package dev.forgesworn.kithmoot.update

import dev.forgesworn.kithmoot.protocol.UpdateManifest
import kotlin.math.ceil

/**
 * The rules for installing a downloaded update without being asked, apart
 * from the Android calls that carry them out. Pure, so each rule has a unit
 * test: [refusal] says why a countdown must not run, or null when one may.
 */
object AutomaticApply {
    /** The 10 second countdown the person sees, and may cancel, before anything is installed. */
    const val COUNTDOWN_MS = 10_000L

    /** What Cancel buys: the update waits an hour, then the countdown may start again. */
    const val SNOOZE_MS = 60L * 60 * 1000

    data class Inputs(
        val automaticOn: Boolean,
        /** Direct install of the production build, not debuggable. */
        val directProduction: Boolean,
        /** The update is downloaded, verified and sitting ready. */
        val ready: Boolean,
        /** The release on offer, as the signed manifest described it. */
        val update: UpdateManifest.AndroidUpdate?,
        /** The release the Ready state is about, by version code. */
        val readyVersionCode: Long?,
        /** This device's wall clock, epoch milliseconds. */
        val nowMs: Long,
        val foreground: Boolean,
        /** The update notice, where the countdown shows and can be cancelled, is on screen. */
        val bannerVisible: Boolean,
        /** Epoch milliseconds the last Cancel snoozes until; 0 for none. */
        val snoozedUntilMs: Long,
        /** Version codes this process has already tried to install on its own. */
        val attempted: Set<Long>,
        val busy: Set<Busy>,
        val mayInstallPackages: Boolean,
    )

    /** Why no countdown may run now, or null when one may. */
    fun refusal(i: Inputs): String? {
        val update = i.update
        return when {
            !i.automaticOn -> "automatic updates are off"
            !i.directProduction -> "not a direct production install"
            !i.ready || update == null || i.readyVersionCode != update.versionCode -> "no verified update is waiting"
            !update.mayApplyAutomatically(i.nowMs) -> "the release is not flagged, or not a day old yet: the notice only"
            update.versionCode in i.attempted -> "already tried once for this release in this run"
            !i.mayInstallPackages -> "installing apps is not allowed yet"
            snoozed(i.snoozedUntilMs, i.nowMs) -> "cancelled for an hour"
            !i.foreground -> "KithMoot is not on screen"
            !i.bannerVisible -> "the update notice is not on screen"
            i.busy.isNotEmpty() -> "busy: ${i.busy.joinToString { it.name.lowercase() }}"
            else -> null
        }
    }

    /**
     * Whether a snooze ending at [untilMs] still holds at [nowMs]. A snooze
     * more than an hour ahead means the clock was moved back since it was set,
     * so it no longer holds.
     */
    fun snoozed(untilMs: Long, nowMs: Long): Boolean = untilMs > nowMs && untilMs - nowMs <= SNOOZE_MS

    /**
     * Android may skip the confirmation only when this app installed itself:
     * the installer of record is this app (so the first update after a
     * browser or file-manager install always asks) and nobody else owns its
     * updates (no update owner recorded, or this app). Anything else keeps
     * Android's default prompt.
     */
    fun silentInstallAllowed(installer: String?, updateOwner: String?, ourPackage: String): Boolean =
        installer == ourPackage && (updateOwner == null || updateOwner == ourPackage)
}

/**
 * The 10 second countdown. Any touch restarts it from the full 10 seconds, so
 * it can only finish while nobody is touching the screen. Times are a
 * monotonic clock's milliseconds.
 */
class Countdown(private val durationMs: Long = AutomaticApply.COUNTDOWN_MS) {
    private var deadline = 0L

    fun start(nowMs: Long) { deadline = nowMs + durationMs }

    /** Any touch: back to the full time. */
    fun touch(nowMs: Long) { deadline = nowMs + durationMs }

    fun remainingMs(nowMs: Long): Long = (deadline - nowMs).coerceAtLeast(0)

    /** Whole seconds left, rounded up, so "1" shows until it reaches zero. */
    fun seconds(nowMs: Long): Int = ceil(remainingMs(nowMs) / 1000.0).toInt()

    fun expired(nowMs: Long): Boolean = nowMs >= deadline
}
