package dev.forgesworn.kithmoot.ui

import dev.forgesworn.kithmoot.session.RekeyUnconfirmedException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** A switch to asking first that fails has to say so, and say which part failed. */
@OptIn(ExperimentalCoroutinesApi::class)
class AskFirstFailureTest {
    @Test fun `only a key no relay confirmed blames the connection`() {
        assertEquals("No relay confirmed the change. Check your connection, then try again.",
            askFirstRekeyFailure(RekeyUnconfirmedException()))
        assertEquals("This phone could not finish changing the room’s key. Try again.",
            askFirstRekeyFailure(IllegalStateException("This device could not follow the room's new key")))
    }

    @Test fun `a wait that runs out is a failure and not a cancellation`() = runTest {
        val error = assertFailsWith<Exception> { timeoutIsFailure { withTimeout(1_000) { awaitCancellation() } } }
        assertTrue(error !is CancellationException)
        assertEquals("kept", timeoutIsFailure { "kept" })
        assertFailsWith<IllegalArgumentException> { timeoutIsFailure { throw IllegalArgumentException("other") } }
    }

    @Test fun `being cancelled is still a cancellation`() = runTest {
        supervisorScope {
            val step = async { timeoutIsFailure { awaitCancellation() } }
            runCurrent()
            step.cancel()
            assertFailsWith<CancellationException> { step.await() }
        }
        // The caller's own limit ran out, so the caller hears it as its own.
        assertFailsWith<TimeoutCancellationException> { withTimeout(1_000) { timeoutIsFailure { awaitCancellation() } } }
    }
}
