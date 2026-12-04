package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.protocol.CallBell
import dev.forgesworn.kithmoot.protocol.CallBellState
import dev.forgesworn.kithmoot.protocol.CallMembership
import dev.forgesworn.kithmoot.protocol.KIND_CALL_BELL
import dev.forgesworn.kithmoot.protocol.KIND_ROSTER
import dev.forgesworn.kithmoot.protocol.Room
import dev.forgesworn.kithmoot.protocol.decodeCallBellEvent
import dev.forgesworn.kithmoot.support.FakeRelay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Whether another endpoint's say-so about a call still counts: only if it has
 * been heard from within [CALL_HEARD_SECONDS], or its media connection to this
 * device is up. A device that dropped without leaving goes on saying it is on
 * its call for the whole presence window, and pressing Call in that window
 * used to rejoin the dead call silently. Mirrors the web client's tests in
 * `src/session.test.ts`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CallHeardWindowTest {

    private val DEAD = "dead0dead0dead0dead0dead0dead0de"
    private val FRESH = "fe5dfe5dfe5dfe5dfe5dfe5dfe5dfe5d"

    /** No heartbeat and no sweep: a device is heard only when the test makes it say something. */
    private val quiet = Fixtures.QUIET

    private fun TestScope.seconds(): Long = currentTime / 1000

    private fun TestScope.bellsFrom(relay: FakeRelay, room: Room, device: String): List<CallBell> =
        relay.published.filter { it.kind == KIND_CALL_BELL }
            .mapNotNull { decodeCallBellEvent(it, room.roomId, room.roomKey, currentTime / 1000) }
            .filter { it.device == device }

    @Test
    fun `a call heard 44 seconds ago still counts and is joined without ringing`() = runTest {
        val room = Fixtures.room()
        val relay = FakeRelay()
        val bob = session(room, Fixtures.primary(room, 3, 4), relay, quiet, seed = 11)
        val alice = session(room, Fixtures.primary(room, 1, 2), relay, quiet)
        bob.join(); alice.join()
        advanceTimeBy(2_000); runCurrent()

        bob.setCall(CallMembership(DEAD, seconds()))
        advanceTimeBy(100); runCurrent()
        advanceTimeBy(43_900); runCurrent()

        assertEquals(listOf(DEAD), alice.calls().map { it.id })
        alice.setCall(CallMembership(DEAD, seconds()))
        advanceTimeBy(100); runCurrent()
        assertEquals(listOf(CallBellState.ANSWER), bellsFrom(relay, room, alice.identity.devicePubkey).map { it.state })
    }

    @Test
    fun `a call heard only 46 seconds ago is not offered and a new call starts and rings`() = runTest {
        val room = Fixtures.room()
        val relay = FakeRelay()
        val bob = session(room, Fixtures.primary(room, 3, 4), relay, quiet, seed = 11)
        val alice = session(room, Fixtures.primary(room, 1, 2), relay, quiet)
        val cy = session(room, Fixtures.primary(room, 5, 6), relay, quiet, seed = 13)
        bob.join(); alice.join(); cy.join()
        advanceTimeBy(2_000); runCurrent()

        bob.setCall(CallMembership(DEAD, seconds()))
        advanceTimeBy(100); runCurrent()
        advanceTimeBy(45_900); runCurrent()

        // Bob's entry is still in the roster, call and all: presence lapses later.
        assertEquals(DEAD, alice.participants.value.single { it.participant == bob.identity.participant }.call?.id)
        assertEquals(emptyList(), alice.calls())
        assertEquals(emptyList(), cy.calls())

        // Alice presses Call: a fresh call, rung as a start, which Cy sees as the room's one call.
        alice.setCall(CallMembership(FRESH, seconds()))
        advanceTimeBy(100); runCurrent()
        assertEquals(listOf(CallBellState.START), bellsFrom(relay, room, alice.identity.devicePubkey).map { it.state })
        assertEquals(listOf(FRESH), cy.calls().map { it.id })

        // Joining the dead call's id by hand rings a start too: nobody on it could be ringing.
        cy.setCall(CallMembership(DEAD, seconds()))
        advanceTimeBy(100); runCurrent()
        val bell = bellsFrom(relay, room, cy.identity.devicePubkey).last()
        assertEquals(CallBellState.START, bell.state)
        assertEquals(DEAD, bell.call.id)
    }

    @Test
    fun `a call restated in time is still heard past the first window`() = runTest {
        val room = Fixtures.room()
        val relay = FakeRelay()
        val bob = session(room, Fixtures.primary(room, 3, 4), relay, quiet, seed = 11)
        val alice = session(room, Fixtures.primary(room, 1, 2), relay, quiet)
        bob.join(); alice.join()
        advanceTimeBy(2_000); runCurrent()

        bob.setCall(CallMembership(DEAD, seconds()))
        advanceTimeBy(25_000); runCurrent()
        // Restated 25 seconds in, so still heard at 50.
        bob.announce()
        advanceTimeBy(25_000); runCurrent()
        assertEquals(listOf(DEAD), alice.calls().map { it.id })

        advanceTimeBy(21_000); runCurrent()
        assertEquals(emptyList(), alice.calls())
    }

    @Test
    fun `an endpoint whose media connection is up still counts past 45 seconds`() = runTest {
        val room = Fixtures.room()
        val relay = FakeRelay()
        val bobIdentity = Fixtures.primary(room, 3, 4)
        val bob = session(room, bobIdentity, relay, quiet, seed = 11)
        val alice = session(room, Fixtures.primary(room, 1, 2), relay, quiet)
        bob.join(); alice.join()
        advanceTimeBy(2_000); runCurrent()

        bob.setCall(CallMembership(DEAD, seconds()))
        advanceTimeBy(100); runCurrent()
        alice.mediaConnected = { it == bobIdentity.devicePubkey }
        advanceTimeBy(60_000); runCurrent()
        assertEquals(listOf(DEAD), alice.calls().map { it.id })

        // The connection goes too: now the ordinary window applies.
        alice.mediaConnected = { false }
        assertEquals(emptyList(), alice.calls())
    }

    @Test
    fun `a first sighting stamped 60 seconds ago does not count`() = runTest {
        val room = Fixtures.room()
        val relay = FakeRelay()
        relay.replays = true
        // Bob never answers a newcomer inside the test, so only the replay is heard.
        val bob = session(room, Fixtures.primary(room, 3, 4), relay, quiet.copy(announceJitterMs = 600_000), seed = 11)
        bob.join()
        advanceTimeBy(2_000); runCurrent()
        bob.setCall(CallMembership(DEAD, seconds()))
        advanceTimeBy(100); runCurrent()
        // A relay keeps only a device's latest presence, so it replays only that.
        val latest = relay.published.last { it.kind == KIND_ROSTER }
        relay.published.clear()
        relay.published += latest

        advanceTimeBy(60_000); runCurrent()
        val alice = session(room, Fixtures.primary(room, 1, 2), relay, quiet)
        alice.join()
        advanceTimeBy(100); runCurrent()

        // Present, since presence lasts 100 seconds, but stamped too long ago to be news.
        assertEquals(DEAD, alice.participants.value.single { it.participant == bob.identity.participant }.call?.id)
        assertEquals(emptyList(), alice.calls())
    }

    @Test
    fun `a first sighting stamped 30 seconds ago counts from its own stamp`() = runTest {
        val room = Fixtures.room()
        val relay = FakeRelay()
        relay.replays = true
        val bob = session(room, Fixtures.primary(room, 3, 4), relay, quiet.copy(announceJitterMs = 600_000), seed = 11)
        bob.join()
        advanceTimeBy(2_000); runCurrent()
        bob.setCall(CallMembership(DEAD, seconds()))
        advanceTimeBy(100); runCurrent()
        val latest = relay.published.last { it.kind == KIND_ROSTER }
        relay.published.clear()
        relay.published += latest

        advanceTimeBy(30_000); runCurrent()
        val alice = session(room, Fixtures.primary(room, 1, 2), relay, quiet)
        alice.join()
        advanceTimeBy(100); runCurrent()
        assertEquals(listOf(DEAD), alice.calls().map { it.id })

        // And it runs out 45 seconds after that stamp, not 45 after it was first seen.
        advanceTimeBy(16_000); runCurrent()
        assertEquals(emptyList(), alice.calls())
    }

    @Test
    fun `two missed heartbeats leave a call heard and presence outlasts the window`() {
        val timing = SessionTiming()
        // One lost or late heartbeat must never make a live call look dead: a
        // newcomer would be offered no call and start a second one beside it.
        assertTrue(CALL_HEARD_SECONDS * 1000 > 2 * timing.heartbeatIntervalMs)
        assertTrue(CALL_HEARD_SECONDS < timing.presenceTtlSeconds)
        assertEquals(CALL_HEARD_SECONDS, timing.callHeardSeconds)
        assertEquals(45L, CALL_HEARD_SECONDS)
    }
}
