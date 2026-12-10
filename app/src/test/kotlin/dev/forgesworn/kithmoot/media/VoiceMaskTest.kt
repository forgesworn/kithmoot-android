package dev.forgesworn.kithmoot.media

import android.media.AudioFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class VoiceMaskTest {
    private val rate = 48_000
    private val frames = 480

    @Test
    fun maskingChangesPitchInEachChannelOfTheOutgoingBuffer() {
        val audio = PlaybackAudio().apply { microphone = true }
        val left = DoubleArray(rate)
        val right = DoubleArray(rate)
        for (start in left.indices step frames) {
            val pcm = block(channels = 2, start)
            audio.fill(pcm, AudioFormat.ENCODING_PCM_16BIT, 2, rate, pcm.capacity(), VoiceMaskPreset.HIGHER)
            for (frame in 0 until frames) {
                left[start + frame] = pcm.getShort(frame * 4).toDouble()
                right[start + frame] = pcm.getShort(frame * 4 + 2).toDouble()
            }
        }
        val pitchRatio = 1.2599210498948732
        val leftPitch = strength(left, 200 * pitchRatio)
        val rightPitch = strength(right, 420 * pitchRatio)
        assertTrue(leftPitch > 5 * strength(left, 200.0))
        assertTrue(rightPitch > 5 * strength(right, 420.0))
        assertTrue(leftPitch > 5 * strength(left, 420 * pitchRatio))
        assertTrue(rightPitch > 5 * strength(right, 200 * pitchRatio))
        assertTrue(leftPitch > 500 && rightPitch > 500, "The live mask must carry audible speech.")
    }

    @Test
    fun offPassesOriginalVoiceAndMutingClearsThePreviousFrame() {
        val audio = PlaybackAudio().apply { microphone = true }
        val pcm = block()
        val original = samples(pcm)
        audio.fill(pcm, AudioFormat.ENCODING_PCM_16BIT, 1, rate, pcm.capacity())
        assertEquals(original, samples(pcm))

        repeat(6) {
            val frame = block()
            audio.fill(frame, AudioFormat.ENCODING_PCM_16BIT, 1, rate, frame.capacity(), VoiceMaskPreset.DEEP)
        }
        audio.microphone = false
        val muted = block()
        audio.fill(muted, AudioFormat.ENCODING_PCM_16BIT, 1, rate, muted.capacity(), VoiceMaskPreset.DEEP)
        assertTrue(samples(muted).all { it == 0.toShort() })
        audio.microphone = true
        val unmuted = block()
        audio.fill(unmuted, AudioFormat.ENCODING_PCM_16BIT, 1, rate, unmuted.capacity(), VoiceMaskPreset.DEEP)
        assertTrue(samples(unmuted).take(256).all { it == 0.toShort() })
    }

    @Test
    fun selectedMaskSilencesAnUnsupportedInputFormat() {
        val audio = PlaybackAudio().apply { microphone = true }
        val pcm = block()
        audio.fill(pcm, AudioFormat.ENCODING_PCM_FLOAT, 1, rate, pcm.capacity(), VoiceMaskPreset.LOWER)
        assertTrue(samples(pcm).all { it == 0.toShort() })
    }

    private fun block(channels: Int = 1, start: Int = 0): ByteBuffer =
        ByteBuffer.allocateDirect(frames * channels * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            for (frame in 0 until frames) {
                val time = (start + frame).toDouble() / rate
                putShort((11_000 * sin(2 * PI * 200 * time)).roundToInt().toShort())
                if (channels == 2) putShort((11_000 * sin(2 * PI * 420 * time)).roundToInt().toShort())
            }
            rewind()
        }

    private fun samples(pcm: ByteBuffer): List<Short> =
        (0 until pcm.limit() step 2).map { pcm.getShort(it) }

    private fun strength(signal: DoubleArray, frequency: Double): Double {
        var re = 0.0
        var im = 0.0
        val start = rate / 4
        for (sample in start until signal.size) {
            val phase = 2 * PI * frequency * sample / rate
            re += signal[sample] * cos(phase)
            im += signal[sample] * sin(phase)
        }
        return hypot(re, im) / (signal.size - start)
    }
}
