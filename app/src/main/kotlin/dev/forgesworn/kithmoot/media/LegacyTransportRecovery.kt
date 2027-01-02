package dev.forgesworn.kithmoot.media

/** Transport repair for the released add/remove-track call profile. This does
 * not invent fixed slots or claim that a connected transport carries media. */
internal class LegacyTransportRecovery(
    private val disconnectGraceMs: Long = 6_000,
    private val restartGraceMs: Long = 8_000,
    private val rebuildWindowMs: Long = 60_000,
    private val maxRebuilds: Int = 3,
    private val restMs: Long = 60_000,
    private val recoveryRestMs: Long = CALL_RECOVERY_REST_MS,
) {
    enum class Action { RESTART_ICE, REBUILD }
    private var failedAt: Long? = null
    private var restartedAt: Long? = null
    private var restingUntil = 0L
    private var resumeRestUntil = 0L
    private var earlyWakePending = false
    private var hasConnected = false
    private val rebuiltAt = ArrayDeque<Long>()

    /** Keep the rate limit when a replacement connection starts fresh. */
    @Synchronized fun replaced() { failedAt = null; restartedAt = null }

    /** A new remote session ends any old rest state while keeping the rate limit. */
    @Synchronized fun newRemoteSession() {
        replaced()
        restingUntil = 0L
        resumeRestUntil = 0L
        earlyWakePending = false
        hasConnected = false
    }

    @Synchronized fun extendTurnAttempt(now: Long) {
        if (now < restingUntil) return
        if (failedAt != null) failedAt = now
        if (restartedAt != null) restartedAt = now
    }

    @Synchronized fun isResting(now: Long): Boolean = now < restingUntil

    /** A relay login arrived while resting after repeated failures without one.
     * End the rest now so the pair can rebuild immediately on the new relay. */
    @Synchronized fun endRest(now: Long): Boolean {
        if (now >= restingUntil) return false
        resumeRestUntil = restingUntil
        restingUntil = 0L
        earlyWakePending = true
        while (rebuiltAt.firstOrNull()?.let { now - it >= rebuildWindowMs } == true) rebuiltAt.removeFirst()
        while (rebuiltAt.size >= maxRebuilds) rebuiltAt.removeFirst()
        rebuiltAt.addLast(now)
        replaced()
        return true
    }

    /** Called only for the current live link, with a monotonic clock. Native
     * CHECKING after a restart must not erase the original failure deadline. */
    @Synchronized fun sample(state: String, now: Long): Action? {
        while (rebuiltAt.firstOrNull()?.let { now - it >= rebuildWindowMs } == true) rebuiltAt.removeFirst()
        if (state == "connected" || state == "completed") {
            hasConnected = true
            replaced(); restingUntil = 0L; resumeRestUntil = 0L; earlyWakePending = false
            return null
        }
        if (state in setOf("disconnected", "failed") && failedAt == null) failedAt = now
        val began = failedAt ?: return null // A cold connection is not a failed one.
        if (now < restingUntil) return null
        val restart = restartedAt
        if (restart == null) {
            if (now - began < disconnectGraceMs) return null
            restartedAt = now
            return Action.RESTART_ICE
        }
        if (now - restart < restartGraceMs) return null
        val effectiveRestMs = if (hasConnected) minOf(restMs, recoveryRestMs) else restMs
        if (earlyWakePending) {
            earlyWakePending = false
            val target = resumeRestUntil
            resumeRestUntil = 0L
            restingUntil = if (now < target) target else now + (effectiveRestMs - (now - target)).coerceAtLeast(0L)
            restartedAt = null
            failedAt = now
            return null
        }
        if (rebuiltAt.size >= maxRebuilds) {
            restingUntil = now + effectiveRestMs
            restartedAt = null
            failedAt = now
            return null
        }
        rebuiltAt.addLast(now)
        replaced()
        return Action.REBUILD
    }
}
