package dev.forgesworn.kithmoot.notifications

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import dev.forgesworn.kithmoot.telecom.CallTelecom
import dev.forgesworn.kithmoot.telecom.EndReason
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Glues [IncomingCallTracker]'s pure ring/stop decision to this device: the
 * per-room choice in [CallRingSettings], whether this room is the one on
 * screen right now, and ringing through [CallTelecom] (which posts
 * [IncomingCallRinger]'s notification either way) or cancelling it.
 *
 * One instance per open room (see `RoomViewModel`), same as
 * [ChatNotifications] - a call starting in a visited chat-only room rings
 * independently of a call already under way in the primary one.
 */
class IncomingCallRingCoordinator(
    private val context: Context,
    /** Which path is deciding - "room" for an open room, "bell" for the
     *  background listener - written into every ring decision logged. */
    private val source: String,
    private val now: () -> Long = System::currentTimeMillis,
    private val onDecline: (roomId: String, callId: String, since: Long) -> Unit = { _, _, _ -> },
) {
    private val tracker = IncomingCallTracker()
    private val settings = CallRingSettings(context)

    /** Set by whichever screen is actually showing this room; see
     *  `RoomViewModel.setCallRingForeground`. A call starting in a room
     *  already on screen shows [banner] as well as its chosen ring. Coming on
     *  screen also takes down an [OwnCallElsewhereNotice]: the room's own
     *  call UI now shows that call. */
    @Volatile var foreground = false
        set(value) {
            field = value
            if (value && currentRoomId.isNotEmpty()) OwnCallElsewhereNotice.cancel(context, currentRoomId)
        }

    private var currentRoomId = ""

    private val main = Handler(Looper.getMainLooper())
    /** Takes the banner down when its call's minute is up. */
    private var bannerExpiry: Runnable? = null

    private val mutableBanner = MutableStateFlow<IncomingCall?>(null)
    /** The call to show as an in-app banner, because this room is already
     *  what the person is looking at and a ring would be redundant. */
    val banner: StateFlow<IncomingCall?> = mutableBanner.asStateFlow()

    fun modeFor(roomId: String): CallRingMode = settings.modeFor(roomId)

    /** What a call does now: the room's choice, unless the room's
     *  notifications come to Nothing (a mute, or Nothing chosen), which keeps
     *  it from ringing as on the web. The banner in an open room still shows. */
    private fun ringingNow(roomId: String): CallRingMode =
        if (roomNotifyLevel(context, roomId, now() / 1000) == NotifyLevel.NOTHING) CallRingMode.NOTHING else settings.modeFor(roomId)
    fun setMode(roomId: String, mode: CallRingMode) = settings.setMode(roomId, mode)

    /** Called on every presence update for this room. `caller` and `self`
     *  are participant identities; `joined` is this person's call membership,
     *  true when any of their devices is on the call; `here` is whether this
     *  device itself is on it; `answeredElsewhere`
     *  says that device is not this one, so a ring it stops ends as answered
     *  elsewhere rather than missed; `since` is when the call started, in
     *  seconds, when known. See [decideRing] for what is held quiet,
     *  [IncomingCallTracker.update] for the ring rule and [ringSecondsFor] for
     *  how long a call may ring. */
    fun update(roomId: String, roomName: String, callId: String?, caller: String?, self: String, joined: Boolean, since: Long? = null, answeredElsewhere: Boolean = false, here: Boolean = false) {
        currentRoomId = roomId
        val call = if (callId != null && caller != null) IncomingCall(callId, caller) else null
        val at = now()
        // A call this device already answered or declined counts as joined:
        // it stops any ring and never starts one, whichever tracker sees it.
        // A new call straight after this device was on one here, or one
        // already a minute old, is held quiet for a while: opening a room
        // where a call has been going a while is not somebody calling, and
        // the room's "Call on" banner offers Join.
        val decision = decideRing(roomId, call, joined, here, since, at)
        val handled = decision.handled
        val ringFor = decision.ringFor
        decision.keptQuiet?.let { reason ->
            val age = if (reason == KeptQuiet.TOO_OLD) " age=${at / 1000 - (since ?: 0)}s" else ""
            Log.i(RING_LOG, "kept quiet source=$source room=${roomId.take(8)} call=${call?.id?.take(8)} ${callerField()}=${call?.caller?.take(8)} self=${self.take(8)} reason=${reason.log}$age")
        }
        val until = ringFor?.takeIf { it > 0 }?.let { at + it * 1000 }
        val change = tracker.update(call, joined || handled)
        if (change is IncomingCallChange.Ring) {
            Log.i(RING_LOG, "ring source=$source room=${roomId.take(8)} call=${call?.id?.take(8)} ${callerField()}=${call?.caller?.take(8)} self=${self.take(8)}")
        }
        when (change) {
            null -> Unit
            is IncomingCallChange.Stop -> {
                hideBanner()
                val elsewhere = call != null && joined && answeredElsewhere
                if (elsewhere) Log.i(RING_LOG, "stopped source=$source room=${roomId.take(8)} call=${call?.id?.take(8)} self=${self.take(8)} reason=answered-elsewhere")
                IncomingCallRinger.stop(context, roomId, if (elsewhere) EndReason.ANSWERED_ELSEWHERE else EndReason.MISSED)
            }
            is IncomingCallChange.Ring -> {
                OwnCallElsewhereNotice.cancel(context, roomId)
                if (foreground) showBanner(change.call, until) else hideBanner()
                val mode = ringingNow(roomId)
                if (mode != CallRingMode.NOTHING && since != null && until != null) {
                    IncomingCallRinger.onDecline(roomId, change.call.id, until) { onDecline(roomId, change.call.id, since) }
                }
                when (mode) {
                    CallRingMode.NOTHING -> Unit
                    // Through Telecom where it can, the notification alone where it cannot.
                    CallRingMode.QUIET -> CallTelecom.ring(context, roomId, roomName, change.call.id, CallerNames.label(context, change.call.caller), quiet = true, until = until)
                    CallRingMode.RING -> CallTelecom.ring(context, roomId, roomName, change.call.id, CallerNames.label(context, change.call.caller), quiet = false, until = until)
                }
            }
        }
    }

    /**
     * A bell said another of this person's devices answered [callId] in
     * [roomId]. It is marked handled whether or not it is ringing yet, so a
     * start that arrives behind the answer never rings, and a ring for that
     * call alone stops, ending a Telecom call as answered elsewhere. A ring
     * for any other call is left alone.
     */
    fun answeredElsewhere(roomId: String, callId: String, self: String) {
        currentRoomId = roomId
        HandledCalls.add(roomId, callId)
        if (tracker.answeredElsewhere(callId) !is IncomingCallChange.Stop) return
        Log.i(RING_LOG, "stopped source=$source room=${roomId.take(8)} call=${callId.take(8)} self=${self.take(8)} reason=answered-elsewhere")
        hideBanner()
        IncomingCallRinger.stop(context, roomId, EndReason.ANSWERED_ELSEWHERE)
    }

    /**
     * A bell said [callId] ended in [roomId]: the ring stops, as missed, only
     * if it is that call's. A ring for a newer call carries on.
     */
    fun ended(roomId: String, callId: String, self: String) {
        currentRoomId = roomId
        if (tracker.ended(callId) !is IncomingCallChange.Stop) return
        Log.i(RING_LOG, "stopped source=$source room=${roomId.take(8)} call=${callId.take(8)} self=${self.take(8)} reason=ended")
        hideBanner()
        IncomingCallRinger.stop(context, roomId, EndReason.MISSED)
    }

    /** The open room names the call's earliest participant; the bell names
     *  the device that rang it, the one that declared the call. Two
     *  different things, so they are logged under two names. */
    private fun callerField(): String = if (source == "bell") "bell-from" else "starter"

    fun dismissBanner(answered: Boolean = false) {
        mutableBanner.value?.let { call ->
            HandledCalls.add(currentRoomId, call.id)
            if (answered) CallTelecom.answeredInApp(currentRoomId) else CallTelecom.declinedInApp(currentRoomId)
            IncomingCallRinger.stop(context, currentRoomId)
        }
        hideBanner()
    }

    /** Shows [call] as the in-app banner, taken down at [until] (epoch
     *  milliseconds) when the call's minute to ring is known. */
    private fun showBanner(call: IncomingCall, until: Long?) {
        mutableBanner.value = call
        bannerExpiry?.let(main::removeCallbacks)
        bannerExpiry = until?.let { deadline ->
            Runnable { mutableBanner.compareAndSet(call, null) }.also { main.postDelayed(it, maxOf(0L, deadline - now())) }
        }
    }

    private fun hideBanner() {
        bannerExpiry?.let(main::removeCallbacks)
        bannerExpiry = null
        mutableBanner.value = null
    }

    /** The room has closed on this device: stop any ring and forget what was seen. */
    fun end() {
        hideBanner()
        val change = tracker.reset()
        if (currentRoomId.isEmpty()) return
        if (change is IncomingCallChange.Stop) IncomingCallRinger.stop(context, currentRoomId)
        OwnCallElsewhereNotice.cancel(context, currentRoomId)
    }
}

/** Every ring decision, with the call, caller and self short ids and which
 *  path made it, so a ring nobody can explain can be traced afterwards. */
private const val RING_LOG = "KithMootRing"
