package dev.forgesworn.kithmoot.ui.room

import dev.forgesworn.kithmoot.account.shortNpub
import dev.forgesworn.kithmoot.ui.RoomState
import kotlin.test.Test
import kotlin.test.assertEquals

class RoomInfoTest {
    private val me = "aa".repeat(32)
    private val rowan = "bb".repeat(32)
    private val tally = "cc".repeat(32)
    private fun tile(id: String, name: String? = null) = ParticipantTile(id, id == me, 1, emptyList(), null, false, name = name)

    @Test fun `the who line says who is here and who may join, as the web does`() {
        val room = RoomState(selfParticipant = me, tiles = listOf(tile(me), tile(rowan), tile(tally)), agentParticipants = setOf(tally))
        assertEquals("2 people, 1 agent · Anyone with the link can join", roomInfoWho(room))
        assertEquals("1 person · Anyone with the link can join", roomInfoWho(room.copy(tiles = listOf(tile(me)), agentParticipants = emptySet())))
        assertEquals("Anyone with the link can join", roomInfoWho(room.copy(tiles = emptyList())))
        assertEquals("Private chat · Only members can join", roomInfoWho(room.copy(privateConversation = true)))
        assertEquals("Quiet chat · Only members can join", roomInfoWho(room.copy(privateConversation = true, quiet = true)))
        // A room on a node lets nobody in on the link alone.
        assertEquals("2 people, 1 agent · People ask to join",
            roomInfoWho(room.copy(nodeHosted = dev.forgesworn.kithmoot.node.NodeHostedRoomView("node.example", keeper = true))))
    }

    @Test fun `the end line joins when it ends and whether it self-destructs`() {
        val line = { _: Long -> "Ends in 3 days" }
        assertEquals("", roomInfoEnds(null, false, line))
        assertEquals("Ends in 3 days", roomInfoEnds(10, false, line))
        assertEquals("Ends in 3 days · Self-destructs", roomInfoEnds(10, true, line))
        assertEquals("Self-destructs if it is ended for everyone", roomInfoEnds(null, true, line))
    }

    @Test fun `the privacy row says how messages travel`() {
        assertEquals("Encrypted · public relays", roomInfoRoute(RoomState()))
        assertEquals("Encrypted · onion relays", roomInfoRoute(RoomState(anonymous = true)))
    }

    @Test fun `room privacy counts admission, quiet activity and shared storage`() {
        val linkRoom = RoomState()
        assertEquals(listOf(0, 0, 30, 0, 0, 0, 0, 0, 0), roomPrivacyChecks(linkRoom).map { it.points })
        assertEquals(listOf(15, 0, 30, 0, 0, 0, 0, 0, 0), roomPrivacyChecks(linkRoom.copy(ownerApprovedAccess = true)).map { it.points })
        val room = linkRoom.copy(membersOnly = true, quiet = true, roomFilesLine = "The room has its own storage.")
        assertEquals(listOf(15, 9, 30, 0, 0, 4, 0, 0, 0), roomPrivacyChecks(room).map { it.points })
    }

    @Test fun `onion transport gets IP protection credit and has no file or call traffic`() {
        val room = RoomState(anonymous = true, roomRelayUrls = listOf("ws://${"a".repeat(56)}.onion/events"))
        assertEquals(listOf(0, 0, 30, 0, 3, 9, 6, 3, 3), roomPrivacyChecks(room).map { it.points })
    }

    @Test fun `members are named as their tiles name them, and you as yourself`() {
        val room = RoomState(selfParticipant = me)
        assertEquals("Ada (you)", memberName(room, tile(me, "Ada")))
        assertEquals("You", memberName(room, tile(me)))
        assertEquals("Rowan", memberName(room, tile(rowan, "Rowan")))
        // Somebody with no name is Somebody, never a key (design-calm-shell C7).
        assertEquals("Somebody", memberName(room, tile(tally)))
        // Two Rowans: each shows the short key to tell them apart.
        val twins = room.copy(tiles = listOf(tile(me, "Ada"), tile(rowan, "Rowan"), tile(tally, "rowan")))
        assertEquals("Rowan (${shortNpub(rowan)})", memberName(twins, tile(rowan, "Rowan")))
        assertEquals("Ada (you)", memberName(twins, tile(me, "Ada")))
    }
}
