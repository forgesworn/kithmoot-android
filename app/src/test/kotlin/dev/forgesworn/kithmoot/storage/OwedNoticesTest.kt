package dev.forgesworn.kithmoot.storage

import dev.forgesworn.kithmoot.protocol.Events
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.relay.RelayGate
import dev.forgesworn.kithmoot.relay.RelayPool
import dev.forgesworn.kithmoot.service.OwedNoticeSweep
import dev.forgesworn.kithmoot.support.FakeSocketFactory
import dev.forgesworn.kithmoot.session.Fixtures
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class OwedNoticesTest {
    private class Store : RoomStorage {
        var bytes: ByteArray? = null; var reads = 0
        override fun read() = bytes?.clone().also { reads++ }
        override fun write(value: ByteArray) { bytes = value.clone() }
        override fun reset() { bytes = null }
    }
    private val one = "wss://one.invalid/"; private val two = "wss://two.invalid/"
    private var at = 1_000L
    private val store = Store()
    private fun box() = OwedNotices(store, { at }, OwedNotices.Schedule())
    private fun notice(seed: Int, size: Int = 0): NostrEvent =
        Events.sign(Fixtures.key(seed), 1461, 900, listOf(listOf("d", "ab".repeat(32))), "x".repeat(size))

    @Test fun `each relay is asked until it has taken the notice, and the others are left alone`() {
        val box = box(); val event = notice(1)
        box.keep(listOf(event), listOf(one, two))
        assertEquals(listOf(one, two), box.due().single().relays)
        box.tried(listOf(event), mapOf(event.id to setOf(one)))
        assertTrue(box.due().isEmpty())
        at += OwedNotices.FIRST_PAUSE
        assertEquals(listOf(two), box().due().single().relays)
        box.tried(listOf(event), mapOf(event.id to setOf(two)))
        at += OwedNotices.LONGEST_PAUSE * 10
        assertTrue(box().due().isEmpty())
    }

    @Test fun `a room still saved here goes on offering a finished notice, which is not taken up again`() {
        val box = box(); val event = notice(1)
        box.keep(listOf(event), listOf(one)); box.tried(listOf(event), mapOf(event.id to setOf(one)))
        val finished = store.bytes!!.decodeToString()
        assertFalse(event.sig in finished, "A finished notice leaves only its id")
        box.keep(listOf(event), listOf(one))
        assertTrue(box().due().isEmpty()); assertEquals(finished, store.bytes!!.decodeToString())
    }

    @Test fun `pauses double to the longest, and being offline does not lengthen them`() {
        val box = box(); val event = notice(1); box.keep(listOf(event), listOf(one))
        repeat(50) { at += OwedNotices.FIRST_PAUSE; assertEquals(1, box.due().size); box.tried(listOf(event), null) }
        at += OwedNotices.FIRST_PAUSE
        var pause = OwedNotices.FIRST_PAUSE
        repeat(12) {
            assertEquals(1, box.due().size); box.tried(listOf(event), emptyMap())
            at += pause - 1; assertTrue(box.due().isEmpty(), "Asked again before $pause seconds"); at += 1
            pause = minOf(pause * 2, OwedNotices.LONGEST_PAUSE)
        }
    }

    @Test fun `a relay that never answers is given up on after a month, but a phone that was off has not tried yet`() {
        val box = box(); val event = notice(1); box.keep(listOf(event), listOf(one))
        at += OwedNotices.KEEP_SECONDS + 1
        repeat(OwedNotices.LEAST_TRIES) { assertEquals(1, box.due().size, "try $it"); box.tried(listOf(event), emptyMap()); at += OwedNotices.LONGEST_PAUSE }
        assertTrue(box.due().isEmpty())
    }

    @Test fun `a full list lets go of finished and then the oldest notices, and never refuses a new one`() {
        val box = box(); val events = (1..60).map { notice(it, 15_000) }
        for (event in events) { at += 1; box.keep(listOf(event), listOf(one)) }
        assertTrue(store.bytes!!.size <= OwedNotices.MOST_BYTES)
        val left = box.due().map { it.event.id }
        assertEquals(events.takeLast(left.size).map { it.id }, left); assertTrue(left.size in 25..40, "${left.size} left")
    }

    @Test fun `a sweep that looks every few seconds reads the list only when something is due`() {
        val box = box(); val event = notice(1); box.keep(listOf(event), listOf(one))
        box.tried(listOf(event), emptyMap())
        val reads = store.reads
        repeat(10) { at += 5; assertTrue(box.due().isEmpty()) }
        assertEquals(reads, store.reads)
    }

    @Test fun `a slow relay is waited for after a quick one has answered`() = runTest {
        val sockets = FakeSocketFactory(); val event = notice(1)
        val pool = RelayPool(listOf(one, two), sockets, backgroundScope, now = { currentTime }, gate = RelayGate())
        val answer = async { OwedNoticeSweep.offer(pool, listOf(one, two), listOf(event)) }
        runCurrent()
        sockets.forUrl(one).single().let { it.open(); runCurrent(); it.deliverOk(event.id, true) }
        advanceTimeBy(5_000); runCurrent(); assertFalse(answer.isCompleted)
        sockets.forUrl(two).single().let { it.open(); runCurrent(); assertEquals(1, it.publishedFrames().size); it.deliverOk(event.id, true) }
        advanceTimeBy(100); runCurrent()
        assertTrue(answer.isCompleted); assertEquals(setOf(one, two), answer.await()[event.id])
        pool.stop()
    }

    @Test fun `relays that never connect are waited for only so long`() = runTest {
        val sockets = FakeSocketFactory(); val event = notice(1)
        val pool = RelayPool(listOf(one), sockets, backgroundScope, now = { currentTime }, gate = RelayGate())
        val answer = async { OwedNoticeSweep.offer(pool, listOf(one), listOf(event)) }
        advanceTimeBy(15_100); runCurrent()
        assertTrue(answer.isCompleted); assertEquals(emptySet(), answer.await()[event.id])
        pool.stop()
    }
}
