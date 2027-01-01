package dev.forgesworn.kithmoot.session

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Long plain messages, carried whole inside the encrypted chat JSON.
 *
 * `text` keeps its limit of [MAX_CHAT_TEXT_LENGTH], because older clients refuse
 * anything longer. A longer message puts the complete original in `longText` and a
 * fixed preview in `text`, which is what an older client shows. A reader that knows
 * `longText` requires that exact preview, so the two cannot say different things.
 */

/** The most UTF-8 bytes a message may hold inline. Anything larger goes as an encrypted document. */
const val MAX_INLINE_CHAT_BYTES: Int = 32_000

/** The most UTF-8 bytes of plaintext sealed for a message carrying `longText`, after JSON escaping. */
internal const val MAX_LONG_CHAT_PLAINTEXT_BYTES: Int = 40_960

internal const val LONG_TEXT_FIELD = "longText"

private const val LONG_TEXT_NOTICE = "Long message. Update KithMoot to read the full text.\n\n"
private const val LONG_TEXT_PREVIEW_UNITS = 480

/** Channels that carry something other than people talking, compared trimmed and lower case. */
private val CHANNELS_WITHOUT_LONG_TEXT = setOf(
    "control", "assignments", "board", "boards", "agents", "minutes", "transcript", "diagnostics",
    "broadcast-preparation", "broadcast-live", "call-studio",
)

private val STATEMENT_FIELDS = listOf("reaction", "retracts", "invite", "roomLogo", "board", "poll", "assignment")

/**
 * Whether [text] can be sent as a chat message in [channel] (null is the main conversation)
 * rather than as a document. Judges the text and channel alone: text that JSON escaping
 * enlarges past [MAX_LONG_CHAT_PLAINTEXT_BYTES] passes here and is refused by [encodeChatEvent].
 */
fun fitsInlineChat(text: String, channel: String? = null): Boolean =
    text.length <= MAX_CHAT_TEXT_LENGTH || (channelTakesLongText(channel) && validLongText(text))

internal fun channelTakesLongText(channel: String?): Boolean =
    channel == null || channel.trim().lowercase() !in CHANNELS_WITHOUT_LONG_TEXT

private fun validLongText(text: String): Boolean {
    // A UTF-16 unit is never less than one UTF-8 byte, so this spares measuring a huge paste.
    if (text.length !in (MAX_CHAT_TEXT_LENGTH + 1)..MAX_INLINE_CHAT_BYTES) return false
    val bytes = utf8Size(text) ?: return false
    return bytes <= MAX_INLINE_CHAT_BYTES
}

/** The UTF-8 size of [text], or null when it holds an unpaired surrogate. */
private fun utf8Size(text: String): Int? {
    var size = 0
    var i = 0
    while (i < text.length) {
        val unit = text[i]
        when {
            unit.code < 0x80 -> size += 1
            unit.code < 0x800 -> size += 2
            !unit.isSurrogate() -> size += 3
            unit.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate() -> {
                size += 4
                i++
            }
            else -> return null
        }
        i++
    }
    return size
}

/** What `text` must hold beside [longText]: the notice, the opening of the message and an ellipsis. */
internal fun longTextFallback(longText: String): String {
    val opening = longText.take(LONG_TEXT_PREVIEW_UNITS)
    return LONG_TEXT_NOTICE + (if (opening.lastOrNull()?.isHighSurrogate() == true) opening.dropLast(1) else opening) + "\u2026"
}

/** Include JSON escaping in the composer preview and allow 2 KiB for ordinary
 * chat metadata. The complete message is checked again before encryption. */
internal fun fitsInlineDraft(text: String, channel: String? = null): Boolean {
    if (text.length <= MAX_CHAT_TEXT_LENGTH) return true
    if (!fitsInlineChat(text, channel)) return false
    val fields = buildJsonObject {
        put("text", longTextFallback(text))
        put(LONG_TEXT_FIELD, text)
    }
    return fields.toString().encodeToByteArray().size <= MAX_LONG_CHAT_PLAINTEXT_BYTES - 2_048
}

/** Refuses a serialised message carrying `longText` that is too large to seal. */
internal fun requireLongChatPlaintext(plaintext: String) =
    require(plaintext.toByteArray(Charsets.UTF_8).size <= MAX_LONG_CHAT_PLAINTEXT_BYTES) {
        "This message is too large after formatting. Split the text or attach it as a document."
    }

/**
 * The full text of a message whose [json] has a `longText` key, whatever its value. Throws
 * unless it is a plain message in an eligible channel, its `longText` is one this client
 * would write and its `text` is exactly the matching preview. [plaintext] is the whole
 * decrypted content, which in envelope 2 is the outer object.
 */
internal fun readLongText(json: JsonObject, channel: String?, plaintext: String): String {
    val longText = stringField(json, LONG_TEXT_FIELD)
    require(longText != null && validLongText(longText)) { "malformed long text" }
    require(channelTakesLongText(channel)) { "long text outside conversation" }
    require(STATEMENT_FIELDS.none { json.containsKey(it) }) { "long text beside a statement" }
    require("kind" !in json) { "long text in a message of another kind" }
    require(stringField(json, "text") == longTextFallback(longText)) { "long text does not match its preview" }
    requireLongChatPlaintext(plaintext)
    return longText
}

private fun stringField(json: JsonObject, name: String): String? =
    (json[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
