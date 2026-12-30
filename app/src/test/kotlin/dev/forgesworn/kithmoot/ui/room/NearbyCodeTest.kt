package dev.forgesworn.kithmoot.ui.room

import dev.forgesworn.kithmoot.epoch.NativeHostingBinding
import dev.forgesworn.kithmoot.epoch.NativeHostingLifecycle
import dev.forgesworn.kithmoot.epoch.NativeHostingState
import dev.forgesworn.kithmoot.epoch.NativeHostingStatus
import dev.forgesworn.kithmoot.protocol.createRoomInvitation
import dev.forgesworn.kithmoot.protocol.decodeInvitationUrl
import dev.forgesworn.kithmoot.protocol.decodeLivePersistentDescriptor
import dev.forgesworn.kithmoot.protocol.encodeInvitationUrl
import dev.forgesworn.kithmoot.relay.RoomBlePhase
import dev.forgesworn.kithmoot.relay.RoomBleState
import dev.forgesworn.kithmoot.relay.RoomRoute
import dev.forgesworn.kithmoot.ui.RoomState
import kotlin.test.*

/**
 * The only "Send nearby code" button was on the call screen, which a nearby
 * room never shows, so nobody could join a Bluetooth-only room.
 */
class NearbyCodeTest {
    private val id = "ab".repeat(32)
    private fun keeper(route: RoomRoute) = NativeHostingState(
        NativeHostingBinding(id, "2".repeat(64), "3".repeat(64), "4".repeat(64), route, emptyList(), "5".repeat(64)),
        NativeHostingStatus.READY, NativeHostingLifecycle.ACTIVE, 0, 1, 1)
    private fun link(persistent: Boolean = true) =
        encodeInvitationUrl("https://fixture.invalid/j/", createRoomInvitation(persistent).invitation, emptyList())
    private fun room(route: RoomRoute, url: String = link()) =
        RoomState(roomId = id, joinUrl = url, route = route, nativeHosting = keeper(route))

    @Test fun `the phone that keeps a nearby room hands out a code that its own link accepts`() {
        for (route in listOf(RoomRoute.NEARBY, RoomRoute.MIXED)) {
            val room = room(route)
            val code = assertNotNull(nearbyCodeFor(room))
            val invitation = decodeInvitationUrl(room.joinUrl)!!.invitation
            assertEquals(id, assertNotNull(decodeLivePersistentDescriptor(code, invitation)).roomId)
            // A replaced link has its own code; the old one no longer fits.
            val replaced = room.copy(joinUrl = link())
            assertNotEquals(code, nearbyCodeFor(replaced))
            assertNull(decodeLivePersistentDescriptor(code, decodeInvitationUrl(replaced.joinUrl)!!.invitation))
        }
    }

    @Test fun `no code where nobody would answer it`() {
        assertNull(nearbyCodeFor(room(RoomRoute.INTERNET)))
        assertNull(nearbyCodeFor(room(RoomRoute.NEARBY).copy(nativeHosting = null)))
        assertNull(nearbyCodeFor(room(RoomRoute.NEARBY, link(persistent = false))))
        // Retiring the link empties it while the room is still on screen.
        assertNull(nearbyCodeFor(room(RoomRoute.NEARBY, "")))
        assertNull(nearbyCodeFor(room(RoomRoute.NEARBY, "https://fixture.invalid/j/#not-a-link")))
        val room = room(RoomRoute.NEARBY)
        assertNull(nearbyCodeFor(room.copy(nativeHosting = room.nativeHosting!!.copy(lifecycle = NativeHostingLifecycle.RETIRED))))
    }

    @Test fun `a Bluetooth room never says the link is enough, and a kept room says you let people in`() {
        val nearby = room(RoomRoute.NEARBY)
        assertEquals(INVITE_NOTE_NEARBY_ONLY, inviteSheetNote(nearby))
        assertTrue("nearby code" in emptyRoomNote(nearby) && "you let them in" in emptyRoomNote(nearby))
        val mixed = room(RoomRoute.MIXED).copy(inviteNote = INVITE_NOTE_WALK_IN)
        assertEquals(INVITE_NOTE_KEEPER, inviteSheetNote(mixed))
        assertEquals("People with the link ask to join, and you let them in. To join over Bluetooth, they need the nearby code too.",
            emptyRoomNote(mixed))
        assertEquals("People with the link ask to join, and you let them in.", emptyRoomNote(room(RoomRoute.INTERNET)))
        for (room in listOf(nearby, mixed)) assertTrue("People ask to join" in roomInfoWho(room))
        val other = RoomState(inviteNote = INVITE_NOTE_WALK_IN)
        assertEquals(INVITE_NOTE_WALK_IN, inviteSheetNote(other))
        assertEquals("Anyone with the link can join.", emptyRoomNote(other))
    }

    @Test fun `somebody who joined a Bluetooth room is not told the link is enough`() {
        val member = room(RoomRoute.NEARBY).copy(nativeHosting = null, inviteNote = INVITE_NOTE_WALK_IN)
        assertTrue(member.canShareInvitation)
        assertNull(nearbyCodeFor(member))
        assertEquals(INVITE_NOTE_NEARBY_MEMBER, inviteSheetNote(member))
        assertEquals(INVITE_NOTE_NEARBY_MEMBER, emptyRoomNote(member))
        assertEquals("Joining over Bluetooth needs a nearby code", roomInfoWho(member))
        // With the Internet as well, the link still works by itself.
        assertEquals(INVITE_NOTE_WALK_IN, inviteSheetNote(member.copy(route = RoomRoute.MIXED)))
    }

    @Test fun `a retired link or an ended room lets nobody new in`() {
        val room = room(RoomRoute.MIXED)
        for (over in listOf(NativeHostingLifecycle.RETIRED, NativeHostingLifecycle.CLOSED))
            assertEquals("Only members can join", roomInfoWho(room.copy(nativeHosting = room.nativeHosting!!.copy(lifecycle = over))))
    }

    @Test fun `connections are not counted as people`() {
        fun line(route: RoomRoute, links: Int) =
            nearbyLine(room(route).copy(nearby = RoomBleState(RoomBlePhase.READY, writablePeers = links), relaysUp = 3))
        assertEquals("Connected nearby · delivery unconfirmed", line(RoomRoute.NEARBY, 1))
        assertEquals(line(RoomRoute.NEARBY, 1), line(RoomRoute.NEARBY, 3))
        assertEquals("Connected nearby · delivery unconfirmed · 3 relays up", line(RoomRoute.MIXED, 3))
        assertEquals("Looking for nearby room members", line(RoomRoute.NEARBY, 0))
    }

    @Test fun `an old error is not shown once a phone is connected again`() {
        fun line(links: Int) = nearbyLine(room(RoomRoute.NEARBY).copy(
            nearby = RoomBleState(RoomBlePhase.READY, writablePeers = links, error = "BLE characteristic write failed (133)")))
        assertEquals("Connected nearby · delivery unconfirmed", line(1))
        assertEquals("Bluetooth unavailable: BLE characteristic write failed (133)", line(0))
    }
}
