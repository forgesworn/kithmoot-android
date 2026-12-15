package dev.forgesworn.kithmoot.storage

import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.epoch.EpochVault
import dev.forgesworn.kithmoot.epoch.pastEpochsFor
import dev.forgesworn.kithmoot.protocol.LeftEpoch
import dev.forgesworn.kithmoot.protocol.OwnerApprovedRoomEpoch
import dev.forgesworn.kithmoot.protocol.RoomEpoch
import dev.forgesworn.kithmoot.protocol.RoomInvitation
import dev.forgesworn.kithmoot.protocol.RoomInvitationHost
import dev.forgesworn.kithmoot.protocol.decodeInvitationUrl
import dev.forgesworn.kithmoot.protocol.deriveRoom
import dev.forgesworn.kithmoot.protocol.encodeInvitationUrl
import dev.forgesworn.kithmoot.session.PrimaryIdentity
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What a phone keeps of a keeper room that asks first: its desk, its passed epochs and its new link. */
class AskFirstStorageTest {
    private val day = 86_400L
    private val now = 1_800_000_000L
    private val relays = listOf("wss://relay.example")
    private val base = "https://kithmoot.example/j/"
    private val original = ByteArray(32) { 11 }
    private val roomId = deriveRoom(original).roomId
    private val keeperKey = ByteArray(32) { 3 }
    private val keeper = Schnorr.publicKeyHex(keeperKey)
    private val who = PrimaryIdentity.create(roomId, now + 3600, now)
    private val k1 = ByteArray(32) { 21 }
    private val k2 = ByteArray(32) { 22 }
    private val k3 = ByteArray(32) { 23 }
    private fun askingLink(bearer: ByteArray = ByteArray(32) { 7 }, inviter: String = keeper, room: String = roomId) =
        encodeInvitationUrl(base, RoomInvitation(bearer, inviter, ownerApprovedRoom = room), relays, name = "Grove")
    private val granted = OwnerApprovedRoomEpoch(RoomEpoch(3, k3), now - 10 * day, desk = true,
        passed = listOf(LeftEpoch(1, k1, now - 5 * day), LeftEpoch(2, k2, now - day)))

    @Test fun `a keeper grant's desk and passed epochs are kept with the room and read back`() {
        val saved = SavedRoom.create(original, who, askingLink(), relays, "Grove", now, null, keeper, ownerApprovedEpoch = granted)
        val read = assertNotNull(SavedRoom.decode(saved.json).ownerApprovedEpoch)
        assertTrue(read.desk)
        assertEquals(3, read.key.epoch)
        assertEquals(listOf(1, 2), read.passed.map { it.epoch })
        assertEquals(listOf(now - 5 * day, now - day), read.passed.map { it.leftAt })
        assertContentEquals(k2, read.passed[1].secret)
    }

    @Test fun `a grant from before desks is saved exactly as before`() {
        val saved = SavedRoom.create(original, who, askingLink(), relays, "Grove", now, null, keeper,
            ownerApprovedEpoch = OwnerApprovedRoomEpoch(RoomEpoch(1, k1), now))
        assertEquals(setOf("epoch", "key", "rotatedAt"), saved.json.getValue("hostApproved").jsonObject.keys)
        val read = assertNotNull(SavedRoom.decode(saved.json).ownerApprovedEpoch)
        assertFalse(read.desk)
        assertTrue(read.passed.isEmpty())
    }

    @Test fun `the vault takes the grant's passed epochs, so a newcomer reads the room's last month`() {
        val vault = EpochVault(MemoryStorage(), MemoryStorage())
        val stored = vault.initialiseApproved(roomId, keeper, original, granted, now)
        assertEquals(3, stored.currentEpoch)
        assertContentEquals(k1, vault.secretAt(roomId, 1))
        assertEquals(now - 5 * day, vault.leftAt(roomId, 1))
        assertContentEquals(k2, vault.secretAt(roomId, 2))
        assertEquals(now - day, vault.leftAt(roomId, 2))
        val read = pastEpochsFor(original, vault.get(roomId), { vault.secretAt(roomId, it) }, { vault.leftAt(roomId, it) }, now, granted.rotatedAt)
        assertEquals(listOf(2, 1, 0), read.map { it.keys.epoch })
        assertEquals(granted.rotatedAt, read.last().leftAt)
    }

    @Test fun `a keeper's signed new link replaces the shared one and stops this phone answering its own`() {
        val groupLink = encodeInvitationUrl(base, RoomInvitation(ByteArray(32) { 4 }, keeper, persistent = true), relays, name = "Grove")
        val member = SavedRoom.create(original, who, groupLink, relays, "Grove", now, null, keeper)
        // A member's own link, answered from this phone.
        val ownKey = ByteArray(32) { 9 }
        val own = RoomInvitationHost(RoomInvitation(ByteArray(32) { 6 }, Schnorr.publicKeyHex(ownKey), authority = keeper), ownKey)
        val answering = member.withOwnInvitation(own, encodeInvitationUrl(base, own.invitation, relays, name = "Grove"))
        assertNotNull(answering.host(now))

        val bearer = ByteArray(32) { 5 }
        val url = assertNotNull(answering.askFirstLinkUrl(bearer.toHex()))
        val decoded = assertNotNull(decodeInvitationUrl(url))
        assertEquals(roomId, decoded.invitation.ownerApprovedRoom)
        assertEquals(keeper, decoded.invitation.canonicalInviter)
        assertContentEquals(bearer, decoded.invitation.bearer)
        assertEquals(relays, decoded.relays)
        assertEquals("Grove", decoded.name)
        assertTrue(url.startsWith(base))

        val held = OwnerApprovedRoomEpoch(RoomEpoch(1, k1), now - day, desk = true)
        val asking = answering.withAskFirstLink(url, held)
        assertEquals(url, asking.joinUrl)
        assertNull(asking.host(now))
        assertFalse(asking.persistent)
        val kept = assertNotNull(SavedRoom.decode(asking.json).ownerApprovedEpoch)
        assertTrue(kept.desk)
        assertEquals(now - day, kept.rotatedAt)
        // Kept with the room's rotatedAt as the keeper signed it, so a later grant on the link matches.
        assertEquals(asking.ownerApprovedEpoch?.rotatedAt, held.rotatedAt)
        // Said again, or said with a different guess at rotatedAt: nothing moves.
        val again = asking.withAskFirstLink(url, OwnerApprovedRoomEpoch(RoomEpoch(2, k2), now, desk = true))
        assertEquals(now - day, again.ownerApprovedEpoch?.rotatedAt)
        assertEquals(1, again.ownerApprovedEpoch?.key?.epoch)
        // A link the keeper did not sign for this room is refused.
        assertFailsWith<IllegalArgumentException> { member.withAskFirstLink(askingLink(room = "ab".repeat(32)), held) }
        assertFailsWith<IllegalArgumentException> { member.withAskFirstLink(askingLink(inviter = Schnorr.publicKeyHex(ByteArray(32) { 8 })), held) }
        assertFailsWith<IllegalArgumentException> { member.withAskFirstLink(groupLink, held) }
    }

    @Test fun `a room changed to asking is saved, read back from the store and shared, even after its old link was retired`() {
        val groupLink = encodeInvitationUrl(base, RoomInvitation(ByteArray(32) { 4 }, keeper, persistent = true), relays, name = "Grove")
        val storage = MemoryStorage()
        val rooms = RoomRepository(storage)
        // The keeper's retirement of the old link can land before its new link: the room is shared again.
        rooms.save(SavedRoom.create(original, who, groupLink, relays, "Grove", now, null, keeper).invitationRetired())
        val url = assertNotNull(assertNotNull(rooms.get(roomId)).askFirstLinkUrl(ByteArray(32) { 5 }.toHex()))
        assertNotNull(rooms.update(roomId) { it.withAskFirstLink(url, OwnerApprovedRoomEpoch(RoomEpoch(1, k1), now - day, desk = true)) })

        val read = assertNotNull(RoomRepository(storage).get(roomId))
        assertEquals(url, read.joinUrl)
        assertFalse(read.retired)
        assertTrue(assertNotNull(read.ownerApprovedEpoch).desk)
        assertTrue(read.keepsAskFirstLink(url))
        assertEquals(roomId, rooms.findInvitation(url)?.id)
        // Its old link no longer finds it.
        assertNull(rooms.findInvitation(groupLink))
    }

    @Test fun `a phone that made a room changes it to asking first in one write, kept across a restart and never twice`() {
        // The phone's own walk-in group room: it holds the room's authority, the link's inviter key.
        val host = dev.forgesworn.kithmoot.protocol.createRoomInvitation(persistent = true)
        val authority = host.invitation.canonicalInviter
        val groupLink = encodeInvitationUrl(base, host.invitation, relays, name = "Grove")
        val storage = MemoryStorage()
        val rooms = RoomRepository(storage)
        rooms.save(SavedRoom.create(original, who, groupLink, relays, "Grove", now, host, authority))
        val next = RoomInvitationHost(RoomInvitation(ByteArray(32) { 6 }, authority, ownerApprovedRoom = roomId), host.inviterSecretKey)
        val url = encodeInvitationUrl(base, next.invitation, relays, name = "Grove")
        val retirement = dev.forgesworn.kithmoot.protocol.encodeInvitationRetirement(host.invitation, host.inviterSecretKey, now)
        val state = dev.forgesworn.kithmoot.protocol.AskFirstState(on = true, can = true, version = now)
        val signed = dev.forgesworn.kithmoot.protocol.SignedAskFirstState(state,
            dev.forgesworn.kithmoot.protocol.signAskFirstState(roomId, state, host.inviterSecretKey))
        assertNotNull(rooms.update(roomId) { it.askingFirst(next, url, retirement, OwnerApprovedRoomEpoch(RoomEpoch(1, k1), now - 60), signed) })

        val read = assertNotNull(RoomRepository(storage).get(roomId))
        assertEquals(url, read.joinUrl)
        assertEquals(roomId, assertNotNull(read.invitation).invitation.ownerApprovedRoom)
        // The same inviter key answers the new link, and the room's desk is this phone.
        assertContentEquals(host.inviterSecretKey, assertNotNull(read.host(now)).inviterSecretKey)
        val held = assertNotNull(read.ownerApprovedEpoch)
        assertEquals(1, held.key.epoch)
        assertEquals(now - 60, held.rotatedAt)
        assertTrue(held.desk)
        assertTrue(read.keeperAsks)
        assertEquals(retirement.id, read.askFirstRetirement?.id)
        assertEquals(signed.sig, read.askFirstState?.sig)
        assertNull(read.askFirstAnnounced)
        assertEquals(now + 5, read.askFirstAnnouncedAt(now + 5).askFirstAnnounced)
        // A second tap after a kill finds the room changed, and cannot change it again.
        assertFailsWith<IllegalArgumentException> { read.askingFirst(next, url, retirement, OwnerApprovedRoomEpoch(RoomEpoch(1, k1), now - 60), signed) }
        // Only a newer signed state replaces the one held.
        val off = dev.forgesworn.kithmoot.protocol.AskFirstState(on = false, can = true, version = now + 1)
        val turned = read.withAskFirstState(dev.forgesworn.kithmoot.protocol.SignedAskFirstState(off,
            dev.forgesworn.kithmoot.protocol.signAskFirstState(roomId, off, host.inviterSecretKey)))
        assertFalse(assertNotNull(turned.askFirstState).state.on)
        assertTrue(assertNotNull(turned.withAskFirstState(signed).askFirstState).state.version == now + 1)
        // The old link no longer finds it.
        assertNull(rooms.findInvitation(groupLink))
    }

    @Test fun `a room that changed to asking keeps its drafts and its bookmark's secret, as a group does`() {
        val groupLink = encodeInvitationUrl(base, RoomInvitation(ByteArray(32) { 4 }, keeper, persistent = true), relays, name = "Grove")
        val group = SavedRoom.create(original, who, groupLink, relays, "Grove", now, null, keeper)
        assertTrue(group.longLived)
        assertEquals(original.toHex(), group.bookmarkAdmission())
        val asking = group.withAskFirstLink(assertNotNull(group.askFirstLinkUrl(ByteArray(32) { 5 }.toHex())),
            OwnerApprovedRoomEpoch(RoomEpoch(1, k1), now - day, desk = true))
        assertFalse(asking.persistent)
        assertTrue(asking.longLived)
        assertEquals(original.toHex(), asking.bookmarkAdmission())
        // A newcomer let in on the keeper's link holds a desk grant: long-lived too.
        val newcomer = SavedRoom.create(original, who, askingLink(), relays, "Grove", now, null, keeper, ownerApprovedEpoch = granted)
        assertTrue(newcomer.longLived)
        assertEquals(original.toHex(), newcomer.bookmarkAdmission())
        // A room whose host approves each device without a keeper's desk, and a plain link's room, are not.
        val hosted = SavedRoom.create(original, who, askingLink(), relays, "Grove", now, null, keeper,
            ownerApprovedEpoch = OwnerApprovedRoomEpoch(RoomEpoch(1, k1), now - day))
        assertFalse(hosted.longLived)
        assertNull(hosted.bookmarkAdmission())
        val meeting = SavedRoom.create(original, who, encodeInvitationUrl(base, RoomInvitation(ByteArray(32) { 4 }, keeper), relays, name = "Grove"),
            relays, "Grove", now, null, keeper)
        assertFalse(meeting.longLived)
        assertNull(meeting.bookmarkAdmission())
    }

    @Test fun `the keeper's own link, already kept, is kept as the keeper wrote it`() {
        val written = askingLink()
        val before = SavedRoom.create(original, who, written, relays, "Grove", now, null, keeper,
            ownerApprovedEpoch = OwnerApprovedRoomEpoch(RoomEpoch(1, k1), now - day))
        assertFalse(before.keepsAskFirstLink(written))
        val reencoded = assertNotNull(before.askFirstLinkUrl(ByteArray(32) { 7 }.toHex()))
        val after = before.withAskFirstLink(reencoded, OwnerApprovedRoomEpoch(RoomEpoch(1, k1), now))
        assertEquals(written, after.joinUrl)
        assertTrue(after.keepsAskFirstLink(reencoded))
        assertTrue(after.keepsAskFirstLink(written))
        kotlin.test.assertSame(after, after.withAskFirstLink(reencoded, OwnerApprovedRoomEpoch(RoomEpoch(1, k1), now)))
    }

    @Test fun `a room that already asks keeps its granted rotation and gains the desk`() {
        val before = SavedRoom.create(original, who, askingLink(), relays, "Grove", now, null, keeper,
            ownerApprovedEpoch = OwnerApprovedRoomEpoch(RoomEpoch(1, k1), now - day))
        val url = assertNotNull(before.askFirstLinkUrl("c4".repeat(32)))
        val after = before.withAskFirstLink(url, OwnerApprovedRoomEpoch(RoomEpoch(2, k2), now, desk = true))
        val kept = assertNotNull(after.ownerApprovedEpoch)
        assertEquals(1, kept.key.epoch)
        assertEquals(now - day, kept.rotatedAt)
        assertTrue(kept.desk)
    }
}
