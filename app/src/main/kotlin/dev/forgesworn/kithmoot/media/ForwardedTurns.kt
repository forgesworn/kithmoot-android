package dev.forgesworn.kithmoot.media

import dev.forgesworn.kithmoot.protocol.KIND_SIGNAL_WRAP
import dev.forgesworn.kithmoot.protocol.NodeRoomRecord
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.protocol.RtpKeeping
import dev.forgesworn.kithmoot.protocol.readRtpKeeping
import dev.forgesworn.kithmoot.protocol.sealRtpKeeping
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Several of the owner's devices can have the room open, and any of them can
 * keep its call. Two at once would end each other's audiences, so they agree
 * on one between themselves. It says so now and then. If it stops, or falls
 * silent, another takes the call over with a new audience.
 *
 * Everything here runs on [scope]'s one dispatcher, one thing at a time. */
internal class ForwardedTurns(
    private val node: NodeRoomRecord,
    private val call: String,
    private val device: String,
    /** The room's key, which each of the owner's devices holds. */
    private val authority: ByteArray,
    private val scope: CoroutineScope,
    /** True once the relay has confirmed it. */
    private val send: suspend (NostrEvent, current: () -> Boolean) -> Boolean,
    /** How long to listen before keeping a call that nobody seems to keep.
     * Each of the owner's devices has a different time, so that one goes
     * first. Null while this device should leave it to others. */
    private val patience: () -> Long?,
    /** Is this device of the owner's still in the room, as far as the room shows? */
    private val present: (String) -> Boolean,
    /** Keep the call until cancelled. */
    private val keep: suspend () -> Unit,
    /** Milliseconds by the clock on the wall, and by one that also counts sleep. */
    private val wall: () -> Long,
    private val monotonic: () -> Long,
) : AutoCloseable {
    private class Other(val claim: RtpKeeping, val heard: Long)
    private class Turn(val claim: RtpKeeping, var said: Long, var confirmed: Long) { var work: Job? = null }

    private val others = mutableMapOf<String, Other>()
    private var turn: Turn? = null
    private var free: Long? = null
    private var looked = monotonic()
    private enum class Asked { NO, ASKING, YES }
    /** Whether this device has asked who keeps the call, and may take a turn
     * if nobody answers. Until the relay has taken the question, nobody can. */
    private var asked = Asked.NO
    private var askedAt = -ASK_MS
    private var closed = false
    private var clock: Job? = null

    val keeping: Boolean get() = turn != null

    fun start() { clock = scope.launch { while (isActive && !closed) { look(); delay(250) } } }

    private fun say(claim: RtpKeeping, then: (Boolean) -> Unit = {}) {
        val event = try { sealRtpKeeping(node, call, claim, authority, wall() / 1000) } catch (_: IllegalArgumentException) { return then(false) }
        val began = monotonic()
        scope.launch {
            val taken = send(event) { claim.done || turn?.claim === claim }
            if (taken) turn?.takeIf { it.claim === claim }?.confirmed = began
            then(taken)
        }
    }

    /** Whoever keeps the call answers a device that says it does not. */
    private fun ask(now: Long) {
        if (now - askedAt < ASK_MS) return
        asked = Asked.ASKING; askedAt = now
        say(RtpKeeping(device, wall(), done = true)) { taken -> if (asked == Asked.ASKING) asked = if (taken) Asked.YES else Asked.NO }
    }

    private fun stop(done: Boolean) {
        val old = turn ?: return
        turn = null
        old.work?.cancel()
        if (done) say(old.claim.copy(done = true))
    }

    private fun look() {
        if (closed) return
        val now = monotonic()
        // Whoever slept, or could not be heard, may have been replaced since.
        // It must not take the call back only because it began earlier.
        val slept = now - looked > SILENT_MS
        looked = now
        if (slept || turn?.let { now - it.confirmed > SILENT_MS } == true) {
            stop(false)
            others.clear()
            asked = Asked.NO
        }
        // It may still keep the call. Perhaps this device is the one cut off.
        if (others.values.removeAll { now - it.heard > if (present(it.claim.device)) SILENT_MS else UNSEEN_MS }) asked = Asked.NO
        val wait = patience()
        turn?.let { own ->
            if (wait == null) stop(true)
            else if (others.values.any { before(it.claim, own.claim) }) stop(false)
            else if (now - own.said >= REPEAT_MS) { own.said = now; say(own.claim) }
            return
        }
        if (asked == Asked.NO && wait != null) ask(now)
        if (others.isNotEmpty() || wait == null || asked != Asked.YES) { free = null; return }
        val since = free ?: now.also { free = it }
        if (now - since < wait) return
        free = null
        val own = Turn(RtpKeeping(device, wall()), now, now)
        turn = own
        say(own.claim)
        own.work = scope.launch { keep() }
    }

    fun receive(event: NostrEvent) {
        if (closed || event.kind != KIND_SIGNAL_WRAP || event.content.length > 8192) return
        val said = readRtpKeeping(node, call, event, authority, wall() / 1000) ?: return
        if (said.device == device) return
        if (said.done) others -= said.device else others[said.device] = Other(said, monotonic())
        // It began before it could hear this one, or wants to know who does.
        turn?.let { own -> if (said.done || before(own.claim, said)) { own.said = monotonic(); say(own.claim) } }
        look()
    }

    override fun close() {
        if (closed) return
        closed = true
        stop(true)
        clock?.cancel()
    }

    private companion object {
        const val REPEAT_MS = 8000L
        const val SILENT_MS = 25_000L
        const val ASK_MS = 3000L
        /** The room can hear of a device a little after its first message. */
        const val UNSEEN_MS = 3000L
        /** Whoever has kept the call longest goes on keeping it. */
        fun before(a: RtpKeeping, b: RtpKeeping) = a.since < b.since || a.since == b.since && a.device < b.device
    }
}
