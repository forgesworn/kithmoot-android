package dev.forgesworn.kithmoot.ui.room

import dev.forgesworn.kithmoot.account.shortNpub
import dev.forgesworn.kithmoot.ui.RoomState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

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

    @Test fun `the owner removes people by the names that the room shows`() {
        val away = "dd".repeat(32)
        val members = listOf(rowan, tally, away).map { it to shortNpub(it) }
        val room = RoomState(selfParticipant = me, tiles = listOf(tile(me, "Me"), tile(rowan, "Rowan"), tile(tally)))
        assertEquals(listOf("Rowan", shortNpub(tally), shortNpub(away)), removable(room, members).map { it.second })
        assertEquals(members.map { it.first }, removable(room, members).map { it.first })
        // Somebody who is not here now can have the same name as somebody who is.
        val alike = room.copy(profiles = mapOf(away to PublicProfile("rowan ", null, 1, "")))
        assertEquals(listOf("Rowan (${shortNpub(rowan)})", shortNpub(tally), "rowan  (${shortNpub(away)})"), removable(alike, members).map { it.second })
        val copied = room.copy(tiles = listOf(tile(me, "Me"), tile(rowan, "me")))
        assertEquals("me (${shortNpub(rowan)})", removable(copied, members).first().second)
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

    @Test fun `a keeper room says who can join by its keeper's signed word, and the dial gets its switch`() {
        val keeper = "dd".repeat(32)
        val off = dev.forgesworn.kithmoot.protocol.AskFirstState(on = false, can = true, version = 9)
        val room = RoomState(roomId = "aa".repeat(32), name = "Grove", roomKeeper = keeper, ownerApprovedAccess = true,
            askFirst = dev.forgesworn.kithmoot.ui.settings.KeeperAskFirst(off, admin = true))
        // Its link knocks, but its keeper lets people straight in.
        assertEquals("Anyone with the link can join", roomInfoWho(room))
        assertEquals(0, roomPrivacyChecks(room, roomPrivacyRoutes(room, dev.forgesworn.kithmoot.ui.settings.CallPrivacy(), null, false))
            .single { it.label == "Who can join" }.points)
        val asking = room.copy(askFirst = room.askFirst!!.copy(state = off.copy(on = true)))
        assertEquals("People ask to join", roomInfoWho(asking))
        assertEquals(asking.askFirst, roomPrivacyPowers(asking, false).askFirst)
        // Outside a keeper room there is no keeper switch.
        assertNull(roomPrivacyPowers(asking.copy(roomKeeper = null), false).askFirst)
        val knock = dev.forgesworn.kithmoot.protocol.KeeperKnock("knock-1", null, null, false, 1)
        assertEquals("Somebody wants to join", knockCardText(knock))
        assertEquals("Rowan wants to join", knockCardText(knock.copy(name = "Rowan")))
    }

    @Test fun `the privacy dial knows a keeper room for every member, and who answers a phone's link`() {
        val keeper = "dd".repeat(32)
        val plain = RoomState(selfParticipant = me)
        assertEquals(dev.forgesworn.kithmoot.ui.settings.RoomDoor.THIS_DEVICE, roomPrivacyPowers(plain, false).door)
        val kept = roomPrivacyPowers(plain.copy(roomKeeper = keeper, canRotateInvitation = true), false)
        assertEquals(dev.forgesworn.kithmoot.ui.settings.RoomDoor.KEEPER, kept.door)
        assertEquals(true, kept.keeper)
        assertEquals(dev.forgesworn.kithmoot.ui.settings.RoomDoor.WALK_IN, roomPrivacyPowers(plain.copy(linkDoor = dev.forgesworn.kithmoot.ui.settings.RoomDoor.WALK_IN), false).door)
        val maker = roomPrivacyPowers(plain.copy(canMoveRoomToNode = true), false)
        assertEquals(true, maker.maker && maker.move)
        val unpaired = roomPrivacyPowers(plain.copy(roomMaker = true), false)
        assertEquals(true, unpaired.maker && !unpaired.move)
        // A member who made their own link is not the room's maker.
        assertEquals(false, roomPrivacyPowers(plain.copy(canRotateInvitation = true), false).maker)
        assertEquals(false, roomPrivacyPowers(plain.copy(canMoveRoomToNode = true, movingRoomToNode = true), false).move)
        // The dial's Settings fixes open the page that holds them, and nothing else goes to Settings.
        assertEquals(dev.forgesworn.kithmoot.ui.settings.SettingsPage.NODE, privacySettingsPage(dev.forgesworn.kithmoot.ui.settings.PrivacyAction.PairNode))
        assertEquals(dev.forgesworn.kithmoot.ui.settings.SettingsPage.CALLS, privacySettingsPage(dev.forgesworn.kithmoot.ui.settings.PrivacyAction.CallRelays))
        assertEquals(dev.forgesworn.kithmoot.ui.settings.SettingsPage.CALLS, privacySettingsPage(dev.forgesworn.kithmoot.ui.settings.PrivacyAction.Calls))
        assertEquals(null, privacySettingsPage(dev.forgesworn.kithmoot.ui.settings.PrivacyAction.MoveRoom))
        assertEquals(null, privacySettingsPage(dev.forgesworn.kithmoot.ui.settings.PrivacyAction.Files))
        val unavailable = dev.forgesworn.kithmoot.storage.AdmissionStatus.Unavailable("delegation expired")
        assertEquals(dev.forgesworn.kithmoot.ui.settings.RoomDoor.OTHERS, linkDoor(false, false, unavailable))
        assertEquals(dev.forgesworn.kithmoot.ui.settings.RoomDoor.WALK_IN, linkDoor(false, true, unavailable))
        assertEquals(dev.forgesworn.kithmoot.ui.settings.RoomDoor.LEGACY, linkDoor(true, false, dev.forgesworn.kithmoot.storage.AdmissionStatus.Own))
        assertEquals(dev.forgesworn.kithmoot.ui.settings.RoomDoor.THIS_DEVICE, linkDoor(false, false, dev.forgesworn.kithmoot.storage.AdmissionStatus.Own))
    }

    @Test fun `the first turn waits for a recording to stop, and the maker's confirm says who can let people in`() {
        val room = dev.forgesworn.kithmoot.ui.RoomState(roomId = "3a".repeat(32))
        kotlin.test.assertNull(askFirstRecordingBlock(room))
        assertEquals(ASK_FIRST_RECORDING, askFirstRecordingBlock(room.copy(recording = dev.forgesworn.kithmoot.protocol.RecordingView.On("r", 1))))
        assertEquals(ASK_FIRST_RECORDING, askFirstRecordingBlock(room.copy(nativeRecording = true)))
        assertEquals(ASK_FIRST_RECORDING, askFirstRecordingBlock(room.copy(recording = dev.forgesworn.kithmoot.protocol.RecordingView.Unconfirmed("r", 1, 2))))
        assertEquals(ASK_FIRST_RECORDING, askFirstRecordingBlock(room.copy(recordingWarnings = listOf(
            dev.forgesworn.kithmoot.session.RecordingWarning(dev.forgesworn.kithmoot.protocol.RecordingView.On("r", 1), null, call = "c")))))
        // Once the link knocks, turning the switch changes no key, so a recording is no reason to wait.
        kotlin.test.assertNull(askFirstRecordingBlock(room.copy(nativeRecording = true,
            browserAskFirst = dev.forgesworn.kithmoot.ui.settings.BrowserAskFirst(maker = true, knocks = true, on = false))))
        assertEquals("Only you can let people in, from this device and any of yours that had the room open when it changed. " +
            "Nobody new can join while none of them has it open. $ASK_FIRST_CONFIRM_TEXT", ASK_FIRST_MAKER_CONFIRM_TEXT)
    }
}
