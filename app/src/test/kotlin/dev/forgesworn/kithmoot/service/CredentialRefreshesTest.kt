package dev.forgesworn.kithmoot.service

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class CredentialRefreshesTest {
    @Test
    fun `stable account and rooms trigger once on startup then once per minute`() = runTest {
        val inputs = MutableStateFlow("alice" to listOf("room"))
        val checks = mutableListOf<Long>()
        backgroundScope.launch { credentialRefreshes(inputs).collect { checks.add(currentTime) } }
        advanceTimeBy(120_001)
        assertEquals(listOf(0L, 60_000L, 120_000L), checks)
    }

    @Test
    fun `account and room changes refresh immediately without resetting the periodic check`() = runTest {
        val start = MutableStateFlow(Triple("alice", listOf("room"), false))
        val checks = mutableListOf<Long>()
        val observer = backgroundScope.launch {
            credentialRefreshes(start.map { it.first to it.second }).collect { checks.add(currentTime) }
        }
        advanceTimeBy(10_000)
        start.value = Triple("alice", listOf("room"), true)
        advanceTimeBy(10_000)
        start.value = Triple("alice", listOf("room", "second"), true)
        advanceTimeBy(10_000)
        start.value = Triple("bob", listOf("room", "second"), true)
        advanceTimeBy(30_000)
        runCurrent()
        observer.cancel()
        advanceTimeBy(60_001)
        assertEquals(listOf(0L, 20_000L, 30_000L, 60_000L), checks)
    }
}
