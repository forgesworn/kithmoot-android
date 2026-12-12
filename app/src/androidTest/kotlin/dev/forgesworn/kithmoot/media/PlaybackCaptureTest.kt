package dev.forgesworn.kithmoot.media

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.graphics.Color
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dev.forgesworn.kithmoot.MainActivity
import dev.forgesworn.kithmoot.drawing.DrawingTargetActivity
import dev.forgesworn.kithmoot.service.ScreenShareService
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.webrtc.EglBase
import org.webrtc.CapturerObserver
import org.webrtc.JavaI420Buffer
import org.webrtc.PeerConnectionFactory
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import org.webrtc.audio.JavaAudioDeviceModule
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.sin

/** Separate instrumentation-package UID: captured media, never a person's app. */
class PlaybackToneActivity : Activity() {
    private var tone: AudioTrack? = null
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(TextView(this).apply { text = "Synthetic playback capture test" })
        val samples = ShortArray(48_000) { (sin(it * 2 * Math.PI * 440 / 48_000) * 8_000).toInt().toShort() }
        tone = AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA).setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_ALL).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(48_000).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(samples.size * 2).build().also {
                it.write(samples, 0, samples.size); it.setLoopPoints(0, samples.size, -1); it.play()
            }
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); if (intent.getBooleanExtra("stop", false)) finish() }
    override fun onDestroy() { tone?.stop(); tone?.release(); super.onDestroy() }
}

class PlaybackCaptureTest {
    @Test fun composedTrackShowsOnlySelectedLumaAndChromaAndCoversAfterResize() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(instrumentation.targetContext).createInitializationOptions(),
        )
        val frames = mutableListOf<Triple<Set<Int>, Set<Int>, Set<Int>>>()
        val receiver = object : CapturerObserver {
            override fun onCapturerStarted(success: Boolean) = Unit
            override fun onCapturerStopped() = Unit
            override fun onFrameCaptured(frame: VideoFrame) {
                val image = checkNotNull(frame.buffer.toI420())
                try {
                    fun values(bytes: ByteBuffer, stride: Int, width: Int, height: Int) =
                        (0 until height).flatMap { row -> (0 until width).map { column ->
                            bytes.get(row * stride + column).toInt() and 255
                        } }.toSet()
                    frames.add(Triple(
                        values(image.dataY, image.strideY, image.width, image.height),
                        values(image.dataU, image.strideU, image.width / 2, image.height / 2),
                        values(image.dataV, image.strideV, image.width / 2, image.height / 2),
                    ))
                } finally {
                    image.release()
                }
            }
        }
        var now = 0L
        val capture = ScreenShareRedaction(receiver, readDisplayRotation = { 0 }, composeAreas = true, elapsedRealtime = { now })
        val masked = Triple(setOf(32), setOf(128), setOf(128))
        val raw = JavaI420Buffer.allocate(128, 64)
        val frame = VideoFrame(raw, 0, 0)
        try {
            // Two selected coloured regions. The middle band represents content
            // outside the selection and has different values in all planes.
            fun bands(plane: ByteBuffer, stride: Int, width: Int, height: Int, left: Int, middle: Int, right: Int) {
                for (y in 0 until height) for (x in 0 until width) {
                    val value = if (x < width / 4) left else if (x >= 3 * width / 4) right else middle
                    plane.put(y * stride + x, value.toByte())
                }
            }
            bands(raw.dataY, raw.strideY, 128, 64, 67, 240, 183)
            bands(raw.dataU, raw.strideU, 64, 32, 42, 222, 99)
            bands(raw.dataV, raw.strideV, 64, 32, 77, 233, 151)
            capture.onCapturerStarted(true)
            capture.sourceReady(capture.sourceChanging(), 128 to 64)
            capture.requestPreview(0)
            capture.onFrameCaptured(frame)
            assertEquals(masked, frames.single())
            val preview = checkNotNull(capture.preview.value)
            val areas = listOf(ScreenMask(0f, 0f, .25f, 1f), ScreenMask(.75f, 0f, 1f, 1f))
            assertTrue(capture.approve(preview, areas))
            assertTrue(capture.state.value.awaitingStart)
            now += 60_000
            bands(raw.dataY, raw.strideY, 128, 64, 240, 240, 240)
            capture.onFrameCaptured(frame)
            assertEquals("The share stays covered even after a slow switch", masked, frames.last())
            bands(raw.dataY, raw.strideY, 128, 64, 67, 240, 183)
            assertTrue(capture.startComposition())
            capture.onFrameCaptured(frame)
            assertEquals(Triple(setOf(32, 67, 183), setOf(128, 42, 99), setOf(128, 77, 151)), frames.last())

            val revision = capture.sourceChanging()
            capture.onFrameCaptured(frame)
            assertEquals("Resizing covers a live share", masked, frames.last())
            assertFalse(capture.approve(preview, areas))
            capture.sourceReady(revision, 128 to 64)
            capture.requestPreview(0)
            capture.onFrameCaptured(frame)
            assertTrue(capture.approve(checkNotNull(capture.preview.value), areas))
            capture.hide()
            assertFalse(capture.startComposition())
            capture.onFrameCaptured(frame)
            assertEquals("Covering again cancels the pending start", masked, frames.last())

            capture.requestPreview(0)
            capture.onFrameCaptured(frame)
            assertTrue(capture.approve(checkNotNull(capture.preview.value), areas))
            capture.sourceChanging()
            assertFalse(capture.startComposition())
            capture.onFrameCaptured(frame)
            assertEquals("Resizing cancels the pending start", masked, frames.last())
            assertFalse(capture.approve(preview, areas))
        } finally {
            capture.onCapturerStopped()
            frame.release()
        }
    }

    @Test fun playback_enters_the_audio_buffer_and_stops_with_screen_capture() = runBlocking {
        // The automatic consent click is confined to a disposable emulator.
        assumeTrue(android.os.Build.HARDWARE in setOf("ranchu", "goldfish"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, android.Manifest.permission.RECORD_AUDIO)
        automation.grantRuntimePermission(context.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val permission = scenario.requestDisplayCapture()
            instrumentation.runOnMainSync { ScreenShareService.start(context) }
            withTimeout(5_000) { ScreenShareService.running.first { it } }
            PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context).createInitializationOptions())
            val playback = PlaybackAudio()
            val callbackPeak = java.util.concurrent.atomic.AtomicInteger(0)
            val module = JavaAudioDeviceModule.builder(context).setSampleRate(48_000)
                .setAudioBufferCallback { buffer, format, channels, rate, bytes, time ->
                    playback.fill(buffer, format, channels, rate, bytes)
                    val pcm = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
                    callbackPeak.set((0 until bytes / 2).maxOf { kotlin.math.abs(pcm.getShort(it * 2).toInt()) })
                    time
                }
                .createAudioDeviceModule()
            val factory = PeerConnectionFactory.builder().setAudioDeviceModule(module).createPeerConnectionFactory()
            val egl = EglBase.create()
            val media = LocalMedia(context, factory, egl, playback)
            try {
                media.startScreenShare(permission)
                assertTrue(playback.active)
                assertFalse(playback.microphone)
                val tone = Intent().setComponent(ComponentName(instrumentation.context.packageName, PlaybackToneActivity::class.java.name))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(tone)
                val buffer = ByteBuffer.allocateDirect(960).order(ByteOrder.LITTLE_ENDIAN)
                module.requestStartRecording()
                withTimeout(10_000) { while (callbackPeak.get() < 100) delay(10) }
                assertTrue("Another app's sound must enter WebRTC's input callback", callbackPeak.get() > 100)
                assertEquals(listOf("screen-audio", "screen"), media.tracks.value.map { it.role })
                media.stopScreenShare()
                assertFalse(playback.active)
                assertTrue(media.tracks.value.isEmpty())
                playback.fill(buffer, AudioFormat.ENCODING_PCM_16BIT, 1, 48_000, 960)
                assertTrue((0 until 960).all { buffer.get(it) == 0.toByte() })
            } finally {
                module.requestStopRecording(); media.releaseAll(); factory.dispose(); module.release(); egl.release(); ScreenShareService.stop(context)
                context.startActivity(Intent().setComponent(ComponentName(instrumentation.context.packageName, PlaybackToneActivity::class.java.name))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("stop", true))
            }
        }
    }

    @Test fun protectedProjectionCoversTheSourceAndLeavesPlaybackOff() = runBlocking {
        assumeTrue(android.os.Build.HARDWARE in setOf("ranchu", "goldfish"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(context.packageName, android.Manifest.permission.RECORD_AUDIO)
        automation.grantRuntimePermission(context.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val consent = scenario.requestDisplayCapture()
            instrumentation.runOnMainSync { ScreenShareService.start(context) }
            withTimeout(5_000) { ScreenShareService.running.first { it } }
            PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context).createInitializationOptions())
            val factory = PeerConnectionFactory.builder().createPeerConnectionFactory()
            val egl = EglBase.create()
            val playback = PlaybackAudio()
            val media = LocalMedia(context, factory, egl, playback)
            val target = ComponentName(instrumentation.context.packageName, DrawingTargetActivity::class.java.name)
            try {
                val track = checkNotNull(media.startScreenShare(consent, shareAudio = true, redact = true))
                val controller = checkNotNull(media.screenRedaction)
                val samples = AtomicReference<Pair<Int, Int>?>(null)
                val sink = VideoSink { frame ->
                    val yuv = frame.buffer.toI420() ?: return@VideoSink
                    try {
                        val y = yuv.dataY
                        val row = (yuv.height * .25).toInt() * yuv.strideY
                        samples.set((y.get(row + yuv.width / 4).toInt() and 255) to
                            (y.get(row + 3 * yuv.width / 4).toInt() and 255))
                    } finally { yuv.release() }
                }
                track.addSink(sink)
                try {
                    withTimeout(5_000) { controller.state.first { it.geometry != null } }
                    assertEquals(listOf("screen"), media.tracks.value.map { it.role })
                    assertFalse(playback.active)
                    context.startActivity(Intent().setComponent(target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    withTimeout(5_000) {
                        while (automation.rootInActiveWindow?.findAccessibilityNodeInfosByText("Target clicks: 0").isNullOrEmpty()) delay(50)
                    }
                    withTimeout(5_000) { while (samples.get() == null) delay(20) }
                    assertEquals("Outgoing picture starts fully covered", 32 to 32, samples.get())
                    controller.requestPreview(delayMillis = 500)
                    val preview = withTimeout(5_000) { controller.preview.first { it != null } }!!
                    assertTrue("The private preview shows the white target source",
                        Color.red(preview.picture.getPixel(preview.picture.width / 4, preview.picture.height / 4)) > 200)
                    assertTrue(controller.approve(preview, listOf(ScreenMask(.10f, .10f, .45f, .45f))))
                    withTimeout(5_000) { while ((samples.get()?.second ?: 0) < 170) delay(20) }
                    assertEquals("The outgoing track still covers the chosen area", 32, samples.get()?.first)
                    controller.hide()
                    withTimeout(5_000) { while (samples.get() != (32 to 32)) delay(20) }
                } finally {
                    track.removeSink(sink)
                }
            } finally {
                media.releaseAll(); factory.dispose(); egl.release(); ScreenShareService.stop(context)
                context.startActivity(Intent().setComponent(target)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("stop", true))
            }
        }
    }

    private fun ActivityScenario<MainActivity>.requestDisplayCapture(): Intent {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val automation = instrumentation.uiAutomation
        var permission: Intent? = null
        val returned = CountDownLatch(1)
        onActivity { activity ->
            val launcher = activity.activityResultRegistry.register("synthetic-projection", ActivityResultContracts.StartActivityForResult()) { result ->
                if (result.resultCode == Activity.RESULT_OK) permission = result.data
                returned.countDown()
            }
            val manager = activity.getSystemService(MediaProjectionManager::class.java)
            launcher.launch(if (android.os.Build.VERSION.SDK_INT >= 34) manager.createScreenCaptureIntent(
                android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay()) else manager.createScreenCaptureIntent())
        }
        val deadline = SystemClock.uptimeMillis() + 15_000
        while (returned.count > 0 && SystemClock.uptimeMillis() < deadline) {
            val root = automation.rootInActiveWindow
            for (label in listOf("Entire screen", "Start now", "Start recording", "Share screen", "Start")) {
                root?.findAccessibilityNodeInfosByText(label)?.firstOrNull { it.isClickable }
                    ?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            SystemClock.sleep(200)
        }
        assertTrue("Screen capture consent did not complete", returned.await(1, TimeUnit.SECONDS))
        return checkNotNull(permission) { "Android did not grant screen capture consent" }
    }
}
