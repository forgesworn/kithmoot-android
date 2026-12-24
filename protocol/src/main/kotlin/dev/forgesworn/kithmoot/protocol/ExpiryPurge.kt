package dev.forgesworn.kithmoot.protocol

import dev.forgesworn.kithmoot.crypto.Entropy

/**
 * Honest disappearing-message wording and NIP-09 deletion-request tracking (G32).
 *
 * NIP-40 permits relays to retain events and NIP-09 is a request, not proof
 * of erasure. Mirrors `src/expiry-purge.ts` on Web/Desktop.
 */
enum class RemovalOutcome { CONFIRMED, FAILED, UNKNOWN }

enum class RemovalTargetKind { RELAY, STORAGE }

data class RemovalTargetReport(
    val target: String,
    val kind: RemovalTargetKind,
    val outcome: RemovalOutcome,
    val reason: String? = null,
)

data class ExpiryPurgeReport(
    val eventIds: List<String>,
    val blobHashes: List<String>,
    val localPurged: Boolean,
    val relays: List<RemovalTargetReport>,
    val storage: List<RemovalTargetReport>,
    val limitsNote: String = DISAPPEARING_LIMITS_NOTE,
)

const val DISAPPEARING_LIMITS_NOTE =
    "People can keep copies. We cannot verify removal from other devices or services. Members who stay offline past the timer may never receive the message."

fun formatTimerDuration(seconds: Long): String = when (seconds) {
    0L -> "Off"
    300L -> "5 minutes"
    3_600L -> "1 hour"
    86_400L -> "24 hours"
    604_800L -> "7 days"
    2_592_000L -> "30 days"
    else -> "Off"
}

fun disappearingRoomNotice(seconds: Long): String =
    if (seconds == 0L) "Disappearing messages are off for new messages."
    else "New messages disappear after ${formatTimerDuration(seconds)} on supported devices. $DISAPPEARING_LIMITS_NOTE"

private val HEX64 = Regex("^[0-9a-f]{64}$", RegexOption.IGNORE_CASE)

/** Build a signed NIP-09 (kind 5) deletion request for expired own events. */
fun buildNip09DeletionEvent(
    eventIds: Collection<String>,
    deviceSecretKey: ByteArray,
    nowSeconds: Long,
    reason: String = "Message expired",
    expiresAt: Long? = null,
    auxRand: ByteArray = Entropy.bytes(32),
): NostrEvent {
    val ids = eventIds.filter { HEX64.matches(it) }.map { it.lowercase() }.distinct()
    require(ids.isNotEmpty()) { "At least one valid event id is required for a NIP-09 deletion request." }
    val tags = buildList {
        ids.forEach { add(listOf("e", it)) }
        if (expiresAt != null) add(listOf("expiration", expiresAt.toString()))
    }
    return Events.sign(
        secretKey = deviceSecretKey,
        kind = 5,
        createdAt = nowSeconds,
        tags = tags,
        content = reason,
        auxRand = auxRand,
    )
}
