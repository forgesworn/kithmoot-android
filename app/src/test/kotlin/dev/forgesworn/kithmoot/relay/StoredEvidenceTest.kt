package dev.forgesworn.kithmoot.relay

import dev.forgesworn.kithmoot.protocol.*
import dev.forgesworn.kithmoot.support.FakeSocketFactory
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class StoredEvidenceTest {
    private val filter = listOf(Filter(kinds = listOf(10002)))
    private val event = Events.sign(ByteArray(32) { 6 }, 10002, 1_800_000_000, listOf(listOf("r", "wss://x.example")), "")

    @Test fun everyRelayEndingEmptyIsEvidenceOfAbsence() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(listOf("wss://one", "wss://two"), sockets, backgroundScope, writeRelays = emptySet())
        pool.start(); runCurrent(); sockets.openAll()
        val result = async { pool.queryWithEvidence(filter, 10_000, 1_000) }
        runCurrent()
        val id = sockets.opened.first().requestedSubscriptions().single()
        sockets.opened[0].deliverRaw("""["EOSE","$id"]""")
        runCurrent(); assertFalse(result.isCompleted)
        sockets.opened[1].deliverRaw("""["EOSE","$id"]""")
        val evidence = result.await()
        assertEquals(setOf("wss://one", "wss://two"), evidence.answered)
        assertTrue(evidence.failed.isEmpty() && evidence.closed.isEmpty() && evidence.events.isEmpty())
        pool.stop()
    }

    @Test fun aSilentRelayIsReportedAsFailedAtTheDeadlineAndKeepsWhatArrived() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(listOf("wss://one", "wss://two"), sockets, backgroundScope, writeRelays = emptySet())
        pool.start(); runCurrent(); sockets.openAll()
        val result = async { pool.queryWithEvidence(filter, 5_000, 1_000) }
        runCurrent()
        val id = sockets.opened.first().requestedSubscriptions().single()
        sockets.opened[0].deliverEvent(id, event); sockets.opened[0].deliverRaw("""["EOSE","$id"]""")
        advanceTimeBy(5_001); runCurrent()
        val evidence = result.await()
        assertEquals(setOf("wss://one"), evidence.answered)
        assertEquals(setOf("wss://two"), evidence.failed)
        assertEquals(listOf(event), evidence.events)
        pool.stop()
    }

    @Test fun closedIsNeitherAnAnswerNorAFailureAndADroppedRelayIsAFailure() = runTest {
        val sockets = FakeSocketFactory()
        val urls = listOf("wss://one", "wss://two", "wss://three")
        val pool = RelayPool(urls, sockets, backgroundScope, writeRelays = emptySet())
        pool.start(); runCurrent(); sockets.openAll()
        val result = async { pool.queryWithEvidence(filter, 10_000, 1_000) }
        runCurrent()
        val id = sockets.opened.first().requestedSubscriptions().single()
        sockets.opened[0].deliverRaw("""["EOSE","$id"]""")
        sockets.opened[1].deliverRaw("""["CLOSED","$id","auth-required: sign in"]""")
        sockets.opened[2].drop()
        val evidence = result.await()
        assertEquals(setOf("wss://one"), evidence.answered)
        assertEquals(setOf("wss://two"), evidence.closed)
        assertEquals(setOf("wss://three"), evidence.failed)
        pool.stop()
    }

    @Test fun aRelayThatNeverOpensIsAFailureNotSkipped() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(listOf("wss://one", "wss://two"), sockets, backgroundScope, writeRelays = emptySet())
        pool.start(); runCurrent()
        sockets.opened[0].open()          // wss://two stays unopened
        val result = async { pool.queryWithEvidence(filter, 10_000, 1_000) }
        advanceTimeBy(1_001); runCurrent()
        val id = sockets.opened[0].requestedSubscriptions().single()
        sockets.opened[0].deliverRaw("""["EOSE","$id"]""")
        advanceTimeBy(10_000); runCurrent()
        val evidence = result.await()
        assertEquals(setOf("wss://one"), evidence.answered)
        assertEquals(setOf("wss://two"), evidence.failed)
        pool.stop()
    }
}
