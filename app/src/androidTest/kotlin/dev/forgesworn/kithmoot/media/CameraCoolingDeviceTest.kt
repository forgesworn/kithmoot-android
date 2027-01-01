package dev.forgesworn.kithmoot.media

import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import dev.forgesworn.kithmoot.MainActivity
import dev.forgesworn.kithmoot.media.effects.BackgroundChoice
import dev.forgesworn.kithmoot.media.effects.BackgroundPreference
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.webrtc.EglBase
import org.webrtc.PeerConnectionFactory
import org.webrtc.VideoSink

class CameraCoolingDeviceTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)

    /** Run only on a disposable emulator. The override affects the entire virtual device. */
    @Test fun cameraResizesOnTheSameTrackAndWaitsForCooling() {
        assumeTrue("Explicit emulator temperature test only",
            InstrumentationRegistry.getArguments().getString("cameraCooling") == "true")
        check(Build.HARDWARE in setOf("ranchu", "goldfish"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val automation = instrumentation.uiAutomation
        val power = requireNotNull(context.getSystemService(PowerManager::class.java))
        fun command(text: String): String = ParcelFileDescriptor.AutoCloseInputStream(
            automation.executeShellCommand(text),
        ).bufferedReader().use { it.readText().trim() }
        check(command("getprop ro.kernel.qemu") == "1")
        automation.grantRuntimePermission(context.packageName, android.Manifest.permission.CAMERA)
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context).createInitializationOptions())
        val egl = EglBase.create()
        val factory = PeerConnectionFactory.builder().createPeerConnectionFactory()
        val media = LocalMedia(context, factory, egl)
        val count = AtomicLong()
        val size = AtomicReference<Pair<Int, Int>>()
        val sink = VideoSink { frame ->
            size.set(maxOf(frame.rotatedWidth, frame.rotatedHeight) to minOf(frame.rotatedWidth, frame.rotatedHeight))
            count.incrementAndGet()
        }
        val results = JSONArray()

        fun status(value: Int) {
            command("cmd thermalservice override-status $value")
            val deadline = SystemClock.elapsedRealtime() + 5_000
            while (power.currentThermalStatus != value && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(100)
            assertEquals(value, power.currentThermalStatus)
            media.refreshCameraFormat()
        }

        try {
            status(PowerManager.THERMAL_STATUS_NONE)
            media.setBackground(BackgroundChoice())
            val track = requireNotNull(media.startCamera())
            track.addSink(sink)
            fun checkFrames(label: String, maxWidth: Int, maxHeight: Int, minWidth: Int = 1) {
                val before = count.get()
                val deadline = SystemClock.elapsedRealtime() + 20_000
                while (SystemClock.elapsedRealtime() < deadline) {
                    val picture = size.get()
                    if (count.get() >= before + 3 && picture != null &&
                        picture.first in minWidth..maxWidth && picture.second in 1..maxHeight) break
                    SystemClock.sleep(100)
                }
                assertSame(track, media.localCameraTrack)
                assertTrue("$label still delivers frames", count.get() >= before + 3)
                val current = requireNotNull(size.get())
                assertTrue("$label dimensions $current", current.first in minWidth..maxWidth && current.second in 1..maxHeight)
                results.put(JSONObject().put("phase", label).put("width", current.first)
                    .put("height", current.second).put("frames", count.get()))
            }

            checkFrames("cool", 1280, 720, minWidth = 641)
            status(PowerManager.THERMAL_STATUS_LIGHT)
            checkFrames("light", 480, 270)
            media.setBackground(BackgroundPreference.DEFAULT)
            checkFrames("light with default background", 480, 270)
            media.setBackground(BackgroundChoice())
            status(PowerManager.THERMAL_STATUS_SEVERE)
            checkFrames("severe", 480, 270)
            status(PowerManager.THERMAL_STATUS_NONE)
            checkFrames("just cooled", 480, 270)
            val restore = SystemClock.elapsedRealtime() + 90_000
            while (SystemClock.elapsedRealtime() < restore) {
                SystemClock.sleep(2_000)
                media.refreshCameraFormat()
            }
            checkFrames("recovered", 1280, 720, minWidth = 641)
            track.removeSink(sink)
            File(context.cacheDir, "camera-cooling.json").writeText(results.toString())
        } finally {
            try {
                command("cmd thermalservice reset")
            } finally {
                media.releaseAll()
                factory.dispose()
                egl.release()
            }
        }
    }
}
