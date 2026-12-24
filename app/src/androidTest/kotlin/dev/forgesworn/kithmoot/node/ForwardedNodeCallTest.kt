package dev.forgesworn.kithmoot.node

import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import dev.forgesworn.kithmoot.account.LocalSigner
import dev.forgesworn.kithmoot.crypto.hexToBytes
import dev.forgesworn.kithmoot.media.ForwardedKeeperAccess
import dev.forgesworn.kithmoot.media.WebRtcEngine
import dev.forgesworn.kithmoot.media.effects.BackgroundChoice
import dev.forgesworn.kithmoot.media.remoteAudioPlayback
import dev.forgesworn.kithmoot.protocol.CallMembership
import dev.forgesworn.kithmoot.protocol.NodeRoomRecord
import dev.forgesworn.kithmoot.protocol.NodeRooms
import dev.forgesworn.kithmoot.protocol.RtpAdmission
import dev.forgesworn.kithmoot.protocol.RtpPlan
import dev.forgesworn.kithmoot.protocol.RtpPresence
import dev.forgesworn.kithmoot.protocol.deriveRoom
import dev.forgesworn.kithmoot.protocol.readRtpRequest
import dev.forgesworn.kithmoot.protocol.requestRtpSlots
import dev.forgesworn.kithmoot.protocol.sealRtpChallenges
import dev.forgesworn.kithmoot.protocol.sealRtpDecisions
import dev.forgesworn.kithmoot.relay.OkHttpRelaySockets
import dev.forgesworn.kithmoot.session.EpochGateResult
import dev.forgesworn.kithmoot.session.Roles
import dev.forgesworn.kithmoot.session.RoomSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.webrtc.AudioTrack
import org.webrtc.AudioTrackSink
import org.webrtc.VideoSink
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule
import java.io.File
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.sin

/** One phone in a call that a disposable local node forwards, with the call
 * parts that the app uses and none of its screens. The computer that runs the
 * emulator keeps the room in a browser, tells the phone when to leave and come
 * back, and judges what the phone says it hears and sees. An emulator on the
 * same computer says nothing about quality, capacity or a real phone. */
class ForwardedNodeCallTest {
    private class Received {
        val loudMs = AtomicLong(); val soundMs = AtomicLong(); val frames = AtomicLong()
    }

    @Test fun aPhoneTakesPartInAForwardedCall() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val path = InstrumentationRegistry.getArguments().getString("nodeConfig")
        assumeTrue("The local node trial was not requested", path != null)
        assertTrue(android.os.Build.HARDWARE in setOf("ranchu", "goldfish"))
        val config = File(requireNotNull(path)).let { file -> Json.parseToJsonElement(file.readText()).jsonObject.also { file.delete() } }
        val context = instrumentation.targetContext
        for (permission in listOf(android.Manifest.permission.CAMERA, android.Manifest.permission.RECORD_AUDIO))
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, permission)
        val orders = File(context.filesDir, "forwarded-phone-order")
        // Counts and states only: never a link, a login, an address or a key.
        fun tell(row: JsonObject) = instrumentation.sendStatus(2, Bundle().apply { putString("phone", row.toString()) })
        fun tell(stage: String) = tell(buildJsonObject { put("stage", stage) })

        val now = { System.currentTimeMillis() / 1000 }
        val node = requireNotNull(NodeRooms.parseLink(config.getValue("browserLink").jsonPrimitive.content, now()))
        val http = fixtureNodeHttp(config.getValue("certificate").jsonPrimitive.content, config.getValue("port").jsonPrimitive.int).build()
        val client = NodeClient(http, now)
        val store = NodeStore(NativeNodeMemoryStorage(), NativeNodeMemoryStorage(), NativeNodeMemoryStorage())
        val identity = runBlocking { NodeJoinIdentityStore(NativeNodeMemoryStorage()).identity(node, null, now, { true }) }
        val sockets = OkHttpRelaySockets(http)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val teardown = mutableListOf<() -> Unit>()
        var session: RoomSession? = null
        var stage = "asking to come in"
        try { runBlocking {
            tell(stage)
            val admitted = withTimeout(60_000) { joinNodeAsGuest(node, identity, store, sockets, { true }, now, name = "Phone") }
            val secret = admitted.roomSecret
            val room = deriveRoom(secret); secret.fill(0)
            val signer = LocalSigner(identity.deviceSecretKey)
            val transport = NodeRoomTransport.create(node, signer, NodeDoor.ROOM, sockets, scope, now)
            teardown += transport::close; transport.start()
            withTimeout(10_000) { transport.connected.first { node.relay in it } }
            val live = RoomSession(room, identity, transport, scope, authority = node.authority,
                nodeRoom = node, ends = node.endsAt, now = now, epochProbe = false, requireFreshEpoch = true,
                epochGate = { _, _ -> EpochGateResult.COMMITTED })
            session = live
            stage = "entering the room"; tell(stage)
            live.join()
            val out = AtomicBoolean(false)
            val access = NodeDeviceAccess(node, identity.participant, identity.devicePubkey, store,
                { id -> client.access(node, id, signer) }, { true }, {}, { store.forgetRoom(node.room) }, {}, now)
            teardown += access::close
            // The throwaway room's key, when this phone also has to keep the call.
            val authority = config["authority"]?.jsonPrimitive?.content?.hexToBytes()
            authority?.let { tell(buildJsonObject { putJsonObject("cost") { keeperCost(node, it, now()).forEach { (what, ms) -> put(what, ms) } } }) }
            val keeping = authority?.let { key -> ForwardedKeeperAccess(client, { key.copyOf() },
                { owner -> NodeRoomTransport.create(node, signer, NodeDoor.ROOM, sockets, owner, now) }, { true }, { true }) }
            val call = NodeManagedCall.create(context, live, signer, access, client, scope, { out.set(true) },
                reconnectSignalling = transport::reconnect, awaitSignalling = transport::awaitReady, keeping = keeping)
            teardown += call::dispose
            assertTrue("The node must forward this room's calls", access.forwards && live.forwardsCalls)
            val engine = call.engine
            access.start(scope)
            engine.setCallActive(false)
            engine.start()
            // The default background runs MediaPipe, which stops with SIGILL on the M4's emulated CPU.
            engine.localMedia.setBackground(BackgroundChoice())
            speak(engine)

            val received = ConcurrentHashMap<String, Received>()
            follow(engine, live, scope, received)
            scope.launch {
                while (true) {
                    delay(500)
                    val connections = engine.connections.value
                    val routes = engine.callConnections().values.map { it.route }.distinct()
                    tell(buildJsonObject {
                        put("at", SystemClock.elapsedRealtime()); put("out", out.get())
                        put("notice", engine.fleetwingNotice.value ?: "")
                        put("connected", connections.values.count { it == "connected" }); put("others", connections.size)
                        engine.forwardedKeeper?.let { kept -> putJsonObject("keeper") {
                            put("phase", kept.phase.name); put("people", kept.members.size); put("trouble", kept.trouble ?: "")
                            putJsonArray("outside") { kept.outside.values.forEach { add(JsonPrimitive(it.name)) } }
                        } }
                        putJsonArray("routes") { routes.forEach { add(JsonPrimitive(it)) } }
                        putJsonObject("received") {
                            // Only those whose tracks the call offers now. A device's name here is a few letters of a throwaway key.
                            engine.remoteTracks.value.map { it.device to it.role }.distinct().forEach { (device, role) ->
                                val row = received["$device $role"] ?: return@forEach
                                put("${device.take(6)} $role", if (role == Roles.MIC || role == Roles.SCREEN_AUDIO) row.loudMs.get() else row.frames.get())
                            }
                        }
                    })
                }
            }

            suspend fun enter() {
                val ongoing = withTimeout(60_000) { while (live.calls().isEmpty()) delay(200); live.calls().first().id }
                // The same steps, in the same order, as the app takes to join.
                engine.setCallActive(true)
                live.setCall(CallMembership(ongoing, now()))
                live.claimTogether(setOf(Roles.MIC, Roles.MONITOR))
                assertNotNull("The microphone must start", engine.localMedia.startMicrophone())
                assertNotNull("The camera must start", engine.localMedia.startCamera())
            }
            fun leave() {
                engine.setCallActive(false)
                live.release(Roles.MIC); live.release(Roles.MONITOR)
                live.setCall(null)
            }
            stage = "in the room"; tell(stage)
            while (true) {
                delay(100)
                if (out.get()) {
                    stage = "removed"
                    assertTrue("Nothing may still arrive", engine.remoteTracks.value.isEmpty())
                    assertTrue("Nobody may still be connected", engine.connections.value.isEmpty())
                    withTimeout(5000) { while (engine.localMedia.tracks.value.isNotEmpty() || store.custody(identity.participant, node.room) != null) delay(50) }
                    assertNull(store.custody(identity.participant, node.room))
                    tell(stage)
                    break
                }
                val order = runCatching { orders.readText().trim() }.getOrNull()?.takeIf { it.isNotEmpty() } ?: continue
                orders.delete()
                stage = order
                when (order) {
                    "join" -> enter()
                    "leave" -> leave()
                    "mute" -> assertTrue(engine.localMedia.setMicrophoneMuted(true))
                    "unmute" -> assertTrue(engine.localMedia.setMicrophoneMuted(false))
                    "camera off" -> engine.localMedia.stopCamera()
                    "camera on" -> assertNotNull(engine.localMedia.startCamera())
                    "finish" -> { leave(); break }
                    else -> error("Unknown order")
                }
                tell("did $order")
            }
            room.roomKey.fill(0)
        } } catch (error: Throwable) { throw AssertionError("The phone stopped at: $stage", error) }
        finally {
            teardown.asReversed().forEach { runCatching(it) }
            runCatching { runBlocking { session?.leave() } }
            scope.cancel(); http.connectionPool.evictAll(); identity.deviceSecretKey.fill(0)
            orders.delete()
        }
    }

    /** What a round for a full call costs this device's processor, in ms. */
    private fun keeperCost(node: NodeRoomRecord, authority: ByteArray, now: Long): Map<String, Long> {
        val operator = LocalSigner(ByteArray(32) { 9 }).pubkey; val nonce = "ab".repeat(16)
        val keys = (1..32).map { n -> ByteArray(32) { (n + 20).toByte() } }
        val people = keys.mapIndexed { n, key -> LocalSigner(key).pubkey to RtpPresence.Join("%064x".format(n + 1), "%08x".format(n + 1), "%032x".format(n + 1)) }.toMap()
        val roster = RtpPresence(node.room, 0, "cd".repeat(16), people)
        fun <T> timed(into: MutableMap<String, Long>, what: String, action: () -> T): T { val from = SystemClock.elapsedRealtime(); return action().also { into[what] = SystemClock.elapsedRealtime() - from } }
        val cost = linkedMapOf<String, Long>()
        repeat(2) {
            timed(cost, "invite 32") { sealRtpChallenges(node, roster, operator, now, nonce, people.mapValues { setOf(Roles.MIC, Roles.CAMERA) }, authority, now) }
            val replies = keys.mapIndexed { n, key -> requestRtpSlots(node, roster, operator, now, nonce, mapOf(Roles.MIC to "%032x".format(n + 100), Roles.CAMERA to "%032x".format(n + 200)), key, now) }
            val asked = timed(cost, "read 32") { replies.map { requireNotNull(readRtpRequest(node, it, authority, now)) } }
            val plan = RtpPlan(node.room, roster.call, 0, operator, now, nonce, asked.map { it.endpoint })
            timed(cost, "approve 32") { sealRtpDecisions(node, plan, RtpAdmission.sign(node, plan, authority, now, now + 200), authority, now) }
        }
        return cost
    }

    /** Play and draw what arrives, as the room does, and count it. */
    private fun follow(engine: WebRtcEngine, live: RoomSession, scope: CoroutineScope, received: ConcurrentHashMap<String, Received>) {
        val playback = remoteAudioPlayback()
        val attached = mutableMapOf<Any, () -> Unit>()
        scope.launch(Dispatchers.Default.limitedParallelism(1)) {
            combine(engine.remoteTracks, live.localRoles, engine.output) { tracks, roles, output -> Triple(tracks, output, output.listeningHere(roles, false)) }
                .collect { (tracks, output, listening) ->
                    playback.apply(tracks.mapNotNull { row -> (row.track as? AudioTrack)?.let { it to if (listening) 1.0 else null } })
                    engine.playbackApplied(output)
                    val current = tracks.associateBy { it.track as Any }
                    (attached.keys - current.keys).forEach { gone -> attached.remove(gone)?.let { runCatching(it) } }
                    for ((track, row) in current) if (track !in attached) {
                        val count = received.getOrPut("${row.device} ${row.role}", ::Received)
                        when (track) {
                            is AudioTrack -> {
                                val sink = AudioTrackSink { data, bits, rate, channels, frames, _ ->
                                    if (bits != 16 || rate <= 0) return@AudioTrackSink
                                    val samples = data.duplicate().order(ByteOrder.nativeOrder()).asShortBuffer()
                                    var square = 0.0
                                    val total = minOf(samples.remaining(), frames * channels)
                                    for (i in 0 until total) { val value = samples.get(i) / 32768.0; square += value * value }
                                    val ms = 1000L * frames / rate
                                    count.soundMs.addAndGet(ms)
                                    if (total > 0 && square / total > 0.0001) count.loudMs.addAndGet(ms)
                                }
                                track.addSink(sink); attached[track] = { track.removeSink(sink) }
                            }
                            is VideoTrack -> {
                                val sink = VideoSink { count.frames.incrementAndGet() }
                                track.addSink(sink); attached[track] = { track.removeSink(sink) }
                            }
                        }
                    }
                }
        }
    }

    /** The emulator has no microphone. Give the recorder short notes of changing
     * pitch where its samples arrive, before anything the app does to them:
     * a steady tone would be taken for noise, or for the others' echo. */
    private fun speak(engine: WebRtcEngine) {
        val input = WebRtcEngine::class.java.getDeclaredField("audioDevice").run { isAccessible = true; get(engine) as JavaAudioDeviceModule }.audioInput
        val field = input.javaClass.getDeclaredField("audioBufferCallback").apply { isAccessible = true }
        val app = field.get(input) as JavaAudioDeviceModule.AudioBufferCallback
        var at = 0L
        field.set(input, JavaAudioDeviceModule.AudioBufferCallback { buffer, format, channels, rate, bytes, time ->
            val samples = buffer.duplicate().order(ByteOrder.nativeOrder()).apply { position(0) }.asShortBuffer()
            for (frame in 0 until bytes / (2 * channels)) {
                val note = at / (rate / 4); val within = at % (rate / 4)
                val value = if (within < rate / 5) (9000 * sin(2 * PI * (550 + 90 * (note % 7)) * within / rate)).toInt().toShort() else 0
                for (channel in 0 until channels) samples.put(frame * channels + channel, value)
                at++
            }
            app.onBuffer(buffer, format, channels, rate, bytes, time)
        })
    }
}
