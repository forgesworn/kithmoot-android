package dev.forgesworn.kithmoot.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ported from app/src/incoming-call.test.ts in the web client. */
class IncomingCallTrackerTest {
    private val call = IncomingCall("call-a", "alice")

    @Test
    fun `a call rings for a minute from when it started, and an older one not at all`() {
        val now = 1_000_000L
        assertEquals(RING_SECONDS, ringSecondsFor(now, now))
        assertEquals(RING_SECONDS - 20, ringSecondsFor(now - 20, now))
        assertEquals(1L, ringSecondsFor(now - (RING_SECONDS - 1), now))
        assertEquals(0L, ringSecondsFor(now - RING_SECONDS, now))
        assertEquals(0L, ringSecondsFor(now - 3_600, now))
        // A caller whose clock runs ahead has just started.
        assertEquals(RING_SECONDS, ringSecondsFor(now + 30, now))
    }

    @Test
    fun `rings every recipient device once for a new call`() {
        val phone = IncomingCallTracker()
        val laptop = IncomingCallTracker()
        assertEquals(IncomingCallChange.Ring(call), phone.update(call, false))
        assertEquals(IncomingCallChange.Ring(call), laptop.update(call, false))
        assertNull(phone.update(call, false))
        assertNull(laptop.update(call, false))
    }

    @Test
    fun `a call one of a person's devices is on rings none of their others, and answering on one stops the rest`() {
        // The caller's own other devices see their person on the call: joined.
        val callersPhone = IncomingCallTracker()
        assertNull(callersPhone.update(call, true))
        assertNull(callersPhone.update(call, true))
        // The person called rings on both devices until one of them answers,
        // and then neither rings again for that call.
        val phone = IncomingCallTracker()
        val laptop = IncomingCallTracker()
        assertEquals(IncomingCallChange.Ring(call), phone.update(call, false))
        assertEquals(IncomingCallChange.Ring(call), laptop.update(call, false))
        assertEquals(IncomingCallChange.Stop, laptop.update(call, true))
        assertEquals(IncomingCallChange.Stop, phone.update(call, true))
        assertNull(phone.update(call, false))
    }

    @Test
    fun `an answer elsewhere stops only the call it names`() {
        val tracker = IncomingCallTracker()
        val friends = IncomingCall("call-b", "carol")
        assertEquals(IncomingCallChange.Ring(friends), tracker.update(friends, false))
        assertNull(tracker.answeredElsewhere(call.id))
        assertEquals(IncomingCallChange.Stop, tracker.answeredElsewhere(friends.id))
        assertNull(tracker.update(friends, false))
    }

    @Test
    fun `an answer elsewhere that arrives before its start keeps the start from ringing`() {
        // Bells are separate events; nothing promises the start comes first.
        val tracker = IncomingCallTracker()
        assertNull(tracker.answeredElsewhere(call.id))
        assertNull(tracker.update(call, false))
    }

    @Test
    fun `a call's end stops only its own ring`() {
        val tracker = IncomingCallTracker()
        val friends = IncomingCall("call-b", "carol")
        assertEquals(IncomingCallChange.Ring(friends), tracker.update(friends, false))
        assertNull(tracker.ended(call.id))
        assertEquals(IncomingCallChange.Stop, tracker.ended(friends.id))
        assertNull(tracker.ended(friends.id))
    }

    @Test
    fun `another persons call still rings`() {
        val tracker = IncomingCallTracker()
        assertEquals(IncomingCallChange.Ring(call), tracker.update(call, false))
    }

    @Test
    fun `no notice for an own call this device has joined`() {
        val tracker = IncomingCallTracker()
        assertNull(tracker.update(call, true))
        assertNull(tracker.update(call, false))
    }

    @Test
    fun `the ring stops when this device joins or the call ends`() {
        val joining = IncomingCallTracker()
        joining.update(call, false)
        assertEquals(IncomingCallChange.Stop, joining.update(call, true))
        assertNull(joining.update(call, false))

        val ending = IncomingCallTracker()
        ending.update(call, false)
        assertEquals(IncomingCallChange.Stop, ending.update(null, false))
        assertNull(ending.update(null, false))
    }

    @Test
    fun `own and other calls each ring once`() {
        val tracker = IncomingCallTracker()
        val friends = IncomingCall("call-b", "carol")
        assertEquals(IncomingCallChange.Ring(call), tracker.update(call, false))
        // The ring replaces the notice, so the one stop that follows is the ring's.
        assertEquals(IncomingCallChange.Ring(friends), tracker.update(friends, false))
        assertEquals(IncomingCallChange.Stop, tracker.update(null, false))

        val next = IncomingCall("call-c", "alice")
        tracker.update(IncomingCall("call-d", "carol"), false)
        assertEquals(IncomingCallChange.Ring(next), tracker.update(next, false))
        assertEquals(IncomingCallChange.Stop, tracker.update(null, false))
    }

    @Test
    fun `returning to an own call already seen stops a ring for another call`() {
        val tracker = IncomingCallTracker()
        tracker.update(call, false)
        tracker.update(IncomingCall("call-b", "carol"), false)
        assertEquals(IncomingCallChange.Stop, tracker.update(call, false))
        assertNull(tracker.update(call, false))
    }

    @Test
    fun `reset stops the ring and permits it again`() {
        val tracker = IncomingCallTracker()
        tracker.update(call, false)
        assertEquals(IncomingCallChange.Stop, tracker.reset())
        assertEquals(IncomingCallChange.Ring(call), tracker.update(call, false))
    }

    @Test
    fun `stops when this device joins or the call ends`() {
        val tracker = IncomingCallTracker()
        tracker.update(call, false)
        assertEquals(IncomingCallChange.Stop, tracker.update(call, true))
        assertNull(tracker.update(call, false))

        val other = IncomingCall("call-b", "alice")
        assertEquals(IncomingCallChange.Ring(other), tracker.update(other, false))
        assertEquals(IncomingCallChange.Stop, tracker.update(null, false))
    }

    @Test
    fun `reset lets a newly opened room ring for its current call`() {
        val tracker = IncomingCallTracker()
        tracker.update(call, false)
        assertEquals(IncomingCallChange.Stop, tracker.reset())
        assertEquals(IncomingCallChange.Ring(call), tracker.update(call, false))
    }

    @Test
    fun `a call handled under one tracker stays handled under the next`() {
        // The room's ringing moves from the open room's tracker back to the
        // background listener's when KithMoot closes mid-call.
        HandledCalls.add("room-1", "call-a")
        assertTrue(HandledCalls.contains("room-1", "call-a"))
        assertFalse(HandledCalls.contains("room-2", "call-a"))
        assertFalse(HandledCalls.contains("room-1", "call-b"))
        val background = IncomingCallTracker()
        assertNull(background.update(call, HandledCalls.contains("room-1", call.id)))
    }

    @Test
    fun `handled calls keep only the most recent`() {
        repeat(100) { HandledCalls.add("room-x", "call-$it") }
        assertFalse(HandledCalls.contains("room-x", "call-0"))
        assertTrue(HandledCalls.contains("room-x", "call-99"))
    }

    @Test
    fun `a room this device was just on a call in stays quiet for a minute`() {
        HandledCalls.onCall("room-q", 1_000L)
        assertTrue(HandledCalls.justOnCall("room-q", 1_000L + QUIET_AFTER_CALL_MILLIS - 1))
        assertFalse(HandledCalls.justOnCall("room-q", 1_000L + QUIET_AFTER_CALL_MILLIS))
        assertFalse(HandledCalls.justOnCall("room-other", 1_000L))
    }

    // --- decideRing: what is held quiet, and for how long ------------------

    /** One presence update or bell through the decision and a tracker, as the coordinator runs it. */
    private fun ring(tracker: IncomingCallTracker, room: String, call: IncomingCall?, at: Long, joined: Boolean = false,
        here: Boolean = false, since: Long? = at / 1000): IncomingCallChange? {
        val decision = decideRing(room, call, joined, here, since, at)
        return tracker.update(call, joined || decision.handled)
    }

    @Test
    fun `another of your devices on a call does not hold this device's next call quiet`() {
        val room = "room-own-elsewhere"
        val tracker = IncomingCallTracker()
        // The laptop is on call-a; this phone is not.
        assertNull(ring(tracker, room, call, 1_000_000L, joined = true, here = false))
        assertNull(ring(tracker, room, null, 1_010_000L))
        // A different call straight after rings here.
        val next = IncomingCall("call-next-1", "bob")
        assertEquals(IncomingCallChange.Ring(next), ring(tracker, room, next, 1_020_000L))
    }

    @Test
    fun `this device just off a call keeps the next call quiet, and only for a while`() {
        val room = "room-just-on"
        val tracker = IncomingCallTracker()
        assertNull(ring(tracker, room, call, 2_000_000L, joined = true, here = true))
        val stray = IncomingCall("call-stray", "bob")
        val decision = decideRing(room, stray, joined = false, here = false, since = 2_010L, atMillis = 2_010_000L)
        assertEquals(RingDecision(true, KeptQuiet.JUST_ON_A_CALL, RING_SECONDS), decision)
        assertNull(tracker.update(stray, decision.handled))
        assertTrue(HandledCalls.heldQuiet(room, stray.id, 2_010_000L + QUIET_MARK_MILLIS - 1))
        assertFalse(HandledCalls.heldQuiet(room, stray.id, 2_010_000L + QUIET_MARK_MILLIS))
        assertFalse(HandledCalls.contains(room, stray.id))
        // Later, a different call rings in a fresh tracker (KithMoot closed and reopened) and in this one.
        val later = IncomingCall("call-later", "carol")
        val at = 2_010_000L + QUIET_MARK_MILLIS
        assertEquals(IncomingCallChange.Ring(later), ring(IncomingCallTracker(), room, later, at))
        assertEquals(IncomingCallChange.Ring(later), ring(tracker, room, later, at))
    }

    @Test
    fun `a too-old call never starts ringing, before or after its quiet mark expires`() {
        val room = "room-too-old"
        val old = IncomingCall("call-old", "bob")
        val started = 3_000L
        val first = decideRing(room, old, joined = false, here = false, since = started, atMillis = (started + RING_SECONDS) * 1000)
        assertEquals(RingDecision(true, KeptQuiet.TOO_OLD, 0L), first)
        // Past the mark, the start still says it is too old: worked out again, not remembered.
        val after = (started + RING_SECONDS) * 1000 + QUIET_MARK_MILLIS
        assertFalse(HandledCalls.heldQuiet(room, old.id, after))
        assertEquals(RingDecision(true, KeptQuiet.TOO_OLD, 0L),
            decideRing(room, old, joined = false, here = false, since = started, atMillis = after))
        assertNull(ring(IncomingCallTracker(), room, old, after, since = started))
        // A new call in the same room, started now, rings.
        val fresh = IncomingCall("call-fresh", "bob")
        assertEquals(IncomingCallChange.Ring(fresh), ring(IncomingCallTracker(), room, fresh, after))
    }

    @Test
    fun `a call this device answered or declined never rings again, however long after`() {
        val room = "room-answered"
        HandledCalls.add(room, "call-declined")
        val declined = IncomingCall("call-declined", "bob")
        val later = 4_000_000L + 10 * QUIET_MARK_MILLIS
        assertEquals(RingDecision(true, null, RING_SECONDS), decideRing(room, declined, false, false, later / 1000, later))
        assertNull(ring(IncomingCallTracker(), room, declined, later))
    }

    @Test
    fun `quiet marks never push an answered call out of the handled set`() {
        val room = "room-churn"
        HandledCalls.add(room, "call-kept")
        repeat(200) { HandledCalls.holdQuiet(room, "stray-$it", 5_000_000L + it) }
        assertTrue(HandledCalls.contains(room, "call-kept"))
    }
}
