package dev.forgesworn.kithmoot.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCadenceTest {
    private fun cadence(r: Double) = UpdateCadence { r }
    private val min = 60_000L

    @Test
    fun jitterStaysWithinTwentyPercentEitherWay() {
        assertEquals(24 * min, cadence(0.0).jittered(30 * min))
        assertEquals(30 * min, cadence(0.5).jittered(30 * min))
        assertEquals(36 * min, cadence(1.0).jittered(30 * min))
        val random = java.util.Random(7)
        val c = UpdateCadence { random.nextDouble() }
        repeat(2000) { assertTrue(c.jittered(30 * min) in 24 * min..36 * min) }
    }

    @Test
    fun theFirstCheckComesTwentySecondsAfterLaunchJittered() {
        assertEquals(20_000L, cadence(0.5).nextDelayMs(0, null, returning = true))
        assertEquals(16_000L, cadence(0.0).nextDelayMs(0, null, returning = true))
        assertEquals(24_000L, cadence(1.0).nextDelayMs(0, null, returning = true))
        assertEquals(5_000L, cadence(0.5).nextDelayMs(15_000, null, returning = true))
        assertEquals(0L, cadence(0.5).nextDelayMs(5 * min, null, returning = true))
    }

    @Test
    fun comingBackChecksAtOnceHoweverRecentTheLastCheckWas() {
        for (since in listOf(0L, 1_000L, 9 * min, 10 * min, 29 * min, 31 * min, 600 * min)) {
            for (r in listOf(0.0, 0.5, 1.0)) assertEquals("$since $r", 0L, cadence(r).nextDelayMs(99 * min, since, returning = true))
        }
    }

    @Test
    fun stayingOnScreenChecksAboutEveryThirtyMinutes() {
        assertEquals(30 * min, cadence(0.5).nextDelayMs(99 * min, 0, returning = false))
        assertEquals(20 * min, cadence(0.5).nextDelayMs(99 * min, 10 * min, returning = false))
        assertEquals(0L, cadence(0.5).nextDelayMs(99 * min, 31 * min, returning = false))
        // Staying on screen: a last check twelve minutes ago is never an immediate one.
        assertEquals(24 * min - 12 * min, cadence(0.0).nextDelayMs(99 * min, 12 * min, returning = false))
    }
}
