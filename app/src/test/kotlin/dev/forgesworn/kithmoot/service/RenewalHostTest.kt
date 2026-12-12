package dev.forgesworn.kithmoot.service

import dev.forgesworn.kithmoot.account.LocalSigner
import dev.forgesworn.kithmoot.account.NostrAccount
import dev.forgesworn.kithmoot.account.ParticipantSigner
import dev.forgesworn.kithmoot.account.SignerException
import dev.forgesworn.kithmoot.account.SignerTimeoutException
import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.notifications.CallRingMode
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.protocol.createRoomInvitation
import dev.forgesworn.kithmoot.protocol.deriveRoom
import dev.forgesworn.kithmoot.protocol.encodeInvitationUrl
import dev.forgesworn.kithmoot.session.PrimaryIdentity
import dev.forgesworn.kithmoot.session.RoomIdentity
import dev.forgesworn.kithmoot.storage.MemoryStorage
import dev.forgesworn.kithmoot.storage.RING_CREDENTIAL_RENEW_BELOW
import dev.forgesworn.kithmoot.storage.RING_CREDENTIAL_TTL
import dev.forgesworn.kithmoot.storage.RoomRepository
import dev.forgesworn.kithmoot.storage.SAVED_CREDENTIAL_TTL
import dev.forgesworn.kithmoot.storage.SavedRoom
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The paths through quiet renewal that end without renewing anything must still say so. */
class RenewalHostTest {
    private val now = 1_800_000_000L
    private val relays = listOf("wss://relay.example")
    private val key = Entropy.bytes(32)
    /** Signs like a local key but is not one, so a room joined with it is saved as an account room. */
    private class AccountSigner(key: ByteArray) : ParticipantSigner {
        private val local = LocalSigner(key)
        override val pubkey = local.pubkey
        override val method = "nip55"
        override suspend fun sign(kind: Int, createdAt: Long, tags: List<List<String>>, content: String) = local.sign(kind, createdAt, tags, content)
        override suspend fun nip44Encrypt(peer: String, plaintext: String) = local.nip44Encrypt(peer, plaintext)
        override suspend fun nip44Decrypt(peer: String, payload: String) = local.nip44Decrypt(peer, payload)
    }
    private val me = AccountSigner(key)

    private class LockedSigner(key: ByteArray) : ParticipantSigner {
        private val local = LocalSigner(key)
        override val pubkey = local.pubkey
        override val method = "nip55"
        override suspend fun sign(kind: Int, createdAt: Long, tags: List<List<String>>, content: String): NostrEvent =
            throw SignerException("The signer is locked.")
        override suspend fun nip44Encrypt(peer: String, plaintext: String) = local.nip44Encrypt(peer, plaintext)
        override suspend fun nip44Decrypt(peer: String, payload: String) = local.nip44Decrypt(peer, payload)
    }

    private fun savedRoom(name: String = "Untitled test"): SavedRoom = kotlinx.coroutines.runBlocking {
        val secret = Entropy.bytes(32)
        val room = deriveRoom(secret)
        val who = PrimaryIdentity.createWith(me, room.roomId, now + SAVED_CREDENTIAL_TTL, now)
        val host = createRoomInvitation(true)
        SavedRoom.create(secret, who, encodeInvitationUrl("https://kithmoot.example/j/", host.invitation, relays), relays, name, now, host, null)
    }

    private inner class FakeHost(
        var account: Result<NostrAccount?>,
        private val quietSigner: ParticipantSigner?,
        var ringOn: Boolean = true,
        expiresIn: Long = 3_600,
        var unreadable: Boolean = false,
        /** Whether the room takes the credential it is given; false is a signed credential the store would not keep. */
        var keeps: Boolean = true,
    ) : RenewalHost {
        val room = savedRoom()
        private var expiresAt = now + expiresIn
        var quietAsked = 0
        val kept = mutableListOf<String>()
        var published: Pair<List<AtRiskRoom>, Boolean>? = null
        val notified = mutableListOf<List<String>>()
        var cancelled = 0

        override fun account() = account
        override suspend fun runWithQuietSigner(account: NostrAccount, block: suspend (ParticipantSigner) -> Unit): Boolean {
            quietAsked++
            block(quietSigner ?: return false)
            return true
        }
        override fun rooms(now: Long): RoomsReading? = if (unreadable) null else RoomsReading(ringOn, mapOf(
            room.id to (room to RenewalCandidate(room.id, true, room.participant, false,
                if (ringOn) CallRingMode.RING else CallRingMode.NOTHING, expiresAt, chosenMode = CallRingMode.RING)),
        ))
        override fun keep(roomId: String, identity: RoomIdentity): Boolean {
            if (!keeps) return false
            kept += roomId; expiresAt = now + RING_CREDENTIAL_TTL
            return true
        }
        override fun publish(atRisk: List<AtRiskRoom>, ringingOff: Boolean) { published = atRisk to ringingOff }
        override fun notify(names: List<String>) { notified += names }
        override fun cancelNotice() { cancelled++ }
    }

    private class TimedOutSigner(key: ByteArray) : ParticipantSigner {
        private val local = LocalSigner(key)
        override val pubkey = local.pubkey
        override val method = "nip55"
        override suspend fun sign(kind: Int, createdAt: Long, tags: List<List<String>>, content: String): NostrEvent =
            throw SignerTimeoutException("My Signet didn't answer. Open it, unlock it, then try again.")
        override suspend fun nip44Encrypt(peer: String, plaintext: String) = local.nip44Encrypt(peer, plaintext)
        override suspend fun nip44Decrypt(peer: String, payload: String) = local.nip44Decrypt(peer, payload)
    }

    private fun nip55() = NostrAccount(me.pubkey, "nip55", signerPackage = "com.example.signer")

    @Test fun `a signer that needs a screen still gets the notice again`() = runTest {
        val host = FakeHost(Result.success(nip55()), quietSigner = null)
        renewQuietlyVia(host, now)
        assertEquals(1, host.quietAsked)
        assertEquals(listOf(listOf("Untitled test")), host.notified)
        assertEquals(listOf("Untitled test"), host.published!!.first.map { it.name })
    }

    @Test fun `a locked signer ends in the notice, not in silence`() = runTest {
        val host = FakeHost(Result.success(nip55()), quietSigner = LockedSigner(key))
        renewQuietlyVia(host, now)
        assertEquals(emptyList(), host.kept)
        assertEquals(listOf(listOf("Untitled test")), host.notified)
    }

    @Test fun `a signer that times out tells the person who pressed the button, and settles first`() = runTest {
        val host = FakeHost(Result.success(nip55()), quietSigner = null)
        val error = kotlin.test.assertFailsWith<SignerTimeoutException> { renewRooms(host, TimedOutSigner(key), now) }
        assertEquals("My Signet didn't answer. Open it, unlock it, then try again.", error.message)
        assertEquals(emptyList(), host.kept)
        assertEquals(listOf(listOf("Untitled test")), host.notified, "the banner's answer and the notice are right either way")
    }

    @Test fun `a signer that refuses is named to the person who pressed the button`() = runTest {
        // A refusal the signer gives without a screen comes back every time: "try again" would loop.
        val host = FakeHost(Result.success(nip55()), quietSigner = null)
        val outcome = renewRooms(host, LockedSigner(key), now)
        assertEquals(RenewalOutcome(0, "The signer is locked."), outcome)
        assertEquals(emptyList(), host.kept)
        assertEquals(listOf("Untitled test"), host.published!!.first.map { it.name }, "the banner stays")
    }

    @Test fun `a credential signed but not kept is not counted, and the room stays at risk`() = runTest {
        val host = FakeHost(Result.success(nip55()), quietSigner = null, keeps = false)
        assertEquals(RenewalOutcome(0, null), renewRooms(host, me, now))
        assertEquals(listOf("Untitled test"), host.published!!.first.map { it.name })
    }

    @Test fun `a signer that answers counts the room it renewed`() = runTest {
        val host = FakeHost(Result.success(nip55()), quietSigner = null)
        assertEquals(RenewalOutcome(1, null), renewRooms(host, me, now))
        assertEquals(emptyList(), host.published!!.first)
    }

    @Test fun `the store says whether it kept a renewed credential`() = runTest {
        val rooms = RoomRepository(MemoryStorage())
        val saved = savedRoom()
        rooms.save(saved)
        // The room's own account and device, for a week: kept, and what the room now holds.
        val renewed = saved.identity(now, me, RING_CREDENTIAL_TTL, RING_CREDENTIAL_RENEW_BELOW)
        assertTrue(keepRenewed(rooms, saved.id, renewed))
        assertEquals(now + RING_CREDENTIAL_TTL, rooms.get(saved.id)!!.keptCredentialExpiry(now))
        // Another account's credential for the same room changes nothing, so it is not counted.
        val stranger = PrimaryIdentity.createWith(AccountSigner(Entropy.bytes(32)), saved.id, now + 2 * RING_CREDENTIAL_TTL, now)
        assertFalse(keepRenewed(rooms, saved.id, stranger))
        assertEquals(now + RING_CREDENTIAL_TTL, rooms.get(saved.id)!!.keptCredentialExpiry(now))
        // Nor does a room that has gone.
        assertFalse(keepRenewed(rooms, "f".repeat(64), renewed))
    }

    @Test fun `a timeout in the quiet path ends the attempt without crashing the background loop`() = runTest {
        val host = FakeHost(Result.success(nip55()), quietSigner = TimedOutSigner(key))
        renewQuietlyVia(host, now)
        assertEquals(listOf(listOf("Untitled test")), host.notified)
    }

    @Test fun `a bunker is never asked quietly, and the notice follows the rooms`() = runTest {
        val host = FakeHost(Result.success(NostrAccount(me.pubkey, "bunker", bunkerUri = "bunker://x")), quietSigner = me)
        renewQuietlyVia(host, now)
        assertEquals(0, host.quietAsked)
        assertEquals(listOf(listOf("Untitled test")), host.notified)
    }

    private fun bunker(pubkey: String = me.pubkey) = NostrAccount(pubkey, "bunker", bunkerUri = "bunker://x")

    @Test fun `a bunker on screen renews a room days before it would be at risk`() = runTest {
        val host = FakeHost(Result.success(bunker()), quietSigner = null, expiresIn = RING_CREDENTIAL_RENEW_BELOW - 60)
        assertEquals(RenewalOutcome(1), renewBunkerVia(host, me, now))
        assertEquals(listOf(host.room.id), host.kept)
        assertEquals(emptyList(), host.notified)
    }

    @Test fun `a bunker is not asked while nothing is due, or for an account that is not its own`() = runTest {
        // TimedOutSigner stands for any contact at all: asking it would come back as an outcome.
        val fresh = FakeHost(Result.success(bunker()), quietSigner = null, expiresIn = RING_CREDENTIAL_RENEW_BELOW + 60)
        assertNull(renewBunkerVia(fresh, TimedOutSigner(key), now))
        assertNull(renewBunkerVia(FakeHost(Result.success(nip55()), quietSigner = null), TimedOutSigner(key), now))
        assertNull(renewBunkerVia(FakeHost(Result.success(bunker("f".repeat(64))), quietSigner = null), TimedOutSigner(key), now))
        assertNull(renewBunkerVia(FakeHost(Result.success(null), quietSigner = null), TimedOutSigner(key), now))
    }

    @Test fun `a bunker that does not answer or refuses says why, without throwing`() = runTest {
        val silent = FakeHost(Result.success(bunker()), quietSigner = null)
        assertEquals("My Signet didn't answer. Open it, unlock it, then try again.", renewBunkerVia(silent, TimedOutSigner(key), now)!!.signerRefusal)
        assertEquals(listOf("Untitled test"), silent.published!!.first.map { it.name }, "the banner stays")
        val refusing = FakeHost(Result.success(bunker()), quietSigner = null)
        assertEquals(RenewalOutcome(0, "The signer is locked."), renewBunkerVia(refusing, LockedSigner(key), now))
    }

    @Test fun `a renewal that is cancelled stops, and is not taken for a room that would not renew`() = runTest {
        val host = FakeHost(Result.success(bunker()), quietSigner = null)
        val cancelled = object : ParticipantSigner by me {
            override suspend fun sign(kind: Int, createdAt: Long, tags: List<List<String>>, content: String): NostrEvent =
                throw kotlinx.coroutines.CancellationException("gone")
        }
        kotlin.test.assertFailsWith<kotlinx.coroutines.CancellationException> { renewRooms(host, cancelled, now) }
        assertNull(host.published)
    }

    @Test fun `an account that cannot be read still says which rooms cannot ring`() = runTest {
        val host = FakeHost(Result.failure(IllegalStateException("storage")), quietSigner = me)
        renewQuietlyVia(host, now)
        assertEquals(0, host.quietAsked)
        assertEquals(listOf(listOf("Untitled test")), host.notified)
        assertEquals(1, host.published!!.first.size)
    }

    @Test fun `nobody signed in means nothing is waiting on a signer`() = runTest {
        val host = FakeHost(Result.success(null), quietSigner = me)
        renewQuietlyVia(host, now)
        assertEquals(emptyList(), host.notified)
        assertEquals(emptyList(), host.published!!.first)
        assertEquals(1, host.cancelled)
    }

    @Test fun `a signer that answers renews the room and clears the notice`() = runTest {
        val host = FakeHost(Result.success(nip55()), quietSigner = me)
        renewQuietlyVia(host, now)
        assertTrue(host.room.viaAccount)
        assertEquals(listOf(host.room.id), host.kept)
        assertEquals(emptyList(), host.notified)
        assertEquals(emptyList(), host.published!!.first)
        assertEquals(1, host.cancelled)
    }

    @Test fun `the foreground looks again without bringing a dismissed notice back`() {
        val host = FakeHost(Result.success(nip55()), quietSigner = null)
        settle(host, now, post = false)
        assertEquals(emptyList(), host.notified)
        assertEquals(1, host.published!!.first.size, "the banner still has its answer")
        val fine = FakeHost(Result.success(nip55()), quietSigner = null, expiresIn = 3 * 86_400)
        settle(fine, now, post = false)
        assertEquals(1, fine.cancelled, "and the notice goes once nothing is wrong")
    }

    @Test fun `rooms that cannot be read change nothing`() {
        val host = FakeHost(Result.success(nip55()), quietSigner = null, unreadable = true)
        assertEquals(emptyList(), settle(host, now, post = true))
        assertEquals(null, host.published)
        assertEquals(0, host.cancelled)
    }

    @Test fun `ringing switched off is published, and is not a signer problem`() {
        val host = FakeHost(Result.success(nip55()), quietSigner = null, ringOn = false)
        settle(host, now, post = true)
        assertEquals(emptyList(), host.published!!.first)
        assertTrue(host.published!!.second)
        assertEquals(emptyList(), host.notified)
        val on = FakeHost(Result.success(nip55()), quietSigner = null, ringOn = true, expiresIn = 3 * 86_400)
        settle(on, now, post = true)
        assertFalse(on.published!!.second)
    }

    @Test fun `a signer closing after sign out must not republish the previous account notice`() = runTest {
        val host = FakeHost(Result.success(bunker()), quietSigner = null)
        val closed = object : ParticipantSigner by me {
            override suspend fun sign(kind: Int, createdAt: Long, tags: List<List<String>>, content: String): NostrEvent {
                host.account = Result.success(null)
                throw SignerException("The signer connection was closed.")
            }
        }
        renewBunkerVia(host, closed, now)
        assertTrue(host.notified.isEmpty(), "Published after sign-out: ${host.notified}")
    }

    @Test fun `a later room switched to nearby while signing the first is not sent to a bunker`() = runTest {
        val base = FakeHost(Result.success(bunker()), quietSigner = null)
        val second = savedRoom("Now nearby only")
        var nearby = false
        val host = object : RenewalHost by base {
            override fun rooms(now: Long): RoomsReading {
                val reading = requireNotNull(base.rooms(now))
                val candidate = reading.rooms.values.single().second.copy(roomId = second.id, excluded = nearby)
                return RoomsReading(true, reading.rooms + (second.id to (second to candidate)))
            }
        }
        var calls = 0
        val changing = object : ParticipantSigner by me {
            override suspend fun sign(kind: Int, createdAt: Long, tags: List<List<String>>, content: String): NostrEvent {
                calls++
                nearby = true
                return me.sign(kind, createdAt, tags, content)
            }
        }
        renewBunkerVia(host, changing, now)
        assertEquals(1, calls)
    }


    @Test fun switchingOffRingingWhileABunkerSignsDropsTheLateResponse() = runTest {
        val host = FakeHost(Result.success(bunker()), quietSigner = null)
        val slow = object : ParticipantSigner by me {
            override suspend fun sign(kind: Int, createdAt: Long, tags: List<List<String>>, content: String): NostrEvent {
                host.ringOn = false
                return me.sign(kind, createdAt, tags, content)
            }
        }
        assertEquals(0, renewBunkerVia(host, slow, now)!!.renewed)
        assertTrue(host.kept.isEmpty())
    }
}
