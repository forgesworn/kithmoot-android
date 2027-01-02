package dev.forgesworn.kithmoot.session

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * A paste over [MAX_CHAT_TEXT_LENGTH] (2,000 UTF-16 units) up to
 * [MAX_INLINE_CHAT_BYTES] (32,000 UTF-8 bytes) in an ordinary conversation
 * channel on an unconstrained transport travels inline via `longText` without
 * uploading a file. Larger pastes, excluded channels and constrained transports
 * still go as an encrypted text document with a short preview. Every client
 * still enforces [MAX_CHAT_TEXT_LENGTH] on the legacy `text` field.
 */

/** How much of the paste stays readable in the message itself when sent as a document. */
const val LONG_CHAT_PREVIEW_CHARS: Int = 600

/** How much of an inline long message shows before tapping Read more. */
const val LONG_CHAT_COLLAPSED_CHARS: Int = 180

/** A message carries at most this many files; the document is one of them. */
const val MAX_CHAT_FILES: Int = 4

/** The preferences MediaComposer keeps the chosen storage server and its consent in. */
const val MEDIA_STORAGE_PREFERENCES: String = "shared-media-storage"

/** The type the web client gives the document inside its envelope, so a room's members open it the same way. The message's own hint drops the parameters, as the reference does. */
const val TEXT_DOCUMENT_TYPE: String = "text/plain;charset=utf-8"

private val documentStamp = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)

/** Whether [type] names a plain text document, whatever parameters follow the type. */
fun isTextDocumentType(type: String?): Boolean = type?.substringBefore(';')?.trim()?.lowercase() == "text/plain"

/** 12,345 style grouping, whatever the phone's own locale. */
fun formatCharacterCount(count: Int): String = String.format(Locale.UK, "%,d", count)

fun isConstrainedChatTransport(
    anonymous: Boolean,
    internet: Boolean,
    quiet: Boolean = false,
    nearby: Boolean = false,
): Boolean = anonymous || !internet || quiet || nearby

/** Whether a draft must go as an encrypted document rather than inline chat. */
fun chatTextNeedsDocument(
    text: String,
    channel: String? = null,
    constrainedTransport: Boolean = false,
): Boolean = text.length > MAX_CHAT_TEXT_LENGTH && (constrainedTransport || !fitsInlineDraft(text, channel))

fun isUnchangedChatEdit(submitted: String, existing: String): Boolean =
    if (submitted.length > MAX_CHAT_TEXT_LENGTH || existing.length > MAX_CHAT_TEXT_LENGTH) submitted == existing
    else submitted.trim() == existing.trim()

fun longChatEditRefusal(
    text: String,
    channel: String? = null,
    constrainedTransport: Boolean = false,
): String? {
    if (!chatTextNeedsDocument(text, channel, constrainedTransport)) return null
    return when {
        constrainedTransport || !channelTakesLongText(channel) ->
            "This edit is over ${formatCharacterCount(MAX_CHAT_TEXT_LENGTH)} characters. Edits cannot be shared as an encrypted document. Shorten it to send it."
        text.toByteArray(Charsets.UTF_8).size > MAX_INLINE_CHAT_BYTES ->
            "This edit is over ${formatCharacterCount(MAX_INLINE_CHAT_BYTES)} bytes. Edits cannot be shared as an encrypted document. Shorten it to send it."
        else ->
            if (fitsInlineChat(text, channel)) "This edit is too large after formatting. Shorten it to send it."
            else "This edit contains invalid text characters and cannot be sent as a long message. Edit or shorten it to send it."
    }
}

/** The note under the composer while the draft is over the legacy limit, or null while it is not. */
fun longChatPasteNote(
    text: String,
    channel: String? = null,
    constrainedTransport: Boolean = false,
    editing: Boolean = false,
): String? {
    if (text.length <= MAX_CHAT_TEXT_LENGTH || text.isBlank()) return null
    if (editing) {
        return longChatEditRefusal(text, channel, constrainedTransport)
            ?: "${formatCharacterCount(text.length)} characters. Save the full edit in chat. Older versions show a preview."
    }
    return if (!chatTextNeedsDocument(text, channel, constrainedTransport)) {
        "${formatCharacterCount(text.length)} characters pasted. Send as one encrypted message. Older versions show a preview."
    } else {
        "${formatCharacterCount(text.length)} characters pasted. Send will share a short preview and the complete encrypted text document."
    }
}

fun isCollapsibleLongChat(text: String): Boolean = text.length > MAX_CHAT_TEXT_LENGTH

fun collapsedLongChatPreview(text: String): String {
    if (!isCollapsibleLongChat(text)) return text
    // Keep short-line code snippets as compact as paragraphs on a phone.
    val head = text.take(LONG_CHAT_COLLAPSED_CHARS).lineSequence().take(5).joinToString("\n")
        .let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }
    return "$head…"
}

/** The message body that stands in for the document: a count, a pointer and the first lines. */
fun longChatPreviewBody(fullText: String): String {
    val head = fullText.take(LONG_CHAT_PREVIEW_CHARS).let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }
    return "Shared full text (${formatCharacterCount(fullText.length)} characters). " +
        "Open the encrypted document to read or copy everything.\n\n$head…"
}

/** `message-` and the ISO 8601 UTC time with its colons and full stop turned into hyphens, then `.txt`. */
fun longChatDocumentName(at: Instant): String =
    "message-" + documentStamp.format(at).replace(':', '-').replace('.', '-') + ".txt"

private val documentName = Regex("message-\\d{4}-\\d{2}-\\d{2}T\\d{2}-\\d{2}-\\d{2}-\\d{3}Z\\.txt")

/** Whether [name] is the name [longChatDocumentName] gives a long paste's document. */
fun isLongChatDocumentName(name: String?): Boolean = name != null && documentName.matches(name)

/**
 * The long paste behind a message: which attachment holds the full text, and
 * the start of that text as the message shows it, without the closing ellipsis.
 * Copy text on such a message reads the document, as the web client does
 * (`app/src/long-text-share.ts`). The sender writes both the words and the
 * file name, so neither decides whether the file is read as text: the
 * attachment safety decision in the viewer does.
 */
data class LongTextShare(val index: Int, val head: String)

/** The count is grouped in the sender's own locale on the web: "12,345", "12.345", "12 345". */
private val longTextHeader = Regex("^Shared full text \\([^()\\n]{1,40} characters\\)\\. Open the encrypted document to read or copy everything\\.\\n\\n")

/** The long paste behind [body], or null for an ordinary message. */
fun longTextShare(body: String, attachments: List<ChatAttachment>): LongTextShare? {
    val header = longTextHeader.find(body) ?: return null
    if (!body.endsWith('…')) return null
    val index = attachments.indexOfLast { isLongChatDocumentName(it.name) && (it.type.isNullOrEmpty() || isTextDocumentType(it.type)) }
    return if (index < 0) null else LongTextShare(index, body.substring(header.value.length, body.length - 1))
}

/** The document's text when it starts with what the message showed, so a copy
 *  never hands over words that differ from the ones on screen; otherwise null. */
fun fullTextOf(share: LongTextShare, documentText: String): String? =
    if (documentText.startsWith(share.head)) documentText else null

/** The paste, sealed exactly as an image is, with nothing of the plaintext left behind. */
fun sealLongChatDocument(fullText: String, at: Instant): SealedMedia {
    val bytes = fullText.toByteArray(Charsets.UTF_8)
    try { return sealMedia(bytes, longChatDocumentName(at), TEXT_DOCUMENT_TYPE) } finally { bytes.fill(0) }
}

/**
 * The storage server the person already chose and allowed under the paperclip,
 * or null when none is set or the disclosure was never accepted. Reads the same
 * two values MediaComposer writes, so nobody is asked twice.
 *
 * Disclosure 2 is a consent a person gave, so it is honoured for any valid
 * origin. Disclosure 1 was written while the app pre-filled its own host, so it
 * is honoured only for a server that is not ForgeSworn's. Every read of the
 * saved choice goes through this rule.
 */
fun rememberedMediaStorage(origin: String?, disclosure: Int): String? {
    if (origin == null || (disclosure != MEDIA_STORAGE_DISCLOSURE && disclosure != SUGGESTED_MEDIA_STORAGE_DISCLOSURE)) return null
    val valid = runCatching { mediaStorageOrigin(origin) }.getOrNull() ?: return null
    // KithMoot no longer sends files to ForgeSworn's storage, so a choice naming it is never a destination.
    return if (isForgeSwornHost(valid)) null else valid
}

private val overLegacy = "This message is over ${formatCharacterCount(MAX_CHAT_TEXT_LENGTH)} characters."
private val overInlineBytes = "This message is over ${formatCharacterCount(MAX_INLINE_CHAT_BYTES)} bytes."
private val invalidInlineText = "This message cannot be sent inline because it contains invalid text characters."

private fun longChatLimitReason(text: String, channel: String?, constrainedTransport: Boolean): String = when {
    constrainedTransport || !channelTakesLongText(channel) -> overLegacy
    text.toByteArray(Charsets.UTF_8).size > MAX_INLINE_CHAT_BYTES -> overInlineBytes
    text.length > MAX_CHAT_TEXT_LENGTH && !fitsInlineChat(text, channel) -> invalidInlineText
    !fitsInlineDraft(text, channel) -> "This message is too large after formatting."
    else -> overLegacy
}

/**
 * Why a message over the limit cannot go as a document, or null when it can.
 * It is never sent short and never dropped without a word: the person is told
 * what stops it and what to do.
 */
fun longChatRefusal(
    text: String,
    anonymous: Boolean,
    internet: Boolean,
    storageChosen: Boolean,
    uploading: Boolean,
    stagedFiles: Int,
    channel: String? = null,
    quiet: Boolean = false,
    nearby: Boolean = false,
): String? {
    val constrained = isConstrainedChatTransport(anonymous, internet, quiet, nearby)
    val over = longChatLimitReason(text, channel, constrained)
    return when {
        anonymous -> "$over An anonymous room cannot upload an encrypted document. Shorten it to send it."
        !internet -> "$over A document needs an Internet connection, and this room is not using one. Shorten it to send it."
        uploading -> "$over A file is still uploading. Wait for it to finish, then send again."
        text.toByteArray(Charsets.UTF_8).size > MAX_MEDIA_SOURCE_BYTES ->
            "$over It is also too large to send as a document (8 MiB at most). Shorten it to send it."
        stagedFiles >= MAX_CHAT_FILES ->
            "$over A document needs a free file slot, and a message carries at most $MAX_CHAT_FILES files. Remove a file or shorten it."
        !storageChosen ->
            "$over $FILE_STORAGE_REQUIRED Or shorten it."
        else -> null
    }
}

/**
 * The document, cut into pieces a list can lay out one at a time, so a very
 * long text does not have to be measured in one go. Pieces break at line ends
 * where they can and never inside a surrogate pair. The full text, not these
 * pieces, is what Copy takes.
 */
fun splitDocumentForDisplay(text: String, limit: Int = 4_000): List<String> {
    require(limit >= 2)
    val pieces = ArrayList<String>()
    var start = 0
    while (start < text.length) {
        var end = minOf(start + limit, text.length)
        if (end < text.length) {
            val newline = text.lastIndexOf('\n', end - 1)
            if (newline > start) end = newline + 1
            else if (text[end - 1].isHighSurrogate()) end -= 1
        }
        pieces += text.substring(start, end).removeSuffix("\n")
        start = end
    }
    return pieces
}
