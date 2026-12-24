package dev.forgesworn.kithmoot.media

import dev.forgesworn.kithmoot.protocol.NostrEvent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class ForwardedTurnsTest {
    private val fixture = ForwardedFixture()

    private inner class Owner(val test: TestScope) {
        val devices = mutableListOf<Device>()
        var most = 0
        inner class Device(n: Int, private val patience: Long?) {
            val key = n.toString(16).padStart(64, '0')
            /** How long this device did nothing, beyond the test's own time. */
            var slept = 0L
            var reaches = true
            var confirmed = true
            var tried = 0
            var here = true
            var begun = 0
            var keeping = false
            val turns = ForwardedTurns(fixture.node, "cd".repeat(16), key, fixture.authority, test.backgroundScope,
                { event: NostrEvent, current -> if (current()) deliver(this, event); tried++; confirmed }, { patience }, { other -> devices.single { it.key == other }.here },
                { begun++; keeping = true; most = maxOf(most, devices.count { it.keeping }); try { awaitCancellation() } finally { keeping = false } },
                { 1_900_000_000_000 + test.currentTime }, { test.currentTime + slept })
        }
        private fun deliver(from: Device, event: NostrEvent) { if (from.reaches) for (to in devices) if (to.reaches && to !== from) to.turns.receive(event) }
        fun device(patience: Long?) = Device(devices.size + 1, patience).also { devices += it; it.turns.start(); test.runCurrent() }
        fun pass(ms: Long) { test.advanceTimeBy(ms); test.runCurrent() }
        val keeping get() = devices.map { it.keeping }
    }

    @Test fun `one device keeps the call, and another takes over when it leaves`() = runTest {
        val o = Owner(this); val a = o.device(0); o.device(600)
        o.pass(60_000)
        assertEquals(listOf(true, false), o.keeping)
        a.turns.close(); o.pass(1000)
        assertEquals(listOf(false, true), o.keeping)
        // A device that comes later asks before it does anything.
        val c = o.device(0); o.pass(20_000)
        assertEquals(0, c.begun)
        assertEquals(1, o.most)
    }

    @Test fun `whoever began first goes on if two begin at once`() = runTest {
        val o = Owner(this); val a = o.device(0)
        a.reaches = false
        o.pass(1000)
        val b = o.device(300); o.pass(1000)
        assertEquals(listOf(true, true), o.keeping)
        a.reaches = true; o.pass(9000)
        assertEquals(listOf(true, false), o.keeping)
        assertEquals(1, a.begun)
        assertFalse(b.turns.keeping)
    }

    @Test fun `a device that slept, or could not be heard, does not take the call back`() = runTest {
        for (asleep in listOf(true, false)) {
            val o = Owner(this); val a = o.device(0); val b = o.device(500)
            o.pass(10_000)
            a.reaches = false
            o.pass(40_000)
            assertTrue(b.keeping)
            if (asleep) a.slept = 60_000 else { assertEquals(listOf(true, true), o.keeping); a.confirmed = false; o.pass(30_000); a.confirmed = true }
            a.reaches = true
            o.pass(30_000)
            assertEquals(listOf(false, true), o.keeping)
            assertEquals(1, b.begun)
            o.devices.forEach { it.turns.close() }
        }
    }

    @Test fun `a device that was cut off itself does not take a turn`() = runTest {
        val o = Owner(this); val a = o.device(0); val b = o.device(500)
        o.pass(10_000)
        val before = b.tried
        b.reaches = false; b.confirmed = false
        o.pass(60_000)
        // It keeps trying, and leaves room for everything else that the relay takes.
        assertTrue(b.tried - before in 8..15)
        b.reaches = true; b.confirmed = true
        o.pass(20_000)
        assertEquals(listOf(true, false), o.keeping)
        assertEquals(listOf(1, 0, 1), listOf(a.begun, b.begun, o.most))
    }

    @Test fun `nobody waits for a device that has left the room, and one that may not keep never does`() = runTest {
        val o = Owner(this); val a = o.device(0); o.device(500); o.device(null)
        o.pass(20_000)
        a.reaches = false; a.here = false
        o.pass(9500)
        assertEquals(listOf(false, true), o.keeping.drop(1).reversed())
        o.pass(60_000)
        assertFalse(o.devices.last().keeping)
    }
}
