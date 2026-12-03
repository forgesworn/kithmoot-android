package dev.forgesworn.kithmoot.notifications

/** One call in progress, as seen from a device deciding whether to ring. */
data class IncomingCall(val id: String, val caller: String)

/**
 * How long a new call rings, counted from when it started. A call nobody
 * answers in a minute stops asking, as a phone does, and a room opened while
 * a call has been going a while does not say somebody is calling: the room's
 * own "Call on" banner already offers Join. The web client's
 * `RING_BANNER_SECONDS` (app/src/incoming-call.ts).
 */
const val RING_SECONDS = 60L

/**
 * Seconds left to ring a call that started at [since], or 0 when it is too
 * old to ring. Both in seconds. A caller whose clock is ahead of this one
 * counts as having just started. The web client's `ringBannerSeconds`.
 */
fun ringSecondsFor(since: Long, now: Long): Long {
    val age = maxOf(0L, now - since)
    return if (age < RING_SECONDS) RING_SECONDS - age else 0L
}

sealed interface IncomingCallChange {
    /** Ring once for a call this person is not on, on any of their devices. */
    data class Ring(val call: IncomingCall) : IncomingCallChange
    /** Stop the ring. */
    data object Stop : IncomingCallChange
}

/**
 * Each device rings once per call until the call ends or `joined` says this
 * person is on it. `joined` is the person, not the device: the caller passes
 * true when any of their devices is on the call, so answering on the laptop
 * stops the phone, and a call started on one of a person's devices never
 * rings their others. The web client's `IncomingCallTracker`
 * (app/src/incoming-call.ts).
 */
class IncomingCallTracker {
    private val seen = mutableSetOf<String>()
    private var ringing: String? = null

    @Synchronized
    fun update(call: IncomingCall?, joined: Boolean): IncomingCallChange? {
        if (call == null || joined) {
            if (call != null) seen.add(call.id)
            return stop()
        }
        if (ringing == call.id) return null
        if (!seen.add(call.id)) return stop()
        ringing = call.id
        return IncomingCallChange.Ring(call)
    }

    /**
     * Another of this person's devices answered [callId], as a bell told the
     * background listener: it never rings here from now on, and stops if it
     * is the one ringing. A ring for any other call carries on.
     */
    @Synchronized
    fun answeredElsewhere(callId: String): IncomingCallChange? {
        seen.add(callId)
        return if (ringing == callId) stop() else null
    }

    /**
     * [callId] ended, as an `end` bell told the background listener: stops
     * the ring if it is that call's, and leaves a ring for any other call.
     */
    @Synchronized
    fun ended(callId: String): IncomingCallChange? = if (ringing == callId) stop() else null

    @Synchronized
    fun reset(): IncomingCallChange? {
        seen.clear()
        return stop()
    }

    private fun stop(): IncomingCallChange? {
        if (ringing == null) return null
        ringing = null
        return IncomingCallChange.Stop
    }
}

/** Why a call that would otherwise ring is kept quiet; [log] is the reason the ring log names. */
enum class KeptQuiet(val log: String) {
    /** This device was on a call in the room under [QUIET_AFTER_CALL_MILLIS] ago. */
    JUST_ON_A_CALL("just-on-a-call"),
    /** The call began [RING_SECONDS] or more ago. */
    TOO_OLD("too-old"),
}

/**
 * What one presence update or bell decides before the tracker sees it.
 * [handled] goes to [IncomingCallTracker.update] beside `joined`; [keptQuiet]
 * says why a call was newly held quiet, for the log; [ringFor] is
 * [ringSecondsFor] when the call's start is known.
 */
data class RingDecision(val handled: Boolean, val keptQuiet: KeptQuiet? = null, val ringFor: Long? = null)

/**
 * The handled-or-quiet half of a ring decision, against [HandledCalls] at
 * [atMillis], recording what it decides there.
 *
 * `joined` is the person: any of their devices on [call] marks it handled
 * for good, so their other devices never ring for it. `here` is this device:
 * only this device being on a call holds the next call in the room quiet
 * (see [QUIET_AFTER_CALL_MILLIS]). Another of the person's devices on a call
 * says nothing about whether this one just put a call down.
 *
 * A call held quiet because this device was just on a call, or because it is
 * already too old, is held quiet only for [QUIET_MARK_MILLIS]: long enough to
 * outlast every bell and ring for that call, and never long enough to silence
 * a later one. A call this device answered or declined stays handled.
 */
fun decideRing(roomId: String, call: IncomingCall?, joined: Boolean, here: Boolean, since: Long?, atMillis: Long): RingDecision {
    if (call != null && joined) HandledCalls.add(roomId, call.id)
    if (here) HandledCalls.onCall(roomId, atMillis)
    val ringFor = since?.let { ringSecondsFor(it, atMillis / 1000) }
    if (call == null) return RingDecision(false, null, ringFor)
    if (HandledCalls.contains(roomId, call.id) || HandledCalls.heldQuiet(roomId, call.id, atMillis)) return RingDecision(true, null, ringFor)
    if (joined) return RingDecision(false, null, ringFor)
    val reason = when {
        HandledCalls.justOnCall(roomId, atMillis) -> KeptQuiet.JUST_ON_A_CALL
        // A minute after a call began it stops asking, and a call already
        // older than that never rings. Unknown start: as before.
        ringFor == 0L -> KeptQuiet.TOO_OLD
        else -> return RingDecision(false, null, ringFor)
    }
    HandledCalls.holdQuiet(roomId, call.id, atMillis)
    return RingDecision(true, reason, ringFor)
}

/**
 * How long a call held quiet ([KeptQuiet]) stays quiet: a bell's whole life
 * and a call's whole ring after it. Past that the call is either over or too
 * old to ring anyway, which [decideRing] works out again from its start.
 */
const val QUIET_MARK_MILLIS: Long = (dev.forgesworn.kithmoot.protocol.CALL_BELL_TTL_SECONDS + RING_SECONDS) * 1000

/**
 * Calls this device has answered, joined or declined, for the life of the
 * process. A room's ringing moves between trackers - the background
 * listener's while KithMoot is closed, the open room's while it is on
 * screen - and each new tracker starts with nothing seen. Without this,
 * leaving a call by closing KithMoot handed the room back to the background
 * listener, which rang again for the call just left.
 */
object HandledCalls {
    private const val LIMIT = 64
    private val calls = LinkedHashSet<String>()

    @Synchronized
    fun add(roomId: String, callId: String) {
        if (roomId.isEmpty() || callId.isEmpty()) return
        calls.remove("$roomId|$callId")
        calls.add("$roomId|$callId")
        while (calls.size > LIMIT) calls.remove(calls.first())
    }

    @Synchronized
    fun contains(roomId: String, callId: String): Boolean = calls.contains("$roomId|$callId")

    /** Calls held quiet, kept apart from [calls] so they expire and never push an answered call out. */
    private val quiet = LinkedHashMap<String, Long>()

    /** Holds [callId] quiet from [atMillis] for [QUIET_MARK_MILLIS]. */
    @Synchronized
    fun holdQuiet(roomId: String, callId: String, atMillis: Long) {
        if (roomId.isEmpty() || callId.isEmpty()) return
        quiet.entries.removeAll { atMillis - it.value >= QUIET_MARK_MILLIS }
        quiet.remove("$roomId|$callId")
        quiet["$roomId|$callId"] = atMillis
        while (quiet.size > LIMIT) quiet.remove(quiet.keys.first())
    }

    /** Whether [callId] was held quiet less than [QUIET_MARK_MILLIS] before [nowMillis]. */
    @Synchronized
    fun heldQuiet(roomId: String, callId: String, nowMillis: Long): Boolean =
        quiet["$roomId|$callId"]?.let { nowMillis - it < QUIET_MARK_MILLIS } == true

    private val lastOnCall = mutableMapOf<String, Long>()

    /** This device, not merely this person, is on a call in [roomId] at [atMillis]. */
    @Synchronized
    fun onCall(roomId: String, atMillis: Long) {
        if (roomId.isEmpty()) return
        lastOnCall[roomId] = atMillis
    }

    /**
     * Whether this device was on a call in [roomId] less than
     * [QUIET_AFTER_CALL_MILLIS] before [nowMillis]: a new call there then
     * does not ring. Kept here, beside the calls handled, for the same
     * reason: the room's ringing moves from the open room's tracker to the
     * background listener's the moment KithMoot closes, and the listener
     * starts with nothing seen.
     */
    @Synchronized
    fun justOnCall(roomId: String, nowMillis: Long): Boolean =
        lastOnCall[roomId]?.let { nowMillis - it < QUIET_AFTER_CALL_MILLIS } == true
}

/**
 * How long after this device was last on a call in a room a new call there
 * does not ring. The web client's `QUIET_AFTER_CALL_MS`.
 *
 * A call nobody started is the one ring worse than none. When a call broke
 * up, a device still running an older build - or one whose relays were a
 * beat behind and so could not see the call it was on - declared a fresh
 * call on its own, and every phone in the room rang with its owner's name
 * while nobody was calling. A minute covers that tail. A call somebody
 * really does start straight after still shows in the room; it just does
 * not ring the people who have only just put the last one down.
 */
const val QUIET_AFTER_CALL_MILLIS = 60_000L
