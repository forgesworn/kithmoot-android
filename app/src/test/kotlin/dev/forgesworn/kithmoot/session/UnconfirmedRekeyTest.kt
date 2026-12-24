package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.epoch.EpochVault
import dev.forgesworn.kithmoot.protocol.KIND_ROOM_REKEY
import dev.forgesworn.kithmoot.protocol.KIND_ROOM_REKEY_SHARD
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.protocol.RekeyNotice
import dev.forgesworn.kithmoot.relay.PublicationNotOfferedException
import dev.forgesworn.kithmoot.relay.PublicationUnconfirmedException
import dev.forgesworn.kithmoot.storage.MemoryStorage
import dev.forgesworn.kithmoot.support.FakeRelay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The maker turns the room's key and no relay says it kept it. A relay may hold the event all the
 * same, and members may have followed it, so a second try sends the same signed event: a second
 * key for the same epoch would split the room between the two.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class UnconfirmedRekeyTest {
    private val room = Fixtures.room()
    private val roomSecret = ByteArray(32) { 7 }
    private val authoritySecret = Fixtures.key(40)
    private val authority = Schnorr.publicKeyHex(authoritySecret)
    private val makerIdentity = Fixtures.primary(room, 1, 2)

    private fun vault() = EpochVault(MemoryStorage(), MemoryStorage()).also { it.initialise(room.roomId, authority, roomSecret, 0) }

    private fun commit(vault: EpochVault, event: NostrEvent, notice: RekeyNotice): EpochGateResult {
        val durable = requireNotNull(vault.get(room.roomId))
        if (notice.catchUp) vault.beginCatchUp(room.roomId, durable.currentEpoch, notice, event.id, null, 0)
        else vault.beginTransition(room.roomId, durable.currentEpoch, notice, event.id, null, 0)
        vault.activate(room.roomId, notice.epoch, 0)
        return EpochGateResult.COMMITTED
    }

    private suspend fun TestScope.joined(relay: FakeRelay, identity: PrimaryIdentity,
        gate: (suspend (NostrEvent, RekeyNotice) -> EpochGateResult)? = null): RoomSession {
        val vault = vault()
        return session(room, identity, relay, authority = authority,
            epochGate = gate ?: { event, notice -> commit(vault, event, notice) }).also { it.join(); runCurrent() }
    }

    private suspend fun RoomSession.turnKey(maxBytes: Int? = null): Int =
        if (maxBytes == null) rekeyScheduled(authoritySecret, emptyList())
        else rekeyScheduled(authoritySecret, emptyList(), maxBytes)

    private fun FakeRelay.keysOffered(): List<String> = offered.filter { it.kind == KIND_ROOM_REKEY }.map { it.id }

    @Test fun `a try after a lost answer sends the same signed key, so nobody is split off`() = runTest {
        val relay = FakeRelay()
        val maker = joined(relay, makerIdentity)
        val member = joined(relay, Fixtures.primary(room, 5, 6))
        // A relay kept it, and the answer never came. The maker's own copy is lost with it.
        var kept: NostrEvent? = null
        relay.onConfirmedSend = { event -> kept = event; throw PublicationUnconfirmedException() }
        assertFailsWith<RekeyUnconfirmedException> { maker.turnKey() }
        assertEquals(0, maker.epochKeys().epoch)

        relay.onConfirmedSend = null
        assertEquals(1, maker.turnKey())
        runCurrent()
        assertEquals(listOf(kept!!.id, kept!!.id), relay.keysOffered())
        assertEquals(maker.epochKeys().id, member.epochKeys().id)
        assertIs<RoomEpochState.Active>(maker.epochState.value)
        // The next change is a new key for the next epoch.
        assertEquals(2, maker.turnKey())
        assertNotEquals(kept!!.id, relay.keysOffered().last())
    }

    @Test fun `no answer in time is said as a failure rather than ending as a cancellation`() = runTest {
        val relay = FakeRelay().apply { timesOut = true }
        val maker = joined(relay, makerIdentity)
        supervisorScope {
            val turning = async { maker.turnKey() }
            val error = assertFailsWith<Exception> { turning.await() }
            assertTrue(error !is CancellationException, "a timeout left as a cancellation shows no error at all")
            assertIs<RekeyUnconfirmedException>(error)
        }
        relay.timesOut = false
        assertEquals(1, maker.turnKey())
        assertEquals(1, relay.keysOffered().distinct().size)
    }

    @Test fun `stopping the change part way keeps the signed key for the next try`() = runTest {
        val relay = FakeRelay()
        val maker = joined(relay, makerIdentity)
        relay.onConfirmedSend = { noAnswer() }
        supervisorScope {
            val turning = async { maker.turnKey() }
            runCurrent()
            turning.cancel()
            assertFailsWith<CancellationException> { turning.await() }
        }
        relay.onConfirmedSend = null
        assertEquals(1, maker.turnKey())
        assertEquals(2, relay.keysOffered().size)
        assertEquals(1, relay.keysOffered().distinct().size)
    }

    @Test fun `hearing the new key back from a relay while waiting for its answer counts as confirmed`() = runTest {
        val relay = FakeRelay()
        val maker = joined(relay, makerIdentity)
        val member = joined(relay, Fixtures.primary(room, 5, 6))
        relay.onConfirmedSend = { event -> publish(event); noAnswer() }
        assertEquals(1, maker.turnKey())
        runCurrent()
        assertEquals(maker.epochKeys().id, member.epochKeys().id)
        assertIs<RoomEpochState.Active>(maker.epochState.value)
        assertEquals(1, relay.keysOffered().size)
    }

    @Test fun `a phone nearby echoing the new key is not a relay keeping it, and the next try still sends it`() = runTest {
        val relay = FakeRelay().apply { receiptConfirms = false }
        val maker = joined(relay, makerIdentity)
        relay.onConfirmedSend = { event -> publish(event); throw PublicationUnconfirmedException() }
        assertFailsWith<RekeyUnconfirmedException> { maker.turnKey() }
        runCurrent()
        // The echo carried this phone to the new key, which no relay is known to hold.
        assertEquals(1, maker.epochKeys().epoch)
        val movedTo = maker.epochKeys().id

        relay.onConfirmedSend = null
        assertEquals(1, maker.turnKey())
        runCurrent()
        assertEquals(2, relay.keysOffered().size)
        assertEquals(1, relay.keysOffered().distinct().size)
        assertEquals(movedTo, maker.epochKeys().id)
    }

    @Test fun `a key every relay refused outright is signed afresh next time`() = runTest {
        val relay = FakeRelay()
        val maker = joined(relay, makerIdentity)
        relay.onConfirmedSend = { event -> refusedOutright += event.id; false }
        assertFailsWith<RekeyUnconfirmedException> { maker.turnKey() }
        relay.onConfirmedSend = null
        assertEquals(1, maker.turnKey())
        assertEquals(2, relay.keysOffered().distinct().size)
    }

    @Test fun `a refusal that proves nothing keeps the signed key`() = runTest {
        val relay = FakeRelay().apply { confirmsPublications = false }
        val maker = joined(relay, makerIdentity)
        assertFailsWith<RekeyUnconfirmedException> { maker.turnKey() }
        relay.confirmsPublications = true
        assertEquals(1, maker.turnKey())
        assertEquals(1, relay.keysOffered().distinct().size)
    }

    @Test fun `a key offered once without an answer stays held when a later try is refused or not offered`() = runTest {
        val relay = FakeRelay()
        val maker = joined(relay, makerIdentity)
        relay.onConfirmedSend = { throw PublicationUnconfirmedException() }
        assertFailsWith<RekeyUnconfirmedException> { maker.turnKey() }
        relay.onConfirmedSend = { event -> refusedOutright += event.id; false }
        assertFailsWith<RekeyUnconfirmedException> { maker.turnKey() }
        relay.onConfirmedSend = { throw PublicationNotOfferedException() }
        assertFailsWith<RekeyUnconfirmedException> { maker.turnKey() }
        relay.onConfirmedSend = null
        assertEquals(1, maker.turnKey())
        assertEquals(1, relay.keysOffered().distinct().size)
    }

    @Test fun `every part is kept before the event that names them is offered`() = runTest {
        val relay = FakeRelay()
        val maker = joined(relay, makerIdentity)
        val members = (0 until 6).map { joined(relay, Fixtures.primary(room, 10 + 2 * it, 11 + 2 * it)) }
        runCurrent()
        relay.onConfirmedSend = { event -> if (event.kind == KIND_ROOM_REKEY_SHARD) false else error("offered before its parts were kept") }
        assertFailsWith<RekeyUnconfirmedException> { maker.turnKey(PARTS) }
        assertEquals(emptyList(), relay.keysOffered())
        relay.onConfirmedSend = { throw PublicationNotOfferedException() }
        assertFailsWith<RekeyUnconfirmedException> { maker.turnKey(PARTS) }
        assertEquals(emptyList(), relay.keysOffered())

        relay.offered.clear()
        relay.onConfirmedSend = null
        assertEquals(1, maker.turnKey(PARTS))
        runCurrent()
        assertTrue(relay.offered.size > 1, "this room's key needs parts at this size")
        assertEquals(KIND_ROOM_REKEY, relay.offered.last().kind)
        assertTrue(relay.offered.dropLast(1).all { it.kind == KIND_ROOM_REKEY_SHARD })
        members.forEach { assertEquals(maker.epochKeys().id, it.epochKeys().id) }
    }

    @Test fun `a phone that could not save the new key tries the same one again without sending it twice`() = runTest {
        val relay = FakeRelay()
        val vault = vault()
        var full = true
        val maker = joined(relay, makerIdentity) { event, notice -> if (full) error("disk full") else commit(vault, event, notice) }
        val member = joined(relay, Fixtures.primary(room, 5, 6))
        val error = assertFailsWith<Exception> { maker.turnKey() }
        assertTrue(error !is RekeyUnconfirmedException, "a relay did keep it")
        full = false
        assertEquals(1, maker.turnKey())
        runCurrent()
        assertEquals(1, relay.keysOffered().size)
        assertEquals(maker.epochKeys().id, member.epochKeys().id)
        assertIs<RoomEpochState.Active>(maker.epochState.value)
    }

    @Test fun `a held key is dropped once another key took its epoch`() = runTest {
        val relay = FakeRelay()
        val maker = joined(relay, makerIdentity)
        // The same maker's other phone. Each seals a new key to the devices it has heard, so let both be heard.
        val elsewhere = joined(relay, Fixtures.primary(room, 1, 24))
        advanceTimeBy(600_001)
        runCurrent()
        relay.onConfirmedSend = { throw PublicationUnconfirmedException() }
        assertFailsWith<RekeyUnconfirmedException> { maker.turnKey() }
        relay.onConfirmedSend = null
        assertEquals(1, elsewhere.turnKey())
        runCurrent()
        assertEquals(1, maker.epochKeys().epoch)

        assertEquals(2, maker.turnKey())
        runCurrent()
        assertEquals(3, relay.keysOffered().distinct().size)
        assertEquals(maker.epochKeys().id, elsewhere.epochKeys().id)
    }

    @Test fun `leaving lets go of a key that was never confirmed`() = runTest {
        val relay = FakeRelay()
        val maker = joined(relay, makerIdentity)
        relay.onConfirmedSend = { throw PublicationUnconfirmedException() }
        assertFailsWith<RekeyUnconfirmedException> { maker.turnKey() }
        assertTrue(maker.holdsUnconfirmedRekey)
        maker.leave()
        assertTrue(!maker.holdsUnconfirmedRekey)
    }

    private companion object { const val PARTS = 4200 }
}
