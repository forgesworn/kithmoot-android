package dev.forgesworn.kithmoot.storage

import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.protocol.*
import dev.forgesworn.kithmoot.session.PrimaryIdentity
import dev.forgesworn.kithmoot.session.SecondaryIdentity
import dev.forgesworn.kithmoot.session.enrolNow
import kotlinx.serialization.json.*
import java.io.IOException
import java.util.concurrent.Executors
import javax.crypto.KeyGenerator
import kotlin.test.*

class RoomRecoveryTest {
    private val now = 1_800_000_000L
    private val relays = listOf("wss://relay.example")
    private val base = "https://kithmoot.example/j/"

    private fun room(name: String = "Workshop", persistent: Boolean = false): SavedRoom {
        val secret = Entropy.bytes(32)
        val derived = deriveRoom(secret)
        val who = PrimaryIdentity.create(derived.roomId, now + 3600, now)
        val host = createRoomInvitation(persistent)
        return SavedRoom.create(secret, who, encodeInvitationUrl(base, host.invitation, relays), relays,
            name, now, host, host.invitation.canonicalInviter)
    }

    @Test fun `conversation retention follows saved group lifetime`() {
        assertFalse(room(persistent = false).keepsConversation())
        assertTrue(room(persistent = true).keepsConversation())
        assertFalse(room(persistent = true).withRoomLifetime(now + 3600, false, now).keepsConversation())
    }

    @Test fun `home inbox addresses open the encrypted index once and reflect later changes`() {
        val disk = MemoryStorage()
        var reads = 0
        val repository = RoomRepository(object : RoomStorage by disk {
            override fun read(): ByteArray? { reads++; return disk.read() }
        })
        val first = room()
        val second = room()
        repository.save(first)
        repository.save(second)
        val selected = setOf(first.id, second.id)
        reads = 0
        assertTrue(repository.inboxAddresses(emptySet(), null).isEmpty())
        assertEquals(0, reads)
        assertEquals(setOf(SavedInboxAddress(first.id, first.participant, first.devicePubkey),
            SavedInboxAddress(second.id, second.participant, second.devicePubkey)),
            repository.inboxAddresses(selected, null).toSet())
        assertEquals(1, reads)
        repository.forget(first.id)
        assertEquals(listOf(second.id), repository.inboxAddresses(selected, null).map { it.room })
        disk.value = byteArrayOf(0)
        assertFailsWith<RoomStorageException> { repository.inboxAddresses(selected, null) }
        assertFailsWith<RoomStorageException> { repository.roomIds() }
    }

    @Test fun `group members return days later without holding any inviter key`() {
        val original = room(persistent = true)
        val member = PrimaryIdentity.create(original.id, now + 3600, now)
        val saved = SavedRoom.create(original.secret, member, original.joinUrl, relays, "Group", now, null, original.authority)
        val disk = MemoryStorage()
        RoomRepository(disk).save(saved)
        val restored = RoomRepository(disk).get(saved.id)!!
        val later = now + 4 * 24 * 60 * 60
        assertEquals(member.participant, restored.identity(later).participant)
        assertEquals(member.devicePubkey, restored.identity(later).devicePubkey)
        assertContentEquals(original.secret, restored.secret)
        assertTrue(restored.invitation!!.invitation.persistent)
        assertNull(restored.host(later))
        assertFalse(restored.json.containsKey("host"))
        RoomRepository(disk).forget(saved.id)
        assertNull(RoomRepository(disk).get(saved.id))
    }

    @Test fun `old temporary links cannot erase saved group creator authority`() {
        val group = room(persistent = true)
        val oldHost = createRoomInvitation()
        val old = SavedRoom.create(group.secret, group.identity(now), encodeInvitationUrl(base, oldHost.invitation, relays),
            relays, "Old meeting", now + 20, oldHost, group.authority)
        val retained = old.retainingHistory(group)
        assertEquals(group.joinUrl, retained.joinUrl)
        assertEquals(group.host(now)!!.invitation, retained.host(now + 4 * 24 * 60 * 60)!!.invitation)
        assertEquals(group.authority, retained.authority)
    }

    @Test fun `a fresh repository restores the creator and can admit somebody with nobody else online`() {
        val disk = MemoryStorage()
        val original = room()
        val before = original.identity(now)
        RoomRepository(disk).save(original)
        val restored = RoomRepository(disk).get(original.id)!!
        val after = restored.identity(now + 2 * SAVED_CREDENTIAL_TTL)
        assertEquals(before.participant, after.participant)
        assertEquals(before.devicePubkey, after.devicePubkey)
        assertContentEquals(original.secret, restored.secret)
        val host = restored.host(now + 2 * SAVED_CREDENTIAL_TTL)!!
        val requestKey = Entropy.bytes(32)
        val request = encodeInvitationRequest(host.invitation, requestKey, now)
        val grant = encodeInvitationGrant(host, Schnorr.publicKeyHex(requestKey), request.id, restored.secret, now)
        val admission = decodeRoomAdmissionGrant(grant, host.invitation, requestKey, request.id, now)!!
        assertContentEquals(original.secret, admission.secret)
        assertTrue(after.credential.createdAt > before.credential.createdAt)
    }

    @Test fun `paired recovery never stores the participant key or extends the credential`() {
        val original = room()
        val owner = original.identity(now) as PrimaryIdentity
        val deviceKey = Entropy.bytes(32)
        val credential = owner.enrolNow(Schnorr.publicKeyHex(deviceKey), original.id, now + 60, now)
        val secondary = SecondaryIdentity.adopt(credential, deviceKey, original.id, now)!!
        val saved = SavedRoom.create(original.secret, secondary, original.joinUrl, relays, "Paired", now, null, original.authority)
        val disk = MemoryStorage()
        RoomRepository(disk).save(saved)
        assertFalse(disk.value!!.toString(Charsets.UTF_8).contains("participantKey"))
        val reopened = RoomRepository(disk).get(original.id)!!
        assertIs<SecondaryIdentity>(reopened.identity(now + 59))
        assertEquals(credential, reopened.identity(now + 59).credential)
        assertFailsWith<RoomRecoveryException> { reopened.identity(now + 60) }
        assertEquals(1, RoomRepository(disk).list().size)
        assertEquals(owner.participant, reopened.participant)
    }

    @Test fun `an expired admission delegate can still reopen but cannot grant or become the creator`() {
        val original = room()
        val creator = original.host(now)!!
        val requester = Entropy.bytes(32)
        val request = encodeInvitationRequest(creator.invitation, requester, now)
        val grant = encodeInvitationGrant(creator, Schnorr.publicKeyHex(requester), request.id, original.secret, now)
        val admission = decodeRoomAdmissionGrant(grant, creator.invitation, requester, request.id, now)!!
        val saved = SavedRoom.create(original.secret, original.identity(now), original.joinUrl, relays,
            "Member", now, admission.delegate, original.authority)
        assertNotNull(saved.host(now))
        assertNull(saved.host(now + INVITATION_DELEGATION_TTL_SECONDS))
        assertEquals(saved.participant, saved.identity(now + INVITATION_DELEGATION_TTL_SECONDS).participant)
    }

    /** A member whose delegation lapsed, as on The moot (3 Oct): the link's maker had gone and nobody could let anyone in. */
    private fun lapsedMember(): SavedRoom {
        val original = room()
        val creator = original.host(now)!!
        val requester = Entropy.bytes(32)
        val request = encodeInvitationRequest(creator.invitation, requester, now)
        val grant = encodeInvitationGrant(creator, Schnorr.publicKeyHex(requester), request.id, original.secret, now)
        val admission = decodeRoomAdmissionGrant(grant, creator.invitation, requester, request.id, now)!!
        return SavedRoom.create(original.secret, original.identity(now), original.joinUrl, relays,
            "Member", now, admission.delegate, original.authority)
    }

    private fun ownHost(authority: String?, persistent: Boolean = false): RoomInvitationHost {
        val key = Entropy.bytes(32)
        return RoomInvitationHost(RoomInvitation(Entropy.bytes(32), Schnorr.publicKeyHex(key), persistent, authority), key)
    }

    @Test fun `a member whose delegation lapsed makes a link of its own and lets newcomers in with it`() {
        val later = now + INVITATION_DELEGATION_TTL_SECONDS
        val member = lapsedMember()
        assertEquals(AdmissionStatus.Unavailable("delegation expired at ${now + INVITATION_DELEGATION_TTL_SECONDS}"), member.admissionStatus(later))
        assertNull(member.host(later))

        val own = ownHost(member.authority)
        val disk = MemoryStorage()
        RoomRepository(disk).save(member.withOwnInvitation(own, encodeInvitationUrl(base, own.invitation, relays)))
        val reopened = RoomRepository(disk).get(member.id)!!
        assertEquals(AdmissionStatus.Own, reopened.admissionStatus(later))
        val host = reopened.host(later)!!
        assertEquals(own.invitation, host.invitation)
        // The link names the room's authority, the one every member pinned,
        // and keeps naming it across a restart: the stored host is read back
        // from the saved link.
        assertEquals(member.authority, decodeInvitationUrl(reopened.joinUrl)!!.invitation.roomAuthority)
        assertEquals(member.authority, host.invitation.roomAuthority)
        assertEquals(member.authority, reopened.authority)

        // Somebody asking with the new link gets the room from this member.
        val newcomer = Entropy.bytes(32)
        val request = encodeInvitationRequest(own.invitation, newcomer, later)
        val grant = encodeInvitationGrant(host, Schnorr.publicKeyHex(newcomer), request.id, reopened.secret, later)
        val admitted = assertNotNull(decodeRoomAdmissionGrant(grant, own.invitation, newcomer, request.id, later))
        assertContentEquals(reopened.secret, admitted.secret)
    }

    @Test fun `a link of a member's own is temporary, undelegated and carried by its own URL`() {
        val member = lapsedMember()
        val own = ownHost(member.authority)
        val group = ownHost(null, persistent = true)
        assertFails { member.withOwnInvitation(group, encodeInvitationUrl(base, group.invitation, relays)) }
        assertFails { member.withOwnInvitation(own, encodeInvitationUrl(base, ownHost(member.authority).invitation, relays)) }
        assertFails { member.withOwnInvitation(member.host(now)!!, member.joinUrl) }
        // A link that does not name the room's authority would strand whoever it lets in.
        val unnamed = ownHost(null)
        assertFails { member.withOwnInvitation(unnamed, encodeInvitationUrl(base, unnamed.invitation, relays)) }
        val other = ownHost(Schnorr.publicKeyHex(Entropy.bytes(32)))
        assertFails { member.withOwnInvitation(other, encodeInvitationUrl(base, other.invitation, relays)) }
    }

    @Test fun `rotation persists the new creator capability and a replayable signed retirement`() {
        val disk = MemoryStorage()
        val old = room()
        RoomRepository(disk).save(old)
        val next = createRoomInvitation()
        val tombstone = encodeInvitationRetirement(old.invitation!!.invitation, old.host(now)!!.inviterSecretKey, now)
        val rotated = old.rotated(next, encodeInvitationUrl(base, next.invitation, relays), tombstone)
        RoomRepository(disk).save(rotated)
        val restored = RoomRepository(disk).get(old.id)!!
        assertEquals(next.invitation, restored.host(now)!!.invitation)
        assertEquals(old.authority, restored.authority)
        assertEquals(listOf(tombstone), restored.retirements)
        assertTrue(decodeInvitationRetirement(restored.retirements.single(), old.invitation!!.invitation))
        assertNull(RoomRepository(disk).findInvitation(old.joinUrl))
        assertEquals(old.id, RoomRepository(disk).findInvitation(rotated.joinUrl)!!.id)
        assertEquals(old.participant, restored.identity(now).participant)
    }

    @Test fun `retiring a link preserves membership but never restores its host key`() {
        val disk = MemoryStorage()
        val original = room()
        RoomRepository(disk).save(original)
        RoomRepository(disk).update(original.id) { it.invitationRetired() }
        val restored = RoomRepository(disk).get(original.id)!!
        assertNull(restored.host(now))
        assertFalse(restored.json.containsKey("host"))
        assertEquals(original.participant, restored.identity(now).participant)
    }

    @Test fun `a known room key change remains a stop after restart`() {
        val disk = MemoryStorage()
        val original = room()
        RoomRepository(disk).save(original.keysChanged())
        val restored = RoomRepository(disk).get(original.id)!!
        assertNull(restored.host(now))
        assertFailsWith<RoomRecoveryException> { restored.identity(now) }
    }

    @Test fun `forgetting one room and renaming another keeps their identities separate`() {
        val disk = MemoryStorage()
        val first = room("First")
        val second = room("Second")
        val repository = RoomRepository(disk)
        repository.save(first)
        repository.save(second)
        repository.update(second.id) { it.renamed("Garden") }
        repository.forget(first.id)
        val restored = RoomRepository(disk)
        assertNull(restored.get(first.id))
        assertEquals("Garden", restored.list().single().name)
        assertEquals(second.participant, restored.get(second.id)!!.identity(now).participant)
    }

    @Test fun `failed writes preserve the previous identity and invitation`() {
        val disk = MemoryStorage()
        val original = room()
        val repository = RoomRepository(disk)
        repository.save(original)
        val before = disk.value!!.copyOf()
        disk.failWrites = true
        assertFailsWith<RoomStorageException> { repository.update(original.id) { it.renamed("Changed") } }
        assertContentEquals(before, disk.value)
        assertEquals(original.participant, RoomRepository(disk).get(original.id)!!.participant)
    }

    @Test fun `corruption and unknown versions block new identities until an explicit reset`() {
        for (broken in listOf("not json", "{\"version\":2,\"rooms\":[]}")) {
            val disk = MemoryStorage().apply { value = broken.toByteArray() }
            val repository = RoomRepository(disk)
            assertFailsWith<RoomStorageException> { repository.list() }
            assertFailsWith<RoomStorageException> { repository.save(room()) }
            assertContentEquals(broken.toByteArray(), disk.value)
            repository.reset()
            repository.save(room())
            assertEquals(1, repository.list().size)
        }
    }

    @Test fun `swapped room secrets and duplicate ids fail closed`() {
        val first = room()
        val other = room()
        val wrong = JsonObject(first.json.toMutableMap().apply { put("secret", other.json.getValue("secret")) })
        for (rooms in listOf(JsonArray(listOf(wrong)), JsonArray(listOf(first.json, first.json)))) {
            val disk = MemoryStorage().apply { value = buildJsonObject { put("version", 1); put("rooms", rooms) }.toString().toByteArray() }
            assertFailsWith<RoomStorageException> { RoomRepository(disk).list() }
        }
    }

    @Test fun `concurrent saves do not lose another room`() {
        val disk = MemoryStorage()
        val repository = RoomRepository(disk)
        val rooms = (1..8).map { room("Room $it") }
        val executor = Executors.newFixedThreadPool(4)
        try { executor.invokeAll(rooms.map { r -> java.util.concurrent.Callable { repository.save(r) } }).forEach { it.get() } }
        finally { executor.shutdown() }
        assertEquals(rooms.map { it.id }.toSet(), repository.list().map { it.id }.toSet())
    }

    @Test fun `encryption survives a new cipher instance and uses a fresh nonce each time`() {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val cipher = RoomCipher { key }
        val plain = "private room access".toByteArray()
        val first = cipher.encrypt(plain)
        val second = cipher.encrypt(plain)
        assertFalse(first.contentEquals(second))
        assertContentEquals(plain, RoomCipher { key }.decrypt(first))
        assertFalse(first.toString(Charsets.UTF_8).contains("private room access"))
    }

    @Test fun `tampering and a missing key never fall back to a new key`() {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val cipher = RoomCipher { key }
        val sealed = cipher.encrypt("private".toByteArray())
        for (index in listOf(0, 1, sealed.lastIndex)) {
            val damaged = sealed.copyOf().apply { this[index] = (this[index].toInt() xor 1).toByte() }
            assertFails { cipher.decrypt(damaged) }
        }
        val missing = RoomCipher { create -> assertFalse(create); throw IOException("Missing key") }
        assertFailsWith<IOException> { missing.decrypt(sealed) }
    }
}

internal class MemoryStorage : RoomStorage {
    var value: ByteArray? = null
    var failWrites = false
    override fun read(): ByteArray? = value?.copyOf()
    override fun write(value: ByteArray) {
        if (failWrites) throw IOException("Simulated disk failure")
        this.value = value.copyOf()
    }
    override fun reset() { value = null }
}

class SavedRoomProjectTest {
    private val now = 1_700_000_000L
    private val relays = listOf("wss://relay.example")

    @Test fun `a project is a label on the device that survives a rename and clears when emptied`() {
        val secret = Entropy.bytes(32)
        val derived = deriveRoom(secret)
        val who = PrimaryIdentity.create(derived.roomId, now + 3600, now)
        val host = createRoomInvitation(false)
        val room = SavedRoom.create(secret, who, encodeInvitationUrl("https://example.test/j/", host.invitation, relays), relays, "Bothy build", now, host, host.invitation.canonicalInviter)
        assertNull(room.project)
        val filed = room.inProject("  Bothy  ")
        assertEquals("Bothy", filed.project)
        assertEquals("Bothy", filed.summary().project)
        assertEquals("Bothy", filed.renamed("Bothy build 2").project)
        assertNull(filed.inProject("   ").project)
        assertNull(filed.inProject(null).project)
        assertEquals(48, filed.inProject("x".repeat(80)).project?.length)
    }

    private fun savedRoom(): SavedRoom {
        val secret = Entropy.bytes(32)
        val derived = deriveRoom(secret)
        val who = PrimaryIdentity.create(derived.roomId, now + 3600, now)
        val host = createRoomInvitation(false)
        return SavedRoom.create(secret, who, encodeInvitationUrl("https://example.test/j/", host.invitation, relays), relays, "Pinned", now, host, host.invitation.canonicalInviter)
    }

    @Test fun `a pin is device-local, survives a reload and clears on unpin`() {
        val room = savedRoom()
        assertFalse(room.pinned)
        assertFalse(room.summary().pinned)
        val disk = MemoryStorage()
        RoomRepository(disk).save(room)
        RoomRepository(disk).update(room.id) { it.withPinned(true) }
        assertTrue(RoomRepository(disk).get(room.id)!!.pinned)
        assertTrue(RoomRepository(disk).list().single().pinned)
        // A rename or a project must not lose it.
        assertTrue(room.withPinned(true).renamed("Other").inProject("Work").pinned)
        RoomRepository(disk).update(room.id) { it.withPinned(false) }
        val unpinned = RoomRepository(disk).get(room.id)!!
        assertFalse(unpinned.pinned)
        assertFalse(unpinned.json.containsKey("pinned"))
    }

    @Test fun `a record written before pins existed reads as not pinned`() {
        val room = savedRoom()
        assertFalse(room.json.containsKey("pinned"))
        val disk = MemoryStorage()
        RoomRepository(disk).save(room)
        assertFalse(RoomRepository(disk).get(room.id)!!.pinned)
    }

    @Test fun `forgetting or resetting takes the pin with the room`() {
        val room = savedRoom().withPinned(true)
        val disk = MemoryStorage()
        val repository = RoomRepository(disk)
        repository.save(room)
        repository.forget(room.id)
        assertNull(repository.get(room.id))
        assertFalse(String(disk.value!!).contains("pinned"))
        repository.save(room)
        repository.reset()
        assertNull(disk.value)
        // Joining again later starts unpinned.
        repository.save(savedRoom().let { assertFalse(it.pinned); it })
    }
}
