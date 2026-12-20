package dev.forgesworn.kithmoot.media

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dev.forgesworn.kithmoot.KithMootApplication
import dev.forgesworn.kithmoot.protocol.*
import dev.forgesworn.kithmoot.relay.*
import dev.forgesworn.kithmoot.session.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.webrtc.AudioTrack
import org.webrtc.VideoTrack

/** Ordinary local calls in the disposable two-switch tester. Use an emulator
 * with synthetic cameras and host audio disabled. No remote relay or ICE server. */
class OptInCallTest {
    @Test fun signedMedia() = exercise(false)
    @Test fun mismatchedSettingsKeepChat() = exercise(true)

    private fun exercise(mixed: Boolean) {
        val probe = InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("optInCall") == "true")
        check(Build.HARDWARE in setOf("ranchu", "goldfish"))
        val app = probe.targetContext.applicationContext as KithMootApplication
        check(app.packageName == "dev.forgesworn.kithmoot.mlstest")
        check(app.vmlsPreview.value && app.vmlsBoxes != null)
        val signed = app.getSharedPreferences("kithmoot.display", android.content.Context.MODE_PRIVATE)
            .getBoolean("requireFleetwingV1", false)
        check(signed)
        for (permission in listOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA))
            probe.uiAutomation.grantRuntimePermission(app.packageName, permission)
        ActivityScenario.launch(ComponentActivity::class.java).use {
            runBlocking { call(app, signed, mixed) }
        }
    }

    private suspend fun call(app: KithMootApplication, signed: Boolean, mixed: Boolean) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val events = MutableSharedFlow<NostrEvent>(extraBufferCapacity = 256)
        val transport = object : RoomTransport {
            override fun publish(event: NostrEvent) { check(events.tryEmit(event)) }
            override fun subscribe(filters: List<Filter>): Flow<NostrEvent> = events.filter { event ->
                filters.any { it.kinds == null || event.kind in it.kinds!! }
            }
        }
        val now = System.currentTimeMillis() / 1000
        val room = deriveRoom(ByteArray(32) { 23 })
        val membership = CallMembership("ab".repeat(16), now)
        fun session(required: Boolean) = RoomSession(room,
            PrimaryIdentity.create(room.roomId, now + 600, now), transport, scope, requireFleetwing = required)
        val a = session(signed)
        val b = session(!mixed)
        val sender = WebRtcEngine(app, a, scope, emptyList())
        val receiver = WebRtcEngine(app, b, scope, emptyList())
        fun report(message: String) = InstrumentationRegistry.getInstrumentation().sendStatus(0,
            Bundle().apply { putString("stream", "Opt-in call $message\n") })
        suspend fun progress(): List<Long> {
            val tracks = receiver.remoteTracks.value.associateBy { it.mid }
            val counts = receiver.receivedMediaProgress().values.flatten().filter { it.flow == RtpFlow.INBOUND }
            val packets = counts.filter { tracks[it.mid]?.track is AudioTrack }.sumOf { it.counter }
            val frames = counts.filter { tracks[it.mid]?.track is VideoTrack }.sumOf { it.counter }
            val tx = sender.fleetwingCounts(true).single()
            val rx = receiver.fleetwingCounts(false).single()
            return listOf(packets, frames, tx[0], tx[1], rx[0], rx[1])
        }
        try {
            for ((session, engine) in listOf(a to sender, b to receiver)) {
                session.join()
                engine.setCallActive(true, soundOff = true)
                engine.start()
                session.setCall(membership)
            }
            withTimeout(25_000) {
                a.remoteDevices.first { it.isNotEmpty() }
                b.remoteDevices.first { it.isNotEmpty() }
                a.sendChat("one")
                b.sendChat("two")
                a.chat.first { rows -> rows.any { it.body == "two" } }
                b.chat.first { rows -> rows.any { it.body == "one" } }
            }
            report("two-way chat mixed=$mixed")
            if (mixed) {
                withTimeout(10_000) {
                    a.mediaRoster.first { it.mismatch }
                    b.mediaRoster.first { it.mismatch }
                }
                delay(4_000)
                check(sender.connections.value.isEmpty() && receiver.connections.value.isEmpty())
                report("mixed media refused")
                return
            }
            withTimeout(30_000) { sender.connections.first { "connected" in it.values } }
            a.claim(Roles.MIC)
            a.claim(Roles.CAMERA)
            checkNotNull(sender.localMedia.startMicrophone())
            sender.localMedia.setBackground(dev.forgesworn.kithmoot.media.effects.BackgroundChoice())
            checkNotNull(sender.localMedia.startCamera())
            delay(6_000)
            val before = progress()
            report("before $before")
            delay(8_000)
            val after = progress()
            report("after $after")
            check(after.zip(before).all { (end, start) -> end > start })
        } finally {
            sender.stop()
            receiver.stop()
            a.leave()
            b.leave()
            scope.cancel()
            sender.dispose()
            receiver.dispose()
        }
    }
}
