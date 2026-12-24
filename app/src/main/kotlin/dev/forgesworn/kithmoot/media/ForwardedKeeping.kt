package dev.forgesworn.kithmoot.media

import android.os.SystemClock
import dev.forgesworn.kithmoot.account.LocalSigner
import dev.forgesworn.kithmoot.node.NodeCallKeeper
import dev.forgesworn.kithmoot.node.NodeClient
import dev.forgesworn.kithmoot.node.NodeRoomTransport
import dev.forgesworn.kithmoot.protocol.KIND_SIGNAL_WRAP
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.protocol.RtpPresence
import dev.forgesworn.kithmoot.protocol.SIGNAL_MAX_AGE_SECONDS
import dev.forgesworn.kithmoot.relay.Filter
import dev.forgesworn.kithmoot.session.RoomSession
import dev.forgesworn.kithmoot.session.Roles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** What a device that holds the room's key needs to keep the room's calls. */
internal class ForwardedKeeperAccess(
    val client: NodeClient,
    /** A copy of the room's key, once this is one of the devices that hold it. */
    val authority: () -> ByteArray?,
    /** Another connection to the room's relay, not yet started. */
    val connect: (CoroutineScope) -> NodeRoomTransport,
    /** The room's own policy on who may speak, be seen or present. */
    val permits: (participant: String) -> Boolean,
    /** The app is on the screen. Android can stop it at any time otherwise,
     * unless it is on a call. */
    val visible: () -> Boolean,
)

/** Keeps the calls of a room whose node forwards them, on a device that holds
 * the room's key, unless another of the owner's devices does. It has its own
 * dispatcher, so that its signatures never hold up the call's own work. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class ForwardedKeeping(
    private val session: RoomSession,
    private val access: ForwardedKeeperAccess,
    private val operator: suspend () -> String,
    /** To this device's own place in the call. */
    private val deliver: (NostrEvent) -> Unit,
    private val taken: () -> Long,
) : AutoCloseable {
    private val node = requireNotNull(session.nodeRoom)
    private val device = session.identity.devicePubkey
    /** Its own, because it still has something to say when the call's is over. */
    private val serial = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1) +
        // Losing the keeper loses the call at worst, never the app.
        CoroutineExceptionHandler { _, failure -> android.util.Log.e("KithMootMedia", "forwarded call keeper stopped: ${whereItFailed(failure)}") })
    private var kept: Kept? = null
    private var closed = false
    /** Null while this device does not keep a call. */
    val state = MutableStateFlow<ForwardedKeeperState?>(null)

    private inner class Line(val transport: NodeRoomTransport, private val owner: CoroutineScope) : ForwardedLine {
        init { transport.start() }
        override suspend fun send(event: NostrEvent, current: () -> Boolean): Boolean {
            val limit = event.createdAt + SIGNAL_MAX_AGE_SECONDS
            return try {
                transport.publishConfirmedGuarded(event, transport.publicationGeneration(), { seconds() < limit && current() }, 4000)
            } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { false }
        }
        override fun close() { transport.close(); owner.cancel() }
    }
    private fun line(): Line {
        val owner = CoroutineScope(serial.coroutineContext + SupervisorJob(serial.coroutineContext[Job]))
        return Line(access.connect(owner), owner)
    }

    private inner class Kept(val call: String, private val authority: ByteArray) : AutoCloseable {
        private val scope = CoroutineScope(serial.coroutineContext + SupervisorJob(serial.coroutineContext[Job]))
        private val line = line()
        private var keeper: ForwardedKeeper? = null
        private val turns = ForwardedTurns(node, call, device, authority, scope, line::send, ::patience,
            { other -> session.participants.value.any { p -> p.devices.any { it.device == other } } },
            ::keep, System::currentTimeMillis, SystemClock::elapsedRealtime)
        private var members = emptyMap<String, Long>()
        private var asked: Long? = null
        private var asking = false

        init {
            scope.launch { line.transport.subscribe(listOf(Filter(kinds = listOf(KIND_SIGNAL_WRAP), tags = mapOf("#p" to listOf(node.authority)))))
                .collect { event -> guarded { turns.receive(event); keeper?.receive(event) } } }
            turns.start()
        }
        fun changed() { keeper?.changed() }

        private suspend fun ask(calls: NodeCallKeeper) {
            if (asking || asked?.let { SystemClock.elapsedRealtime() - it < MEMBERS_MS } == true) return
            asking = true
            asked = SystemClock.elapsedRealtime()
            try { members = calls.members(); keeper?.refresh() } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Asked again when somebody is missing. */ } finally { asking = false }
        }

        private suspend fun keep() {
            try {
                while (scope.isActive) {
                    try { coroutineScope { round(this) } } catch (cancelled: CancellationException) { throw cancelled }
                    catch (failure: Exception) { android.util.Log.w("KithMootMedia", "forwarded call not kept: ${whereItFailed(failure)}") }
                    delay(1500)
                }
            } finally { keeper?.close(); keeper = null; state.value = null }
        }

        private suspend fun round(own: CoroutineScope) {
            val calls = NodeCallKeeper(access.client, node, LocalSigner(authority), ::next)
            val forwarder = operator()
            ask(calls)
            val room = object : ForwardedKeeperRoom {
                override val node get() = this@ForwardedKeeping.node
                override val device get() = this@ForwardedKeeping.device
                override fun roster(): RtpPresence? = session.forwardedRoster(call)
                override fun presenting() = session.participants.value.flatMap { it.tracks }.filter { it.role == Roles.SCREEN }.map { it.device }.toSet()
                override fun permits(device: String, participant: String, role: String) = access.permits(participant)
                override fun access(device: String): Long? {
                    val until = members[device]
                    // Let in a moment ago, or renewed, perhaps by another device.
                    if (until == null || until - seconds() < 120) own.launch { ask(calls) }
                    return until
                }
            }
            val writer = ForwardedWriter(line, this@ForwardedKeeping::line, scope, SystemClock::elapsedRealtime)
            val made = ForwardedKeeper(room, forwarder, authority, calls, writer, own, deliver, taken,
                { now -> state.value = now; if (now.trouble == "call-access-changed") own.launch { ask(calls) } }, ::seconds, SystemClock::elapsedRealtime)
            keeper = made
            try {
                made.start()
                // Whoever is missing may be on their way through the door.
                while (own.isActive) { delay(2000); if (state.value?.outside?.containsValue(ForwardedOutside.NO_ACCESS) == true) ask(calls) }
            } finally { made.close(); keeper = null }
        }

        override fun close() {
            turns.close()
            state.value = null
            // Once the others have been told.
            serial.launch { try { delay(2000) } finally { scope.cancel(); line.close(); authority.fill(0) } }
        }
    }

    private var sequence = 0L
    private fun next() = maxOf(sequence + 1, System.currentTimeMillis()).also { sequence = it }
    private fun seconds() = System.currentTimeMillis() / 1000

    /** Somebody who is on the call goes first, then in order of device. Whoever
     * keeps the call already has a second to say so. Off the call and off the
     * screen, Android may stop this app at any time. */
    private fun patience(): Long? {
        val here = session.forwardedJoin() != null
        if (!here && !access.visible()) return null
        val mine = session.participants.value.find { it.participant == session.identity.participant }?.devices.orEmpty().map { it.device }.sorted()
        return 1000L + (if (here) 0 else 1500) + 700L * maxOf(0, mine.indexOf(device))
    }

    private fun guarded(action: () -> Unit) {
        try { action() } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { android.util.Log.w("KithMootMedia", "forwarded call keeper step failed: ${whereItFailed(failure)}") }
    }

    /** The room showed something new, or time went by. */
    fun follow() { serial.launch { guarded(::look) } }

    private fun look() {
        if (closed) return
        val call = session.forwardedCall()?.takeIf { patience() != null }
        val own = kept
        if (own != null && own.call != call) { kept = null; own.close() }
        if (call != null && kept == null && session.forwardedRoster(call) != null) access.authority()?.let { key ->
            try { kept = Kept(call, key) } catch (failure: Throwable) { key.fill(0); throw failure }
        }
        kept?.changed()
    }

    /** The others hear that this device has stopped, and then it is gone. */
    override fun close() { serial.launch {
        closed = true
        kept?.close()
        kept = null
        delay(2500)
        serial.cancel()
    } }

    private companion object { const val MEMBERS_MS = 5000L }
}
