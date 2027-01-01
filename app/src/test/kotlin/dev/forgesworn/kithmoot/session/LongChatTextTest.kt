package dev.forgesworn.kithmoot.session

import kotlinx.serialization.json.Json
import java.time.Instant
import kotlin.test.*

class LongChatTextTest {
    private val tooLong = "x".repeat(MAX_CHAT_TEXT_LENGTH + 1)
    private val overInlineBytes = "x".repeat(MAX_INLINE_CHAT_BYTES + 1)

    private fun opened(sealed: SealedMedia) = openAttachment(sealed.envelope,
        ChatAttachment("https://files.example/${sealed.hash}", sealed.hash, sealed.key, sealed.name, sealed.type, sealed.envelope.size.toLong()))

    @Test fun `the legacy and inline limits govern document routing by size, channel and transport`() {
        assertEquals(2_000, MAX_CHAT_TEXT_LENGTH)
        assertEquals(32_000, MAX_INLINE_CHAT_BYTES)

        assertFalse(chatTextNeedsDocument("x".repeat(2_000)))
        assertFalse(chatTextNeedsDocument(tooLong))
        assertFalse(chatTextNeedsDocument("x".repeat(MAX_INLINE_CHAT_BYTES)))
        assertFalse(chatTextNeedsDocument("€".repeat(10_666))) // 31,998 UTF-8 bytes
        assertFalse(chatTextNeedsDocument("😀".repeat(8_000))) // 32,000 UTF-8 bytes, 16,000 UTF-16 units
        assertFalse(chatTextNeedsDocument("  \n" + "x".repeat(2_100) + "\t  "))
        assertFalse(chatTextNeedsDocument(tooLong, channel = "general"))
        assertFalse(chatTextNeedsDocument(tooLong, channel = "design"))

        assertTrue(chatTextNeedsDocument(overInlineBytes))
        val escaped = "\"".repeat(22_000)
        assertTrue(chatTextNeedsDocument(escaped))
        assertTrue("document" in assertNotNull(longChatPasteNote(escaped)))
        assertTrue("too large after formatting" in assertNotNull(longChatEditRefusal(escaped)))
        assertTrue(chatTextNeedsDocument("€".repeat(10_667))) // 32,001 UTF-8 bytes
        assertTrue(chatTextNeedsDocument("😀".repeat(8_001))) // 32,004 UTF-8 bytes
        assertTrue(chatTextNeedsDocument("a".repeat(2_000) + "\uD800"))

        val excluded = listOf(
            "control", " Control ", "assignments", "board", "boards",
            "agents", "minutes", "transcript", "diagnostics",
            "broadcast-preparation", "broadcast-live", "call-studio",
        )
        for (channel in excluded) {
            assertFalse(chatTextNeedsDocument("x".repeat(2_000), channel = channel), channel)
            assertTrue(chatTextNeedsDocument(tooLong, channel = channel), channel)
        }

        assertFalse(chatTextNeedsDocument("x".repeat(2_000), constrainedTransport = true))
        assertTrue(chatTextNeedsDocument(tooLong, constrainedTransport = true))
    }

    @Test fun `constrained transport covers anonymous, offline, quiet and nearby rooms`() {
        assertFalse(isConstrainedChatTransport(anonymous = false, internet = true, quiet = false, nearby = false))
        assertTrue(isConstrainedChatTransport(anonymous = true, internet = true, quiet = false, nearby = false))
        assertTrue(isConstrainedChatTransport(anonymous = false, internet = false, quiet = false, nearby = false))
        assertTrue(isConstrainedChatTransport(anonymous = false, internet = true, quiet = true, nearby = false))
        assertTrue(isConstrainedChatTransport(anonymous = false, internet = true, quiet = false, nearby = true))
    }

    @Test fun `the paste note distinguishes inline chat, encrypted documents and edits`() {
        assertNull(longChatPasteNote(""))
        assertNull(longChatPasteNote("x".repeat(2_000)))
        assertNull(longChatPasteNote(" ".repeat(2_500)))

        assertEquals(
            "2,001 characters pasted. Send as one encrypted message. Older versions show a preview.",
            longChatPasteNote(tooLong),
        )
        assertEquals(
            "12,345 characters pasted. Send as one encrypted message. Older versions show a preview.",
            longChatPasteNote("x".repeat(12_345), channel = "general"),
        )
        assertEquals(
            "32,001 characters pasted. Send will share a short preview and the complete encrypted text document.",
            longChatPasteNote(overInlineBytes),
        )
        assertEquals(
            "10,667 characters pasted. Send will share a short preview and the complete encrypted text document.",
            longChatPasteNote("€".repeat(10_667)),
        )
        assertEquals(
            "2,001 characters pasted. Send will share a short preview and the complete encrypted text document.",
            longChatPasteNote(tooLong, channel = "control"),
        )
        assertEquals(
            "2,001 characters pasted. Send will share a short preview and the complete encrypted text document.",
            longChatPasteNote(tooLong, constrainedTransport = true),
        )

        assertEquals(
            "2,001 characters. Save the full edit in chat. Older versions show a preview.",
            longChatPasteNote(tooLong, editing = true),
        )
        assertEquals(
            longChatEditRefusal(overInlineBytes),
            longChatPasteNote(overInlineBytes, editing = true),
        )
        assertEquals(
            longChatEditRefusal(tooLong, constrainedTransport = true),
            longChatPasteNote(tooLong, constrainedTransport = true, editing = true),
        )
        assertEquals("1,234,567", formatCharacterCount(1_234_567))
    }

    @Test fun `edit refusals cover size, constrained transports, excluded channels and lone surrogates`() {
        assertNull(longChatEditRefusal("x".repeat(2_000)))
        assertNull(longChatEditRefusal(tooLong, channel = "general"))

        val overBytes = assertNotNull(longChatEditRefusal(overInlineBytes))
        assertTrue("32,000 bytes" in overBytes)
        assertTrue("Shorten" in overBytes)

        val excludedChannel = assertNotNull(longChatEditRefusal(tooLong, channel = "control"))
        assertTrue("2,000 characters" in excludedChannel)

        val constrained = assertNotNull(longChatEditRefusal(tooLong, constrainedTransport = true))
        assertTrue("2,000 characters" in constrained)

        val malformed = assertNotNull(longChatEditRefusal("a".repeat(2_000) + "\uD800"))
        assertTrue("invalid text characters" in malformed)
    }

    @Test fun `collapsible inline messages preserve leading whitespace and never split surrogate pairs`() {
        assertFalse(isCollapsibleLongChat("x".repeat(MAX_CHAT_TEXT_LENGTH)))
        assertTrue(isCollapsibleLongChat(tooLong))
        assertEquals("short", collapsedLongChatPreview("short"))

        assertEquals("a\na\na\na\na…", collapsedLongChatPreview("a\n".repeat(1_100)))
        val padded = "   " + "a".repeat(LONG_CHAT_COLLAPSED_CHARS - 3) + "tail" + "z".repeat(2_000)
        val preview = collapsedLongChatPreview(padded)
        assertEquals("   " + "a".repeat(LONG_CHAT_COLLAPSED_CHARS - 3) + "…", preview)

        val emoji = "😀"
        val split = "a".repeat(LONG_CHAT_COLLAPSED_CHARS - 1) + emoji + "b".repeat(2_000)
        assertEquals("a".repeat(LONG_CHAT_COLLAPSED_CHARS - 1) + "…", collapsedLongChatPreview(split))
        val whole = "a".repeat(LONG_CHAT_COLLAPSED_CHARS - 2) + emoji + "b".repeat(2_000)
        assertEquals("a".repeat(LONG_CHAT_COLLAPSED_CHARS - 2) + emoji + "…", collapsedLongChatPreview(whole))
    }

    @Test fun `edit change detection trims short edits and preserves whitespace on long edits`() {
        assertTrue(isUnchangedChatEdit("  hello  ", "hello"))
        assertFalse(isUnchangedChatEdit("hello", "world"))
        assertFalse(isUnchangedChatEdit("  $tooLong  ", tooLong))
        assertTrue(isUnchangedChatEdit("  $tooLong  ", "  $tooLong  "))
    }

    @Test fun `the preview body is the web client's, with the count grouped by thousands`() {
        val text = "a".repeat(12_345)
        assertEquals(
            "Shared full text (12,345 characters). Open the encrypted document to read or copy everything.\n\n" +
                "a".repeat(600) + "…",
            longChatPreviewBody(text))
    }

    @Test fun `the preview keeps the first 600 characters and fits under the limit`() {
        val text = (0 until 5_000).map { ('a' + it % 26) }.joinToString("")
        val body = longChatPreviewBody(text)
        assertTrue(body.endsWith(text.take(600) + "…"))
        assertFalse(text.take(601) in body)
        assertTrue(body.length <= MAX_CHAT_TEXT_LENGTH)
        assertEquals(1, body.count { it == '…' })
    }

    @Test fun `a cut through a surrogate pair drops the lone high half`() {
        val emoji = "😀"
        val split = "a".repeat(599) + emoji + "b".repeat(2_000)
        val cut = longChatPreviewBody(split).substringAfter("\n\n")
        assertEquals("a".repeat(599) + "…", cut)
        assertTrue(cut.none { it.isSurrogate() })
        val whole = "a".repeat(598) + emoji + "b".repeat(2_000)
        assertEquals("a".repeat(598) + emoji + "…", longChatPreviewBody(whole).substringAfter("\n\n"))
    }

    @Test fun `the document name is message, the UTC time without colons or full stop, then txt`() {
        assertEquals("message-2026-10-19T12-34-56-789Z.txt", longChatDocumentName(Instant.parse("2026-10-19T12:34:56.789Z")))
        assertEquals("message-2026-10-19T12-34-56-000Z.txt", longChatDocumentName(Instant.parse("2026-10-19T12:34:56Z")))
        assertEquals("message-2026-01-02T03-04-05-006Z.txt", longChatDocumentName(Instant.parse("2026-01-02T03:04:05.006Z")))
        val name = longChatDocumentName(Instant.now())
        assertTrue(name.matches(Regex("message-\\d{4}-\\d{2}-\\d{2}T\\d{2}-\\d{2}-\\d{2}-\\d{3}Z\\.txt")), name)
        assertEquals(name, canonicalAttachmentName(name), "the envelope reader must take the name as it stands")
    }

    @Test fun `sealMedia accepts plain text with or without its charset`() {
        for (type in listOf("text/plain", "text/plain;charset=utf-8")) {
            val sealed = sealMedia("hello".toByteArray(), "note.txt", type)
            assertEquals(type, sealed.type)
            val opened = opened(sealed)
            assertEquals(type, opened.type); assertEquals("note.txt", opened.name); assertEquals("hello", String(opened.bytes))
        }
    }

    @Test fun `sealMedia still refuses other types, nothing, and more than 8 MiB`() {
        assertFailsWith<IllegalArgumentException> { sealMedia("<p>".toByteArray(), "page.html", "text/html") }
        assertFailsWith<IllegalArgumentException> { sealMedia("x".toByteArray(), "a.pdf", "application/pdf") }
        assertFailsWith<IllegalArgumentException> { sealMedia("x".toByteArray(), "a.txt", "text/plain;charset=latin1") }
        assertFailsWith<IllegalArgumentException> { sealMedia(ByteArray(0), "a.txt", "text/plain") }
        assertFailsWith<IllegalArgumentException> { sealMedia(ByteArray(MAX_MEDIA_SOURCE_BYTES + 1), "a.txt", "text/plain") }
        val message = assertFailsWith<IllegalArgumentException> { sealMedia("x".toByteArray(), "a.bin", "application/octet-stream") }.message!!
        assertTrue("text" in message && "image" in message, "the refusal must not claim only images are allowed: $message")
        assertNotNull(sealMedia(ByteArray(MAX_MEDIA_SOURCE_BYTES) { 65 }, "big.txt", "text/plain"))
    }

    @Test fun `a long paste seals as a document that opens to the very same text`() {
        val text = "Café ☕ 😀 line one\nline two\n" + "z".repeat(5_000)
        val at = Instant.parse("2026-10-19T12:34:56.789Z")
        val opened = opened(sealLongChatDocument(text, at))
        assertEquals("message-2026-10-19T12-34-56-789Z.txt", opened.name)
        assertEquals(TEXT_DOCUMENT_TYPE, opened.type)
        assertEquals(text, String(opened.bytes, Charsets.UTF_8))
        assertTrue(isTextDocumentType(opened.type))
    }

    @Test fun `the document's envelope does not carry the text in the clear`() {
        val sealed = sealLongChatDocument("a secret that is quite distinctive " + "q".repeat(3_000), Instant.now())
        assertFalse(sealed.envelope.toString(Charsets.ISO_8859_1).contains("a secret that is quite distinctive"))
    }

    @Test fun `a document type is recognised whatever follows the type, and nothing else is`() {
        assertTrue(isTextDocumentType("text/plain"))
        assertTrue(isTextDocumentType("text/plain;charset=utf-8"))
        assertTrue(isTextDocumentType("Text/Plain; charset=UTF-8"))
        assertFalse(isTextDocumentType("text/html"))
        assertFalse(isTextDocumentType("image/png"))
        assertFalse(isTextDocumentType(null))
    }

    @Test fun `a type hint with parameters is dropped as the reference drops it, and the attachment survives`() {
        fun parse(type: String) = parseAttachment(Json.parseToJsonElement(
            """{"url":"https://files.example/f","sha256":"${"ab".repeat(32)}","key":"${"cd".repeat(32)}","name":"message.txt","type":"$type"}"""))
        // The reference's MEDIA_TYPE is /^[\w.+-]+\/[\w.+-]+$/: the web client's "text/plain;charset=utf-8" is not a hint it carries.
        assertNull(parse("text/plain;charset=utf-8")?.type)
        assertNull(parse("Text/Plain;Charset=UTF-8")?.type)
        assertNull(parse("text/plain;charset=utf-8;x=y")?.type)
        assertNull(parse("text/plain; boundary=\u0001")?.type)
        assertEquals("text/plain", parse("text/plain")?.type)
        assertEquals("text/plain", parse("Text/Plain")?.type)
        assertNotNull(parse("text/plain;charset=utf-8"), "the attachment itself must survive either way")
    }

    @Test fun `a remembered storage server needs both the origin and the accepted disclosure`() {
        assertEquals("https://files.example", rememberedMediaStorage("https://files.example", 1))
        assertEquals("https://files.example", rememberedMediaStorage("https://FILES.example/", 1))
        assertNull(rememberedMediaStorage(null, 1))
        assertNull(rememberedMediaStorage("https://files.example", 0))
        assertEquals("https://files.example", rememberedMediaStorage("https://files.example", 2))
        assertNull(rememberedMediaStorage("https://files.example", 3))
        assertNull(rememberedMediaStorage("http://files.example", 1))
        assertNull(rememberedMediaStorage("not a url", 1))
    }

    private fun refusal(
        text: String = overInlineBytes, anonymous: Boolean = false, internet: Boolean = true, storage: Boolean = true,
        uploading: Boolean = false, staged: Int = 0, channel: String? = null, quiet: Boolean = false, nearby: Boolean = false,
    ) = longChatRefusal(text, anonymous, internet, storage, uploading, staged, channel, quiet, nearby)

    @Test fun `a message that can go as a document is not refused`() {
        assertNull(refusal())
        assertNull(refusal(staged = MAX_CHAT_FILES - 1))
    }

    @Test fun `every reason a long message cannot go as a document is said in a sentence of its own`() {
        val reasons = mapOf(
            "anonymous" to refusal(text = tooLong, anonymous = true),
            "no internet" to refusal(text = tooLong, internet = false),
            "uploading" to refusal(uploading = true),
            "too large" to refusal(text = "x".repeat(MAX_MEDIA_SOURCE_BYTES + 1)),
            "no free slot" to refusal(staged = MAX_CHAT_FILES),
            "no storage" to refusal(storage = false),
        )
        for ((why, message) in reasons) {
            assertNotNull(message, why)
            val expectedPrefix = if (why == "anonymous" || why == "no internet") {
                "This message is over 2,000 characters."
            } else {
                "This message is over 32,000 bytes."
            }
            assertTrue(message.startsWith(expectedPrefix), "$why: $message")
            assertFalse('\u2014' in message || '\u2013' in message, "$why: no dashes")
        }
        assertEquals(reasons.size, reasons.values.toSet().size, "each reason reads differently")
        assertTrue("anonymous" in reasons.getValue("anonymous")!!)
        assertTrue("Internet" in reasons.getValue("no internet")!!)
        assertTrue("uploading" in reasons.getValue("uploading")!!)
        assertTrue("8 MiB" in reasons.getValue("too large")!!)
        assertTrue("file" in reasons.getValue("no free slot")!!)
        assertTrue("Where files go" in reasons.getValue("no storage")!! && "shorten" in reasons.getValue("no storage")!!.lowercase())

        val quietMessage = assertNotNull(refusal(text = tooLong, storage = false, quiet = true))
        assertTrue(quietMessage.startsWith("This message is over 2,000 characters."), quietMessage)
        val nearbyMessage = assertNotNull(refusal(text = tooLong, storage = false, nearby = true))
        assertTrue(nearbyMessage.startsWith("This message is over 2,000 characters."), nearbyMessage)
        val excludedMessage = assertNotNull(refusal(text = tooLong, storage = false, channel = "control"))
        assertTrue(excludedMessage.startsWith("This message is over 2,000 characters."), excludedMessage)
        val invalidInline = assertNotNull(refusal(text = "a".repeat(2_000) + "\uD800", storage = false))
        assertTrue(invalidInline.startsWith("This message cannot be sent inline because it contains invalid text characters."), invalidInline)
    }

    @Test fun `the first thing in the way is the one reported`() {
        assertTrue("anonymous" in refusal(anonymous = true, internet = false, storage = false)!!)
        assertTrue("Internet" in refusal(internet = false, storage = false, staged = 4)!!)
        assertTrue("uploading" in refusal(uploading = true, storage = false)!!)
        assertTrue("8 MiB" in refusal(text = "x".repeat(MAX_MEDIA_SOURCE_BYTES + 1), storage = false)!!)
        assertTrue("file" in refusal(storage = false, staged = 4)!!)
    }

    @Test fun `size is counted in bytes, not characters`() {
        val threeBytes = "€".repeat(MAX_MEDIA_SOURCE_BYTES / 3 + 1)
        assertTrue(threeBytes.length < MAX_MEDIA_SOURCE_BYTES)
        assertTrue("8 MiB" in refusal(text = threeBytes)!!)
        assertNull(refusal(text = "€".repeat(MAX_MEDIA_SOURCE_BYTES / 3)))
    }

    @Test fun `display pieces break at line ends, never inside a pair, and lose nothing`() {
        val emoji = "😀"
        val lines = (1..300).joinToString("\n") { "line $it $emoji" }
        val pieces = splitDocumentForDisplay(lines, limit = 500)
        assertTrue(pieces.size > 1)
        assertTrue(pieces.all { it.length <= 500 })
        assertEquals(lines, pieces.joinToString("\n"))
        assertTrue(pieces.none { it.lastOrNull()?.isHighSurrogate() == true || it.firstOrNull()?.isLowSurrogate() == true })
        val oneLine = "a".repeat(499) + emoji + "b".repeat(1_200)
        val hard = splitDocumentForDisplay(oneLine, limit = 500)
        assertEquals(oneLine, hard.joinToString(""))
        assertTrue(hard.none { it.lastOrNull()?.isHighSurrogate() == true || it.firstOrNull()?.isLowSurrogate() == true })
        assertEquals(listOf("short"), splitDocumentForDisplay("short"))
        assertEquals(emptyList<String>(), splitDocumentForDisplay(""))
    }

    private val docName = "message-2026-12-15T10-11-12-345Z.txt"
    private fun file(name: String?, type: String?) = ChatAttachment("https://files.example/a", "a".repeat(64), "b".repeat(64), name, type, 100)

    @Test fun `a long paste is found from the preview body, whatever the sender's locale grouped the count with`() {
        val text = "Line one\n" + "x".repeat(12_991)
        val head = longChatPreviewBody(text).substringAfter("\n\n").dropLast(1)
        listOf("13,000", "13.000", "13\u00a0000", "13\u202f000", "13000").forEach { count ->
            val body = "Shared full text ($count characters). Open the encrypted document to read or copy everything.\n\n$head…"
            assertEquals(LongTextShare(0, head), longTextShare(body, listOf(file(docName, "text/plain"))), count)
        }
        assertEquals(LongTextShare(0, head), longTextShare(longChatPreviewBody(text), listOf(file(docName, null))))
    }

    @Test fun `the document is picked out from the other files`() {
        val body = longChatPreviewBody("y".repeat(3_000))
        assertEquals(2, longTextShare(body, listOf(file("photo.jpg", "image/jpeg"), file("notes.txt", "text/plain"), file(docName, "text/plain")))?.index)
    }

    @Test fun `ordinary messages and look-alikes are not long pastes`() {
        val body = longChatPreviewBody("z".repeat(3_000))
        assertNull(longTextShare("Hello", listOf(file(docName, "text/plain"))))
        assertNull(longTextShare(body, emptyList()))
        assertNull(longTextShare(body, listOf(file("message.txt", "text/plain"))))
        assertNull(longTextShare(body, listOf(file(docName, "application/octet-stream"))))
        assertNull(longTextShare(body.dropLast(1), listOf(file(docName, "text/plain"))))
    }

    @Test fun `only a document that starts with the preview is copied whole`() {
        val text = "@Ada " + "a".repeat(594) + "\uD83D\uDE42\n" + "Line\tof the plan.  \n".repeat(200)
        val share = assertNotNull(longTextShare(longChatPreviewBody(text), listOf(file(docName, "text/plain"))))
        assertEquals(text, fullTextOf(share, text))
        assertNull(fullTextOf(share, "rm -rf / " + text))
        assertNull(fullTextOf(share, "short"))
    }
}
