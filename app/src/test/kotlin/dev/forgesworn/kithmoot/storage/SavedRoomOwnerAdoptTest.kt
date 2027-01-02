package dev.forgesworn.kithmoot.storage

import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.protocol.createRoomInvitation
import dev.forgesworn.kithmoot.protocol.deriveRoom
import dev.forgesworn.kithmoot.protocol.encodeInvitationUrl
import dev.forgesworn.kithmoot.session.PrimaryIdentity
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

class SavedRoomOwnerAdoptTest {
    private val now = System.currentTimeMillis() / 1000
    private val relays = listOf("wss://relay.example")

    @Test fun `promotes a persistent guest room without a host key to root ownership and round-trips through storage`() {
        val secret = Entropy.bytes(32)
        val ownerHost = createRoomInvitation(persistent = true)
        val guest = PrimaryIdentity.create(deriveRoom(secret).roomId, now + 3600, now)
        val url = encodeInvitationUrl("https://kithmoot.example/j/", ownerHost.invitation, relays)
        val saved = SavedRoom.create(secret, guest, url, relays, "Group", now, host = null, authority = ownerHost.invitation.canonicalInviter)

        val promoted = saved.withAdoptedOwnerKey(ownerHost.inviterSecretKey)
        assertNotSame(saved, promoted)
        val disk = MemoryStorage()
        RoomRepository(disk).save(promoted)
        val restored = RoomRepository(disk).get(promoted.id)!!
        val adoptedHost = restored.host(now)!!
        assertTrue(adoptedHost.delegation.isEmpty())
        assertContentEquals(ownerHost.inviterSecretKey, adoptedHost.inviterSecretKey)
        assertSame(restored, restored.withAdoptedOwnerKey(ownerHost.inviterSecretKey))
    }

    @Test fun `rejects mismatched keys and leaves non-persistent, anonymous, or retired rooms untouched`() {
        val secret = Entropy.bytes(32)
        val ownerHost = createRoomInvitation(persistent = true)
        val guest = PrimaryIdentity.create(deriveRoom(secret).roomId, now + 3600, now)
        val url = encodeInvitationUrl("https://kithmoot.example/j/", ownerHost.invitation, relays)
        val saved = SavedRoom.create(secret, guest, url, relays, "Group", now, host = null, authority = ownerHost.invitation.canonicalInviter)

        assertSame(saved, saved.withAdoptedOwnerKey(Entropy.bytes(32)))

        val nonPersistent = createRoomInvitation(persistent = false)
        val tempUrl = encodeInvitationUrl("https://kithmoot.example/j/", nonPersistent.invitation, relays)
        val tempRoom = SavedRoom.create(secret, guest, tempUrl, relays, "Temp", now, host = null, authority = nonPersistent.invitation.canonicalInviter)
        assertSame(tempRoom, tempRoom.withAdoptedOwnerKey(nonPersistent.inviterSecretKey))

        val retired = SavedRoom.decode(JsonObject(saved.json + ("retired" to JsonPrimitive(true))))
        assertSame(retired, retired.withAdoptedOwnerKey(ownerHost.inviterSecretKey))

        val anonRelays = listOf("ws://duckduckgogg42xjoc72x3sjasowoarfbgcmvfimaftt6twagswzczad.onion")
        val anonUrl = encodeInvitationUrl("https://kithmoot.example/j/", ownerHost.invitation, anonRelays)
        val anon = SavedRoom.create(secret, guest, anonUrl, anonRelays, "Anon", now, host = null, authority = ownerHost.invitation.canonicalInviter, anonymous = true)
        assertSame(anon, anon.withAdoptedOwnerKey(ownerHost.inviterSecretKey))
        assertEquals(ownerHost.invitation.canonicalInviter, saved.authority)
    }
}
