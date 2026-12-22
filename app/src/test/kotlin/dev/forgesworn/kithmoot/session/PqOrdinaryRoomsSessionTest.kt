package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.protocol.KIND_ROOM_REKEY
import dev.forgesworn.kithmoot.protocol.KIND_ROOM_REKEY_SHARD
import dev.forgesworn.kithmoot.protocol.RekeyRecipient
import dev.forgesworn.kithmoot.protocol.RoomEpoch
import dev.forgesworn.kithmoot.protocol.RoomInvitation
import dev.forgesworn.kithmoot.protocol.decodeRekeyEvent
import dev.forgesworn.kithmoot.protocol.encodeRekeyEvents
import dev.forgesworn.kithmoot.protocol.encodeInvitationUrl
import dev.forgesworn.kithmoot.relay.RoomRoute
import dev.forgesworn.kithmoot.storage.SavedRoom
import dev.forgesworn.kithmoot.support.FakeRelay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PqOrdinaryRoomsSessionTest {

    @Test
    fun `sessions exchange credential-bound pqSeal and rekey with pq-hybrid ciphertext`() = runTest {
        val secret = ByteArray(32) { 21 }
        val room = Fixtures.room(seed = 21)
        val authoritySk = Fixtures.key(41)
        val authority = Schnorr.publicKeyHex(authoritySk)
        val relay = FakeRelay().apply { replays = true }

        val keeperId = Fixtures.primary(room, 1, 2)
        val peerId = Fixtures.primary(room, 3, 4)

        val keeper = session(
            room = room,
            identity = keeperId,
            relay = relay,
            authority = authority,
            epochGate = { _, _ -> EpochGateResult.COMMITTED },
        )
        val peer = session(
            room = room,
            identity = peerId,
            relay = relay,
            authority = authority,
            epochGate = { _, _ -> EpochGateResult.COMMITTED },
        )

        keeper.join(); runCurrent()
        peer.join(); runCurrent()
        advanceTimeBy(100); runCurrent()

        assertNotNull(keeper.pqSealFor(peerId.devicePubkey))
        assertEquals("active", keeper.pqProtection().mode)
        assertEquals(2, keeper.pqProtection().pqDevices)

        val nextEpoch = keeper.rekeyScheduled(authoritySk, listOf(keeperId.participant, peerId.participant))
        runCurrent()

        assertEquals(1, nextEpoch)
        assertEquals(1, peer.epochKeys().epoch)
        assertEquals("pq-hybrid", peer.pqProtection().lastRekeyMode)

        // Device key alone (without seal/PQ secrets) cannot decrypt the peer's PQ-sealed rekey copy.
        val publishedRekey = relay.published.last { it.kind == KIND_ROOM_REKEY }
        val epoch0 = dev.forgesworn.kithmoot.protocol.deriveEpoch(RoomEpoch(0, secret))
        val bare = requireNotNull(decodeRekeyEvent(publishedRekey, room.roomId, authority, epoch0, peerId.deviceSecretKey))
        assertNull(bare.secret)

        // Both can exchange chat messages under epoch 1.
        keeper.sendChat("quantum safe")
        runCurrent()
        assertTrue(peer.chat.value.any { it.body == "quantum safe" })
        keeper.leave(); peer.leave()
    }

    @Test
    fun `session follows split kind 1466 shard when primary kind 1462 omits its copy`() = runTest {
        val room = Fixtures.room(seed = 29)
        val authoritySk = Fixtures.key(42)
        val authority = Schnorr.publicKeyHex(authoritySk)
        val relay = FakeRelay().apply { replays = true }

        val keeperId = Fixtures.primary(room, 5, 6)
        val peerId = Fixtures.primary(room, 7, 8)
        val keeper = session(room = room, identity = keeperId, relay = relay, authority = authority,
            epochGate = { _, _ -> EpochGateResult.COMMITTED })
        val peer = session(room = room, identity = peerId, relay = relay, authority = authority,
            epochGate = { _, _ -> EpochGateResult.COMMITTED })

        keeper.join(); runCurrent()
        peer.join(); runCurrent()
        advanceTimeBy(100); runCurrent()

        val epoch0 = keeper.epochKeys()
        val next = RoomEpoch(1, Fixtures.key(99))
        val (primary, shards) = encodeRekeyEvents(
            roomId = room.roomId,
            authoritySecretKey = authoritySk,
            current = epoch0,
            next = next,
            recipients = listOf(
                RekeyRecipient(keeperId.devicePubkey, keeperId.credential, keeperId.activePqSealEk),
                RekeyRecipient(peerId.devicePubkey, peerId.credential, peerId.activePqSealEk),
            ),
            removed = emptyList(),
            now = 10,
            commit = true,
            maxBytes = 4200,
        )
        assertEquals(KIND_ROOM_REKEY, primary.kind)
        assertTrue(shards.isNotEmpty() && shards.all { it.kind == KIND_ROOM_REKEY_SHARD })

        // Publish shard before primary (tests shard buffering + primary correlation).
        shards.forEach { relay.publish(it) }
        relay.publish(primary)
        runCurrent()

        assertEquals(1, peer.epochKeys().epoch)
        assertEquals("pq-hybrid", peer.pqProtection().lastRekeyMode)
        keeper.leave(); peer.leave()
    }

    @Test
    fun `saved room persists classical and PQ seal keys in encrypted payload`() {
        val secret = ByteArray(32) { 33 }
        val room = Fixtures.room(seed = 33)
        val primary = Fixtures.primary(room, 9, 10)
        val url = encodeInvitationUrl(
            "https://kithmoot.example/j/",
            RoomInvitation(Fixtures.key(55), primary.participant, persistent = true),
            listOf("wss://relay.example"),
        )
        val saved = SavedRoom.create(
            secret = secret,
            identity = primary,
            joinUrl = url,
            relays = listOf("wss://relay.example"),
            name = "PQ Room",
            now = 100L,
            host = null,
            authority = primary.participant,
            route = RoomRoute.INTERNET,
        )
        assertEquals(1, saved.sealSecretKeys().size)
        assertEquals(1, saved.pqSealDecryptKeys().size)
        val reopened = SavedRoom.decode(saved.json)
        assertEquals(saved.sealSecretKeys().single().toList(), reopened.sealSecretKeys().single().toList())
        assertEquals(saved.pqSealDecryptKeys().single().pqSeed.toList(), reopened.pqSealDecryptKeys().single().pqSeed.toList())
    }
}
