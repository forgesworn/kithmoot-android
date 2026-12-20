package dev.forgesworn.kithmoot.storage

import dev.forgesworn.kithmoot.session.*
import kotlin.test.*

class ConversationHistoryTest {
    private class Disk : RoomStorage {
        private var data: ByteArray? = null
        override fun read() = data?.clone()
        override fun write(value: ByteArray) { data = value.clone() }
        override fun reset() { data = null }
    }
    private val participant = "a".repeat(64)
    private fun message(id: String, time: Long) = ChatMessage(id, participant, "b".repeat(64), "Text $id", time)

    @Test fun oldReplyFileMarkerAndVerifiedSyncSurviveReopenAndDuplicateDelivery() {
        val disk = Disk()
        val history = ConversationHistory(disk, "chat-room-a")
        val old = message("old", 1)
        val reply = message("reply", 2).copy(reply = refOf(old), attachments = listOf(
            ChatAttachment("https://files.example/report", "d".repeat(64), "e".repeat(64), name = "Minutes.pdf")))
        history.merge(1, listOf(old, reply), 2, checkedAt = 2) { true }
        history.mark(1, refOf(reply))
        val restored = ConversationHistory(disk, "chat-room-a")
        val after = restored.merge(1, listOf(reply, message("new", 90L * 86400)), 90L * 86400) { true }!!
        assertEquals(listOf("old", "reply", "new"), after.messages.map { it.id })
        assertEquals("Minutes.pdf", after.messages[1].attachments.single().name)
        assertEquals(refOf(old), after.messages[1].reply)
        assertEquals(refOf(reply), after.read)
        assertEquals(2L, after.checkedAt)
        assertEquals(90L * 86400, after.updatedAt)
    }

    @Test fun changedEpochIdentityAndForgottenSessionCannotReadOrRecreateTheArchive() {
        val disk = Disk()
        val old = ConversationHistory(disk, "test-scope")
        old.merge(0, listOf(message("old", 1)), 1) { true }
        assertFails { ConversationHistory(disk, "other-account").load(0) }
        assertTrue(old.load(1).messages.isEmpty())
        assertNull(old.merge(0, listOf(message("new", 2)), 2) { false })
        ConversationHistory(disk, "test-scope").forget()
        assertNull(old.merge(0, listOf(message("late", 3)), 3) { true })
        assertTrue(ConversationHistory(disk, "test-scope").load(0).messages.isEmpty())
    }

    @Test fun aRetractionStillHidesItsOriginalAfterItLeavesTheLiveWindow() {
        val store = ConversationHistory(Disk(), "retraction")
        val original = message("original", 1)
        store.merge(0, listOf(original), 1) { true }
        val newer = (2..510).map { message("id-$it", it.toLong()) }
        store.merge(0, newer, 510) { true }
        val state = store.merge(0, listOf(message("deleted", 511).copy(retracts = original.id)), 511) { true }!!
        assertTrue(resolveConversation(state.messages).byKey.getValue(refOf(original).key).retracted)
    }

    @Test fun explicitMentionsEmptyMentionsAndLegacyAbsentMentionsSurviveRestart() {
        val disk = Disk()
        val other = "c".repeat(64)
        val explicit = message("explicit", 10).copy(body = "Hello there", mentions = listOf(other, EVERYONE))
        val explicitNone = message("explicit-none", 11).copy(body = "Ada is mentioned only in text", mentions = emptyList())
        val legacyAbsent = message("legacy-absent", 12).copy(body = "Ada legacy mention", mentions = null)
        ConversationHistory(disk, "mentions-room").merge(0, listOf(explicit, explicitNone, legacyAbsent), 12) { true }

        val restored = ConversationHistory(disk, "mentions-room").load(0).messages
        assertEquals(listOf(other, EVERYONE), restored.first { it.id == "explicit" }.mentions)
        assertEquals(emptyList(), restored.first { it.id == "explicit-none" }.mentions)
        assertNull(restored.first { it.id == "legacy-absent" }.mentions)

        // Explicit empty mentions must stay empty rather than triggering legacy text-name fallback.
        val ada = Named("d".repeat(64), "Ada")
        assertFalse(mentionedBy(restored.first { it.id == "explicit-none" }, ada.participant, listOf(ada)))
        assertTrue(mentionedBy(restored.first { it.id == "legacy-absent" }, ada.participant, listOf(ada)))
    }
}
