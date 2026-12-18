package dev.forgesworn.kithmoot.update

import kotlin.random.Random

/**
 * When the next update check is due. Pure, so the schedule is unit-tested
 * without a clock: the caller says how long it has been, this says how long
 * to wait.
 *
 * Checks run only while KithMoot is on screen, from in-process timers: no
 * WorkManager, alarms or wake-ups. They come 20 seconds after launch, on
 * return to the screen when the last check is at least ten minutes old (a
 * check on every return would show when the person opens the app), and every
 * 30 minutes while it stays on screen. Every interval is jittered by up to
 * 20% either way, so copies do not check in step.
 */
class UpdateCadence(private val random: () -> Double = { Random.nextDouble() }) {

    /** [base] scaled by a factor in [0.8, 1.2). */
    fun jittered(base: Long): Long = (base * (1.0 - JITTER + 2 * JITTER * random().coerceIn(0.0, 1.0))).toLong()

    /**
     * How long to wait before the next check. [sinceStartMs] is the time since
     * the process started and [sinceLastCheckMs] the time since the last check,
     * null when there has been none. [returning] is true when the screen has
     * just come back (and for the first wait after launch).
     */
    fun nextDelayMs(sinceStartMs: Long, sinceLastCheckMs: Long?, returning: Boolean): Long {
        if (sinceLastCheckMs == null) return (jittered(FIRST_CHECK_MS) - sinceStartMs).coerceAtLeast(0)
        if (returning && sinceLastCheckMs >= jittered(RETURN_MIN_MS)) return 0
        return (jittered(INTERVAL_MS) - sinceLastCheckMs).coerceAtLeast(0)
    }

    companion object {
        const val FIRST_CHECK_MS = 20_000L
        const val RETURN_MIN_MS = 10 * 60 * 1000L
        const val INTERVAL_MS = 30 * 60 * 1000L
        const val JITTER = 0.2
    }
}
