package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.crypto.Nip44
import dev.forgesworn.kithmoot.protocol.Events
import dev.forgesworn.kithmoot.protocol.NostrEvent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InlineChatTest {

    private val room = Fixtures.room()
    private val owner = Fixtures.primary(room, 1, 2)
    private val notice = "Long message. Update KithMoot to read the full text.\n\n"
    private val long = "  " + "A long line. ".repeat(200) + "\n "
    private val excluded = listOf(
        "control", "assignments", "board", "boards", "agents", "minutes", "transcript", "diagnostics",
        "broadcast-preparation", "broadcast-live", "call-studio", " Control ", "BOARD",
    )

    private fun encode(
        body: String,
        channel: String? = null,
        replaces: String? = null,
        retracts: String? = null,
        mentions: List<String>? = null,
    ) = encodeChatEvent(
        body = body,
        participant = owner.participant,
        credential = owner.credential,
        roomId = room.roomId,
        roomKey = room.roomKey,
        deviceSecretKey = owner.deviceSecretKey,
        sentAt = 100,
        channel = channel,
        replaces = replaces,
        retracts = retracts,
        mentions = mentions,
    )

    private fun decode(event: NostrEvent, channel: String? = null) =
        decodeChatEvent(event, room.roomId, room.roomKey, now = 200, channel = channel)

    private fun fields(event: NostrEvent, channel: String? = null): JsonObject =
        Json.parseToJsonElement(Nip44.decrypt(event.content, deriveChatChannel(room.roomId, room.roomKey, channel).key)).jsonObject

    /** Any plaintext at all, sealed and signed as the owner's device would. */
    private fun seal(plaintext: String, channel: String? = null): NostrEvent {
        val address = deriveChatChannel(room.roomId, room.roomKey, channel)
        return Events.sign(
            secretKey = owner.deviceSecretKey, kind = KIND_CHAT, createdAt = 100,
            tags = listOf(listOf("d", address.id)), content = Nip44.encrypt(plaintext, address.key),
        )
    }

    private fun tampered(vararg changes: Pair<String, JsonElement>) =
        decode(seal(JsonObject(fields(encode(long)) + changes).toString()))

    private fun utf8(text: String) = text.toByteArray(Charsets.UTF_8).size

    @Test
    fun `a message of 2000 units is written as before`() {
        val body = "x".repeat(MAX_CHAT_TEXT_LENGTH)
        val event = encode(body)
        assertFalse("longText" in fields(event))
        assertEquals(JsonPrimitive(body), fields(event)["text"])
        assertEquals(body, assertNotNull(decode(event)).body)
    }

    @Test
    fun `a longer message arrives whole behind the exact preview`() {
        for (body in listOf("x".repeat(MAX_CHAT_TEXT_LENGTH + 1), long)) {
            val event = encode(body)
            assertEquals(JsonPrimitive(body), fields(event)["longText"])
            assertEquals(JsonPrimitive(notice + body.take(480) + "\u2026"), fields(event)["text"])
            assertEquals(body, assertNotNull(decode(event)).body)
        }
    }

    @Test
    fun `the preview never splits a surrogate pair`() {
        val body = "a" + "😀".repeat(1_500)
        val event = encode(body)
        assertEquals(JsonPrimitive(notice + "a" + "😀".repeat(239) + "\u2026"), fields(event)["text"])
        assertEquals(body, assertNotNull(decode(event)).body)
    }

    @Test
    fun `edits, mentions, references and named channels carry long text`() {
        val original = "ab".repeat(16)
        val edit = assertNotNull(decode(encode(long, replaces = original)))
        assertEquals(long, edit.body)
        assertEquals(original, edit.replaces)
        val mention = assertNotNull(decode(encode(long, mentions = listOf(owner.participant))))
        assertEquals(long, mention.body)
        assertEquals(listOf(owner.participant), mention.mentions)
        // An unreadable reference is dropped and the message kept, long or short.
        assertEquals(long, assertNotNull(tampered("reply" to JsonObject(emptyMap()), "thread" to JsonObject(emptyMap()))).body)
        assertEquals(long, assertNotNull(decode(encode(long, channel = "design"), channel = "design")).body)
    }

    @Test
    fun `the limit counts UTF-8 bytes`() {
        for (body in listOf("a".repeat(32_000), "é".repeat(16_000), "😀".repeat(8_000))) {
            assertEquals(MAX_INLINE_CHAT_BYTES, utf8(body))
            assertTrue(fitsInlineChat(body))
            assertEquals(body, assertNotNull(decode(encode(body))).body)
            assertFalse(fitsInlineChat(body + "a"))
            assertFailsWith<IllegalArgumentException> { encode(body + "a") }
        }
    }

    @Test
    fun `text that escaping enlarges past the plaintext limit is refused before sealing`() {
        val body = "\"".repeat(32_000)
        assertTrue(fitsInlineChat(body))
        assertFailsWith<IllegalArgumentException> { encode(body) }
    }

    @Test
    fun `the plaintext limit holds on reading`() {
        val padded = JsonObject(fields(encode(long)) + ("pad" to JsonPrimitive("")))
        fun ofSize(size: Int) = JsonObject(padded + ("pad" to JsonPrimitive("x".repeat(size - utf8(padded.toString()))))).toString()
        assertEquals(40_960, utf8(ofSize(40_960)))
        assertEquals(long, assertNotNull(decode(seal(ofSize(40_960)))).body)
        assertNull(decode(seal(ofSize(40_961))))
    }

    @Test
    fun `unpaired surrogates are refused both ways`() {
        val start = "x".repeat(MAX_CHAT_TEXT_LENGTH)
        for (bad in listOf("\uD83D", "\uDE00", "\uDE00\uD83D", "\uD83Dx")) {
            assertFalse(fitsInlineChat(start + bad))
            assertFailsWith<IllegalArgumentException> { encode(start + bad) }
        }
        // Spliced in as JSON escapes: sealing a raw one would turn it into a question mark.
        val plaintext = fields(encode(start + "MARK")).toString()
        assertEquals("$start😀", assertNotNull(decode(seal(plaintext.replace("MARK", "\\ud83d\\ude00")))).body)
        assertNull(decode(seal(plaintext.replace("MARK", "\\ud83d"))))
        assertNull(decode(seal(plaintext.replace("MARK", "\\ude00"))))
    }

    @Test
    fun `a malformed long text refuses the whole message`() {
        assertEquals(long, assertNotNull(tampered()).body)
        for (value in listOf(JsonNull, JsonPrimitive(1), JsonPrimitive(true), JsonArray(listOf(JsonPrimitive(long))), JsonObject(emptyMap()))) {
            assertNull(tampered("longText" to value), "$value")
        }
        for (body in listOf("", "short", "x".repeat(MAX_CHAT_TEXT_LENGTH), "x".repeat(MAX_INLINE_CHAT_BYTES + 1))) {
            assertNull(tampered("longText" to JsonPrimitive(body), "text" to JsonPrimitive(longTextFallback(body))), "${body.length} units")
        }
    }

    @Test
    fun `the preview must match exactly`() {
        val preview = longTextFallback(long)
        for (text in listOf(preview.dropLast(1), "$preview ", preview.replace("Long", "long"), long.take(480), "", long)) {
            assertNull(tampered("text" to JsonPrimitive(text)))
        }
        assertNull(tampered("text" to JsonNull))
        assertNull(tampered("longText" to JsonPrimitive("y$long")))
    }

    @Test
    fun `text past its own limit is still refused without long text`() {
        val plain = JsonObject(fields(encode(long)) - "longText" + ("text" to JsonPrimitive(long)))
        assertNull(decode(seal(plain.toString())))
    }

    @Test
    fun `statements, transcripts and directives never carry long text`() {
        val json = fields(encode(long))
        for (field in listOf("reaction", "retracts", "invite", "roomLogo", "board", "poll", "assignment")) {
            assertFailsWith<IllegalArgumentException>(field) { readLongText(JsonObject(json + (field to JsonNull)), null, "") }
        }
        for (kind in listOf(JsonPrimitive("transcript"), JsonPrimitive("directive"), JsonPrimitive("unknown"), JsonNull)) {
            assertNull(tampered("kind" to kind), "$kind")
        }
        assertFailsWith<IllegalArgumentException> { encode(long, retracts = "ab".repeat(16)) }
    }

    @Test
    fun `excluded channels neither write nor read long text`() {
        val plaintext = fields(encode(long)).toString()
        assertEquals(long, assertNotNull(decode(seal(plaintext, "design"), "design")).body)
        for (channel in excluded) {
            assertTrue(fitsInlineChat("short", channel), channel)
            assertFalse(fitsInlineChat(long, channel), channel)
            assertFailsWith<IllegalArgumentException>(channel) { encode(long, channel = channel) }
            assertNull(decode(seal(plaintext, channel), channel), channel)
        }
    }
}
