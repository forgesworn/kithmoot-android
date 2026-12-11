package dev.forgesworn.kithmoot.session

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ChatPollsTest {
    @Test
    fun `room votes are authenticated, hidden from chat and counted once per participant`() {
        val room = Fixtures.room()
        val owner = Fixtures.primary(room, 1, 2)
        val voter = Fixtures.primary(room, 3, 4)
        val question = ChatPoll.Open("Where should we meet?", listOf("Library", "Park", "Cafe"))
        val open = encodeChatEvent(chatPollFallback(question), owner.participant, owner.credential,
            room.roomId, room.roomKey, owner.deviceSecretKey, sentAt = 100, poll = question)
        val root = assertNotNull(decodeChatEvent(open, room.roomId, room.roomKey, now = 200))
        assertEquals(question, root.poll)

        fun vote(index: Int, id: String, millis: Long): ChatMessage {
            val ballot = ChatPoll.Vote(refOf(root), index)
            val event = encodeChatEvent(chatPollFallback(ballot), voter.participant, voter.credential,
                room.roomId, room.roomKey, voter.deviceSecretKey, sentAt = 101, sentAtMs = millis, id = id, poll = ballot)
            val decoded = assertNotNull(decodeChatEvent(event, room.roomId, room.roomKey, now = 200))
            assertEquals(ballot, decoded.poll)
            return decoded
        }

        val previous = vote(0, "older", 101_007)
        val current = vote(2, "newer", 101_010)
        val outOfRange = vote(7, "ignored", 101_020)
        val messages = listOf(current, outOfRange, root, previous)
        assertEquals(listOf(root), resolveConversation(messages).stream.map { it.original })
        val result = chatPollResults(messages, voter.participant).getValue(refOf(root).key)
        assertEquals(listOf(0, 0, 1), result.counts)
        assertEquals(2, result.selection)
        assertEquals("Where should we meet?\nLibrary: 0\nPark: 0\nCafe: 1\nResults from the votes loaded in chat.", result.shareText())
        assertFailsWith<IllegalArgumentException> {
            encodeChatEvent(chatPollFallback(question), owner.participant, owner.credential,
                room.roomId, room.roomKey, owner.deviceSecretKey, sentAt = 100, channel = "Other", poll = question)
        }
    }

    @Test
    fun `yes and no are ordinary options and duplicate options are refused`() {
        val json = Json.parseToJsonElement("""{"kind":"open","question":"  Ready?","options":["Yes","No "]}""")
        assertEquals(ChatPoll.Open("Ready?", listOf("Yes", "No")), parseChatPoll(json))
        val duplicate = Json.parseToJsonElement("""{"kind":"open","question":"Ready?","options":["Yes","Yes "]}""")
        assertNull(parseChatPoll(duplicate))
    }
}
