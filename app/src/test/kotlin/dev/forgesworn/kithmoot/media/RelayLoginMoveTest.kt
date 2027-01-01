package dev.forgesworn.kithmoot.media

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class RelayLoginMoveTest {
    @Test fun connectedPeersTakeDifferentTurnsEvenWhenTheirLoginsArriveAtDifferentTimes() {
        val first = "0123".padEnd(64, '0')
        val second = "abce".padEnd(64, '0')
        assertEquals(6_773L, relayLoginDelayMs(first, second, true, 5_500))
        assertEquals(2_773L, relayLoginDelayMs(second, first, true, 5_500))
        for (split in listOf(-5_000, -2_000, 0, 2_000, 3_500, 8_000)) {
            val a = 10_000L
            val b = a + split
            val left = relayLoginDelayMs(first, second, true, a)
            val right = relayLoginDelayMs(second, first, true, b)
            assertTrue(kotlin.math.abs((a + left) - (b + right)) >= 4_000)
            assertTrue(left in 0L..7_999L && right in 0L..7_999L)
        }
        assertEquals(2_000L, relayLoginDelayMs(first, second, false, 5_500))
        assertEquals(0L, relayLoginDelayMs(second, first, false, 5_500))
    }

    /** A call on the relay whose login has just been replaced. */
    private class Call(private val scope: TestScope) {
        var ufrag = "old"
        var selected: SelectedLocal? = SelectedLocal("relay", "old")
        var current = true
        var waiting = false
        val restarts = mutableListOf<Long>()
        var onRestart: () -> Unit = {}
        val job = scope.launch {
            moveToRelayLogin("old", { scope.currentTime }, { current }, { selected }, { ufrag }, { waiting }) {
                restarts += scope.currentTime
                onRestart()
            }
        }
        fun move(to: String) { ufrag = to; selected = SelectedLocal("relay", to) }
    }

    @Test fun `a call on the relay restarts at once and stops asking when it has moved`() = runTest {
        val call = Call(this)
        call.onRestart = { call.ufrag = "new" }
        runCurrent()
        assertEquals(listOf(0L), call.restarts)
        advanceTimeBy(3_000)
        assertTrue(call.job.isActive, "a new generation is not enough while the old allocation still carries the call")
        call.move("new")
        advanceTimeBy(1_001)
        assertFalse(call.job.isActive)
        assertEquals(1, call.restarts.size)
    }

    @Test fun `a restart declined behind another offer is asked for again until it is taken`() = runTest {
        val call = Call(this)
        advanceTimeBy(4_500)
        assertEquals(5, call.restarts.size)
        call.onRestart = { call.move("new") }
        advanceTimeBy(2_000)
        assertEquals(6, call.restarts.size)
        assertFalse(call.job.isActive)
    }

    @Test fun `a call that stays on the old allocation is restarted again`() = runTest {
        val call = Call(this)
        call.onRestart = { call.ufrag = "new${call.restarts.size}" }
        advanceTimeBy(LOGIN_MOVE_RETRY_MS - 1)
        assertEquals(listOf(0L), call.restarts)
        advanceTimeBy(1_001)
        assertEquals(listOf(0L, LOGIN_MOVE_RETRY_MS), call.restarts)
        // The first restart's generation was gathered with the new login too.
        call.selected = SelectedLocal("relay", "new1")
        advanceTimeBy(1_001)
        assertFalse(call.job.isActive)
    }

    @Test fun `the far end's restart moves both, so this side does not offer another`() = runTest {
        val call = Call(this)
        call.ufrag = "answer"
        advanceTimeBy(3_000)
        call.move("answer")
        advanceTimeBy(1_001)
        assertFalse(call.job.isActive)
        assertEquals(emptyList(), call.restarts)
    }

    @Test fun `a far end's restart that never moves this side is followed by our own`() = runTest {
        val call = Call(this)
        call.ufrag = "answer"
        advanceTimeBy(LOGIN_MOVE_RETRY_MS + 1)
        assertEquals(listOf(LOGIN_MOVE_RETRY_MS), call.restarts)
        call.job.cancel()
    }

    @Test fun `a direct call is left alone`() = runTest {
        for (type in listOf("host", "srflx", "prflx")) {
            val call = Call(this)
            call.selected = SelectedLocal(type, "old")
            runCurrent()
            assertFalse(call.job.isActive)
            assertEquals(emptyList(), call.restarts)
        }
    }

    @Test fun `a stalled first connection gets the new relay before it has a selected candidate`() = runTest {
        val call = Call(this)
        call.waiting = true
        call.selected = null
        call.onRestart = { if (call.restarts.size == 2) call.ufrag = "new" }
        advanceTimeBy(3_000)
        assertEquals(listOf(0L, 1_000L), call.restarts)
        call.move("new")
        advanceTimeBy(1_001)
        assertFalse(call.job.isActive)
    }

    @Test fun `a late room login leaves a direct connection that won the race alone`() = runTest {
        val call = Call(this)
        call.waiting = true
        call.selected = SelectedLocal("host", "old")
        runCurrent()
        assertTrue(call.restarts.isEmpty())
        assertFalse(call.job.isActive)
    }

    @Test fun `a call that is down is left to the health ladder until it is back`() = runTest {
        val call = Call(this)
        call.selected = null
        advanceTimeBy(20_000)
        assertEquals(emptyList(), call.restarts)
        call.move("repaired")
        advanceTimeBy(1_001)
        assertFalse(call.job.isActive)
        assertEquals(emptyList(), call.restarts)
    }

    @Test fun `an engine that hides the candidate's generation restarts once`() = runTest {
        val call = Call(this)
        call.selected = SelectedLocal("relay", null)
        call.onRestart = { call.ufrag = "new" }
        advanceTimeBy(1_001)
        assertFalse(call.job.isActive)
        assertEquals(1, call.restarts.size)
    }

    @Test fun `it stops with the link and before the next login`() = runTest {
        val ended = Call(this)
        runCurrent()
        ended.current = false
        advanceTimeBy(1_001)
        assertFalse(ended.job.isActive)
        val stuck = Call(this)
        advanceTimeBy(LOGIN_MOVE_MAX_MS + 1_001)
        assertFalse(stuck.job.isActive)
    }

    @Test fun `decideLegacyIceRefresh leaves resting pairs alone unless a new relay is gained or cold offer is stuck`() {
        fun restingRecovery(): LegacyTransportRecovery = LegacyTransportRecovery().apply {
            for (start in listOf(0L, 14_000L, 28_000L)) {
                sample("failed", start)
                sample("failed", start + 6_000)
                sample("checking", start + 14_000)
                replaced()
            }
            sample("failed", 42_000)
            sample("failed", 48_000)
            sample("failed", 56_000)
        }

        val restingSameRenewal = restingRecovery()
        assertEquals(
            IceRefreshAction.NONE,
            decideLegacyIceRefresh(hasRelay = true, wakeResting = false, connected = false, coldLocalOffer = false, restingSameRenewal, 60_000),
        )
        assertTrue(restingSameRenewal.isResting(60_000))

        val restingWithdrawal = restingRecovery()
        assertEquals(
            IceRefreshAction.NONE,
            decideLegacyIceRefresh(hasRelay = false, wakeResting = false, connected = false, coldLocalOffer = false, restingWithdrawal, 60_000),
        )
        assertTrue(restingWithdrawal.isResting(60_000))

        val restingNewRelay = restingRecovery()
        assertEquals(
            IceRefreshAction.REBUILD,
            decideLegacyIceRefresh(hasRelay = true, wakeResting = true, connected = false, coldLocalOffer = false, restingNewRelay, 60_000),
        )
        assertFalse(restingNewRelay.isResting(60_000))

        val coldOfferNewRelay = LegacyTransportRecovery()
        assertEquals(
            IceRefreshAction.REBUILD,
            decideLegacyIceRefresh(hasRelay = true, wakeResting = true, connected = false, coldLocalOffer = true, coldOfferNewRelay, 5_000),
        )

        val connectedRenewal = LegacyTransportRecovery()
        assertEquals(
            IceRefreshAction.RESTART_ICE,
            decideLegacyIceRefresh(hasRelay = true, wakeResting = false, connected = true, coldLocalOffer = false, connectedRenewal, 5_000),
        )
        assertEquals(
            IceRefreshAction.RESTART_ICE,
            decideLegacyIceRefresh(hasRelay = true, wakeResting = false, connected = false, coldLocalOffer = false, connectedRenewal, 5_000),
        )
    }

    @Test fun `decideProfileTwoIceRefresh leaves resting pairs alone unless a new relay is gained`() {
        fun restingHealth(): PairHealth = PairHealth(HealthTiming(maxRebuilds = 1, restJitter = 0.0)) { 0.5 }.apply {
            reset(0)
            var t = 0L
            while (t <= 26_000L) {
                sample(t, mapOf("1" to "camera"), setOf("camera"), emptyList())
                t += 2_000L
            }
        }

        val restingRenewal = restingHealth()
        assertTrue(restingRenewal.resting)
        assertEquals(
            IceRefreshAction.NONE,
            decideProfileTwoIceRefresh(hasRelay = true, wakeResting = false, connected = false, restingRenewal, 28_000),
        )
        assertTrue(restingRenewal.resting)

        val restingWithdrawal = restingHealth()
        assertEquals(
            IceRefreshAction.NONE,
            decideProfileTwoIceRefresh(hasRelay = false, wakeResting = false, connected = false, restingWithdrawal, 28_000),
        )
        assertTrue(restingWithdrawal.resting)

        val restingNewRelay = restingHealth()
        assertEquals(
            IceRefreshAction.REBUILD,
            decideProfileTwoIceRefresh(hasRelay = true, wakeResting = true, connected = false, restingNewRelay, 28_000),
        )
        assertFalse(restingNewRelay.resting)

        val connectedRenewal = PairHealth()
        assertEquals(
            IceRefreshAction.MOVE_TO_RELAY,
            decideProfileTwoIceRefresh(hasRelay = true, wakeResting = false, connected = true, connectedRenewal, 10_000),
        )
        assertEquals(
            IceRefreshAction.MOVE_TO_RELAY,
            decideProfileTwoIceRefresh(hasRelay = true, wakeResting = true, connected = false, connectedRenewal, 10_000),
        )
    }
}
