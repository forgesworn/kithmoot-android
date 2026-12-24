package dev.forgesworn.kithmoot.media

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WaveformMeterTest {
    @Test fun `RMS covers all blocks but the latest trace is an independent snapshot`() {
        val meter = WaveformMeter()
        val data = ByteBuffer.allocateDirect(960).order(ByteOrder.LITTLE_ENDIAN)
        repeat(480) { data.putShort(it * 2, 16384) }
        repeat(4) { meter.addPcm16(data, 960) }
        repeat(480) { data.putShort(it * 2, 0) }
        meter.addPcm16(data, 960)
        val first = meter.drain()
        assertEquals(kotlin.math.sqrt(0.2), first.level!!, 1e-9)
        data.putShort(0, Short.MIN_VALUE)
        meter.addPcm16(data, 2)
        assertEquals(listOf(-1f, -1f), meter.drain().waveform)
        assertEquals(List(256) { 0f }, first.waveform)
        assertNull(meter.drain().level)
    }

    @Test fun `PCM peaks retain transients and draining clears the old trace without touching the buffer`() {
        val data = ByteBuffer.allocateDirect(2048).order(ByteOrder.LITTLE_ENDIAN)
        data.putShort(6, Short.MAX_VALUE); data.putShort(8, Short.MIN_VALUE)
        data.position(16)
        val meter = WaveformMeter()
        meter.addPcm16(data, 2048)
        assertEquals(16, data.position())
        val reading = meter.drain()
        assertTrue(reading.level!! > 0)
        assertEquals(256, reading.waveform.size)
        assertEquals(listOf(-1f, 32767f / 32768f), reading.waveform.take(2))
        assertTrue(reading.waveform.drop(2).all { it == 0f })
        assertNull(meter.drain().level)
        assertTrue(meter.drain().waveform.isEmpty())
        meter.addPcm16(ByteBuffer.allocate(4), 4)
        assertEquals(listOf(0f, 0f, 0f, 0f), meter.drain().waveform)
    }

    @Test fun `bulk reads match signed little endian PCM for short odd and oversized blocks`() {
        for (count in listOf(1, 63, 127, 128, 129, 480, 960, 4096, 4113)) {
            val samples = List(count) { ((it * 13897 + 32768).toShort()).toInt() }
            val data = ByteBuffer.allocateDirect(count * 2 + 4).order(ByteOrder.LITTLE_ENDIAN)
            samples.forEach { data.putShort(it.toShort()) }
            data.putShort(Short.MAX_VALUE)
            data.order(ByteOrder.BIG_ENDIAN).position(1)
            val meter = WaveformMeter()
            meter.addPcm16(data.asReadOnlyBuffer(), count * 2 + 1)
            val reading = meter.drain()
            val expectedPower = samples.map { it / 32768.0 }.map { it * it }.average()
            assertEquals(kotlin.math.sqrt(expectedPower), reading.level!!, 1e-12)
            val trace = samples.take(4096)
            val buckets = minOf(128, count)
            val expected = (0 until buckets).flatMap { i ->
                val values = trace.subList(i * trace.size / buckets, (i + 1) * trace.size / buckets)
                listOf(values.min() / 32768f, values.max() / 32768f)
            }
            assertEquals(expected, reading.waveform)
        }
    }

    @Test fun `empty callback has no trace`() {
        val meter = WaveformMeter()
        meter.addPcm16(ByteBuffer.allocate(0), 0)
        assertNull(meter.drain().level)
        assertTrue(meter.drain().waveform.isEmpty())
    }

    @Test fun `a reading outlasts a short gap in the sound and no more`() {
        val steady = SteadyReading(gap = 2)
        val heard = AudioReading(0.2, listOf(0.1f, 0.2f)); val nothing = AudioReading(null)
        assertEquals(nothing, steady.next(nothing))
        assertEquals(heard, steady.next(heard))
        assertEquals(listOf(heard, heard, nothing, nothing), List(4) { steady.next(nothing) })
        steady.next(heard); steady.next(nothing)
        // Silence is a reading of its own.
        assertEquals(AudioReading(0.0), steady.next(AudioReading(0.0)))
        steady.next(heard); steady.forget()
        assertEquals(nothing, steady.next(nothing))
    }
}
