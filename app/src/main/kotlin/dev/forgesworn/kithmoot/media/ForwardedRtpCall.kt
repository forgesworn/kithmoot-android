package dev.forgesworn.kithmoot.media

import dev.forgesworn.kithmoot.node.callEnded
import dev.forgesworn.kithmoot.node.mustRejoinCall
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.protocol.RtpPlan
import dev.forgesworn.kithmoot.protocol.SignedRtpCall
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.random.Random

/** One approved audience's media on this device. Use on the call dispatcher. */
internal interface ForwardedAudienceMedia : ForwardedKeys, AutoCloseable {
    /** Returns once the relay route is verified at both ends, before any
     * capture or playback. */
    suspend fun connect(route: String)
    /** Follow what is captured, what the room allows and what is on show.
     * Returns the cameras to ask the forwarder for, when that has changed. */
    fun sync(): ForwardedCameraSelection?
    suspend fun select(sequence: Long, ids: List<String>, withinMs: Long)
    /** Called every second. True when there is a reason to [sync] again. */
    suspend fun look(): Boolean
    /** Packets that have come so far, or null if that cannot be told. */
    suspend fun received(): Long?
    fun sending(): Set<String>
    val connected: Boolean
    /** The way to the relay may be gone, as after a change of network. Mend
     * the connection where it is, or say that it is lost. */
    fun mend()
}

internal interface ForwardedCallTransport {
    /** Which of the node's own relay addresses this network lets through. */
    suspend fun findRoute(): String
    /** [ended] is called once, however it ends. [lost] says that its
     * connection cannot be used any more. */
    fun open(approval: SignedRtpCall.Active, plan: RtpPlan, ended: () -> Unit, lost: () -> Unit): ForwardedAudienceMedia
}

internal data class ForwardedCallState(
    val phase: Phase, val members: Set<String> = emptySet(),
    /** People in it whose media this device cannot open yet. */
    val unheard: Set<String> = emptySet(),
    /** The step that last failed, if the call is not back since. */
    val trouble: Trouble? = null,
) {
    enum class Phase { FINDING_ROUTE, WAITING, CONNECTING, CONNECTED, ENDED }
    enum class Trouble { ROUTE, CONNECTION, FORWARDER, MEDIA_KEYS }
}

/** What somebody else is sending that this device should be getting. A
 * microphone that is on always sends and a camera nearly always does. A shared
 * screen may send nothing while it does not change, so it is not counted. */
internal enum class ForwardedMissing { SOUND, PICTURE }

/** Notices a connection that is up but brings nothing. The forwarder can lose
 * its right to send while this end's own checks still succeed. Counts looks,
 * not time: a device that was asleep has missed nothing yet. */
internal class ForwardedArrival {
    enum class Step { ASK, GIVE_UP }
    private var last = -1L
    private var silent = 0
    fun look(received: Long?, missing: ForwardedMissing?): Step? {
        // Not knowing is no reason to end a call.
        if (received == null) return null
        if (received != last || missing == null) { last = received; silent = 0; return null }
        silent++
        return if (silent >= GIVE_UP_AFTER && missing == ForwardedMissing.SOUND) Step.GIVE_UP
            else Step.ASK.takeIf { silent % ASK_AFTER == 0 }
    }
    companion object { const val ASK_AFTER = 4; const val GIVE_UP_AFTER = 12 }
}

/** One device's part in a call that the room's own node forwards, from asking
 * for a place until it leaves. Every approved audience gets a new connection
 * and new keys. Nothing is ever sent another way if this fails. */
internal class ForwardedRtpCall(
    private val room: ForwardedRoom, approvals: SignedRtpCall, operator: String, private val scope: CoroutineScope,
    private val transport: ForwardedCallTransport,
    /** What this person would publish now. */
    wants: () -> Set<String>,
    /** What should be arriving, given the cameras that were asked for. */
    private val expected: (members: Set<String>, cameras: Set<String>) -> ForwardedMissing?,
    /** What the room may be told: the roles that are really being sent, and
     * whether this device may hold its person's microphone and sound. */
    private val show: (sending: Set<String>, holding: Boolean) -> Unit,
    private val onState: (ForwardedCallState) -> Unit = {},
    seconds: () -> Long = { System.currentTimeMillis() / 1000 },
    private val monotonic: () -> Long = { System.nanoTime() / 1_000_000 },
    private val jitter: () -> Double = { .8 + Random.nextDouble() * .4 },
) : AutoCloseable {
    private class Audience(val approval: SignedRtpCall.Active, val members: Set<String>) {
        lateinit var media: ForwardedAudienceMedia
        var job: Job? = null
        var choosing: Job? = null
        var overtaking: Job? = null
        var choseAt = 0L
        var wanted: ForwardedCameraSelection? = null
        var asked: ForwardedCameraSelection? = null
        /** On its way to the node now, or the last that was. */
        var choice: ForwardedCameraSelection? = null
        var ready = false
    }

    private var closed = false
    private var phase = ForwardedCallState.Phase.FINDING_ROUTE
    private var trouble: ForwardedCallState.Trouble? = null
    private var stated: ForwardedCallState? = null
    private var route: String? = null
    private var current: Audience? = null
    private var sending = emptySet<String>()
    private var holding = false
    private var failures = 0
    private var recovering: Job? = null
    private var releasing: Job? = null
    var audiences = 0
        private set

    // Every audience has the others start again, so do not join one without a
    // way to reach it.
    private val member = ForwardedRtpMember(room, approvals, operator, scope, { if (route == null) emptySet() else wants() },
        ::enter, seconds, monotonic)

    /** The latest round that this device has a place in. */
    val serial get() = member.serial

    fun start() {
        state()
        show(sending, holding)
        scope.launch {
            search()
            if (closed) return@launch
            state(ForwardedCallState.Phase.WAITING)
            if (route == null || !member.again()) recover()
        }
    }

    private fun state(next: ForwardedCallState.Phase = phase) {
        phase = next
        val audience = current
        val members = audience?.members.orEmpty()
        val heard = audience?.let { runCatching { it.media.heard() }.getOrNull() }.orEmpty()
        val value = ForwardedCallState(phase, members, members - heard - room.device, trouble)
        if (value != stated) { stated = value; runCatching { onState(value) } }
    }

    private suspend fun search() {
        try {
            route = transport.findRoute()
            if (trouble == ForwardedCallState.Trouble.ROUTE) trouble = null
        } catch (timeout: TimeoutCancellationException) { trouble = ForwardedCallState.Trouble.ROUTE }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { trouble = ForwardedCallState.Trouble.ROUTE }
        state()
    }

    /** The audience ended. If that was not this device's connection, the
     * keeper is probably approving another already, so give it a moment. Then
     * ask, less and less often. */
    private fun recover(firstMs: Long = 1200) {
        recovering?.cancel()
        recovering = scope.launch {
            var wait = firstMs
            while (!closed) {
                delay((minOf(30_000L, wait shl minOf(failures, 6)) * jitter()).toLong())
                if (closed || member.approved) return@launch
                failures++
                if (route == null) search()
                if (closed || member.approved) return@launch
                if (route != null) member.again()
                wait = 1200
            }
        }
    }

    private fun enter(approval: SignedRtpCall.Active, plan: RtpPlan): ForwardedKeys {
        recovering?.cancel()
        releasing?.cancel()
        val own = Audience(approval, plan.members.map { it.device }.toSet())
        own.media = try { transport.open(approval, plan, { ended(own) }, { lost(own) }) } catch (failure: Throwable) {
            android.util.Log.w("KithMootMedia", "forwarded call not opened: ${whereItFailed(failure)}")
            trouble = ForwardedCallState.Trouble.MEDIA_KEYS
            state(ForwardedCallState.Phase.WAITING)
            recover()
            throw failure
        }
        current = own
        audiences++
        own.job = scope.launch { run(own) }
        state(ForwardedCallState.Phase.CONNECTING)
        return own.media
    }

    private fun ended(own: Audience) {
        own.job?.cancel()
        own.overtaking?.cancel()
        own.choosing?.cancel()
        if (current !== own) return
        current = null
        if (closed) return
        // Unless another audience comes soon, another of this person's
        // devices may take their microphone.
        releasing?.cancel()
        releasing = scope.launch {
            delay(RELEASE_MS)
            holding = false
            sending = emptySet()
            show(sending, holding)
        }
        state(ForwardedCallState.Phase.WAITING)
        recover(if (trouble != null) 200 else 1200)
    }

    /** The connection failed. Its address may be the reason. */
    private fun lost(own: Audience) = fail(own, ForwardedCallState.Trouble.CONNECTION)

    private fun fail(own: Audience, reason: ForwardedCallState.Trouble, failure: Throwable? = null) {
        if (current !== own) return
        android.util.Log.w("KithMootMedia", "forwarded call interrupted: $reason ${failure?.let(::whereItFailed) ?: ""}")
        trouble = reason
        if (reason == ForwardedCallState.Trouble.CONNECTION) route = null
        own.media.close()
    }

    private fun reasonFor(failure: Throwable) = if (failure.callEnded || failure.mustRejoinCall)
        ForwardedCallState.Trouble.FORWARDER else ForwardedCallState.Trouble.CONNECTION

    private suspend fun run(own: Audience) {
        try {
            own.media.connect(route ?: throw IllegalStateException("No relay route"))
            own.ready = true
            trouble = null
            // In the audience now, so this device may hold the microphone.
            // What it was sending in the last one is on its way again, and
            // nobody needs to be told that it paused.
            holding = true
            show(sending, holding)
            sync(own)
            state(ForwardedCallState.Phase.CONNECTED)
            val arrival = ForwardedArrival()
            var looks = 0
            while (current === own) {
                delay(1000)
                // The approval, the room or the login can end without a word.
                if (!own.approval.current()) return
                if (++looks == STEADY_LOOKS) failures = 0
                if (own.media.look()) sync(own)
                val cameras = own.asked?.ids.orEmpty().toSet()
                // Silence says nothing while the connection is being mended.
                val up = own.media.connected
                when (arrival.look(own.media.received(), if (up) expected(own.members, cameras) else null)) {
                    ForwardedArrival.Step.GIVE_UP -> return lost(own)
                    // The same page again changes nothing, and has the node look.
                    ForwardedArrival.Step.ASK -> own.asked?.let { page ->
                        try { own.media.select(page.sequence, page.ids, 3000) }
                        catch (timeout: TimeoutCancellationException) { }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (failure: Exception) { if (failure.callEnded || failure.mustRejoinCall) throw failure }
                    }
                    null -> Unit
                }
                state(if (up) ForwardedCallState.Phase.CONNECTED else ForwardedCallState.Phase.CONNECTING)
            }
        } catch (timeout: TimeoutCancellationException) { fail(own, ForwardedCallState.Trouble.CONNECTION, timeout) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { fail(own, reasonFor(failure), failure) }
    }

    private fun sync(own: Audience) {
        if (current !== own || !own.ready) return
        val page = try { own.media.sync() } catch (failure: Exception) { fail(own, ForwardedCallState.Trouble.CONNECTION, failure); return }
        val now = own.media.sending()
        if (now != sending) { sending = now; show(sending, holding) }
        if (page == null) return
        own.wanted = page
        if (own.choosing?.isActive != true) { own.choosing = scope.launch { choose(own) }; return }
        if (own.overtaking?.isActive == true) return
        own.overtaking = scope.launch {
            // Answered in time, the next one has gone already.
            while (own.choosing?.isActive == true && own.wanted !== own.choice) {
                val wait = own.choseAt + ANSWER_MS - monotonic()
                if (wait > 0) { delay(wait); continue }
                own.choosing?.cancel()
                own.choosing = scope.launch { choose(own) }
                return@launch
            }
        }
    }

    /** Only the latest choice matters. A slow network must not cost anybody
     * their sound, so a choice that does not arrive is only tried again. Nor
     * does a newer choice wait long for the answer to the last one, which can be
     * in line behind the very pictures that are to stop. The node goes by the
     * number of each choice, so their order is safe. */
    private suspend fun choose(own: Audience) {
        while (current === own) {
            val page = own.wanted?.takeIf { it !== own.asked } ?: return
            own.choice = page
            own.choseAt = monotonic()
            try {
                own.media.select(page.sequence, page.ids, 8000)
                own.asked = page
            } catch (timeout: TimeoutCancellationException) { delay(2000) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                if (failure.callEnded || failure.mustRejoinCall) return fail(own, ForwardedCallState.Trouble.FORWARDER, failure)
                delay(2000)
            }
        }
    }

    fun receive(event: NostrEvent) { if (!closed) { member.receive(event); state() } }

    /** Somebody came, went, muted or presented, or the room's key moved on. */
    fun changed() {
        if (closed) return
        if (room.over()) { close(); return }
        member.changed()
        update()
    }

    /** A capture, a volume or the page that is showing changed. */
    fun update() {
        if (closed) return
        show(sending, holding)
        current?.let(::sync)
    }

    /** The device moved to another network. A connection that survives it is
     * left alone. */
    fun networkChanged() {
        if (closed) return
        route = null
        val own = current ?: return recover(200)
        scope.launch {
            val before = own.media.received()
            delay(2500)
            if (current !== own) return@launch
            // The old network can look connected for several seconds more.
            val still = own.media.connected && (before == null || own.media.received() != before)
            if (!still) if (own.ready) own.media.mend() else lost(own)
        }
    }

    /** Milliseconds until the approval ends, unless the keeper renews it. */
    val remainingMillis: Long? get() = current?.approval?.remainingMillis()

    override fun close() {
        if (closed) return
        closed = true
        recovering?.cancel()
        releasing?.cancel()
        val own = current
        current = null
        own?.job?.cancel()
        own?.choosing?.cancel()
        own?.media?.close()
        member.close()
        state(ForwardedCallState.Phase.ENDED)
    }

    private companion object {
        const val RELEASE_MS = 10_000L
        const val STEADY_LOOKS = 15
        const val ANSWER_MS = 1000L
    }
}

/** The kind of failure and the line it came from. Never its message, which
 * may quote an address or a description. */
internal fun whereItFailed(failure: Throwable): String {
    val at = failure.stackTrace.firstOrNull { it.className.startsWith("dev.forgesworn.") }
    return failure::class.java.simpleName + (at?.let { " at ${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" } ?: "")
}
