package dev.forgesworn.kithmoot.ui.room

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import dev.forgesworn.kithmoot.session.*
import kotlinx.serialization.json.*

internal data class ChatShortcut(
    val code: String,
    val label: String,
    val value: String,
    val keys: List<String>,
    val words: String,
    val media: CatalogueImage? = null,
    val member: Boolean = false,
)

internal data class ChatCompletion(
    val start: Int, val end: Int, val options: List<ChatShortcut>, val passive: Boolean = false,
) {
    fun insert(
        draft: TextFieldValue,
        row: ChatShortcut,
        tone: Int,
        channel: String? = null,
        constrainedTransport: Boolean = false,
    ): TextFieldValue? {
        val inserted = if (row.media == null) emojiForSkinTone(row.value, tone) else ""
        val nextText = draft.text.replaceRange(start, end, inserted)
        if (chatTextNeedsDocument(nextText, channel = channel, constrainedTransport = constrainedTransport)) return null
        return TextFieldValue(nextText, TextRange(start + inserted.length))
    }
}

/** Locally indexed from the same catalogues as the tray. No network or message history. */
internal object ChatShortcuts {
    private val settings by lazy {
        checkNotNull(javaClass.getResourceAsStream("/chat-aliases.json")).bufferedReader().use {
            Json.parseToJsonElement(it.readText()).jsonObject
        }
    }
    private val aliases by lazy { settings.getValue("aliases").jsonObject.mapValues { it.value.jsonPrimitive.content } }
    private val matches by lazy { settings.getValue("matches").jsonObject.mapValues { (_, a) -> a.jsonArray.map { it.jsonPrimitive.content } } }
    private val separators = Regex("[^a-z0-9]+")
    private val token = Regex("""(?:^|[\s(\[{"'“‘]):([a-zA-Z0-9_+-]{1,156})(:?)$""")
    private val toneSuffix = Regex("[🏻-🏿]")
    private fun normal(value: String) = value.lowercase().replace(separators, "_").trim('_')

    val catalogue by lazy {
        val rows = linkedMapOf<String, ChatShortcut>()
        val claimed = aliases.toMutableMap()
        val byValue = aliases.entries.groupBy({ it.value }, { it.key })
        fun add(value: String, label: String, extra: String = "", member: Boolean = false) {
            val name = normal(label)
            val known = rows[value]
            if (known != null) {
                rows[value] = known.copy(keys = known.keys + name, words = known.words + " " + normal(extra))
                return
            }
            val custom = value.startsWith(':')
            val preferred = byValue[value].orEmpty()
            var code = preferred.firstOrNull() ?: if (custom) value.trim(':') else name
            if (code.isBlank() || (code in claimed && claimed[code] != value)) {
                code = "u_" + value.codePoints().toArray().joinToString("_") { it.toString(16) }
            }
            claimed[code] = value
            val keys = listOf(code, name) + preferred + if (custom) listOf(value.trim(':')) else emptyList()
            rows[value] = ChatShortcut(code, label, value, keys, normal(extra), member = member)
        }
        (FAMILIAR_ART + ROOM_ART + EMOJI_LIBRARY).forEach { add(it.emoji, it.title, it.slug + " " + it.searchWords()) }
        EmojiCatalog.entries.forEach { (value, name) -> add(value, name) }
        ORIGINAL_EMOJIS.forEach { (value, words) -> add(value, value.drop(4).dropLast(1), words) }
        CULT_EMOJIS.forEach { (value, name) -> add(value, name, member = true) }
        val stickers = searchMediaCatalogue("", true).associateBy { it.slug }
        val gifs = searchMediaCatalogue("", false).associateBy { it.slug }
        rows.values.toList() + ORIGINAL_ART.flatMap { art ->
            listOfNotNull(stickers[art.slug], gifs[art.slug]).map { item ->
                val key = normal(art.slug)
                val code = (if (item.type == "image/gif") "gif_" else "sticker_") + key
                ChatShortcut(code, art.title, art.slug, listOf(code, key, normal(art.title)), normal(art.keywords), item)
            }
        }
    }

    fun complete(draft: TextFieldValue, member: Boolean, media: Boolean, closing: Boolean = false): ChatCompletion? {
        if (!draft.selection.collapsed) return null
        val text = draft.text
        val caret = draft.selection.start
        val prefix = text.substring(maxOf(0, caret - 162), caret)
        val match = token.find(prefix)
        if (match != null && match.range.last == prefix.lastIndex && match.groupValues[2].isNotEmpty() == closing &&
            (match.range.first > 0 || caret == prefix.length || !match.value.startsWith(':'))) {
            if (text.getOrNull(caret)?.let { it.isLetterOrDigit() || it in "_+-" } == true) return null
            val raw = match.groupValues[1].lowercase()
            val start = caret - raw.length - 1 - match.groupValues[2].length
            if (text.take(start).count { it == '`' } % 2 != 0) return null
            val query = if (raw == "-1" || raw == "+1") raw else raw.replace('-', '_')
            val exact = aliases[query]
            val ranks = List(4) { mutableListOf<ChatShortcut>() }
            for (row in catalogue) {
                if ((row.member && !member) || (row.media != null && !media)) continue
                when {
                    row.code == query || row.value == exact -> ranks[0].add(row)
                    query in row.keys -> ranks[1].add(row)
                    !closing && row.keys.any { it.startsWith(query) } -> ranks[2].add(row)
                    !closing && query.length > 1 && (query in row.words || row.keys.any { query in it }) -> ranks[3].add(row)
                }
            }
            val options = ranks.flatten().take(8)
            val end = if (!closing && text.getOrNull(caret) == ':') caret + 1 else caret
            if (options.isNotEmpty()) return ChatCompletion(start, end, options)
        }
        if (!closing && media && prefix.endsWith(':')) {
            return complete(draft, member, media, closing = true)?.takeIf { it.options.first().media != null }
        }
        if (!closing && media && caret == text.length && text.length in 1..16 && !text.first().isLetterOrDigit()) {
            val slugs = matches[text.replace(toneSuffix, "")] ?: return null
            val options = catalogue.filter { it.media != null && it.value in slugs }
            if (options.isNotEmpty()) return ChatCompletion(0, caret, options, passive = true)
        }
        return null
    }
}
