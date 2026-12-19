package dev.forgesworn.kithmoot.media

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class PeerHandoverTest {
    @Test fun `a second repair cannot adopt a new join and hide the first retiring link`() = runTest {
        class Peer(val join: Int)
        val closed = mutableListOf<Peer>()
        val retiring = PeerHandover<Peer>(backgroundScope, closed::add)
        val links = LinkTable<Peer>()
        val a = Peer(1)
        val b = Peer(1)
        links.put("peer", b)
        retiring.replace("peer", a, b, true, 20_000)
        val c = Peer(b.join)
        val latestJoin = 2
        links.put("peer", c)
        retiring.replace("peer", b, c, true, 20_000) { previous, next ->
            links.isCurrent("peer", next) && previous.join == next.join && next.join == latestJoin
        }
        assertEquals(listOf(b), closed)
        assertNotEquals(latestJoin, links["peer"]?.join)
        links.remove("peer")?.let { closed.add(it) }
        retiring.remove("peer")
        assertEquals(listOf(b, c, a), closed)
        assertTrue(retiring.snapshot().isEmpty())
    }

    @Test fun `a stop or rejoin between swap and retirement cannot restore old media`() = runTest {
        for (stop in listOf(true, false)) {
            val closed = mutableListOf<Any>()
            val retiring = PeerHandover<Any>(backgroundScope, closed::add)
            val links = LinkTable<Any>()
            val old = Any()
            val replacement = Any()
            links.put("peer", replacement)
            if (stop) {
                links.clear()
                retiring.clear()
            } else {
                links.remove("peer")
                retiring.remove("peer")
                links.put("peer", Any())
            }
            retiring.replace("peer", old, replacement, true, 20_000) { _, next -> links.isCurrent("peer", next) }
            assertEquals(listOf(old), closed)
            assertTrue(retiring.snapshot().isEmpty())
        }
    }

    @Test fun `different attendance cannot inherit a node grace period`() = runTest {
        val closed = mutableListOf<String>()
        val retiring = PeerHandover<String>(backgroundScope, closed::add)
        retiring.replace("peer", "join1", "join2", true, 20_000) { previous, next -> previous == next }
        assertEquals(listOf("join1"), closed)
        assertTrue(retiring.snapshot().isEmpty())
    }


    @Test fun `working media retires one second after its current replacement connects`() = runTest {
        val closed = mutableListOf<Any>(); val handover = PeerHandover<Any>(backgroundScope, closed::add)
        val old = Any(); val fresh = Any()
        handover.replace("peer", old, fresh, true, 20_000); runCurrent()
        assertTrue(handover.owns("peer", old)); assertTrue(closed.isEmpty())
        handover.connected("peer", fresh); runCurrent(); advanceTimeBy(999); runCurrent()
        assertTrue(closed.isEmpty()); advanceTimeBy(1); runCurrent()
        assertEquals(listOf(old), closed); assertTrue(handover.snapshot().isEmpty())
    }
    @Test fun `repeated repairs retain one old transport and never extend its deadline`() = runTest {
        val closed = mutableListOf<Any>(); val handover = PeerHandover<Any>(backgroundScope, closed::add)
        val old = Any(); val first = Any(); val second = Any()
        handover.replace("peer", old, first, true, 20_000); runCurrent(); advanceTimeBy(19_000)
        handover.replace("peer", first, second, false, 20_000)
        handover.connected("peer", first); runCurrent()
        assertEquals(listOf(first), closed); assertEquals(listOf("peer" to old), handover.snapshot())
        advanceTimeBy(1_000); runCurrent(); assertEquals(listOf(first, old), closed)
        assertTrue(handover.snapshot().isEmpty())
    }
    @Test fun `removal closes retained media immediately and timers cannot close it twice`() = runTest {
        val closed = mutableListOf<Any>(); val handover = PeerHandover<Any>(backgroundScope, closed::add)
        val old = Any(); val other = Any()
        handover.replace("peer", old, Any(), true, 20_000)
        handover.replace("other", other, Any(), true, 20_000); runCurrent()
        handover.remove("peer"); assertEquals(listOf(old), closed)
        handover.clear(); advanceTimeBy(30_000); runCurrent()
        assertEquals(listOf(old, other), closed)
    }
    @Test fun `unconnected peers close immediately and grace cannot exceed the old login lifetime`() = runTest {
        val closed = mutableListOf<Any>(); val handover = PeerHandover<Any>(backgroundScope, closed::add)
        val failed = Any(); val old = Any()
        handover.replace("failed", failed, Any(), false, 20_000); assertEquals(listOf(failed), closed)
        handover.replace("peer", old, Any(), true, 500); runCurrent(); advanceTimeBy(500); runCurrent()
        assertEquals(listOf(failed, old), closed)
    }
}
