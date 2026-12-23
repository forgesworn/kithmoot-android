package dev.forgesworn.kithmoot.ui.room

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import dev.forgesworn.kithmoot.session.*
import kotlin.test.*

class ChatShortcutsTest {
    private fun field(s: String) = TextFieldValue(s, TextRange(s.length))
    private fun pick(s: String, member: Boolean = false, media: Boolean = true) =
        ChatShortcuts.complete(field(s), member, media, closing = s.endsWith(':'))

    @Test fun illustratedEmojiKeepTheirUnicodeAndConversationalNames() {
        for (query in listOf("facepalm", "person facepalming", "head against wall")) {
            val (glyph, words) = emojiPickerEntries(EmojiSection.FAMILIAR, query, 0, false).first()
            assertEquals("🤦", glyph)
            assertEquals("🤦 Facepalm", emojiPickerDescription(glyph, words))
        }
        assertEquals("🤦🏿", emojiPickerEntries(EmojiSection.FAMILIAR, "head against wall", 5, false).first().first)
        assertEquals("🤦", pick(":head_against_wall")!!.options.first().value)
    }

    @Test fun allEntriesHaveDistinctCodes() {
        val rows = ChatShortcuts.catalogue
        assertEquals(rows.size, rows.map { it.code }.toSet().size)
        val values = rows.map { it.value }.toSet()
        assertEquals(3963, EmojiCatalog.entries.size)
        assertTrue(EmojiCatalog.entries.all { it.first in values && EmojiCatalog.accepts(it.first) })
        assertEquals(":fs_pride_progress_heart:", pick(":progress_pride_heart")!!.options.first().value)
        assertEquals("🫫", pick(":cracking_face")!!.options.first().value)
    }
    @Test fun textAndCaretArePreserved() {
        val draft = TextFieldValue("Wait :brb please", TextRange(9))
        val match = ChatShortcuts.complete(draft, false, true)!!
        val next = match.insert(draft, match.options.first(), 0)!!
        assertEquals("Wait :fs_room_signals_back_soon: please", next.text)
        assertEquals(TextRange(next.text.indexOf(" please")), next.selection)
        assertEquals(":fs_room_signals_back_soon:", pick(":BRB:")!!.options.first().value)
        assertEquals("👍🏿", pick(":thumbsup")!!.run { insert(field(":thumbsup"), options.first(), 5)!!.text })
        assertNull(ChatShortcuts.complete(draft.copy(selection = TextRange(1, 9)), false, true))
        for (s in listOf("12:30", "https://a/:brb", "x:brb", "::brb", "`:brb", ":br:", ":unknown_xyz")) assertNull(pick(s), s)
    }
    @Test fun favouritesAreBoundedAndRespectMembership() {
        val quick = quickReactions(listOf("🫂", "🫂", "bogus", ":600_laser:"), false, 0)
        assertEquals(REACTION_EMOJIS.size, quick.size)
        assertEquals(listOf("🫂", "👍"), quick.take(2))
        assertFalse(":600_laser:" in quick)
        assertEquals(":600_laser:", quickReactions(listOf(":600_laser:"), true, 0).first())
    }
    @Test fun mediaRequiresAChoiceAndMembershipIsRespected() {
        assertNull(pick(":600_laser"))
        assertEquals(":600_laser:", pick(":600_laser", true)!!.options.first().value)
        assertEquals("rabbit-brb", ChatShortcuts.complete(field(":gif_rabbit_brb:"), false, true)!!.options.first().media!!.slug)
        assertNull(pick(":gif_coffee", media = false))
        assertEquals("image/gif", pick(":gif_coffee")!!.options.first().media!!.type)
        assertEquals("image/png", pick(":sticker_coffee")!!.options.first().media!!.type)
        assertTrue(pick("☕")!!.passive)
        assertEquals(2, pick("☕")!!.options.size)
    }
}
