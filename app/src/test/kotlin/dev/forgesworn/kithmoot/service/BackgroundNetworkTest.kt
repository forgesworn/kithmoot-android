package dev.forgesworn.kithmoot.service

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BackgroundNetworkTest {
    @Test fun `recover on a validated handover or return and ignore duplicate updates and stale loss`() = runTest {
        val network = BackgroundNetwork()
        network.capabilities(11, validated = true)
        var recoveries = 0
        val watch = network.onRecovery(backgroundScope) { recoveries++ }
        network.capabilities(11, validated = true)
        runCurrent()
        assertEquals(0, recoveries)

        network.capabilities(22, validated = true)
        network.lost(11)
        runCurrent()
        assertTrue(network.online)
        assertEquals(1, recoveries)

        network.capabilities(22, validated = false)
        runCurrent()
        assertFalse(network.online)
        assertEquals(1, recoveries)
        network.capabilities(22, validated = true)
        runCurrent()
        assertEquals(2, recoveries)

        network.lost(22)
        network.capabilities(33, validated = false)
        runCurrent()
        assertFalse(network.online)
        network.capabilities(33, validated = true)
        runCurrent()
        assertEquals(3, recoveries)
        network.blocked(33, true)
        assertFalse(network.online)
        network.blocked(22, false)
        network.capabilities(33, validated = true)
        assertFalse(network.online)
        network.blocked(33, false)
        network.blocked(33, false)
        runCurrent()
        assertTrue(network.online)
        assertEquals(4, recoveries)

        watch.cancel()
        network.capabilities(44, validated = true)
        runCurrent()
        assertEquals(4, recoveries)
    }
}
