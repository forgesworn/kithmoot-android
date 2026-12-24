package dev.forgesworn.kithmoot.media

import dev.forgesworn.kithmoot.account.ParticipantSigner
import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.node.NodeAccess
import dev.forgesworn.kithmoot.node.NodeCallMember
import dev.forgesworn.kithmoot.node.NodeClient
import dev.forgesworn.kithmoot.node.NodeDeviceAccess
import dev.forgesworn.kithmoot.node.NodeRequestException
import dev.forgesworn.kithmoot.node.NodeTurnLogin
import dev.forgesworn.kithmoot.node.nodeCallIdentity
import dev.forgesworn.kithmoot.node.retryNodeRead
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.protocol.RtpPlan
import dev.forgesworn.kithmoot.protocol.SignedRtpCall
import dev.forgesworn.kithmoot.protocol.TrackRef
import dev.forgesworn.kithmoot.session.RoomEpochState
import dev.forgesworn.kithmoot.session.RoomSession
import dev.forgesworn.kithmoot.session.Roles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription

/** The room's own node, as its open runtime holds it. */
class ForwardingNode internal constructor(internal val access: NodeDeviceAccess, internal val client: NodeClient, internal val device: ParticipantSigner,
    /** On a device that holds the room's key. */
    internal val keeping: ForwardedKeeperAccess? = null)

/** The references that others see for what this device shows on the roster.
 * They are nobody's track or publication, and change with the room's key,
 * because others then disregard the ones from before. */
internal class ForwardedAdverts {
    private val references = mutableMapOf<String, Pair<Any, String>>()
    private var epoch: Int? = null

    /** Everything is muted until it is really being sent. */
    fun next(at: Int, captures: List<LocalTrack>, sending: Set<String>): List<TrackRef> {
        if (epoch != at) { references.clear(); epoch = at }
        val screen = captures.firstOrNull { it.role == Roles.SCREEN }
        val shown = buildMap {
            if (captures.any { it.microphoneOn }) put(Roles.MIC, Roles.MIC to captures.any { it.microphoneOn && !it.microphoneMuted && !it.muted })
            captures.firstOrNull { it.role == Roles.CAMERA }?.let { put(Roles.CAMERA, Roles.CAMERA to !it.muted) }
            // Another screen is another presentation. It starts blank.
            if (screen != null) put(Roles.SCREEN, screen.track to !screen.muted)
            if (screen != null) captures.firstOrNull { it.role == Roles.SCREEN_AUDIO }?.let { put(Roles.SCREEN_AUDIO, screen.track to !it.muted) }
        }
        references.keys.retainAll(shown.keys)
        return shown.map { (role, value) ->
            val (source, on) = value
            val held = references[role]?.takeIf { it.first == source || it.first === source }
                ?: (source to Entropy.bytes(16).toHex()).also { references[role] = it }
            TrackRef(held.second, role, if (on && role in sending) null else true)
        }
    }
}

/** Cameras worth asking for: on the page that is showing, and first those
 * that are on, so that one that is off never takes a picture's place. */
internal fun forwardedCameras(cameras: List<ForwardedRtpLine>, hidden: Set<String>, on: Set<String>, limit: Int = 9): List<String> =
    cameras.filter { it.device !in hidden }.sortedBy { it.device !in on }.take(limit).map { it.id }

/** What to tell the person, or nothing while all is well. [keeper]: this
 * device can open the call itself. */
internal fun forwardedNotice(state: ForwardedCallState?, others: Boolean, remainingMs: Long?, keeper: Boolean = false): String? = when {
    state == null || state.phase == ForwardedCallState.Phase.ENDED ||
        state.phase == ForwardedCallState.Phase.FINDING_ROUTE && state.trouble == null -> "Connecting to the call…"
    state.trouble == ForwardedCallState.Trouble.ROUTE -> "This network is not letting the call through. Still trying."
    state.trouble != null -> "The call was interrupted. Reconnecting…"
    state.phase == ForwardedCallState.Phase.WAITING ->
        if (!others) null else if (keeper) "Connecting to the call…"
        else "Waiting for the call to open. Somebody who manages this room must have it open."
    state.phase == ForwardedCallState.Phase.CONNECTING -> "Connecting to the call…"
    // The keeper renews it with 110 seconds left.
    remainingMs != null && remainingMs < 75_000 ->
        "This call ends in about ${maxOf(1, remainingMs / 1000)} seconds unless somebody who manages this room comes back."
    state.unheard.isEmpty() -> null
    state.unheard.size == 1 -> "Waiting for one person to connect."
    else -> "Waiting for ${state.unheard.size} people to connect."
}

/** Calls in a room whose node forwards them, for as long as the room is open.
 *
 * It follows what the room says about this device: on a call it takes a place
 * in it, and off the call it lets go. It borrows the engine's factory and
 * captures, and gives the engine back what arrives. There is no other way for
 * these calls to travel. Everything here runs on one serial dispatcher. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class ForwardedCallHost(
    private val session: RoomSession,
    private val on: ForwardingNode,
    private val factory: PeerConnectionFactory,
    private val localMedia: LocalMedia,
    scope: CoroutineScope,
    /** Whether the person is on a call with sound and pictures here. */
    private val active: () -> Boolean,
    /** A native connection owns the microphone, or no longer does. */
    private val microphone: (owner: Any, held: Boolean) -> Unit,
    private val remoteTracks: MutableStateFlow<List<RemoteTrack>>,
    private val connections: MutableStateFlow<Map<String, String>>,
) {
    private val node = requireNotNull(session.nodeRoom)
    private val serial = CoroutineScope(scope.coroutineContext + MediaDispatcher.limitedParallelism(1))
    val notice = MutableStateFlow<String?>(null)
    private var joined: Joined? = null
    private var closed = false
    /** The room's key is being replaced, so nobody may be on a call here. */
    private var held = false
    private var operator: String? = null
    @Volatile private var hidden = emptySet<String>()
    /** Somebody else's media has come this lately. Read under the room's lock. */
    @Volatile private var arriving = emptyMap<String, Long>()
    @Volatile private var place: Media? = null
    /** For diagnostics, while this device is on a call here. */
    @Volatile var facts: ForwardedCallFacts? = null
        private set
    private val wake = Channel<Unit>(Channel.CONFLATED)
    /** The latest round that this device has had a place in, on any call here. */
    @Volatile private var taken = 0L
    private val keeping = on.keeping?.let { ForwardedKeeping(session, it, { withContext(serial.coroutineContext) { forwarder() } },
        { event -> serial.launch { guarded { joined?.call?.receive(event) } } }, { taken }) }

    /** What this device keeps for the others, if it does. */
    val keeps get() = keeping?.state?.value

    init { require(on.access.node.event.id == node.event.id && on.device.pubkey == session.identity.devicePubkey) }

    private inner class Joined(val join: String) {
        var call: ForwardedRtpCall? = null
        var starting: Job? = null
        var state: ForwardedCallState? = null
        val adverts = ForwardedAdverts()
    }

    private fun guarded(action: () -> Unit) {
        try { action() } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { android.util.Log.w("KithMootMedia", "forwarded call step failed: ${whereItFailed(failure)}") }
    }

    fun start() {
        serial.launch { session.callWraps.collect { event -> guarded { joined?.call?.receive(event) } } }
        serial.launch {
            merge(session.mediaRoster.map { }, session.participants.map { }, session.epochState.map { },
                session.movedOn.map { }, session.credentialExpiry.map { }).conflate().collect { look() }
        }
        // Access, presence and the approval can all age without a word.
        serial.launch { while (isActive) { delay(1000); look() } }
        serial.launch { for (change in wake) guarded { joined?.call?.update() } }
        // Asked for early, so that a call need not wait for it.
        serial.launch { guarded { follow() }; runCatching { forwarder() } }
    }

    private fun look() = guarded {
        follow()
        joined?.call?.let { it.changed(); taken = maxOf(taken, it.serial) }
        keeping?.follow()
        tell()
    }

    private suspend fun forwarder(): String = operator ?: nodeCallIdentity(on.client, node, on.device).operator.also { operator = it }

    private fun follow() {
        if (closed || held) return
        val join = session.forwardedJoin()?.takeIf { active() && on.access.permitted() }
        if (joined != null && joined?.join != join) leave()
        if (join != null && joined == null && session.signedRtpPresence() != null) enter(join)
    }

    private fun enter(join: String) {
        val own = Joined(join)
        joined = own
        tell()
        own.starting = serial.launch {
            try {
                val pinned = forwarder()
                if (joined !== own) return@launch
                val call = ForwardedRtpCall(Room(join), session.signedRtpCall(), pinned, serial, Transport(), ::wants, ::expected,
                    { sending, holding -> show(own, sending, holding) }, { state -> own.state = state; if (joined === own) tell() })
                own.call = call
                call.start()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                android.util.Log.w("KithMootMedia", "forwarded call not started: ${whereItFailed(failure)}")
                own.call?.close()
                own.call = null
                delay(3000)
                if (joined === own) { joined = null; look() }
            }
        }
    }

    private fun leave() {
        val own = joined ?: return
        joined = null
        own.starting?.cancel()
        own.call?.close()
        // Still on the call as far as the room knows, but sending nothing.
        runCatching { session.showForwarded(own.join, emptyList(), false) }
        remoteTracks.value = emptyList()
        connections.value = emptyMap()
        arriving = emptyMap()
        notice.value = null
        facts = null
    }

    /** Nothing more is sent under the room's old key once this returns. The
     * person's microphone, camera and screen stay as they are, and so does what
     * this device keeps for the others. Never call it from here. */
    fun hold() = runBlocking(serial.coroutineContext.minusKey(Job)) {
        held = true
        if (joined != null) { leave(); notice.value = forwardedNotice(null, true, null) }
    }
    /** The new key is in use: take a place again. */
    fun resume() { serial.launch { held = false; look() } }

    /** Every connection is gone when this returns. Never call it from here. */
    fun stop() = runBlocking(serial.coroutineContext.minusKey(Job)) { leave() }
    fun close() = runBlocking(serial.coroutineContext.minusKey(Job)) { closed = true; leave(); keeping?.close() }

    /** A capture, a volume or whether the person is on the call changed. */
    fun update() { wake.trySend(Unit) }
    fun follows() { serial.launch { look() } }
    fun hide(devices: Set<String>) { if (hidden != devices) { hidden = devices; update() } }

    /** The device moved to another network. */
    fun networkChanged() { serial.launch { guarded { joined?.call?.networkChanged() } } }

    fun hears(device: String): Boolean = arriving[device]?.let { System.nanoTime() / 1_000_000 - it < 15_000 } == true

    private fun wants(): Set<String> = if (localMedia.tracks.value.any { it.role == Roles.SCREEN })
        setOf(Roles.MIC, Roles.CAMERA, Roles.SCREEN, Roles.SCREEN_AUDIO) else setOf(Roles.MIC, Roles.CAMERA)

    /** What others say that they are sending, by device and role. */
    private fun live(): Set<Pair<String, String>> = session.participants.value.flatMap { it.tracks }
        .filter { !it.muted }.map { it.device to it.role }.toSet()

    private fun expected(members: Set<String>, cameras: Set<String>): ForwardedMissing? {
        val approved = place?.approval?.tracks ?: return null
        val live = live()
        fun sent(device: String, role: String) = device != on.device.pubkey && device in members && (device to role) in live
        return when {
            approved.any { (device, tracks) -> Roles.MIC in tracks && sent(device, Roles.MIC) } -> ForwardedMissing.SOUND
            approved.any { (device, tracks) -> tracks[Roles.CAMERA] in cameras && sent(device, Roles.CAMERA) } -> ForwardedMissing.PICTURE
            else -> null
        }
    }

    private fun show(own: Joined, sending: Set<String>, holding: Boolean) {
        val epoch = (session.epochState.value as? RoomEpochState.Active)?.epoch ?: return
        if (joined === own) session.showForwarded(own.join, own.adverts.next(epoch, localMedia.tracks.value, sending), holding)
    }

    private fun tell() {
        val own = joined ?: return
        val state = own.state
        val others = session.signedRtpPresence()?.devices.orEmpty().keys - on.device.pubkey
        notice.value = forwardedNotice(state, others.isNotEmpty(), own.call?.remainingMillis, keeping != null)
        facts = ForwardedCallFacts(state?.phase, state?.trouble, state?.members.orEmpty().size, state?.unheard.orEmpty().size, keeping?.state?.value?.phase)
        connections.value = others.associateWith { device ->
            if (state?.phase == ForwardedCallState.Phase.CONNECTED && device in state.members && device !in state.unheard) "connected" else "connecting"
        }
    }

    private inner class Room(private val join: String) : ForwardedRoom {
        override val node get() = this@ForwardedCallHost.node
        override val device get() = session.identity.devicePubkey
        override val key get() = session.identity.deviceSecretKey
        override fun presence() = session.signedRtpPresence()
        override fun over() = closed || session.forwardedJoin() != join || session.movedOn.value != null
        // Decided here, on the call's own dispatcher. What the session checks
        // under the relay's lock may not come back here.
        override suspend fun send(event: NostrEvent, current: () -> Boolean) = current() && session.publishCallWrap(event)
    }

    private suspend fun login(): NodeTurnLogin {
        val held = (on.access.state.value as? NodeAccess.Active)?.takeIf { on.access.permitted() }
        val access = held ?: retryNodeRead { on.access.refresh() } as? NodeAccess.Active ?: throw NodeRequestException(403)
        return retryNodeRead { on.client.turn(node, access, on.device) }
    }

    private inner class Transport : ForwardedCallTransport {
        override suspend fun findRoute() = login().let { login ->
            findForwardedRoute(factory, serial, login.urls.filter { it in node.turnUrls }, login.username, login.credential)
        }
        override fun open(approval: SignedRtpCall.Active, plan: RtpPlan, ended: () -> Unit, lost: () -> Unit): ForwardedAudienceMedia =
            Media(approval, plan, ended, lost).also { place = it }
    }

    private class Description : SdpObserver {
        val done = CompletableDeferred<Unit>()
        override fun onSetSuccess() { done.complete(Unit) }
        override fun onSetFailure(message: String?) { done.completeExceptionally(IllegalStateException("Description refused")) }
        override fun onCreateSuccess(description: SessionDescription?) = Unit
        override fun onCreateFailure(message: String?) = onSetFailure(message)
    }

    /** One approved audience's connection and keys. */
    private inner class Media(val approval: SignedRtpCall.Active, private val plan: RtpPlan,
        private val ended: () -> Unit, private val lost: () -> Unit) : ForwardedAudienceMedia {
        private var over = false
        private val up = CompletableDeferred<Unit>()
        private val from = mutableSetOf<String>()
        private var lease: NodeCallLease? = null
        private var renewing: Job? = null
        private var mending: Job? = null
        /** One new relay login at a time. */
        private val turning = Mutex()
        private var sounds = emptyMap<ForwardedRtpLine, ForwardedSound>()
        private val slots: ForwardedRtpSlots
        private val sealed: Map<String, NostrEvent>
        private val member = NodeCallMember(on.client, node, on.device, approval.binding, approval.label)
        private var last: Any? = null
        private var uncertain = 0
        private var packets: Map<String, Long>? = null
        private val levels = AudioLevels()

        init {
            // Preview capture must stop before a native sender can exist.
            microphone(this, true)
            slots = ForwardedRtpSlots(approval, node, null, ::finished) { ms, action ->
                val timer = serial.launch { delay(ms); guarded(action) }
                AutoCloseable { timer.cancel() }
            }
            sealed = slots.seal(session.identity.deviceSecretKey)
        }

        private fun finished() {
            if (over) return
            over = true
            up.cancel()
            renewing?.cancel()
            mending?.cancel()
            lease?.close()
            val old = sounds.values
            sounds = emptyMap()
            if (place === this) { place = null; remoteTracks.value = emptyList() }
            old.forEach { sound -> runCatching { sound.dispose() } }
            // The next audience takes it over without the recorder stopping.
            serial.launch { delay(3000) }.invokeOnCompletion { microphone(this, false) }
            ended()
        }
        override fun close() = slots.close()

        override fun receive(event: NostrEvent) = slots.open(event, session.identity.deviceSecretKey)?.also { from += it }
        override fun heard() = from.toSet()
        override fun sealedFor(device: String) = sealed[device]
        override fun sealedAgain(device: String) = if (device in sealed) slots.sealAgain(session.identity.deviceSecretKey, device) else null
        override val connected get() = slots.connected
        override fun sending() = slots.sending()

        private val observer = object : PeerConnection.Observer {
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) = Unit
            override fun onConnectionChange(state: PeerConnection.PeerConnectionState?) {
                if (state == PeerConnection.PeerConnectionState.CONNECTED) up.complete(Unit)
                // A native callback must never wait for this call's own work.
                if (state == PeerConnection.PeerConnectionState.FAILED) {
                    up.completeExceptionally(IllegalStateException("Connection failed"))
                    serial.launch { if (!over && !startMending()) lost() }
                }
                if (state == PeerConnection.PeerConnectionState.DISCONNECTED) serial.launch { startMending() }
            }
            override fun onSignalingChange(state: PeerConnection.SignalingState?) = Unit
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) = Unit
            override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
            override fun onIceCandidate(candidate: IceCandidate?) = Unit
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) = Unit
            override fun onAddStream(stream: MediaStream?) = Unit
            override fun onRemoveStream(stream: MediaStream?) = Unit
            override fun onDataChannel(channel: DataChannel?) = Unit
            override fun onRenegotiationNeeded() = Unit
        }

        override suspend fun connect(route: String) {
            var step = "a relay login"
            try {
                withTimeout(20_000) {
                    val login = login()
                    val held = NodeCallLease(node, on.device.pubkey, on.access::permitted, requiredTurnUrl = route)
                    held.install(login)
                    check(!over)
                    lease = held
                    slots.attach(held)
                    step = "an offer"
                    val local = Description()
                    slots.open(factory, observer, forwardedRtpOrder(plan.members), local)
                    local.done.await()
                    step = "the relay"
                    val offer = slots.initialOffer()
                    step = "the node's answer"
                    val answer = member.offer(offer)
                    val remote = Description()
                    slots.answer(answer.sdp, answer.proof, remote)
                    remote.done.await()
                    step = "the connection"
                    up.await()
                    slots.verifyRoute()
                    sounds = slots.sounds(::update)
                    renewing = serial.launch { renew(held) }
                    publish()
                }
            } catch (timeout: TimeoutCancellationException) {
                android.util.Log.w("KithMootMedia", "forwarded call waited too long for $step")
                throw timeout
            }
        }

        /** Each relay login lasts five minutes. Move to a new one on the same
         * connection. If that cannot be proven, the connection ends when the
         * old login does and a new audience follows. */
        private suspend fun renew(held: NodeCallLease) {
            while (!over) {
                val left = slots.loginRemainingMillis
                if (left > RENEW_MS) { delay(left - RENEW_MS); continue }
                // A mended connection has a new login already.
                when (turning.withLock { if (slots.loginRemainingMillis > RENEW_MS) true else renewNow(held) }) {
                    false -> return
                    null -> delay(5000)
                    true -> Unit
                }
            }
        }

        override fun mend() { if (!startMending(true)) lost() }

        /** A phone that changes network, or a train in a tunnel, breaks the
         * way to the relay and nothing else. Mend it here and nobody else
         * notices. The forwarder gives a silent connection up after 30
         * seconds, and some have passed before this end knows. False if this
         * connection is not one to mend: it never worked, or is being renewed. */
        private fun startMending(certain: Boolean = false): Boolean {
            if (over || mending?.isActive == true) return true
            val held = lease ?: return false
            if (renewing == null || !turning.tryLock()) return false
            mending = serial.launch(start = CoroutineStart.UNDISPATCHED) {
                val mended = try { withTimeoutOrNull(MEND_MS) { mendNow(held, certain) } ?: false }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { false }
                    finally { turning.unlock() }
                if (!mended && !over) lost()
            }
            return true
        }

        private suspend fun mendNow(held: NodeCallLease, certain: Boolean): Boolean {
            while (!over && (certain || !slots.connected)) {
                try {
                    val login = login()
                    // It came back by itself.
                    if (over || !certain && slots.connected) return true
                    held.install(login)
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { delay(1500); continue }
                slots.rotateLogin(broken = true) { offer -> member.offer(offer) }
                return true
            }
            return true
        }

        /** False once this connection has ended, null if there was no login to be had. */
        private suspend fun renewNow(held: NodeCallLease): Boolean? {
            val before = held.servers().single().username
            try {
                val login = login()
                if (over) return false
                if (login.username == before) return null
                // Nothing may run between these two.
                held.install(login)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { return null }
            return try { slots.rotateLogin { offer -> member.offer(offer) }; true }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { false }
        }

        override fun sync(): ForwardedCameraSelection? {
            // The roster and its view of people can differ for a moment. What
            // was allowed stays as it is until they agree, though not for long.
            val roles = try { slots.roomRoles(session).also { uncertain = 0 } }
                catch (failure: Exception) { if (over || ++uncertain > 4) throw failure; return null }
            val captures = if (active()) forwardedCaptures(localMedia.tracks.value) else emptyList()
            val gains = sounds.entries.mapNotNull { (line, sound) -> sound.gain?.let { line.id to it } }.toMap()
            val live = live().filter { it.second == Roles.CAMERA }.map { it.first }.toSet()
            val screens = slots.screens().filter { it in roles.presentations }
            val video = forwardedCameras(slots.cameras(), hidden, live) + screens
            val wanted = listOf(captures, roles.microphoneOwner, roles.monitorOwner, roles.audible, roles.presentations, gains, video)
            if (wanted == last) return null
            val page = slots.sync(captures, roles, gains, video.toSet())
            last = wanted
            localMedia.adaptCamera(VideoLadder.rungFor(plan.members.size - 1))
            publish()
            return page
        }

        override suspend fun select(sequence: Long, ids: List<String>, withinMs: Long) = member.select(sequence, ids, withinMs)

        override suspend fun look(): Boolean {
            val (feedback, stats) = slots.look() ?: return false
            if (stats != null) count(stats)
            // Pressure changed, so the same wishes may now mean other pictures.
            if (feedback.changed) last = null
            return feedback.changed || uncertain > 0
        }

        /** How each person's sound has arrived lately. One connection brings everybody's. */
        private val health = java.util.concurrent.ConcurrentHashMap<String, IncomingAudioHealth>()
        fun incomingAudio(now: Long): Map<String, IncomingAudioWindow> =
            if (over) emptyMap() else health.mapNotNull { (device, sound) -> sound.window(now)?.let { device to it } }.toMap()

        private fun count(stats: List<CallRouteStat>) {
            val lines = slots.received().associateBy { it.mid }
            val at = android.os.SystemClock.elapsedRealtime()
            stats.filter { it.type == "inbound-rtp" }.groupBy { lines[it.members["mid"] as? String]?.device }.forEach { (device, own) ->
                if (device != null) health.getOrPut(device, ::IncomingAudioHealth).update(at, own.asSequence())
            }
            val now = System.nanoTime() / 1_000_000
            val counts = mutableMapOf<String, Long>()
            for (stat in stats) if (stat.type == "inbound-rtp") {
                val line = lines[stat.members["mid"] as? String] ?: continue
                counts[line.id] = (stat.members["packetsReceived"] as? Number)?.toLong() ?: 0
            }
            val before = packets
            packets = counts
            val heard = lines.values.filter { (counts[it.id] ?: 0) > (before?.get(it.id) ?: 0) }.map { it.device }
            arriving = arriving.filterValues { now - it < 15_000 } + heard.associateWith { now }
        }
        override suspend fun received(): Long? = packets?.values?.sum()

        private fun publish() {
            if (place !== this || over) return
            val lines = slots.received().associateBy { it.id }
            val next = sounds.map { (line, sound) -> RemoteTrack(line.device, sound, line.id, line.mid, role = line.role) } +
                slots.pictures().map { (id, track) -> lines.getValue(id).let { RemoteTrack(it.device, track, id, it.mid, role = it.role) } }
            if (remoteTracks.value != next) remoteTracks.value = next
        }

        suspend fun speech(): ForwardedSpeech? {
            val stats = slots.stats() ?: return null
            val lines = slots.received().associateBy { it.mid }
            val people = mutableMapOf<String, Double>()
            var playing: Double? = null
            var local: Double? = null
            for (stat in stats) {
                if ((stat.members["kind"] ?: stat.members["mediaType"]) != "audio") continue
                if (stat.type == "media-source") levels.read(stat.id, stat.members)?.let { local = maxOf(local ?: 0.0, it) }
                val line = lines[stat.members["mid"] as? String]?.takeIf { stat.type == "inbound-rtp" } ?: continue
                val level = levels.read(stat.id, stat.members) ?: continue
                playing = maxOf(playing ?: 0.0, level)
                if (line.role == Roles.MIC) people[line.device] = maxOf(people[line.device] ?: 0.0, level)
            }
            return ForwardedSpeech(people, local, playing)
        }

        suspend fun details(): Map<String, CallConnection> {
            val stats = slots.stats().orEmpty()
            return connections.value.mapValues { (_, state) -> observedCallConnection(state, if (state == "connected") stats else emptyList()) }
        }
    }

    /** Who is heard now, this device's own sound, and all that plays here. */
    suspend fun speech(): ForwardedSpeech? = kotlinx.coroutines.withContext(serial.coroutineContext.minusKey(Job)) {
        place?.let { media -> runCatching { media.speech() }.getOrNull() }
    }
    fun incomingAudio(now: Long): Map<String, IncomingAudioWindow> = place?.incomingAudio(now).orEmpty()

    suspend fun details(): Map<String, CallConnection> = kotlinx.coroutines.withContext(serial.coroutineContext.minusKey(Job)) {
        place?.details() ?: connections.value.mapValues { (_, state) -> observedCallConnection(state, emptyList()) }
    }

    private companion object { const val RENEW_MS = 60_000L; const val MEND_MS = 20_000L }
}

internal class ForwardedSpeech(val people: Map<String, Double>, val local: Double?, val playing: Double?)
