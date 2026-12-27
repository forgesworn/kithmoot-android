package dev.forgesworn.kithmoot.relay

import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.support.FakeSocketFactory
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** How a pool answers a relay that asks it to slow down or to stop. */
@OptIn(ExperimentalCoroutinesApi::class)
class RelayPoolRefusalTest {
    private val one = "wss://one.example"
    private val two = "wss://two.example"

    private fun event(id: String, kind: Int) = NostrEvent(kind = kind, createdAt = 1799995000,
        tags = listOf(listOf("d", "room")), content = "opaque", pubkey = "aa".repeat(32), id = id, sig = "cc".repeat(64))

    /** Past any hold: the longest first hold plus its resume jitter. */
    private val pastFirstHold = RelayGate.FIRST_HOLD_MS + 5_001

    @Test fun `a rate limit holds writes to that relay, dropping heartbeats and keeping the rest for the lift`() = runTest {
        val sockets = FakeSocketFactory()
        val gate = RelayGate()
        val pool = RelayPool(listOf(one, two), sockets, backgroundScope, now = { currentTime }, random = Random(1), gate = gate)
        pool.start(); runCurrent(); sockets.openAll(); runCurrent()
        val first = event("01".repeat(32), 1464)
        pool.publish(first); runCurrent()
        val limited = sockets.forUrl(one).single()
        limited.deliverRaw("""["OK","${first.id}",false,"ERROR: rate-limited: slow down"]"""); runCurrent()
        assertTrue(gate.isHeld(one, currentTime))

        val heartbeat = event("02".repeat(32), 20461)
        val bell = event("03".repeat(32), 1464)
        pool.publish(heartbeat); pool.publish(bell); runCurrent()
        assertEquals(1, limited.publishedFrames().size, "Nothing more reaches the relay while it holds us off")
        assertEquals(3, sockets.forUrl(two).single().publishedFrames().size, "The other relay carries on")

        advanceTimeBy(pastFirstHold); runCurrent()
        val after = limited.publishedFrames()
        assertEquals(2, after.size, "The held bell goes once the hold lifts; the heartbeat was dropped")
        assertTrue(after.last().contains(bell.id))
        assertFalse(after.any { it.contains(heartbeat.id) })
        pool.stop()
    }

    @Test fun `a held relay is not reachable and a confirmed send is not offered to it`() = runTest {
        val sockets = FakeSocketFactory()
        val gate = RelayGate()
        val pool = RelayPool(listOf(one), sockets, backgroundScope, now = { currentTime }, random = Random(1), gate = gate)
        pool.start(); runCurrent(); sockets.openAll(); runCurrent()
        assertTrue(pool.reachable())
        gate.rateLimited(one, currentTime)
        assertFalse(pool.reachable())
        supervisorScope {
            val result = async { pool.publishConfirmed(event("04".repeat(32), 1460), 15_000) }
            runCurrent()
            assertFailsWith<PublicationNotOfferedException> { result.await() }
        }
        assertTrue(sockets.opened.single().publishedFrames().isEmpty())
        pool.stop()
    }

    @Test fun `the hold is shared by every pool on the phone`() = runTest {
        val sockets = FakeSocketFactory()
        val gate = RelayGate()
        val room = RelayPool(listOf(one), sockets, backgroundScope, now = { currentTime }, random = Random(1), gate = gate)
        val account = RelayPool(listOf(one), sockets, backgroundScope, now = { currentTime }, random = Random(2), gate = gate)
        room.start(); account.start(); runCurrent(); sockets.openAll(); runCurrent()
        val first = event("05".repeat(32), 1464)
        room.publish(first); runCurrent()
        sockets.opened[0].deliverRaw("""["OK","${first.id}",false,"rate-limited: too fast"]"""); runCurrent()
        account.publish(event("06".repeat(32), 20461)); runCurrent()
        assertTrue(sockets.opened[1].publishedFrames().isEmpty())
        room.stop(); account.stop()
    }

    @Test fun `a NOTICE about rate limits holds the relay`() = runTest {
        val sockets = FakeSocketFactory()
        val gate = RelayGate()
        val pool = RelayPool(listOf(one), sockets, backgroundScope, now = { currentTime }, random = Random(1), gate = gate)
        pool.start(); runCurrent(); sockets.openAll(); runCurrent()
        sockets.opened.single().deliverRaw("""["NOTICE","Too many requests, slow down"]"""); runCurrent()
        assertTrue(gate.isHeld(one, currentTime))
        sockets.opened.single().deliverRaw("""["NOTICE","This relay is moderated"]""")
        pool.stop()
    }

    @Test fun `bothy's lagged-reader NOTICE reconnects and keeps a node room's only relay`() = runTest {
        val sockets = FakeSocketFactory()
        val gate = RelayGate()
        val pool = RelayPool(listOf(one), sockets, backgroundScope, now = { currentTime }, random = Random(1), gate = gate)
        pool.start(); runCurrent(); sockets.openAll(); runCurrent()
        val collector = backgroundScope.launch { pool.subscribe(listOf(Filter(kinds = listOf(1460)))).collect { } }
        runCurrent()
        val lagged = sockets.opened.single()
        assertEquals(1, lagged.requestedSubscriptions().size)
        // bothyd's frame, word for word, then it closes the socket.
        lagged.deliverRaw("""["NOTICE","rate-limited: reader fell behind; reconnect and query again"]"""); runCurrent()
        assertFalse(gate.isHeld(one, currentTime))
        lagged.drop()
        advanceTimeBy(5_000); runCurrent()
        sockets.opened.drop(1).forEach { it.open() }; runCurrent()
        assertEquals(2, sockets.forUrl(one).size, "Dialled again")
        assertEquals(1, sockets.forUrl(one).last().requestedSubscriptions().size, "The room's read is asked for again")
        val sent = event("07".repeat(32), 1464)
        pool.publish(sent); runCurrent()
        assertTrue(sockets.forUrl(one).last().publishedFrames().any { it.contains(sent.id) }, "Writes go straight out")
        collector.cancel(); pool.stop()
    }

    @Test fun `a subscription refused for good is not sent again on reconnect`() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(listOf(one, two), sockets, backgroundScope, now = { currentTime }, random = Random(1), gate = RelayGate())
        pool.start(); runCurrent(); sockets.openAll(); runCurrent()
        val collector = backgroundScope.launch { pool.subscribe(listOf(Filter(kinds = listOf(1460)))).collect { } }
        runCurrent()
        val first = sockets.forUrl(one).single()
        val id = first.requestedSubscriptions().single()
        first.deliverRaw("""["CLOSED","$id","ERROR: blocked: not on the allow list"]""")
        sockets.forUrl(two).single().deliverRaw("""["CLOSED","$id","auth-required: sign in first"]""")
        runCurrent()
        sockets.opened.toList().forEach { it.drop() }
        advanceTimeBy(5_000); runCurrent()
        sockets.opened.drop(2).forEach { it.open() }; runCurrent()
        assertTrue(sockets.forUrl(one).last().requestedSubscriptions().isEmpty(), "blocked: is not asked again")
        assertTrue(sockets.forUrl(two).last().requestedSubscriptions().isEmpty(), "auth-required: with no grant is not asked again")
        collector.cancel(); pool.stop()
    }

    @Test fun `a subscription closed for a rate limit is sent again when the hold lifts`() = runTest {
        val sockets = FakeSocketFactory()
        val gate = RelayGate()
        val pool = RelayPool(listOf(one), sockets, backgroundScope, now = { currentTime }, random = Random(1), gate = gate)
        pool.start(); runCurrent(); sockets.openAll(); runCurrent()
        val collector = backgroundScope.launch { pool.subscribe(listOf(Filter(kinds = listOf(1460)))).collect { } }
        runCurrent()
        val socket = sockets.opened.single()
        val id = socket.requestedSubscriptions().single()
        socket.deliverRaw("""["CLOSED","$id","rate-limited: too many subscriptions"]"""); runCurrent()
        // A new subscription while held waits too.
        val second = backgroundScope.launch { pool.subscribe(listOf(Filter(kinds = listOf(1464)))).collect { } }
        runCurrent()
        assertEquals(listOf(id), socket.requestedSubscriptions())
        advanceTimeBy(pastFirstHold); runCurrent()
        assertEquals(3, socket.requestedSubscriptions().size)
        assertTrue(id in socket.requestedSubscriptions().drop(1))
        collector.cancel(); second.cancel(); pool.stop()
    }

    @Test fun `an event refused for good is not offered to that relay again`() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(listOf(one, two), sockets, backgroundScope, now = { currentTime }, random = Random(1), gate = RelayGate())
        pool.start(); runCurrent(); sockets.openAll(); runCurrent()
        val retirement = event("07".repeat(32), 1461)
        pool.publish(retirement); runCurrent()
        sockets.forUrl(one).single().deliverRaw("""["OK","${retirement.id}",false,"pow: difficulty 28 required"]"""); runCurrent()
        pool.publish(retirement); runCurrent()
        assertEquals(1, sockets.forUrl(one).single().publishedFrames().size)
        assertEquals(2, sockets.forUrl(two).single().publishedFrames().size)
        pool.stop()
    }

    @Test fun `Retry reoffers exactly the restricted chat event while automatic offers and holds remain blocked`() = runTest {
        val sockets = FakeSocketFactory()
        val gate = RelayGate()
        val pool = RelayPool(listOf(one), sockets, backgroundScope, now = { currentTime }, random = Random(1), gate = gate)
        pool.start(); runCurrent(); sockets.openAll(); runCurrent()
        val chat = event("10".repeat(32), 1460)
        val socket = sockets.opened.single()
        suspend fun offer(retry: Boolean = false) =
            pool.publishConfirmedBounded(chat, pool.publicationGeneration(), chat.createdAt + 60,
                { true }, 15_000, retryRestricted = retry)

        val original = async { offer() }
        runCurrent()
        socket.deliverRaw("""["OK","${chat.id}",false,"ERROR: restricted: writes temporarily unavailable"]""")
        assertFalse(original.await())
        assertFailsWith<PublicationNotOfferedException> { offer() }
        assertEquals(1, socket.publishedFrames().size)

        gate.rateLimited(one, currentTime)
        assertFailsWith<PublicationNotOfferedException> { offer(retry = true) }
        advanceTimeBy(pastFirstHold); runCurrent()
        assertEquals(1, socket.publishedFrames().size)

        val retry = async { offer(retry = true) }
        runCurrent()
        assertEquals(listOf(socket.publishedFrames().first(), socket.publishedFrames().first()), socket.publishedFrames())
        socket.deliverRaw("""["OK","${chat.id}",true,""]""")
        assertTrue(retry.await())
        assertFalse(gate.eventStopped(one, chat.id))
        pool.stop()
    }

    @Test fun `Retry leaves a hard refusal in force even after a stale restricted refusal`() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(listOf(one), sockets, backgroundScope, now = { currentTime }, random = Random(1), gate = RelayGate())
        pool.start(); runCurrent(); sockets.openAll(); runCurrent()
        val chat = event("11".repeat(32), 1460)
        val socket = sockets.opened.single()
        val original = async { pool.publishConfirmed(chat) }
        runCurrent()
        socket.deliverRaw("""["OK","${chat.id}",false,"blocked: banned"]""")
        socket.deliverRaw("""["OK","${chat.id}",false,"restricted: offline"]""")
        assertFalse(original.await())
        assertFailsWith<PublicationNotOfferedException> {
            pool.publishConfirmedBounded(chat, pool.publicationGeneration(), chat.createdAt + 60,
                { true }, 15_000, retryRestricted = true)
        }
        assertEquals(1, socket.publishedFrames().size)
        pool.stop()
    }

    @Test fun `a refused upgrade is not redialled until the hold lifts`() = runTest {
        val sockets = FakeSocketFactory()
        val gate = RelayGate()
        val pool = RelayPool(listOf(one), sockets, backgroundScope, now = { currentTime }, random = Random(1), gate = gate)
        pool.start(); runCurrent()
        sockets.opened.single().drop(RelayRefusal.httpCloseReason(503)); runCurrent()
        assertTrue(gate.isHeld(one, currentTime))
        pool.reconnect(networkChanged = true); runCurrent()
        advanceTimeBy(RelayGate.FIRST_HOLD_MS - 1_000); runCurrent()
        assertEquals(1, sockets.opened.size, "No dial while the relay holds us off")
        advanceTimeBy(10_000); runCurrent()
        assertEquals(2, sockets.opened.size)
        pool.stop()
    }

    @Test fun `a healthy socket that drops is redialled after 1 to 2 s, never at once`() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(listOf(one), sockets, backgroundScope, now = { currentTime }, random = Random(1), gate = RelayGate())
        pool.start(); runCurrent(); sockets.openAll(); runCurrent()
        advanceTimeBy(20_000); runCurrent()
        sockets.opened.single().drop(); runCurrent()
        advanceTimeBy(999); runCurrent()
        assertEquals(1, sockets.opened.size)
        advanceTimeBy(1_002); runCurrent()
        assertEquals(2, sockets.opened.size)
        pool.stop()
    }

    @Test fun `publishTo offers only to the relays named and acknowledgedBy reports who said OK`() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(listOf(one, two), sockets, backgroundScope, now = { currentTime }, random = Random(1), gate = RelayGate())
        pool.start(); runCurrent(); sockets.openAll(); runCurrent()
        val retirement = event("08".repeat(32), 1461)
        pool.publishTo(retirement, setOf(two)); runCurrent()
        assertTrue(sockets.forUrl(one).single().publishedFrames().isEmpty())
        sockets.forUrl(two).single().deliverOk(retirement.id, true); runCurrent()
        assertEquals(setOf(two), pool.acknowledgedBy(retirement.id))
        pool.stop()
    }

    /** The quickest relay to connect can be one closed to strangers. */
    @Test fun `a refusal from the first relay to connect does not speak for the ones still connecting`() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(listOf(one, two), sockets, backgroundScope, now = { currentTime }, random = Random(1), gate = RelayGate())
        pool.start(); runCurrent()
        val invitation = event("0a".repeat(32), 1463)
        val saved = async { pool.publishAsRelaysConnect(invitation, 15_000) }
        runCurrent()
        val closed = sockets.forUrl(one).single(); closed.open(); runCurrent()
        closed.deliverRaw("""["OK","${invitation.id}",false,"auth-required: this relay is for members"]"""); advanceTimeBy(500); runCurrent()
        assertFalse(saved.isCompleted)
        val willing = sockets.forUrl(two).single(); willing.open(); runCurrent()
        assertEquals(1, willing.publishedFrames().size)
        willing.deliverRaw("""["OK","${invitation.id}",true,""]"""); advanceTimeBy(100); runCurrent()
        assertTrue(saved.await())
        pool.stop()
    }

    @Test fun `every relay refusing is a refusal, without waiting out the time`() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(listOf(one, two), sockets, backgroundScope, now = { currentTime }, random = Random(1), gate = RelayGate())
        pool.start(); runCurrent(); sockets.openAll(); runCurrent()
        val invitation = event("0b".repeat(32), 1463)
        val started = currentTime
        val saved = async { pool.publishAsRelaysConnect(invitation, 15_000) }
        runCurrent()
        for (url in listOf(one, two)) sockets.forUrl(url).single().deliverRaw("""["OK","${invitation.id}",false,"blocked: not here"]""")
        assertFalse(saved.await())
        assertTrue(currentTime - started < 1_000)
        pool.stop()
    }

    /** Somebody told only that it "could not be saved" would try the same relays again. */
    @Test fun `one relay refusing and the rest never connecting is still a refusal`() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(listOf(one, two), sockets, backgroundScope, now = { currentTime }, random = Random(1), gate = RelayGate())
        pool.start(); runCurrent()
        val invitation = event("0c".repeat(32), 1463)
        val saved = async { pool.publishAsRelaysConnect(invitation, 15_000) }
        runCurrent()
        val closed = sockets.forUrl(one).single(); closed.open(); runCurrent()
        closed.deliverRaw("""["OK","${invitation.id}",false,""]"""); advanceTimeBy(14_000); runCurrent()
        assertFalse(saved.isCompleted)
        advanceTimeBy(1_100); runCurrent()
        assertFalse(saved.await())
        pool.stop()
    }

    @Test fun `no relay answering at all is not called a refusal`() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(listOf(one, two), sockets, backgroundScope, now = { currentTime }, random = Random(1), gate = RelayGate())
        pool.start(); runCurrent()
        val saved = async { runCatching { pool.publishAsRelaysConnect(event("0d".repeat(32), 1463), 15_000) } }
        advanceTimeBy(15_100); runCurrent()
        assertTrue(saved.await().exceptionOrNull() is PublicationUnconfirmedException)
        pool.stop()
    }

    @Test fun `only a reason that means nothing was kept, from every relay asked, counts as refused outright`() = runTest {
        suspend fun answered(vararg answers: String): Boolean {
            val sockets = FakeSocketFactory()
            val pool = RelayPool(listOf(one, two).take(answers.size), sockets, backgroundScope, now = { currentTime }, random = Random(1), gate = RelayGate())
            pool.start(); runCurrent(); sockets.openAll(); runCurrent()
            val rekey = event("0a".repeat(32), 1462)
            return supervisorScope {
                val result = async { pool.publishConfirmed(rekey, 15_000) }
                runCurrent()
                answers.forEachIndexed { at, answer ->
                    sockets.forUrl(listOf(one, two)[at]).single().deliverRaw("""["OK","${rekey.id}",$answer]""")
                }
                runCurrent()
                assertFalse(result.await())
                pool.refusedOutright(rekey.id).also { pool.stop() }
            }
        }
        for (prefix in listOf("auth-required", "blocked", "banned", "invalid", "pow", "rate-limited", "restricted"))
            assertTrue(answered("false,\"$prefix: no\""), prefix)
        assertTrue(answered("false,\"ERROR: blocked: no\""))
        assertTrue(answered("false,\"blocked: no\"", "false,\"rate-limited: no\""))
        // The relay may hold it, or does not say.
        assertFalse(answered("false,\"error: could not write\""))
        assertFalse(answered("false,\"duplicate: have it\""))
        assertFalse(answered("false,\"no thanks\""))
        assertFalse(answered("false,\"\""))
        assertFalse(answered("false,\"blocked: no\"", "false,\"error: could not write\""))
    }

    @Test fun `a key change that ends the wait, no answer, and a new offer are not an outright refusal`() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(listOf(one, two), sockets, backgroundScope, now = { currentTime }, random = Random(1), gate = RelayGate())
        pool.start(); runCurrent(); sockets.openAll(); runCurrent()
        val rekey = event("0b".repeat(32), 1462)
        fun refuse(url: String) = sockets.forUrl(url).single().deliverRaw("""["OK","${rekey.id}",false,"invalid: no"]""")
        supervisorScope {
            val interrupted = async { pool.publishConfirmed(rekey, 15_000) }
            runCurrent(); refuse(one); runCurrent()
            pool.beginRekey(); runCurrent()
            assertFalse(interrupted.await())
            assertFalse(pool.refusedOutright(rekey.id), "one relay had not answered when the key change began")
            pool.completeRekey()

            val refused = async { pool.publishConfirmed(rekey, 15_000) }
            runCurrent(); refuse(one); refuse(two); runCurrent()
            assertFalse(refused.await())
            assertTrue(pool.refusedOutright(rekey.id))

            val again = async { pool.publishConfirmed(rekey, 15_000) }
            runCurrent()
            assertFalse(pool.refusedOutright(rekey.id), "offered again, so the old answer no longer stands")
            advanceTimeBy(15_001); runCurrent()
            assertTrue(again.isCancelled)
            assertFalse(pool.refusedOutright(rekey.id))
        }
        pool.stop()
    }
}
