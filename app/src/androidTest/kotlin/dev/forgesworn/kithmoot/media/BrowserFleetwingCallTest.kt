package dev.forgesworn.kithmoot.media

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dev.forgesworn.kithmoot.KithMootApplication
import dev.forgesworn.kithmoot.crypto.hexToBytes
import dev.forgesworn.kithmoot.protocol.*
import dev.forgesworn.kithmoot.relay.*
import dev.forgesworn.kithmoot.session.*
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.webrtc.AudioTrack
import org.webrtc.PeerConnection
import org.webrtc.VideoTrack

/** The other endpoint is a Chromium page on the host. Use only a disposable
 * call probe emulator with synthetic cameras and host audio disabled. */
class BrowserFleetwingCallTest {
    private val probe = InstrumentationRegistry.getInstrumentation()

    private fun report(message: String) = probe.sendStatus(0, Bundle().apply {
        putString("stream", "Browser call $message\n")
    })

    @Test fun nativeAnswersBrowser() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("browserFleetwing") == "true")
        check(Build.HARDWARE in setOf("ranchu", "goldfish"))
        val app = probe.targetContext.applicationContext as KithMootApplication
        check(app.packageName == "dev.forgesworn.kithmoot.callprobe")
        val config = File(app.filesDir, "browser-fleetwing.json").let {
            try { JSONObject(it.readText()) } finally { it.delete() }
        }
        for (permission in listOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA))
            probe.uiAutomation.grantRuntimePermission(app.packageName, permission)
        ActivityScenario.launch(ComponentActivity::class.java).use {
            runBlocking { answer(app, config) }
        }
    }

    private suspend fun answer(app: KithMootApplication, config: JSONObject) {
        val port = config.getInt("port").also { require(it in 1024..65535) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val urls = listOf("ws://127.0.0.1:$port")
        val pool = RelayPool(urls, OkHttpRelaySockets(), scope, pinnedUrls = urls.toSet())
        val room = deriveRoom(config.getString("seed").hexToBytes())
        val now = System.currentTimeMillis() / 1000
        val identity = PrimaryIdentity.create(room.roomId, now + 600, now)
        val session = RoomSession(room, identity, pool, scope, requireFleetwing = config.getBoolean("required"))
        val turn = config.optJSONObject("turn")
        val servers = listOfNotNull(turn?.let {
            val relayPort = it.getInt("port").also { p -> require(p in 1024..65535) }
            // 10.0.2.2 reaches only the emulator host’s loopback interface.
            PeerConnection.IceServer.builder("turn:10.0.2.2:$relayPort?transport=udp")
                .setUsername(it.getString("username")).setPassword(it.getString("credential")).createIceServer()
        })
        val engine = WebRtcEngine(app, session, scope, servers, relayOnly = turn != null)
        suspend fun progress(): List<Long> {
            val tracks = engine.remoteTracks.value.associateBy { it.mid }
            val counts = engine.receivedMediaProgress().values.flatten().filter { it.flow == RtpFlow.INBOUND }
            val packets = counts.filter { tracks[it.mid]?.track is AudioTrack }.sumOf { it.counter }
            val frames = counts.filter { tracks[it.mid]?.track is VideoTrack }.sumOf { it.counter }
            val tx = engine.fleetwingCounts(true).single()
            val rx = engine.fleetwingCounts(false).single()
            return listOf(packets, frames, tx[0], tx[1], rx[0], rx[1])
        }
        try {
            pool.start()
            session.join()
            report("joined")
            val call = withTimeout(30_000) {
                session.participants.first { session.calls().isNotEmpty() }
                session.calls().first()
            }
            engine.setCallActive(true, soundOff = true)
            engine.start()
            session.setCall(CallMembership(call.id, call.since))
            report("answered")
            withTimeout(35_000) { engine.connections.first { "connected" in it.values } }
            check(session.mediaRoster.value.signed.size == 1)
            report("connected")
            session.sendChat("Android connected")
            withTimeout(20_000) { session.chat.first { rows -> rows.any { it.body == "Desktop received" } } }
            report("two-way chat")
            session.claim(Roles.MIC)
            session.claim(Roles.CAMERA)
            checkNotNull(engine.localMedia.startMicrophone())
            engine.localMedia.setBackground(dev.forgesworn.kithmoot.media.effects.BackgroundChoice())
            checkNotNull(engine.localMedia.startCamera())
            delay(6_000)
            // An ICE state notification can precede the selected pair
            // statistics. Verify the path while both tracks are flowing.
            if (turn != null) {
                val route = engine.callConnections().values.single().route
                check("TURN relay" in route && "other end also uses a relay" in route) { "Unexpected probe route: $route" }
                report("both relayed")
            }
            val before = progress()
            report("before $before")
            delay(8_000)
            val after = progress()
            report("after $after")
            check(after.zip(before).all { (end, start) -> end > start })
            report("media passed")
        } finally {
            engine.stop()
            session.leave()
            pool.stop()
            scope.cancel()
            engine.dispose()
        }
    }
}
