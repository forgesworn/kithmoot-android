package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.storage.RoomStorage
import dev.forgesworn.kithmoot.support.FakeRelay
import dev.forgesworn.kithmoot.ui.room.RetractMessageWords
import dev.forgesworn.kithmoot.ui.room.canEditMessage
import dev.forgesworn.kithmoot.ui.room.canRetractMessage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class RoomSessionEditRetractTest {

    private class MemoryStore : RoomStorage {
        private var bytes: ByteArray? = null
        override fun read(): ByteArray? = bytes?.copyOf()
        override fun write(value: ByteArray) { bytes = value.copyOf() }
        override fun reset() { bytes = null }
    }

    @Test
    fun `confirmed and durable edits and retractions follow the wire contract and resolve cleanly for recipients`() = runTest {
        val room = Fixtures.room(seed = 23)
        val relay = FakeRelay().apply { replays = true }
        val aliceId = Fixtures.primary(room, 1, 2)
        val bobId = Fixtures.primary(room, 41, 42)
        val outbox = PendingChatOutbox(MemoryStore(), room.roomId, aliceId.participant, aliceId.devicePubkey)
        val alice = session(room, aliceId, relay, chatOutbox = outbox)
        val bob = session(room, bobId, relay, seed = 19)

        alice.join(); bob.join(); advanceTimeBy(2_000); runCurrent()

        // Alice sends a durable message and edits it via durable outbox.
        assertTrue(alice.sendChatDurable("Initial words"))
        runCurrent()
        val original = assertNotNull(alice.chat.value.firstOrNull { it.body == "Initial words" })

        val preparedEdit = assertNotNull(alice.prepareChatForSend("Edited words", replaces = original.id))
        assertFalse(preparedEdit.pending.editable, "Pending edits must not be re-queued as plain new messages")
        assertTrue(alice.sendChatDurable("Edited words", replaces = original.id))
        runCurrent()

        val bobResolvedAfterEdit = resolveConversation(bob.chat.value)
        val bobEntry = assertNotNull(bobResolvedAfterEdit.byKey[refOf(original).key])
        assertTrue(bobEntry.edited)
        assertFalse(bobEntry.retracted)
        assertEquals("Edited words", bobEntry.shown.body)

        // Alice sends a confirmed retraction of her own message.
        assertTrue(alice.sendChatConfirmed(retractionText(), retracts = original.id))
        runCurrent()

        val bobResolvedAfterRetract = resolveConversation(bob.chat.value)
        val retractedEntry = assertNotNull(bobResolvedAfterRetract.byKey[refOf(original).key])
        assertTrue(retractedEntry.retracted)

        // Editing or retracting an already-retracted message is refused.
        assertFailsWith<IllegalArgumentException> {
            alice.prepareChatForSend("Too late", replaces = original.id)
        }
        assertFailsWith<IllegalArgumentException> {
            alice.prepareChatForSend(retractionText(), retracts = original.id)
        }

        // Bob cannot edit or retract Alice's message; Alice cannot edit Bob's message.
        assertTrue(bob.sendChatConfirmed("Bob's line"))
        runCurrent()
        val bobOriginal = assertNotNull(alice.chat.value.firstOrNull { it.body == "Bob's line" })
        assertFailsWith<IllegalArgumentException> {
            alice.prepareChatForSend("Hijack", replaces = bobOriginal.id)
        }
        assertFailsWith<IllegalArgumentException> {
            alice.prepareChatForSend(retractionText(), retracts = bobOriginal.id)
        }

        // Retractions cannot carry attachments or mentions; edits cannot combine with replyTo.
        assertTrue(alice.sendChatConfirmed("Another line"))
        runCurrent()
        val second = assertNotNull(alice.chat.value.firstOrNull { it.body == "Another line" })
        assertFailsWith<IllegalArgumentException> {
            alice.prepareChatForSend(retractionText(), retracts = second.id, mentions = listOf(bobId.participant))
        }
        assertFailsWith<IllegalArgumentException> {
            alice.prepareChatForSend("Bad combo", replaces = second.id, replyTo = bobOriginal)
        }

        // Own open polls cannot be edited, but CAN be retracted (matching Web/Desktop).
        val openPoll = ChatPoll.Open("Ship today?", listOf("Yes", "No"))
        assertTrue(alice.sendChatConfirmed(chatPollFallback(openPoll), poll = openPoll))
        runCurrent()
        val pollMsg = assertNotNull(alice.chat.value.firstOrNull { it.poll is ChatPoll.Open })
        assertFailsWith<IllegalArgumentException> {
            alice.prepareChatForSend("Cannot edit poll", replaces = pollMsg.id)
        }
        assertTrue(alice.sendChatDurable(retractionText(), retracts = pollMsg.id))
        runCurrent()
        assertTrue(resolveConversation(bob.chat.value).byKey.getValue(refOf(pollMsg).key).retracted)
    }

    @Test
    fun `ChatPane eligibility and cooperative retraction wording match Web and Desktop`() {
        val me = "a".repeat(64)
        val other = "b".repeat(64)
        val mine = ChatMessage("m1", me, "d".repeat(64), "Hello", 100)
        val theirs = ChatMessage("m2", other, "e".repeat(64), "Hi", 101)
        val myPoll = ChatMessage("m3", me, "d".repeat(64), "Poll", 102, poll = ChatPoll.Open("Lunch?", listOf("Soup", "Salad")))
        val myInvite = ChatMessage("m4", me, "d".repeat(64), "Invite", 103, invite = ChatInvite(other, "1".repeat(64), "sealed"))

        val resolved = resolveConversation(listOf(mine, theirs, myPoll, myInvite))
        assertTrue(canEditMessage(resolved.byKey[refOf(mine).key], me, canSend = true))
        assertTrue(canRetractMessage(resolved.byKey[refOf(mine).key], me, canSend = true))
        assertFalse(canEditMessage(resolved.byKey[refOf(mine).key], me, canSend = false))
        assertFalse(canEditMessage(resolved.byKey[refOf(mine).key], me, canSend = true, historyOnly = true))
        assertFalse(canEditMessage(resolved.byKey[refOf(theirs).key], me, canSend = true))
        assertFalse(canRetractMessage(resolved.byKey[refOf(theirs).key], me, canSend = true))
        assertFalse(canEditMessage(resolved.byKey[refOf(myPoll).key], me, canSend = true))
        assertTrue(canRetractMessage(resolved.byKey[refOf(myPoll).key], me, canSend = true))
        assertFalse(canEditMessage(resolved.byKey[refOf(myInvite).key], me, canSend = true))
        assertFalse(canRetractMessage(resolved.byKey[refOf(myInvite).key], me, canSend = true))

        // Retracted message cannot be edited or retracted again.
        val retracted = resolveConversation(listOf(mine, ChatMessage("r1", me, "d".repeat(64), retractionText(), 104, retracts = mine.id)))
        assertFalse(canEditMessage(retracted.byKey[refOf(mine).key], me, canSend = true))
        assertFalse(canRetractMessage(retracted.byKey[refOf(mine).key], me, canSend = true))

        assertEquals("Retract this message?", RetractMessageWords.TITLE)
        assertEquals("It will be marked retracted. People who already received it may still have a copy.", RetractMessageWords.BODY)
        assertEquals("Retract message", RetractMessageWords.CONFIRM)
    }
}
