package dev.forgesworn.kithmoot.media.broadcast

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference
import java.lang.reflect.Proxy
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SpaceAudioOutputDeviceTest {
    @Test fun resolvesTheSystemAudioBuilder() {
        val audio = Native.load("aaudio", SpaceAAudio::class.java)
        val builder = PointerByReference()
        assertEquals(0, audio.AAudio_createStreamBuilder(builder))
        assertEquals(0, audio.AAudioStreamBuilder_delete(checkNotNull(builder.value)))
    }

    @Test fun rejectsSharedOrWrongInitialRouteBeforeStarting() {
        for (driver in listOf(AudioDriver(sharingMode = 1), AudioDriver(device = INTERNAL_SPEAKER))) {
            val output = driver.output()
            assertThrows(IllegalStateException::class.java) { output.prepare() }
            assertEquals(0, driver.starts)
            assertEquals(0, driver.writes.size)
            assertEquals(1, driver.closes)
        }
    }

    @Test fun writesStereoOnlyWhileTheSelectedRouteAndPermissionRemain() {
        val input = shortArrayOf(30, -20)
        for (interrupt in listOf<(AudioDriver) -> Unit>(
            { it.device = INTERNAL_SPEAKER },
            { it.sharingMode = 1 },
            { it.connected = false },
            { it.permitted = false },
        )) {
            val driver = AudioDriver()
            driver.output().use { output ->
                output.prepare()
                output.write(input)
                interrupt(driver)
                assertThrows(IllegalStateException::class.java) { output.write(input) }
            }
            assertEquals(1, driver.writes.size)
            assertArrayEquals(shortArrayOf(30, 30, -20, -20), driver.writes.single())
            assertEquals(1, driver.closes)
        }
    }

    private class AudioDriver(var device: Int = USB, var sharingMode: Int = 0) {
        var connected = true
        var permitted = true
        var starts = 0
        var closes = 0
        val writes = mutableListOf<ShortArray>()

        private val audio = Proxy.newProxyInstance(
            SpaceAAudio::class.java.classLoader, arrayOf(SpaceAAudio::class.java),
        ) { _, method, args ->
            when (method.name) {
                "AAudio_createStreamBuilder" -> allocate(args[0] as PointerByReference)
                "AAudioStreamBuilder_openStream" -> allocate(args[1] as PointerByReference)
                "AAudioStream_getDeviceId" -> device
                "AAudioStream_getSharingMode" -> sharingMode
                "AAudioStream_getFormat" -> 1
                "AAudioStream_getChannelCount" -> 2
                "AAudioStream_getSampleRate" -> 48_000
                "AAudioStream_setBufferSizeInFrames" -> args[1]
                "AAudioStream_requestStart" -> { starts++; 0 }
                "AAudioStream_getState" -> if (starts == 0) 2 else 4
                "AAudioStream_write" -> {
                    val frames = args[2] as Int
                    writes += (args[1] as Pointer).getShortArray(0, frames * 2)
                    frames
                }
                "AAudioStream_close" -> { closes++; 0 }
                else -> 0
            }
        } as SpaceAAudio

        private fun allocate(reference: PointerByReference): Int {
            reference.value = Pointer.createConstant(1)
            return 0
        }

        fun output() = SpaceAudioOutput(USB, { connected }, { permitted }) { audio }
    }

    private companion object {
        const val USB = 10
        const val INTERNAL_SPEAKER = 3
    }
}
