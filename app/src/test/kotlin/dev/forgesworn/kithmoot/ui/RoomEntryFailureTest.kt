package dev.forgesworn.kithmoot.ui

import dev.forgesworn.kithmoot.account.SignerException
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.epoch.RoomRekeyBinding
import dev.forgesworn.kithmoot.epoch.RoomRekeyLedger
import dev.forgesworn.kithmoot.relay.RoomRoute
import dev.forgesworn.kithmoot.storage.MemoryStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RoomEntryFailureTest {
    @Test
    fun `a signer refusal remains actionable at room entry`() {
        assertEquals(
            "Cambium declined to sign.",
            roomEntryFailureMessage(SignerException("Cambium declined to sign.")),
        )
    }

    @Test
    fun `an unknown failure does not expose implementation detail`() {
        assertEquals(
            "The room could not be opened. Try again.",
            roomEntryFailureMessage(IllegalStateException("private detail")),
        )
    }

    @Test fun `entry diagnostics contain code locations but no private messages`() {
        val nested = IllegalArgumentException("private signer bearer and source bytes")
        val failure = IllegalStateException("private saved data", nested)
        val diagnostic = roomEntryFailureDiagnostic(failure)
        assertTrue(diagnostic.contains("java.lang.IllegalStateException"))
        assertTrue(diagnostic.contains("java.lang.IllegalArgumentException"))
        assertTrue(diagnostic.contains("RoomEntryFailureTest"))
        assertFalse(diagnostic.contains("private saved data"))
        assertFalse(diagnostic.contains("private signer bearer and source bytes"))
        assertFalse(diagnostic.contains("signer bearer"))
        assertEquals("The room could not be opened. Try again.", roomEntryFailureMessage(failure))
    }

    @Test fun `cyclic causes cannot produce unbounded diagnostics`() {
        val one = IllegalStateException("private one")
        val two = IllegalArgumentException("private two", one)
        one.initCause(two)
        val diagnostic = roomEntryFailureDiagnostic(one)
        assertEquals(4, diagnostic.split(" <- ").size)
        assertFalse(diagnostic.contains("private"))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `timeout during room entry is treated as a failure and releases active courier ledger`() = runTest {
        val room = "11".repeat(32)
        val authority = Schnorr.publicKeyHex(ByteArray(32) { 2 })
        val device = Schnorr.publicKeyHex(ByteArray(32) { 4 })
        val binding = RoomRekeyBinding(room, authority, device, null, listOf("wss://node.example"), RoomRoute.INTERNET)
        val storage = MemoryStorage()
        var ledger: RoomRekeyLedger? = RoomRekeyLedger(storage, binding, { 1_000L }, createIfMissing = true)
        var shownError: String? = null
        var cancelled = false
        var opened = false
        try {
            withTimeout(50) {
                delay(200)
            }
            opened = true
        } catch (e: Exception) {
            if (isRoomEntryCancellation(e, isActive)) {
                cancelled = true
                throw e
            }
            ledger?.close()
            ledger = null
            shownError = roomEntryFailureMessage(e)
        } finally {
            if (!opened && ledger != null) {
                withContext(NonCancellable) { ledger?.close(); ledger = null }
            }
        }
        assertFalse(cancelled, "TimeoutCancellationException while coroutine is active must not be rethrown as cancellation")
        assertEquals("The room could not be opened. Try again.", shownError)
        assertEquals("released", RoomRekeyLedger.withInactiveOwner(binding.owner) { "released" })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `explicit cancellation propagates and closes under NonCancellable`() = runTest {
        val room = "22".repeat(32)
        val authority = Schnorr.publicKeyHex(ByteArray(32) { 2 })
        val device = Schnorr.publicKeyHex(ByteArray(32) { 4 })
        val binding = RoomRekeyBinding(room, authority, device, null, listOf("wss://node.example"), RoomRoute.INTERNET)
        var ledger: RoomRekeyLedger? = RoomRekeyLedger(MemoryStorage(), binding, { 1_000L }, createIfMissing = true)
        var sawCancellation = false
        val job = launch {
            try {
                delay(10_000)
            } catch (e: Exception) {
                if (isRoomEntryCancellation(e, isActive)) {
                    sawCancellation = true
                    throw e
                }
            } finally {
                if (!isActive) withContext(NonCancellable) { ledger?.close(); ledger = null }
            }
        }
        testScheduler.runCurrent()
        job.cancel(CancellationException("stopped by person"))
        job.join()
        assertTrue(sawCancellation)
        assertEquals("released", RoomRekeyLedger.withInactiveOwner(binding.owner) { "released" })
    }

    @Test
    fun `a nearby join nobody answered says which part went unanswered`() {
        val words = dev.forgesworn.kithmoot.session.LiveEntryUnansweredException.Reason.entries.map {
            roomEntryFailureMessage(dev.forgesworn.kithmoot.session.LiveEntryUnansweredException(it))
        }
        assertEquals(3, words.distinct().size)
        // Each try is a new request, so letting somebody in after they gave up does nothing: the try comes first.
        assertTrue(words.last().indexOf("Try again") in 0 until words.last().indexOf("tap Let in"))
    }
}
