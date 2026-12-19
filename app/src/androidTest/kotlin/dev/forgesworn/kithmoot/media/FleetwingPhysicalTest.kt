package dev.forgesworn.kithmoot.media

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.hexToBytes
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.protocol.*
import dev.forgesworn.kithmoot.relay.*
import dev.forgesworn.kithmoot.session.*
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.webrtc.*

/** Opt-in on disposable probe packages only. The USB control socket transports
 * signed room events. RTP must select TURN on both sides. No camera, screen
 * capture, real room keys or recorded samples are used. */
class FleetwingPhysicalTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun report(line: String) {
        instrumentation.sendStatus(0, Bundle().apply { putString("stream", "FW $line\n") })
    }

    @Test fun relayCall() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("fleetwingProbe") == "true")
        val context = instrumentation.targetContext
        check(context.packageName == "dev.forgesworn.kithmoot.callprobe")
        check(android.os.Build.HARDWARE !in setOf("ranchu", "goldfish"))
        val config = File(context.filesDir, "fw-test.json").let {
            try { JSONObject(it.readText()) } finally { it.delete() }
        }
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val network = checkNotNull(manager.activeNetwork)
        val vpn = manager.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        check(vpn == config.getBoolean("vpn")) { "Wrong default route for test app" }
        val host = config.getString("host")
        val port = config.getInt("port")
        val salt = config.getString("salt")
        val observed = mapped(network, host, port, salt)
        val ice = PeerConnection.IceServer.builder("turn:$host:$port?transport=udp")
            .setUsername(config.getString("user")).setPassword(config.getString("password")).createIceServer()
        val signed = config.getBoolean("signed")
        Socket("127.0.0.1", config.getInt("usb")).use { socket ->
            val writer = socket.getOutputStream().bufferedWriter()
            fun write(line: String) = synchronized(writer) { writer.write(line); writer.newLine(); writer.flush() }
            write(config.getString("token") + " " + observed)
            val reader = socket.getInputStream().bufferedReader()
            check(reader.readLine() == "start")
            val events = MutableSharedFlow<NostrEvent>(extraBufferCapacity = 256)
            val transport = object : RoomTransport {
                override fun publish(event: NostrEvent) { write(event.toCompactJson()) }
                override fun subscribe(filters: List<Filter>): Flow<NostrEvent> = events.filter { event ->
                    filters.any { it.kinds == null || event.kind in it.kinds!! }
                }
            }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val room = deriveRoom(config.getString("seed").hexToBytes())
            val now = System.currentTimeMillis() / 1000
            val identity = PrimaryIdentity.create(room.roomId, now + 600, now)
            val session = RoomSession(room, identity, transport, scope, requireFleetwing = signed)
            val engine = WebRtcEngine(context, session, scope, listOf(ice), relayOnly = true)
            val factory = WebRtcEngine::class.java.getDeclaredField("factory").run {
                isAccessible = true
                get(engine) as PeerConnectionFactory
            }
            // A silent Opus track. PlaybackAudio overwrites the input while
            // its microphone flag is false. Also mute the native input.
            val adm = WebRtcEngine::class.java.getDeclaredField("audioDevice").run {
                isAccessible = true
                get(engine) as org.webrtc.audio.JavaAudioDeviceModule
            }
            adm.setMicrophoneMute(true)
            val mic = factory.createAudioSource(MediaConstraints())
            val audio = factory.createAudioTrack("mic-fixture", mic)
            val video = factory.createVideoSource(false)
            val camera = factory.createVideoTrack("camera-fixture", video)
            val screen = factory.createVideoTrack("screen-fixture", video)
            @Suppress("UNCHECKED_CAST")
            val tracks = LocalMedia::class.java.getDeclaredField("_tracks").run {
                isAccessible = true
                get(engine.localMedia) as MutableStateFlow<List<LocalTrack>>
            }
            runBlocking {
                val receive = scope.launch(Dispatchers.IO) {
                    runCatching {
                        while (isActive) {
                            val line = reader.readLine() ?: break
                            events.emit(NostrEvent.fromJson(Json.parseToJsonElement(line).jsonObject))
                        }
                    }
                }
                var frames: Job? = null
                try {
                    session.join()
                    engine.setCallActive(true, soundOff = true)
                    engine.start()
                    session.setCall(CallMembership(config.getString("call"), now))
                    report("joined vpn=$vpn signed=$signed")
                    withTimeout(25_000) { session.remoteDevices.first { it.isNotEmpty() } }
                    repeat(3) {
                        session.sendChat(if (vpn) "vpn" else "control")
                        delay(600)
                    }
                    withTimeout(8_000) { session.chat.first { rows -> rows.any { it.body == if (vpn) "control" else "vpn" } } }
                    report("chat received")
                    if (config.optBoolean("mixed")) {
                        withTimeout(8_000) { session.mediaRoster.first { it.mismatch } }
                        delay(4_000)
                        check(engine.connections.value.isEmpty())
                        report("mismatch blocked")
                        return@runBlocking
                    }
                    withTimeout(30_000) { engine.connections.first { "connected" in it.values } }
                    val route = engine.callConnections().values.single()
                    check("TURN relay" in route.route && "other end also uses a relay" in route.route)
                    report("connected both-relayed")
                    val sources = listOf(LocalTrack(audio, Roles.MIC), LocalTrack(camera, Roles.CAMERA), LocalTrack(screen, Roles.SCREEN))
                    tracks.value = sources
                    video.capturerObserver.onCapturerStarted(true)
                    frames = scope.launch {
                        var index = 0
                        while (isActive) {
                            val buf = JavaI420Buffer.allocate(320, 240)
                            buf.dataY.put(ByteArray(320 * 240) { (it / 320 + index).toByte() })
                            buf.dataU.put(ByteArray(160 * 120) { 110 })
                            buf.dataV.put(ByteArray(160 * 120) { 140.toByte() })
                            val frame = VideoFrame(buf, 0, SystemClock.elapsedRealtimeNanos())
                            try { video.capturerObserver.onFrameCaptured(frame) } finally { frame.release() }
                            index += 5
                            delay(80)
                        }
                    }
                    suspend fun sample(): List<Long> {
                        val incoming = engine.receivedMediaProgress().values.flatten().filter { it.flow == RtpFlow.INBOUND }
                        val rx = engine.fleetwingCounts(false).singleOrNull().orEmpty()
                        val tx = engine.fleetwingCounts(true).singleOrNull().orEmpty()
                        val counts = (0..2).map { mid -> incoming.find { it.mid == mid.toString() }?.counter ?: 0L }
                        report("rtp=$counts signedTx=$tx verifiedRx=$rx")
                        if (signed) check(rx.size == 4 && tx.size == 4)
                        else check(rx.isEmpty() && tx.isEmpty())
                        return counts + rx.take(3) + tx.take(3)
                    }
                    delay(4000)
                    val before = sample()
                    tracks.value = sources.filter { it.role != Roles.CAMERA }
                    delay(800)
                    tracks.value = sources
                    delay(8500)
                    val after = sample()
                    check(after.zip(before).all { (a, b) -> a > b }) { "Missing media progress" }
                    check(network == manager.activeNetwork && mapped(network, host, port, salt) == observed)
                    report("media passed")
                    delay(1500)
                } finally {
                    frames?.cancelAndJoin()
                    tracks.value = emptyList()
                    runCatching { engine.stop() }
                    runCatching { session.leave() }
                    receive.cancel()
                    scope.cancel()
                    video.capturerObserver.onCapturerStopped()
                    screen.dispose(); camera.dispose(); video.dispose()
                    audio.dispose(); mic.dispose()
                    engine.dispose()
                }
            }
        }
    }

    // The host matches this per-run digest against the live TURN allocation.
    // No address or digest is printed, stored or sent to another service.
    private fun mapped(network: Network, host: String, port: Int, salt: String): String {
        DatagramSocket().use { socket ->
            network.bindSocket(socket)
            socket.connect(InetSocketAddress(host, port))
            socket.soTimeout = 2300
            val cookie = byteArrayOf(0x21, 0x12, 0xa4.toByte(), 0x42)
            val request = byteArrayOf(0, 1, 0, 0) + cookie + Entropy.bytes(12)
            val response = ByteArray(512)
            socket.send(DatagramPacket(request, request.size))
            socket.receive(DatagramPacket(response, response.size))
            check(response.copyOfRange(4,20).contentEquals(request.copyOfRange(4,20)))
            check(response[0].toInt() == 1 && response[1].toInt() == 1 && response[21].toInt() == 32 && response[25].toInt() == 1)
            val address = cookie.indices.joinToString(".") { ((response[28 + it].toInt() xor cookie[it].toInt()) and 255).toString() }
            return MessageDigest.getInstance("SHA-256").digest((salt + address).encodeToByteArray()).toHex()
        }
    }
}
