package dev.forgesworn.kithmoot.mls

import dev.forgesworn.kithmoot.BuildConfig
import dev.forgesworn.kithmoot.account.EngineSnapshotFormat
import dev.forgesworn.vmls.ffi.VmlsGroupProfile
import java.util.Base64

/** APK selection authorizes a wire profile; the person's persisted VMLS switch still starts the runtime. */
class InvitationAccessPolicy internal constructor(
    private val debug: Boolean,
    private val profile: String,
    accountNetworkDefault: String,
    private val legacyDevelopment: Boolean,
    private val localAdminDevelopment: Boolean,
) {
    init {
        require(profile in setOf("disabled", "admin2")) { "Unknown invitation product profile." }
        require(accountNetworkDefault in setOf("nostr", "private-invitations"))
        require(profile != "admin2" || (!legacyDevelopment && !localAdminDevelopment)) {
            "Admin2 product selection excludes development switches."
        }
        require(!localAdminDevelopment || legacyDevelopment) { "Local Admin2 development requires legacy development opt-in." }
    }

    // An earlier opt-in for the preview must not silently enable private groups on upgrade.
    internal val privateGroups: Boolean get() = profile == "admin2"
    internal val devicePreferenceKey: String get() = if (privateGroups) "private-groups.admin2" else "preview"

    /** The rooms list and the dedicated invitation screen must select the same group type. */
    internal fun creationProfile(legacy: Boolean, admin: Boolean): VmlsGroupProfile {
        require(!legacy || !admin) { "Select exactly one invitation profile." }
        return when {
            legacy -> { requireLegacy(); VmlsGroupProfile.INVITATION1 }
            privateGroups || admin -> { requireAdmin2(); VmlsGroupProfile.INVITATION_ADMINS2 }
            else -> VmlsGroupProfile.FULL_VMLS1
        }
    }

    /** Nostr may serve ordinary rooms without granting private groups a public transport. */
    internal fun requirePublicRelay() {
        check(!privateGroups) { "Private groups use your paired Bothy home. Public relay actions are unavailable." }
    }

    fun requireLegacy() = InvitationDevelopmentPolicy.requireEnabled(debug, legacyDevelopment)

    fun requireAdmin2() {
        check(profile == "admin2" || (debug && legacyDevelopment && localAdminDevelopment)) {
            "Admin2 requires the selected product profile or an explicitly enabled local development build."
        }
    }

    /** Shared private pairing and keeper registration carry no legacy group authorization. */
    fun requirePrivateCeremony() {
        check(profile == "admin2" || (debug && legacyDevelopment)) { "Private invitation operations are disabled in this build." }
    }

    /** Checked before opening native persisted state: no reinterpretation or migration between profiles. */
    internal fun requireRestore(format: EngineSnapshotFormat) = when (format) {
        EngineSnapshotFormat.Legacy -> Unit
        EngineSnapshotFormat.Invitation1 -> requireLegacy()
        EngineSnapshotFormat.Admin2 -> requireAdmin2()
    }

    companion object {
        internal fun current() = InvitationAccessPolicy(BuildConfig.DEBUG, BuildConfig.INVITATION_PROFILE,
            BuildConfig.ACCOUNT_NETWORK_DEFAULT, BuildConfig.EXPERIMENTAL_INVITATION_MLS, BuildConfig.EXPERIMENTAL_ADMIN_INVITATION_MLS)
    }
}

/** Only a FullVmls1 founder is a box keeper by virtue of creating the room.
 * Admin2 roles come from the engine's current roster, never the local room record. */
internal fun VmlsGroupProfile.createdRoom(persona: String, id: String, name: String, box: String): VmlsRoom {
    val keeper = this == VmlsGroupProfile.FULL_VMLS1
    return VmlsRoom(persona, id, name, box, if (keeper) VmlsRole.KEEPER else VmlsRole.GUEST,
        joined = true, keeperIdentity = if (keeper) persona else null)
}

/** Bounded, canonical byte parsing has no authorization side effects. Public callers must select their policy first. */
internal object PrivateInvitationEncoding {
    fun decode(value: String): ByteArray {
        require(value.length in 1..2_000_000)
        val text = value.trim()
        return Base64.getDecoder().decode(text).also {
            require(it.isNotEmpty() && Base64.getEncoder().encodeToString(it) == text)
        }
    }
    fun fixed(value: String, size: Int): ByteArray {
        val text = value.trim()
        require(text.length == ((size + 2) / 3) * 4)
        return decode(text).also { require(it.size == size) }
    }
}
