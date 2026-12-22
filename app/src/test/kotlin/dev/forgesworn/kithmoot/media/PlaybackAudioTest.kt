package dev.forgesworn.kithmoot.media

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.*

class PlaybackAudioTest {
    @Test fun `screen-only or muted capture never forwards microphone samples`() {
        val audio = PlaybackAudio()
        val buffer = ByteBuffer.allocateDirect(960).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until 480) buffer.putShort(i * 2, 2345)
        audio.fill(buffer, 2, 1, 48_000, 960)
        assertTrue((0 until 960).all { buffer.get(it) == 0.toByte() })
        audio.microphone = true
        buffer.putShort(0, 2345)
        audio.fill(buffer, 2, 1, 48_000, 960)
        assertEquals(2345.toShort(), buffer.getShort(0))
        audio.microphone = false
        audio.fill(buffer, 99, 2, 44_100, 960)
        assertTrue((0 until 960).all { buffer.get(it) == 0.toByte() })
    }
    @Test fun `mixing clips instead of wrapping into inverted audio`() {
        assertEquals(Short.MAX_VALUE, mixPcm(30_000, 10_000))
        assertEquals(Short.MIN_VALUE, mixPcm(-30_000, -10_000))
        assertEquals(1_234.toShort(), mixPcm(0, 1_234))
    }

    @Test fun `unmuting after mute drains one 20 ms boundary frame across sample rates`() {
        for (rate in listOf(44_100, 48_000)) {
            val audio = PlaybackAudio()
            val frameCount = 480 // 10 ms at 48 kHz
            val bytes = frameCount * 2
            val buffer = ByteBuffer.allocateDirect(bytes).order(ByteOrder.LITTLE_ENDIAN)
            fun fillWith(sample: Short) {
                for (i in 0 until frameCount) buffer.putShort(i * 2, sample)
            }
            // Start live: passes immediately.
            audio.microphone = true
            fillWith(1_500)
            audio.fill(buffer, android.media.AudioFormat.ENCODING_PCM_16BIT, 1, rate, bytes)
            assertEquals(1_500.toShort(), buffer.getShort(0))

            // Mute: zeroes output.
            audio.microphone = false
            fillWith(9_000)
            audio.fill(buffer, android.media.AudioFormat.ENCODING_PCM_16BIT, 1, rate, bytes)
            assertTrue((0 until bytes).all { buffer.get(it) == 0.toByte() })

            // Unmute: first 20 ms of captured frames (which can span the click) are drained to silence.
            audio.microphone = true
            val guardFrames = kotlin.math.ceil(rate / 50.0).toInt()
            var drained = 0
            while (drained < guardFrames) {
                fillWith(8_000)
                audio.fill(buffer, android.media.AudioFormat.ENCODING_PCM_16BIT, 1, rate, bytes)
                val expectZero = minOf(frameCount, guardFrames - drained)
                for (i in 0 until expectZero) assertEquals(0.toShort(), buffer.getShort(i * 2))
                drained += frameCount
            }
            // The next frame carries fresh speech cleanly.
            fillWith(2_400)
            audio.fill(buffer, android.media.AudioFormat.ENCODING_PCM_16BIT, 1, rate, bytes)
            assertEquals(2_400.toShort(), buffer.getShort(0))
        }
    }
}
