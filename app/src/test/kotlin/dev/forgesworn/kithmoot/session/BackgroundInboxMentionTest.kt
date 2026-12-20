package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.storage.RoomStorage
import kotlin.test.*

/** The inbox's mention mark, which only Chats' Mentions filter reads. Local storage; nothing on the wire. */
class BackgroundInboxMentionTest {
    private class Store(var bytes: ByteArray? = null) : RoomStorage {
        override fun read() = bytes?.copyOf()
        override fun write(value: ByteArray) { bytes = value.copyOf() }
        override fun reset() { bytes = null }
    }
    private val room = "1".repeat(64)
    private val me = "a".repeat(64)
    private val device = "d".repeat(64)
    private val other = "b".repeat(64)

    @Test fun `a message naming this person is kept as a mention, others are not, across a reread`() {
        val store = Store()
        val inbox = BackgroundInbox(store, room, me, device)
        assertTrue(inbox.record("e1", 100, ChatMessage("m1", other, "c".repeat(64), "for you", 100, mentions = listOf(me))))
        assertTrue(inbox.record("e2", 101, ChatMessage("m2", other, "c".repeat(64), "for nobody", 101)))
        val unread = BackgroundInbox(store, room, me, device).state().unread
        assertEquals(listOf(true, false), unread.map { it.mentioned })
    }

    @Test fun `a record written before the mark reads as no mention`() {
        val old = """{"v":1,"room":"$room","participant":"$me","device":"$device","cursor":5,"readThrough":0,""" +
            """"latestMessageAt":5,"seen":["e1"],"unread":[{"id":"m1","participant":"$other","sentAt":5}]}"""
        val unread = BackgroundInbox(Store(old.toByteArray()), room, me, device).state().unread
        assertEquals(listOf(BackgroundInbox.Unread("m1", other, 5, mentioned = false)), unread)
    }

    @Test fun `remote read position preserves same-second message identity and agrees between unread and mentions`() {
        val store = Store()
        val inbox = BackgroundInbox(store, room, me, device)
        val firstId = "11111111111111111111111111111111"
        val secondId = "22222222222222222222222222222222"
        val thirdId = "33333333333333333333333333333333"
        assertTrue(inbox.record("e1", 500, ChatMessage(firstId, other, "c".repeat(64), "plain", 500)))
        assertTrue(inbox.record("e2", 500, ChatMessage(secondId, other, "c".repeat(64), "@me look", 500, mentions = listOf(me))))

        // Another device read up to firstId in the same second: secondId stays unread AND mentioned.
        assertTrue(inbox.applyRemoteRead(ReadPosition(500, firstId)))
        val afterFirst = BackgroundInbox(store, room, me, device).state()
        assertEquals(ReadPosition(500, firstId), afterFirst.readPosition)
        assertEquals(listOf(secondId), afterFirst.unread.map { it.id })
        assertTrue(afterFirst.unread.single().mentioned)

        // A late arrival of an older same-second id is already covered; a higher same-second id still counts.
        assertFalse(inbox.record("e0", 500, ChatMessage("00000000000000000000000000000000", other, "c".repeat(64), "already read", 500)))
        assertTrue(inbox.record("e3", 500, ChatMessage(thirdId, other, "c".repeat(64), "later in same second", 500)))
        assertEquals(listOf(secondId, thirdId), inbox.state().unread.map { it.id })

        // Advancing remote read past secondId clears the mention while leaving thirdId unread.
        assertTrue(inbox.applyRemoteRead(ReadPosition(500, secondId)))
        assertEquals(listOf(thirdId), inbox.state().unread.map { it.id })
        assertFalse(inbox.state().unread.any { it.mentioned })

        // Local markRead records the exact (sentAt, id) boundary of the newest shown message.
        val pos = inbox.markRead(505, listOf(ChatMessage(thirdId, other, "c".repeat(64), "later in same second", 500)))
        assertEquals(ReadPosition(500, thirdId), pos)
        assertTrue(inbox.state().unread.isEmpty())

        // A slow-clocked sender arriving after local markRead (within clock allowance) still counts,
        // even when our own published read position echoes back to applyRemoteRead.
        val slowStore = Store()
        val slowInbox = BackgroundInbox(slowStore, room, me, device)
        val localPos = slowInbox.markRead(2_000, listOf(ChatMessage("shown", other, "c".repeat(64), "seen", 1_960)))
        assertEquals(ReadPosition(1_960, "shown"), localPos)
        assertTrue(slowInbox.record("e-slow", 1_951, ChatMessage("slow", other, "c".repeat(64), "behind clock", 1_951)))
        assertFalse(slowInbox.applyRemoteRead(localPos!!))
        assertEquals(listOf("slow"), slowInbox.state().unread.map { it.id })
    }
}
