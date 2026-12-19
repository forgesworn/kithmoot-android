package dev.forgesworn.kithmoot.update

/**
 * When an update may be downloaded without being asked. An APK is well over a
 * hundred megabytes, so the answer is narrow: a direct install of the
 * production build with automatic updates on, on a network that is not
 * metered and not in battery saver, and only if the person has already
 * allowed KithMoot to install apps (the quiet path never opens Settings).
 * Pure, so every condition is unit-tested.
 */
object QuietPrefetch {
    data class Conditions(
        val automaticOn: Boolean,
        val debuggable: Boolean,
        /** This is the production application id: debug builds and forks share the id but not the key. */
        val productionId: Boolean,
        val installedFrom: InstalledFrom,
        /** `PackageManager.canRequestPackageInstalls()`. */
        val mayInstallPackages: Boolean,
        /** The active network has `NOT_METERED` or `TEMPORARILY_NOT_METERED`. */
        val unmetered: Boolean,
        val batterySaver: Boolean,
    )

    /** Why the quiet download must not run, or null when it may. */
    fun refusal(c: Conditions): String? = when {
        !c.automaticOn -> "automatic updates are off"
        c.debuggable -> "a debug build"
        !c.productionId -> "not the production build"
        c.installedFrom != InstalledFrom.DIRECT -> "installed through a store"
        !c.mayInstallPackages -> "installing apps is not allowed yet"
        !c.unmetered -> "the network is metered"
        c.batterySaver -> "battery saver is on"
        else -> null
    }

    /** A network counts as unmetered with either capability: a hotspot or a plan's free period reports the second. */
    fun unmetered(notMetered: Boolean, temporarilyNotMetered: Boolean): Boolean = notMetered || temporarilyNotMetered
}
