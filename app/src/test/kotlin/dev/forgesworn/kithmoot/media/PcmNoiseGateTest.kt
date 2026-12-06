package dev.forgesworn.kithmoot.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class PcmNoiseGateTest {
    private val rate = 48_000
    private val frames = 480

    @Test fun calibrationUsesQuietPeaksAndRejectsInsufficientOrLoudInput() {
        assertEquals(-54, calibratedGateThreshold(List(29) { -60 } + -12))
        assertEquals(MICROPHONE_GATE_MIN_DB, calibratedGateThreshold(List(30) { -90 }))
        assertNull(calibratedGateThreshold(List(30) { -25 }))
        assertNull(calibratedGateThreshold(List(9) { -60 }))
    }

    private fun block(left: Int, right: Int): ByteBuffer =
        ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.LITTLE_ENDIAN).apply {
            for (frame in 0 until frames) {
                putShort(frame * 4, left.toShort())
                putShort(frame * 4 + 2, right.toShort())
            }
        }

    @Test fun quietInputsAreReducedAndLoudSpeechOpensBothChannels() {
        val gate = PcmNoiseGate()
        val quiet = block(100, 100)
        gate.apply(quiet, 2, rate, quiet.capacity(), -42)
        assertEquals(6, quiet.getShort(0).toInt())
        val voice = block(4000, 100)
        gate.apply(voice, 2, rate, voice.capacity(), -42)
        assertTrue(voice.getShort(0).toInt() in 200..400)
        assertTrue(voice.getShort(voice.capacity() - 4).toInt() > 3900)
        assertTrue(voice.getShort(voice.capacity() - 2).toInt() >= 99)
    }

    @Test fun holdsThroughWordGapsAndTurningOffRestoresUnmodifiedPcm() {
        val gate = PcmNoiseGate()
        val voice = block(4000, 4000)
        gate.apply(voice, 2, rate, voice.capacity(), -42)
        val gap = block(100, 100)
        gate.apply(gap, 2, rate, gap.capacity(), -42)
        assertEquals(100, gap.getShort(0).toInt())
        repeat(120) {
            val quiet = block(100, 100)
            gate.apply(quiet, 2, rate, quiet.capacity(), -42)
        }
        val quiet = block(100, 100)
        gate.apply(quiet, 2, rate, quiet.capacity(), -42)
        assertEquals(6, quiet.getShort(0).toInt())
        val bypass = block(100, -500)
        gate.apply(bypass, 2, rate, bypass.capacity(), null)
        assertEquals(100, bypass.getShort(0).toInt())
        assertEquals(-500, bypass.getShort(2).toInt())
    }
}
