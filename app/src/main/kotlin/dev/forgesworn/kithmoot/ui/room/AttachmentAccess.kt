package dev.forgesworn.kithmoot.ui.room

import dev.forgesworn.kithmoot.session.ChatAttachment

internal const val BLOCKED_ATTACHMENT_ERROR = "Attachments from blocked contacts are not downloaded."

internal class BlockedAttachmentException(message: String = BLOCKED_ATTACHMENT_ERROR) : IllegalStateException(message)

/**
 * Fail-closed check run before any network or room-storage attachment fetch.
 * When [isBlocked] is supplied, a missing or blocked [senderPubkey] refuses the fetch.
 */
internal fun attachmentFetchRefusal(
    senderPubkey: String?,
    isBlocked: ((String) -> Boolean)?,
): String? {
    if (isBlocked == null) return null
    val clean = senderPubkey?.trim().orEmpty()
    if (clean.isEmpty()) return BLOCKED_ATTACHMENT_ERROR
    if (isBlocked(clean.lowercase()) || isBlocked(clean)) return BLOCKED_ATTACHMENT_ERROR
    return null
}

internal fun requireUnblockedAttachment(
    senderPubkey: String?,
    isBlocked: ((String) -> Boolean)?,
) {
    attachmentFetchRefusal(senderPubkey, isBlocked)?.let { throw BlockedAttachmentException(it) }
}

internal suspend fun downloadAttachmentEnvelope(
    attachment: ChatAttachment,
    senderPubkey: String?,
    isBlocked: ((String) -> Boolean)?,
    fetchGroup: (suspend (ChatAttachment) -> ByteArray?)?,
    httpFetch: () -> ByteArray,
): ByteArray {
    requireUnblockedAttachment(senderPubkey, isBlocked)
    return fetchGroup?.invoke(attachment) ?: httpFetch()
}
