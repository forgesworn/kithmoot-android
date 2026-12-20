package dev.forgesworn.kithmoot.account

import dev.forgesworn.kithmoot.crypto.Nip44
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.hexToBytes
import dev.forgesworn.kithmoot.protocol.Events
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.protocol.deriveRoom
import dev.forgesworn.kithmoot.session.READ_POSITION_KIND
import dev.forgesworn.kithmoot.session.READ_POSITION_LABEL
import dev.forgesworn.kithmoot.session.ReadPosition
import dev.forgesworn.kithmoot.session.decodeReadPositions
import dev.forgesworn.kithmoot.session.encodeReadPositions
import dev.forgesworn.kithmoot.support.FakeRelay
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Verifies signer-backed read-position encoding, decoding and synchronisation
 * without exporting raw secret keys (covering NIP-55, NIP-46 and Signet accounts).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReadPositionSyncTest {

    /** Simulates a remote NIP-55 / NIP-46 / Signet signer that never exposes its secret key. */
    private class RemoteStyleSigner(
        private val secret: ByteArray,
        override val method: String = "nip55",
        override val canEncrypt: Boolean = true,
    ) : ParticipantSigner {
        override val pubkey: String = Schnorr.publicKeyHex(secret)
        var signCount = 0
        var encryptCount = 0
        var decryptCount = 0
        var rejectSign = false
        var signGate: CompletableDeferred<Unit>? = null

        override suspend fun sign(kind: Int, createdAt: Long, tags: List<List<String>>, content: String): NostrEvent {
            signGate?.await()
            if (rejectSign) throw SignerException("User declined")
            signCount++
            return Events.sign(secret, kind, createdAt, tags, content)
        }

        override suspend fun nip44Encrypt(peer: String, plaintext: String): String {
            encryptCount++
            return Nip44.encrypt(plaintext, Nip44.conversationKey(secret, peer.hexToBytes()))
        }

        override suspend fun nip44Decrypt(peer: String, payload: String): String {
            decryptCount++
            return Nip44.decrypt(payload, Nip44.conversationKey(secret, peer.hexToBytes()))
        }
    }

    private fun key(seed: Int) = ByteArray(32) { (seed + it).toByte() }

    @Test
    fun `signer-backed encode and decode round-trip without exposing secrets and stay wire-compatible with raw-key codecs`() = runTest {
        val secret = key(11)
        val signer = RemoteStyleSigner(secret, method = "bunker")
        val room = deriveRoom(ByteArray(32) { 5 })
        val positions = mapOf(
            "" to ReadPosition(1_800_000_050L, "bbbb2222bbbb2222bbbb2222bbbb2222"),
            "design" to ReadPosition(1_800_000_040L),
        )

        val event = encodeReadPositions(positions, room.roomId, room.roomKey, signer, createdAt = 1_800_000_055L, roomEnds = 1_800_003_600L)
        assertEquals(READ_POSITION_KIND, event.kind)
        assertEquals(1, signer.encryptCount)
        assertEquals(1, signer.signCount)
        assertTrue(event.tags.any { it.size == 2 && it[0] == "l" && it[1] == READ_POSITION_LABEL })
        assertTrue(event.tags.any { it.size == 2 && it[0] == "expiration" && it[1] == "1800003600" })

        // Raw-key decoder (matching Web's read-position vectors) reads what ParticipantSigner wrote.
        val rawDecoded = assertNotNull(decodeReadPositions(event, signer.pubkey, room.roomId, room.roomKey, secret))
        assertEquals(positions, rawDecoded.read)

        // Signer-backed decoder reads what raw-key encoder wrote.
        val fromOtherDevice = encodeReadPositions(positions, room.roomId, room.roomKey, secret, createdAt = 1_800_000_056L)
        val signerDecoded = assertNotNull(decodeReadPositions(fromOtherDevice, room.roomId, room.roomKey, signer))
        assertEquals(positions, signerDecoded.read)
        assertEquals(1, signer.decryptCount)

        // Non-encrypting signer refuses encoding and returns null on decode.
        val noEncrypt = RemoteStyleSigner(secret, canEncrypt = false)
        assertFailsWith<IllegalStateException> {
            encodeReadPositions(positions, room.roomId, room.roomKey, noEncrypt, createdAt = 1_800_000_055L)
        }
        assertNull(decodeReadPositions(event, room.roomId, room.roomKey, noEncrypt))
        // Wrong room key or wrong participant fails cleanly.
        val otherRoom = deriveRoom(ByteArray(32) { 9 })
        assertNull(decodeReadPositions(event, otherRoom.roomId, otherRoom.roomKey, signer))
        val otherSigner = RemoteStyleSigner(key(99))
        assertNull(decodeReadPositions(event, room.roomId, room.roomKey, otherSigner))
    }

    @Test
    fun `ReadPositionSync converges across devices with same-second tie-breaker and never republishes when behind`() = runTest {
        val secret = key(21)
        val signer = RemoteStyleSigner(secret, method = "nip55")
        val room = deriveRoom(ByteArray(32) { 13 })
        val relay = FakeRelay().apply { replays = true; answersQueries = true }
        val received = mutableListOf<Pair<String, Map<String, ReadPosition>>>()
        var clock = 1_800_000_100L

        val sync = ReadPositionSync(
            signer = signer,
            transport = relay.transport(),
            scope = backgroundScope,
            onRemoteAhead = { roomId, pos -> received += roomId to pos },
            now = { clock },
            publishDelayMs = 4_000L,
        )

        sync.follow(room.roomId, room.roomKey, mapOf("" to ReadPosition(100L, "11111111111111111111111111111111")))
        runCurrent()

        // Remote device is ahead in the same second (id "2222..." > "1111...").
        val remoteAhead = encodeReadPositions(
            mapOf("" to ReadPosition(100L, "22222222222222222222222222222222")),
            room.roomId, room.roomKey, secret, createdAt = 101L,
        )
        relay.publish(remoteAhead)
        runCurrent()

        assertEquals(1, received.size)
        assertEquals(ReadPosition(100L, "22222222222222222222222222222222"), received.single().second[""])
        advanceTimeBy(10_000L); runCurrent()
        // Being behind never causes a bounce-back publish.
        assertEquals(0, signer.signCount)

        // Local device reads further in the same second (id "3333...") and publishes once after debounce.
        clock = 105L
        sync.note(room.roomId, mapOf("" to ReadPosition(100L, "33333333333333333333333333333333")))
        advanceTimeBy(3_999L); runCurrent()
        assertEquals(0, signer.signCount)
        advanceTimeBy(1L); runCurrent()
        assertEquals(1, signer.signCount)

        val published = relay.published.last()
        val decoded = assertNotNull(decodeReadPositions(published, signer.pubkey, room.roomId, room.roomKey, secret))
        assertEquals(ReadPosition(100L, "33333333333333333333333333333333"), decoded.read[""])

        sync.close()
    }

    @Test
    fun `forget and close cancel in-flight signer work so forgotten rooms never publish late`() = runTest {
        val secret = key(31)
        val gate = CompletableDeferred<Unit>()
        val signer = RemoteStyleSigner(secret, method = "nip55").apply { signGate = gate }
        val room = deriveRoom(ByteArray(32) { 17 })
        val relay = FakeRelay()
        var beforePublishCalls = 0

        val sync = ReadPositionSync(
            signer = signer,
            transport = relay.transport(),
            scope = backgroundScope,
            onRemoteAhead = { _, _ -> },
            beforePublish = { beforePublishCalls++ },
            now = { 200L },
            publishDelayMs = 1_000L,
        )

        sync.follow(room.roomId, room.roomKey, emptyMap())
        runCurrent()
        sync.note(room.roomId, mapOf("" to ReadPosition(200L, "aaaa1111aaaa1111aaaa1111aaaa1111")))
        advanceTimeBy(1_000L); runCurrent()

        // Signer is still waiting for approval when the user forgets the room.
        sync.forget(room.roomId)
        gate.complete(Unit)
        runCurrent()

        assertEquals(0, beforePublishCalls)
        assertTrue(relay.published.isEmpty())
        sync.close()
    }
}
