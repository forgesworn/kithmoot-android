package dev.forgesworn.kithmoot.media

import android.Manifest
import android.os.Build
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dev.forgesworn.kithmoot.protocol.*
import dev.forgesworn.kithmoot.relay.*
import dev.forgesworn.kithmoot.session.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Test
import org.webrtc.AudioTrack
import org.webrtc.VideoTrack
import java.util.concurrent.atomic.AtomicBoolean

/** Local call on a disposable emulator. Only the receiver loss counter is synthetic.
 * Both tracks, the sender statistics and the far end's decode counters are native. */
class SpeechPriorityCallTest {
    @Test fun lossPausesOnlyCameraAndOverrideRestoresTheSameCall() = runBlocking {
        check(Build.HARDWARE in setOf("ranchu", "goldfish"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        for (permission in listOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA))
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, permission)
        val activity = ActivityScenario.launch(ComponentActivity::class.java)
        activity.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val events = MutableSharedFlow<NostrEvent>(extraBufferCapacity = 256)
        val transport = object : RoomTransport {
            override fun publish(event: NostrEvent) { check(events.tryEmit(event)) }
            override fun subscribe(filters: List<Filter>): Flow<NostrEvent> = events.filter { event ->
                filters.any { it.kinds == null || event.kind in it.kinds!! }
            }
        }
        val room = deriveRoom(ByteArray(32) { 23 })
        val now = System.currentTimeMillis() / 1000
        fun session(seed: Int) = RoomSession(room, PrimaryIdentity.create(room.roomId, now + 3600, now,
            ByteArray(32) { seed.toByte() }, ByteArray(32) { (seed + 1).toByte() }), transport, scope)
        val first = session(7)
        val second = session(9)
        val sender = WebRtcEngine(context, first, scope, emptyList())
        val receiver = WebRtcEngine(context, second, scope, emptyList())
        val impaired = AtomicBoolean()
        val observed = AtomicBoolean()
        // A link too small for the camera: speech loses a quarter while the camera is
        // sent and a tenth without it. The pause helps, so it is kept, and a tenth is
        // still too much for the camera to be tried again.
        var last: SpeechReport? = null
        var lost = 0L
        sender.prioritiseSpeech(true, SpeechPriority { stats, tracks ->
            speechReport(stats, tracks)?.let { sample ->
                if (sample.camera != null && sample.loss != null && sample.packets > 0) observed.set(true)
                val before = last?.takeIf { it.mic == sample.mic && it.packets <= sample.packets }
                last = sample
                if (!impaired.get()) sample else {
                    val sending = (sample.camera?.bytes ?: 0) > (before?.camera?.bytes ?: 0)
                    lost += (sample.packets - (before?.packets ?: sample.packets)) / if (sending) 4 else 10
                    sample.copy(loss = SpeechReport.Loss("loss", sample.time, lost), room = null)
                }
            }
        })
        suspend fun counters(): Pair<Long, Long> {
            val tracks = receiver.remoteTracks.value.associateBy { it.mid }
            val counts = withTimeout(5_000) { receiver.receivedMediaProgress() }.values.flatten().filter { it.flow == RtpFlow.INBOUND }
            return counts.filter { tracks[it.mid]?.track is AudioTrack }.sumOf { it.counter } to
                counts.filter { tracks[it.mid]?.track is VideoTrack }.sumOf { it.counter }
        }
        try {
            first.join()
            first.claim(Roles.MIC)
            first.claim(Roles.CAMERA)
            sender.start()
            sender.audioRouting.setActive(true)
            checkNotNull(sender.localMedia.startMicrophone())
            // Use the unprocessed camera. MediaPipe segmentation is outside this transport test.
            sender.localMedia.setBackground(dev.forgesworn.kithmoot.media.effects.BackgroundChoice())
            val camera = checkNotNull(sender.localMedia.startCamera())
            second.join()
            receiver.start()
            withTimeout(20_000) { sender.connections.first { "connected" in it.values } }
            check(withTimeoutOrNull(20_000) { while (counters().second < 10) delay(200); true } == true) {
                "No decoded camera frames. Counters ${counters()}"
            }
            check(withTimeoutOrNull(20_000) { while (!observed.get()) delay(200); true } == true) {
                "Native sender and receiver reports missing"
            }
            assertNull(sender.speechPause.value)
            impaired.set(true)
            withTimeout(15_000) { sender.speechPause.first { it?.reason == SpeechPause.CONNECTION } }
            delay(2_000)
            val before = counters()
            // Outlast the six-second dead-slot report and a refresh of the
            // sender. A healthy microphone must keep the original call alive.
            delay(12_000)
            val paused = counters()
            assertTrue("Speech packets still arrive", paused.first > before.first)
            assertTrue("No camera frames while paused", paused.second > 0 && paused.second == before.second)
            assertSame(camera, sender.localMedia.localCameraTrack)
            sender.localMedia.setMicrophoneMuted(true)
            withTimeout(10_000) { while (counters().second <= paused.second) delay(200) }
            assertTrue(sender.localMedia.micMuted)
            sender.localMedia.setMicrophoneMuted(false)
            withTimeout(10_000) { sender.speechPause.first { it?.reason == SpeechPause.CONNECTION } }
            impaired.set(false)
            withTimeout(65_000) { sender.speechPause.first { it == null } }
            val automatic = counters()
            withTimeout(10_000) { while (counters().second <= automatic.second) delay(200) }
            assertSame(camera, sender.localMedia.localCameraTrack)
            impaired.set(true)
            withTimeout(15_000) { sender.speechPause.first { it?.reason == SpeechPause.CONNECTION } }
            sender.showCameraAnyway()
            withTimeout(10_000) { sender.speechPause.first { it == null } }
            val restored = counters()
            delay(5_000)
            val after = counters()
            instrumentation.sendStatus(0, android.os.Bundle().apply {
                putString("stream", "Incoming (audio packets, video frames) protected $before -> $paused, override $restored -> $after\n")
            })
            assertTrue("Both tracks resume", after.first > restored.first && after.second > restored.second)
            assertNull(sender.speechPause.value)
            assertSame(camera, sender.localMedia.localCameraTrack)
        } finally {
            sender.stop(); receiver.stop(); first.leave(); second.leave(); scope.cancel()
            sender.dispose(); receiver.dispose()
            activity.close()
        }
    }
}
