package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.storage.RoomStorage
import dev.forgesworn.kithmoot.support.FakeRelay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Deleting a room's files must leave the ones a message on this phone has yet to send. */
@OptIn(ExperimentalCoroutinesApi::class)
class WaitingFilesTest {
    private class Store : RoomStorage {
        var value: ByteArray? = null
        override fun read() = value?.clone()
        override fun write(value: ByteArray) { this.value = value.clone() }
        override fun reset() { value = null }
    }
    private fun file(hash: String) = ChatAttachment("https://files.example/$hash", hash, "cd".repeat(32), "plan.pdf", "application/pdf", 100L)

    @Test fun `names the files of messages no relay has taken, also after a restart and once the room is left`() = runTest {
        val room = Fixtures.room(); val owner = Fixtures.primary(room, 1, 2)
        val relay = FakeRelay(); val store = Store()
        fun open() = RoomSession(room, owner, relay.transport(), backgroundScope, timing = Fixtures.QUIET, now = { 1_000L },
            chatOutbox = PendingChatOutbox(store, room.roomId, owner.participant, owner.devicePubkey, io = EmptyCoroutineContext))
        val sent = "aa".repeat(32); val waits = "bb".repeat(32)
        val live = open(); live.join(); advanceTimeBy(1_000); runCurrent()
        assertTrue(live.sendChatDurable("Sent", attachments = listOf(file(sent))))
        assertEquals(emptySet(), live.waitingFiles())
        relay.confirmsPublications = false
        assertFalse(live.sendChatDurable("Waits", attachments = listOf(file(waits))))
        assertTrue(live.chat.value.none { message -> message.attachments.any { it.sha256 == waits } }, "the chat does not name it yet")
        assertEquals(setOf(waits), live.waitingFiles())
        live.leave()
        assertEquals(setOf(waits), live.waitingFiles(), "read after the room has closed, as leaving does")

        val again = open(); again.join(); advanceTimeBy(1_000); runCurrent()
        assertEquals(setOf(waits), again.waitingFiles(), "kept across a restart")
        relay.confirmsPublications = true
        assertTrue(again.retryPendingChat())
        assertEquals(emptySet(), again.waitingFiles(), "once it has gone, its file is like any other")
    }

    @Test fun `a message that can no longer go needs no file`() = runTest {
        val room = Fixtures.room(); val owner = Fixtures.primary(room, 1, 2); val relay = FakeRelay()
        val outbox = PendingChatOutbox(Store(), room.roomId, owner.participant, owner.devicePubkey, io = EmptyCoroutineContext)
        val live = RoomSession(room, owner, relay.transport(), backgroundScope, timing = Fixtures.QUIET, now = { 1_000L }, chatOutbox = outbox)
        live.join(); advanceTimeBy(1_000); runCurrent()
        relay.confirmsPublications = false
        assertFalse(live.sendChatDurable("Old key", attachments = listOf(file("bb".repeat(32)))))
        assertEquals(setOf("bb".repeat(32)), live.waitingFiles())
        assertTrue(outbox.setState(outbox.items().single().event.id, PendingChatState.MOVED, force = true))
        assertEquals(emptySet(), live.waitingFiles())
    }
}
