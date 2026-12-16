package dev.forgesworn.kithmoot.media

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class CallSamplingTest {
    @Test fun `hidden speaking stats follow health cadence and wake immediately on return`() = runTest {
        val active = MutableStateFlow(true)
        val visible = MutableStateFlow(false)
        var samples = 0
        backgroundScope.launch {
            while (isActive) {
                active.awaitSpeechSample(visible) {}
                if (active.value) samples++
            }
        }
        advanceTimeBy(10_500)
        assertEquals(5, samples)
        visible.value = true
        runCurrent()
        assertEquals(6, samples)
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(11, samples)
        visible.value = false
        advanceTimeBy(500)
        active.value = false
        advanceTimeBy(10_000)
        assertEquals(11, samples)
    }

    @Test
    fun `idle chat parks all four samplers and repeated joins retain their cadence`() = runTest {
        val active = MutableStateFlow(false)
        val periods = listOf(50L, 200L, 2_000L, 10_000L)
        val samples = MutableList(periods.size) { 0 }
        val parked = MutableList(periods.size) { 0 }
        periods.forEachIndexed { index, period ->
            backgroundScope.launch {
                while (isActive) {
                    active.awaitCallSample(period) { parked[index]++ }
                    samples[index]++
                }
            }
        }
        advanceTimeBy(60_000)
        assertEquals(listOf(0, 0, 0, 0), samples)
        assertEquals(listOf(1, 1, 1, 1), parked)
        repeat(2) { round ->
            active.value = true
            advanceTimeBy(25)
            active.value = true
            advanceTimeBy(9_975)
            runCurrent()
            val expected = listOf(200, 50, 5, 1).map { it * (round + 1) }
            assertEquals(expected, samples)
            active.value = false
            advanceTimeBy(60_000)
            assertEquals(expected, samples)
            assertEquals(List(4) { round + 2 }, parked)
        }
    }

    @Test
    fun `a leave during a pending interval drops that sample and cancellation ends the wait`() = runTest {
        val active = MutableStateFlow(true)
        var samples = 0
        val job = launch {
            active.awaitCallSample(50)
            samples++
        }
        advanceTimeBy(49)
        active.value = false
        advanceTimeBy(1_000)
        assertEquals(0, samples)
        job.cancel()
        job.join()
        active.value = true
        advanceTimeBy(1_000)
        assertEquals(0, samples)
    }
}
