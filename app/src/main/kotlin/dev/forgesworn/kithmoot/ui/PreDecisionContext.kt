package dev.forgesworn.kithmoot.ui

import dev.forgesworn.kithmoot.account.LocalIdentityCheck
import dev.forgesworn.kithmoot.account.SignetDirectoryView
import dev.forgesworn.kithmoot.account.npubOf
import dev.forgesworn.kithmoot.account.shortNpub
import dev.forgesworn.kithmoot.protocol.ContactSource
import dev.forgesworn.kithmoot.protocol.IdentityLookalike
import dev.forgesworn.kithmoot.protocol.KnownIdentityContact
import dev.forgesworn.kithmoot.protocol.LookalikeAssessment
import dev.forgesworn.kithmoot.protocol.LookalikeCandidate
import dev.forgesworn.kithmoot.protocol.LookalikeStatus
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class PreDecisionKind {
    INVITATION_KNOCK,
    NODE_KNOCK,
    KEEPER_KNOCK,
    MEMBER_ASK,
    PRIVATE_INVITATION,
    NEW_KEY_MESSAGE,
}

enum class KeyProofKind {
    SIGNED_REQUEST,
    ROOM_CREDENTIAL,
    CLAIMED_UNVERIFIED,
    UNSIGNED,
}

enum class PreviousCheckStatus {
    SIGNET_CHECKED,
    LOCAL_CHECKED,
    NOT_CHECKED,
    UNAVAILABLE,
}

data class PriorInteractionInfo(
    val hasPrivateChat: Boolean = false,
    val messageCount: Int = 0,
    val lastAt: Long? = null,
)

data class MutualRoomInfo(
    val roomId: String,
    val name: String,
)

data class VerifiedIntroductionInfo(
    val sponsor: String,
    val sponsorName: String? = null,
    val bot: Boolean = false,
    val expiresAt: Long,
)

data class PreDecisionInput(
    val kind: PreDecisionKind,
    val chosenName: String? = null,
    val nip05: String? = null,
    val deviceKey: String? = null,
    val verifiedParticipant: String? = null,
    val claimedParticipant: String? = null,
    val roomCredentialVerified: Boolean = false,
    val selfPubkey: String? = null,
    val blocked: Set<String> = emptySet(),
    val signet: SignetDirectoryView = SignetDirectoryView(),
    val verifiedLocal: List<LocalIdentityCheck> = emptyList(),
    val cards: List<KnownIdentityContact> = emptyList(),
    val follows: List<KnownIdentityContact> = emptyList(),
    val priorInteraction: PriorInteractionInfo? = null,
    val mutualRooms: List<MutualRoomInfo> = emptyList(),
    val introduction: VerifiedIntroductionInfo? = null,
    val now: Long = System.currentTimeMillis() / 1000,
    val expiresAt: Long? = null,
)

data class PreDecisionContext(
    val kind: PreDecisionKind,
    val chosenName: String?,
    val chosenNameLine: String,
    val authorisedContactName: String?,
    val keyProofKind: KeyProofKind,
    val keyProofLine: String,
    val provedPubkey: String?,
    val fullNpub: String?,
    val shortKeyLabel: String?,
    val deviceKey: String?,
    val previousCheckStatus: PreviousCheckStatus,
    val previousCheckLine: String,
    val reliedOnSignetCheck: Boolean,
    val lookalike: LookalikeAssessment,
    val priorInteractionLine: String?,
    val mutualRooms: List<MutualRoomInfo>,
    val mutualRoomsLine: String?,
    val introductionLine: String?,
    val canMarkCheckedLocally: Boolean,
    val locallyChecked: Boolean,
    val requiresConfirmation: Boolean,
    val expired: Boolean,
    val blocked: Boolean,
)

enum class DecisionRefusalReason {
    EXPIRED,
    BLOCKED,
    CONTACT_ACCESS_UNAVAILABLE,
    CONTACT_ACCESS_REVOKED,
    AUTHORITY_LOST,
}

data class DecisionRecheckResult(
    val ok: Boolean,
    val reason: DecisionRefusalReason? = null,
    val message: String? = null,
)

private val HEX64 = Regex("^[0-9a-f]{64}$")
private val DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.UK)

private fun formatDate(unixSeconds: Long): String =
    Instant.ofEpochSecond(unixSeconds).atZone(ZoneId.systemDefault()).format(DATE_FORMAT)

private fun shortHex(key: String): String =
    if (key.length > 16) "${key.take(8)}…${key.takeLast(8)}" else key

fun buildPreDecisionContext(input: PreDecisionInput): PreDecisionContext {
    val validVerified = input.verifiedParticipant?.lowercase(Locale.ROOT)?.takeIf { HEX64.matches(it) }
    val validClaimed = input.claimedParticipant?.lowercase(Locale.ROOT)?.takeIf { HEX64.matches(it) }

    val keyProofKind = when {
        validVerified != null -> if (input.roomCredentialVerified) KeyProofKind.ROOM_CREDENTIAL else KeyProofKind.SIGNED_REQUEST
        validClaimed != null -> KeyProofKind.CLAIMED_UNVERIFIED
        else -> KeyProofKind.UNSIGNED
    }

    val provedPubkey = if (keyProofKind == KeyProofKind.SIGNED_REQUEST || keyProofKind == KeyProofKind.ROOM_CREDENTIAL) {
        validVerified
    } else null

    val allBlocked = buildSet {
        for (k in input.blocked) add(k.lowercase(Locale.ROOT))
        for (k in input.signet.blocked) add(k.lowercase(Locale.ROOT))
    }

    val signetUnavailable = input.signet.status == "unavailable"
    val blocked = signetUnavailable ||
        (provedPubkey != null && provedPubkey in allBlocked) ||
        (validClaimed != null && validClaimed in allBlocked)
    val expired = input.expiresAt != null && input.now >= input.expiresAt

    val cleanChosen = input.chosenName?.let { IdentityLookalike.normaliseLabel(it).stripped }?.takeIf { it.isNotEmpty() }
    val signetReady = input.signet.status == "ready"
    val signetUsableNames = signetReady || input.signet.status == "stale"

    val authorisedContacts = IdentityLookalike.authorisedContacts(
        selfPubkey = input.selfPubkey,
        blocked = allBlocked,
        verified = input.verifiedLocal.map { it.toKnownContact() },
        signetStatus = input.signet.status,
        signetContacts = input.signet.contacts.map {
            KnownIdentityContact(
                pubkey = it.pubkey,
                name = it.name,
                source = ContactSource.SIGNET,
                checked = it.checked,
            )
        },
        cards = input.cards,
        follows = input.follows,
    )

    val lookalike = IdentityLookalike.assess(
        authorisedContacts,
        LookalikeCandidate(
            pubkey = provedPubkey,
            name = input.chosenName,
            nip05 = input.nip05,
        ),
    )

    val signetContact = if (provedPubkey != null && !blocked && signetUsableNames) {
        input.signet.contacts.firstOrNull { it.pubkey.equals(provedPubkey, ignoreCase = true) }
    } else null
    val localRecord = if (provedPubkey != null && !blocked) {
        input.verifiedLocal.firstOrNull { it.participant.equals(provedPubkey, ignoreCase = true) }
    } else null
    val cardRecord = if (provedPubkey != null && !blocked) {
        input.cards.firstOrNull { it.pubkey.equals(provedPubkey, ignoreCase = true) }
    } else null

    val authorisedContactName = signetContact?.name?.takeIf { it.isNotBlank() }
        ?: cardRecord?.name?.takeIf { it.isNotBlank() }
        ?: localRecord?.name?.takeIf { it.isNotBlank() }

    val chosenNameLine = when {
        cleanChosen != null && (input.kind == PreDecisionKind.PRIVATE_INVITATION || input.kind == PreDecisionKind.NEW_KEY_MESSAGE) ->
            "Chosen name: $cleanChosen (self-reported)"
        cleanChosen != null ->
            "Chosen name: $cleanChosen (supplied by the guest)"
        input.kind == PreDecisionKind.PRIVATE_INVITATION ->
            "Chosen name: none shown"
        else ->
            "Chosen name: none given"
    }

    val fullNpub = provedPubkey?.let(::npubOf)
    val shortKeyLabel = provedPubkey?.let(::shortNpub) ?: validClaimed?.let(::shortNpub)

    val keyProofLine = when (keyProofKind) {
        KeyProofKind.SIGNED_REQUEST -> when (input.kind) {
            PreDecisionKind.PRIVATE_INVITATION -> "Key proof: Sealed and signed by $shortKeyLabel"
            PreDecisionKind.NEW_KEY_MESSAGE -> "Key proof: Account key $shortKeyLabel"
            else -> "Key proof: Proved control of $shortKeyLabel (signed this request)"
        }
        KeyProofKind.ROOM_CREDENTIAL -> "Key proof: Proved control of $shortKeyLabel (this room’s device credential)"
        KeyProofKind.CLAIMED_UNVERIFIED -> "Key proof: Claimed $shortKeyLabel, not proved for this request"
        KeyProofKind.UNSIGNED -> if (!input.deviceKey.isNullOrBlank()) {
            "Key proof: No verified account key (request device ${shortHex(input.deviceKey)})"
        } else {
            "Key proof: No verified account key"
        }
    }

    var previousCheckStatus = PreviousCheckStatus.NOT_CHECKED
    var previousCheckLine = "Previous identity check: Not checked before"
    var reliedOnSignetCheck = false

    when {
        blocked -> {
            previousCheckStatus = PreviousCheckStatus.UNAVAILABLE
            previousCheckLine = "Previous identity check: Unavailable"
        }
        provedPubkey == null -> {
            previousCheckStatus = PreviousCheckStatus.NOT_CHECKED
            previousCheckLine = "Previous identity check: None (no proved key to check)"
        }
        signetReady && signetContact?.checked == true -> {
            previousCheckStatus = PreviousCheckStatus.SIGNET_CHECKED
            previousCheckLine = "Previous identity check: Checked in Signet"
            reliedOnSignetCheck = true
        }
        localRecord != null -> {
            previousCheckStatus = PreviousCheckStatus.LOCAL_CHECKED
            previousCheckLine = "Previous identity check: Checked on this device (${formatDate(localRecord.verifiedAt)})"
        }
        input.signet.status == "revoked" -> {
            previousCheckStatus = PreviousCheckStatus.NOT_CHECKED
            previousCheckLine = "Previous identity check: Not checked (Signet contact access was revoked)"
        }
        input.signet.status == "stale" || input.signet.status == "lapsed" -> {
            previousCheckStatus = PreviousCheckStatus.NOT_CHECKED
            previousCheckLine = "Previous identity check: Not checked here (Signet check data expired)"
        }
    }

    val canShowContext = provedPubkey != null && !blocked

    val priorInteractionLine = if (canShowContext && input.priorInteraction != null) {
        val info = input.priorInteraction
        when {
            info.hasPrivateChat && info.messageCount > 0 ->
                "Prior interactions: Private chat on this device (${info.messageCount} ${if (info.messageCount == 1) "message" else "messages"})"
            info.hasPrivateChat ->
                "Prior interactions: Private chat on this device"
            info.messageCount > 0 ->
                "Prior interactions: ${info.messageCount} prior ${if (info.messageCount == 1) "message" else "messages"} on this device"
            else -> null
        }
    } else null

    val mutualRooms = if (canShowContext) input.mutualRooms else emptyList()
    val mutualRoomsLine = if (mutualRooms.isNotEmpty()) {
        val shown = mutualRooms.take(3).map { it.name }
        val extra = mutualRooms.size - shown.size
        if (extra > 0) "Mutual rooms: ${shown.joinToString(", ")} and $extra more"
        else "Mutual rooms: ${shown.joinToString(", ")}"
    } else null

    val introductionLine = if (
        canShowContext &&
        input.introduction != null &&
        input.introduction.expiresAt > input.now &&
        input.introduction.sponsor.lowercase(Locale.ROOT) !in allBlocked
    ) {
        val who = input.introduction.sponsorName?.takeIf { it.isNotBlank() } ?: shortNpub(input.introduction.sponsor)
        if (input.introduction.bot) "Introduction: Bot sponsored by $who until ${formatDate(input.introduction.expiresAt)}"
        else "Introduction: Private introduction from $who"
    } else null

    val canMarkCheckedLocally = provedPubkey != null &&
        !blocked &&
        !provedPubkey.equals(input.selfPubkey, ignoreCase = true)

    val requiresConfirmation = lookalike.status == LookalikeStatus.WARNING ||
        (lookalike.status == LookalikeStatus.KNOWN_RENAMED && lookalike.matches.isNotEmpty())

    return PreDecisionContext(
        kind = input.kind,
        chosenName = cleanChosen,
        chosenNameLine = chosenNameLine,
        authorisedContactName = authorisedContactName,
        keyProofKind = keyProofKind,
        keyProofLine = keyProofLine,
        provedPubkey = provedPubkey,
        fullNpub = fullNpub,
        shortKeyLabel = shortKeyLabel,
        deviceKey = input.deviceKey,
        previousCheckStatus = previousCheckStatus,
        previousCheckLine = previousCheckLine,
        reliedOnSignetCheck = reliedOnSignetCheck,
        lookalike = lookalike,
        priorInteractionLine = priorInteractionLine,
        mutualRooms = mutualRooms,
        mutualRoomsLine = mutualRoomsLine,
        introductionLine = introductionLine,
        canMarkCheckedLocally = canMarkCheckedLocally,
        locallyChecked = localRecord != null,
        requiresConfirmation = requiresConfirmation,
        expired = expired,
        blocked = blocked,
    )
}

fun recheckDecisionAuthority(
    now: Long,
    expiresAt: Long? = null,
    blocked: Boolean,
    signetStatus: String? = null,
    reliedOnSignetCheck: Boolean = false,
    requiresSignetAccess: Boolean = false,
    hasAuthority: Boolean,
): DecisionRecheckResult {
    if (expiresAt != null && now >= expiresAt) {
        return DecisionRecheckResult(false, DecisionRefusalReason.EXPIRED, "This request has expired.")
    }
    if (signetStatus == "unavailable") {
        return DecisionRecheckResult(
            false,
            DecisionRefusalReason.CONTACT_ACCESS_UNAVAILABLE,
            "Contact permissions are unavailable. Review your Signet link before deciding.",
        )
    }
    if (blocked) {
        return DecisionRecheckResult(false, DecisionRefusalReason.BLOCKED, "This person is blocked.")
    }
    if ((reliedOnSignetCheck || requiresSignetAccess) && (signetStatus == "revoked" || signetStatus == "lapsed")) {
        return DecisionRecheckResult(
            false,
            DecisionRefusalReason.CONTACT_ACCESS_REVOKED,
            "Signet contact access was revoked or expired. Review this identity before deciding.",
        )
    }
    if (!hasAuthority) {
        return DecisionRecheckResult(
            false,
            DecisionRefusalReason.AUTHORITY_LOST,
            "You no longer have authority to decide this request.",
        )
    }
    return DecisionRecheckResult(true)
}
