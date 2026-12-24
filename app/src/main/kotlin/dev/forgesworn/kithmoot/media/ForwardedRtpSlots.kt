package dev.forgesworn.kithmoot.media

import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.protocol.SignedRtpCall
import dev.forgesworn.kithmoot.protocol.ForwardedRtpGroup
import dev.forgesworn.kithmoot.protocol.NodeRoomRecord
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.session.RoomSession
import dev.forgesworn.kithmoot.session.Roles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.webrtc.CryptoOptions
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpParameters
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.VideoSink

/** One connection per approved generation. The room controller owns admission,
 * operator pinning, signalling, capture and immediate withdrawal on change. A
 * TURN login alone never admits a group. Use on the call executor. No ordinary
 * mesh entry point invokes this. */
internal class ForwardedRtpSlots(
    private val admission: SignedRtpCall.Active,
    private val node: NodeRoomRecord,
    lease: NodeCallLease?,
    /** However it ended. Its keys and its connection are gone. */
    private val onClosed: () -> Unit = {},
    // Schedule and cancel on the same serial call executor as the peer.
    private val schedule: (Long, () -> Unit) -> AutoCloseable,
) : AutoCloseable {
    /** The keys come first, so that others need not wait for this device's
     * relay login. Nothing can connect until it is here. */
    private var relay: NodeCallLease? = lease
    private val lease get() = checkNotNull(relay)
    private class Slot(val handle: Long, val send: Boolean, val video: Boolean, var installed: Boolean = false)
    private val active = mutableMapOf<String, Slot>()
    private var connection: PeerConnection? = null
    private var preparation: AutoCloseable? = null
    private var preGatherRelay = false
    @Volatile private var closed = false
    private var grantsDelivered = false
    private var sealed = false
    private var verified = false
    private var releasedOffer: String? = null
    private var order = emptyList<String>()
    private var lines = emptyList<ForwardedRtpLine>()
    private var media: ForwardedRtpMedia? = null
    private lateinit var bound: NodeCallLease.Allocation
    private var rotating: NodeCallLease.Allocation? = null
    private val audience = admission.audience
    private val group = ForwardedRtpGroup(audience, admission.tracks, ::install)
    private var deadline: AutoCloseable? = null
    private var watcher: Job? = null
    private var watchedRoom: RoomSession? = null
    private var followRoomRoles = false
    private val references = admission.tracks.getValue(audience.local).mapValuesTo(mutableMapOf()) { Entropy.bytes(16).toHex() }
    private var presentationVersion = 0L
    private var advertised: Set<String>? = null

    private fun updatePresence() {
        val current = checkNotNull(media)
        val live = current.sendingRoles()
        if (presentationVersion != current.presentationVersion) {
            references[Roles.SCREEN] = Entropy.bytes(16).toHex()
            presentationVersion = current.presentationVersion
        } else if (live == advertised) return
        checkNotNull(watchedRoom).setSignedRtpTracks(admission, forwardedRtpAdverts(references, live))
        advertised = live
    }

    init {
        require(admission.nodeId == node.event.id)
        admission.onRetire(::close)
        recheck()
    }

    /** This device's login for the relay, for this generation alone. */
    fun attach(next: NodeCallLease) {
        check(!closed && relay == null)
        relay = next
        recheck()
    }

    /** This device's media keys, each sealed for one approved member. There is
     * no second set of keys. */
    fun seal(deviceSecret: ByteArray): Map<String, NostrEvent> = keyed {
        check(!sealed)
        // Every receiver is bound before the offer and refuses all media
        // until its publisher's own keys arrive, whenever that is.
        for ((device, tracks) in admission.tracks) if (device != audience.local) for ((role, publication) in tracks)
            reserve(publication, false, role == Roles.CAMERA || role == Roles.SCREEN)
        group.publish(deviceSecret, roomEnds = admission.expiresAt).also { sealed = true }
    }

    /** The same keys sealed once more, for a member who has not had them. */
    fun sealAgain(deviceSecret: ByteArray, device: String): NostrEvent = keyed {
        check(sealed)
        group.publishAgain(deviceSecret, device, roomEnds = admission.expiresAt)
    }

    /** Whose keys these are, once their media can be opened here. */
    fun open(event: NostrEvent, deviceSecret: ByteArray): String? = keyed { group.receiveFrom(event, deviceSecret) }

    private inline fun <T> keyed(action: () -> T): T {
        try {
            check(!closed && node.room == audience.room && admission.current())
            return action()
        } catch (failure: Throwable) { close(); throw failure }
    }

    /** Attach on the serial call scope before exchanging grants. Room
     * changes wake the owner even when no UI or stats sampler is running.
     * The clock also catches access and presence ageing without an event.
     * A route owner must close immediately on losing operator control. */
    fun watchRoom(scope: CoroutineScope, room: RoomSession): Job = authorised {
        require(room.nodeRoom?.event?.id == node.event.id && room.identity.devicePubkey == audience.local)
        watchedRoom = room
        watch(scope, merge(room.mediaRoster.map { Unit }, room.participants.map { Unit },
            room.epochState.map { Unit }, room.movedOn.map { Unit }, room.credentialExpiry.map { Unit }))
    }

    internal fun watch(scope: CoroutineScope, changes: Flow<Unit>): Job {
        check(scope.isActive && !closed && watcher == null)
        recheck()
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val elapsed = flow { while (true) { delay(1000L); emit(Unit) } }
                merge(changes, elapsed).collect {
                    if (!closed) runCatching {
                        recheck()
                        if (followRoomRoles) {
                            checkNotNull(media).restrict(roomRoles())
                            updatePresence()
                        }
                    }.onFailure { close() }
                }
            } finally { close() }
        }
        watcher = job
        return job
    }

    /** Call immediately on a room, access, route or roster notification.
     * The timer also handles silent credential expiry without a notification. */
    fun recheck() {
        if (closed) return
        try {
            deadline?.close()
            deadline = null
            check(admission.current())
            val left = relay?.let { lease ->
                check(lease.permitted())
                if (!::bound.isInitialized) bound = lease.allocation()
                lease.assertConfiguration(node, audience.local, (rotating ?: bound).servers, relayOnly = true)
                minOf(admission.remainingMillis(), lease.remainingMillis(), bound.remainingMillis())
            } ?: admission.remainingMillis()
            check(left > 0L)
            deadline = schedule(left) {
                deadline = null
                if (!closed) runCatching { recheck() }.onFailure { close() }
            }
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    private fun install(publication: String, send: Boolean, video: Boolean, epoch: Int,
        record: ByteArray, metadata: ByteArray): AutoCloseable {
        check(!closed)
        val slot = active[publication] ?: reserve(publication, send, video)
        check(slot.send == send && slot.video == video && !slot.installed)
        // A slot that cannot be used is retired with the rest, on close.
        check(FleetwingNative.initialise(slot.handle, send, epoch, record, metadata))
        slot.installed = true
        return AutoCloseable { retire(publication) }
    }

    private fun reserve(publication: String, send: Boolean, video: Boolean): Slot {
        check(publication !in active)
        val handle = if (send) FleetwingNative.createDormantSender(video) else FleetwingNative.create(false, video)
        check(handle != 0L)
        return Slot(handle, send, video).also { active[publication] = it }
    }

    private fun retire(publication: String) {
        val slot = active.remove(publication) ?: return
        FleetwingNative.retire(slot.handle, slot.send)
    }

    private inline fun <T> authorised(action: (List<PeerConnection.IceServer>) -> T): T {
        try {
            check(!closed && node.room == audience.room && admission.current())
            check(bound.remainingMillis() > 0L)
            val servers = (rotating ?: bound).servers
            lease.assertConfiguration(node, audience.local, servers, relayOnly = true)
            return action(servers).also {
                check(!closed && admission.current() && bound.remainingMillis() > 0L)
                lease.assertConfiguration(node, audience.local, servers, relayOnly = true)
            }
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    /** Do not hand out a batch to an unguarded socket. The local media
     * slots exist when sealing finishes, before the last relay receipt. */
    suspend fun publishGrants(): Map<String, String> {
        try {
            val room = checkNotNull(watchedRoom)
            val watching = checkNotNull(watcher)
            val allocation = bound
            val started = System.nanoTime()
            val lifetimeMs = admission.remainingMillis()
            val expiry = admission.expiresAt
            val confirmed = room.publishSignedRtpGrants(admission, {
                !closed && watching.isActive && allocation.remainingMillis() > 0 &&
                    System.nanoTime() - started in 0L until lifetimeMs * 1_000_000L
            }) {
                authorised { group.publish(room.identity.deviceSecretKey, roomEnds = expiry) }
            }
            return authorised {
                check(watching.isActive && allocation === bound)
                grantsDelivered = true
                confirmed
            }
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    fun receive(event: NostrEvent, deviceSecret: ByteArray, publisher: String) = authorised {
        group.receive(event, deviceSecret, publisher)
    }

    fun receiveFrom(event: NostrEvent, deviceSecret: ByteArray) = authorised {
        group.receiveFrom(event, deviceSecret)
    }

    private fun configuration(servers: List<PeerConnection.IceServer>) =
        PeerConnection.RTCConfiguration(forwardedRtpServers(servers)).apply {
            cryptoOptions = CryptoOptions.builder().setRequireFrameEncryption(true).createCryptoOptions()
            iceTransportsType = PeerConnection.IceTransportsType.RELAY
            iceCandidatePoolSize = if (preGatherRelay) 1 else 0
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
        }

    private fun emptyPeer(factory: PeerConnectionFactory, observer: PeerConnection.Observer,
        servers: List<PeerConnection.IceServer>): PeerConnection {
        check(connection == null)
        val peer = checkNotNull(factory.createPeerConnection(configuration(servers), observer))
        connection = peer
        // Reserved audio slots can start the device before negotiation.
        peer.setAudioRecording(false)
        peer.setAudioPlayout(false)
        return peer
    }

    /** Only the signed approval can start fresh relay gathering. Keep the
     * peer private and empty until this exact group has all its grants.
     * A roster change, lease expiry or a stalled exchange retires it. */
    fun prepareRelay(factory: PeerConnectionFactory, observer: PeerConnection.Observer): (List<String>, SdpObserver) -> Unit =
        authorised { servers ->
            check(!group.ready() && watcher?.isActive == true && watchedRoom != null)
            val started = System.nanoTime()
            preGatherRelay = true
            val peer = emptyPeer(factory, observer, servers)
            preparation = schedule(10_000L) {
                if (preparation != null && !closed) close()
            }
            val finish: (List<String>, SdpObserver) -> Unit = { ids, local ->
                authorised {
                    check(preparation != null && connection === peer && grantsDelivered && watcher?.isActive == true)
                    check(System.nanoTime() - started in 0L until 10_000_000_000L)
                    check(peer.localDescription == null && peer.remoteDescription == null && peer.transceivers.isEmpty())
                    preparation?.close()
                    preparation = null
                    negotiate(factory, peer, ids, local)
                }
            }
            finish
        }

    /** The approved publication order, never a remote SDP, assigns identity.
     * This side creates the offer. All callbacks precede negotiation and
     * attachment of the first track. Do not retain Java transceiver wrappers. */
    fun open(factory: PeerConnectionFactory, observer: PeerConnection.Observer, order: List<String>, local: SdpObserver) =
        authorised { servers ->
            check(grantsDelivered || sealed)
            negotiate(factory, emptyPeer(factory, observer, servers), order, local)
        }

    private fun negotiate(factory: PeerConnectionFactory, peer: PeerConnection, order: List<String>, local: SdpObserver) {
        require(order.size == active.size && order.toSet() == active.keys)
        val codecs = FleetwingCodecs(factory)
        this.order = order.toList()
        for (id in this.order) {
            val slot = active.getValue(id)
            val kind = if (slot.video) MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO else MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO
            val direction = if (slot.send) RtpTransceiver.RtpTransceiverDirection.SEND_ONLY
                else RtpTransceiver.RtpTransceiverDirection.RECV_ONLY
            // Native audio can emit packets for an unbound sender when
            // another sender starts the shared recorder. No encoding is
            // authorised by reserving a transceiver or receiving a grant.
            val encodings = if (slot.send) listOf(RtpParameters.Encoding(null, false, null)) else emptyList()
            val transceiver = checkNotNull(peer.addTransceiver(kind,
                RtpTransceiver.RtpTransceiverInit(direction, emptyList(), encodings)))
            check(transceiver.mediaType == kind && transceiver.direction == direction)
            check(transceiver.setCodecPreferences(codecs.forVideo(slot.video)).isSuccess)
            if (slot.send) transceiver.sender.setFrameEncryptor { slot.handle }
            else transceiver.receiver.setFrameDecryptor { slot.handle }
        }
        peer.offerRepairingSound(local)
    }

    private fun relaySdp(sdp: String): String {
        require(relayDescription(sdp))
        return sdp
    }

    /** Call once after setting the local offer. No media can start during
     * gathering or on a timeout. */
    suspend fun initialOffer(beforeRelease: (() -> Unit)? = null): String {
        try {
            val ready = initialForwardedOffer(beforeRelease) {
                authorised {
                    val peer = checkNotNull(connection)
                    check(releasedOffer == null && !verified && media == null && peer.remoteDescription == null)
                    val local = checkNotNull(peer.localDescription)
                    check(local.type == SessionDescription.Type.OFFER)
                    local.description
                }
            }
            return authorised {
                check(releasedOffer == null && sameRtpOffer(ready, offer()))
                releasedOffer = ready
                ready
            }
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    /** Non-trickle offer. Neither a remote call id nor a forwarded SDP
     * selects the local device, the approved publications or the keys. */
    private fun offer(): String = authorised {
        val peer = checkNotNull(connection)
        check(!verified)
        val local = checkNotNull(peer.localDescription)
        check(local.type == SessionDescription.Type.OFFER)
        relaySdp(local.description)
    }

    fun answer(sdp: String, proof: String, observer: SdpObserver) = authorised {
        val local = checkNotNull(releasedOffer)
        releasedOffer = null
        check(sameRtpOffer(local, offer())) { "Local offer changed before answer" }
        val remote = relaySdp(sdp)
        check(admission.authenticate(local, remote, proof)) { "Unverified answer" }
        check(sameRtpOffer(local, offer())) { "Local offer changed during verification" }
        lines = forwardedRtpLayout(admission.tracks, audience.local, order, local, sdp)
        verified = true
        checkNotNull(connection).setRemoteDescription(observer, SessionDescription(SessionDescription.Type.ANSWER, sdp))
    }

    private fun connected(): PeerConnection {
        val peer = checkNotNull(connection)
        check(verified && peer.remoteDescription?.type == SessionDescription.Type.ANSWER &&
            peer.signalingState() == PeerConnection.SignalingState.STABLE &&
            peer.connectionState() == PeerConnection.PeerConnectionState.CONNECTED)
        return peer
    }

    /** Call after setRemoteDescription succeeds and the peer connects.
     * A proof never authorises capture or playout by itself. No raw peer
     * or receiver wrapper escapes the signed generation. */
    suspend fun verifyRoute(): String? {
        try {
            val peer = authorised { connected().also { check(media == null && rotating == null) } }
            val selected = withTimeout(2_500L) {
                settledForwardedStats(generateSequence(20L) { minOf(it * 2, 100L) }) { forwardedStats(authorised { connected().also { check(it === peer) } }) }
                    ?.let(::forwardedRelayPair)
            }
            return authorised {
                check(connected() === peer && media == null && rotating == null)
                check(selected != null && selected.type == "relay")
                check(selected.ufrag == null || selected.ufrag == localUfrag(peer.localDescription?.description))
                media = ForwardedRtpMedia(peer, lines, admission.ownDevices, admission.label) { id, enabled ->
                    val slot = active.getValue(id)
                    check(slot.send && FleetwingNative.allowPublication(slot.handle, enabled))
                }
                selected.relayProtocol
            }
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    internal fun roomRoles(room: RoomSession = checkNotNull(watchedRoom)): ForwardedRtpAudio {
        val current = checkNotNull(room.signedRtpPresence())
        check(admission.admits(room.identity.devicePubkey, current))
        return forwardedRtpAudio(audience.local, current, admission.tracks, room.participants.value,
            room.retiredRtpReferences())
    }

    /** Plan on the call executor. A stale UI choice may be rejected
     * without ending audio. Applying it still checks this live generation. */
    fun cameraPage(index: Int, size: Int, pin: String? = null): ForwardedCameraPage {
        val approved = authorised { check(media != null); lines }
        return forwardedCameraPage(approved, index, size, pin)
    }

    /** The same for a room controller that already knows the current roles.
     * There is no media before the route is proven. Afterwards a mute or a
     * withdrawn right applies at once, also while the connection is mended. */
    fun sync(captures: List<LocalTrack>, roles: ForwardedRtpAudio, gains: Map<String, Double>, video: Set<String>): ForwardedCameraSelection? = authorised {
        checkNotNull(media).apply(captures, roles.microphoneOwner, roles.monitorOwner, captures.any { it.role == Roles.SCREEN_AUDIO },
            gains.filterKeys { it in roles.audible }, video.associateWith { id -> tiles.getOrPut(id, ::ForwardedTile) }, SpeechCamera(), roles)
    }

    private val tiles = mutableMapOf<String, ForwardedTile>()

    /** What this device is really sending, by role. */
    fun sending(): Set<String> = if (closed) emptySet() else media?.sendingRoles().orEmpty()
    fun pictures(): Map<String, org.webrtc.VideoTrack> = if (closed) emptyMap() else media?.pictures().orEmpty()
    fun received(): List<ForwardedRtpLine> = lines.filter { !it.send }
    fun cameras(): List<ForwardedRtpLine> = received().filter { it.role == Roles.CAMERA }
    fun screens(): List<String> = received().filter { it.role == Roles.SCREEN }.map { it.id }

    /** Once a second: whether pressure has changed what can be sent or shown,
     * and the report that says so. Null once this generation is over. */
    suspend fun look(): Pair<ForwardedAudioFeedback, List<CallRouteStat>?>? = if (closed) null else sample(route = false) { active, source, stats ->
        active.feedback(source, System.nanoTime() / 1_000_000, stats.orEmpty()) to stats
    }

    /** Everybody else's sound, silent until the room asks for it. */
    fun sounds(changed: () -> Unit): Map<ForwardedRtpLine, ForwardedSound> = authorised {
        check(media != null)
        val receivers = checkNotNull(connection).transceivers.associateBy { it.mid }
        lines.filter { !it.send && !it.video && it.device !in admission.ownDevices }.associateWith {
            ForwardedSound.retain(receivers.getValue(it.mid).receiver.track() as org.webrtc.AudioTrack, it.id, changed)
        }
    }

    /** Null once this generation is over. */
    suspend fun stats(): List<CallRouteStat>? {
        val peer = connection?.takeUnless { closed } ?: return null
        return kotlinx.coroutines.withTimeoutOrNull(1_000L) { forwardedStats(peer) }?.takeIf { !closed && connection === peer }
    }
    val connected: Boolean get() = !closed && connection?.connectionState() == PeerConnection.PeerConnectionState.CONNECTED
    /** Until the login that carries this connection runs out. */
    val loginRemainingMillis: Long get() = if (closed || !::bound.isInitialized) 0 else bound.remainingMillis()

    /** Read only the admitted room on the call executor. Stop the old
     * source and sinks on a handover before applying local volume choices.
     * Share sound still requires separate consent and an active screen. */
    fun syncRoomMedia(
        captures: List<LocalTrack>, shareSound: Boolean = false, gains: Map<String, Double> = emptyMap(),
        video: Map<String, VideoSink> = emptyMap(), camera: SpeechCamera = SpeechCamera(),
    ) = authorised {
        val roles = roomRoles()
        followRoomRoles = true
        check(connection?.connectionState() == PeerConnection.PeerConnectionState.CONNECTED)
        checkNotNull(media).apply(captures, roles.microphoneOwner, roles.monitorOwner, shareSound,
            gains.filterKeys { it in roles.audible }, video, camera, roles).also { updatePresence() }
    }

    /** Run immediately on capture, claim, gallery and mute changes. Empty
     * maps withhold all remote sound and pictures. Keys are publication ids.
     * Send a returned selection to the pinned operator for this generation.
     * Any control channel failure must withdraw the entire trial. */
    fun syncMedia(
        captures: List<LocalTrack>, microphoneOwner: Boolean, monitorOwner: Boolean,
        shareSound: Boolean = false, gains: Map<String, Double> = emptyMap(),
        video: Map<String, VideoSink> = emptyMap(), camera: SpeechCamera = SpeechCamera(),
    ) = authorised {
        check(connection?.connectionState() == PeerConnection.PeerConnectionState.CONNECTED)
        check(!followRoomRoles) // A watched room may never bypass its live role checks.
        checkNotNull(media).apply(captures, microphoneOwner, monitorOwner, shareSound, gains, video, camera)
    }

    /** Signed frame counters for the current generation only. No media or
     * key material leaves the native transform. */
    fun frameCounts(): Map<String, Long> = authorised {
        check(media != null)
        active.mapValues { (_, slot) -> FleetwingNative.count(slot.handle, slot.send) }
    }

    private suspend fun <T> sample(
        route: Boolean = true, read: (ForwardedRtpMedia, Any, List<CallRouteStat>?) -> T,
    ): T {
        val (peer, source) = authorised { checkNotNull(connection) to checkNotNull(media).source }
        suspend fun report() = forwardedStats(authorised { peer.also { check(connection === peer) } })
        val stats = kotlinx.coroutines.withTimeoutOrNull(1_000L) {
            if (route) settledForwardedStats { report() } else report()
        }
        return authorised {
            check(connection === peer)
            read(checkNotNull(media), source, stats)
        }
    }

    /** Diagnostics alone do not advance the gallery pressure controller. */
    suspend fun reception(): ForwardedRtpReception = sample { _, _, stats ->
        ForwardedRtpReception(lines, stats)
    }

    /** Sample once per second. On a change reapply the latest local choices
     * with syncMedia. No captured source or old choice crosses the suspension. */
    suspend fun audioFeedback(): ForwardedAudioFeedback = sample(route = false) { active, source, stats ->
        active.feedback(source, System.nanoTime() / 1_000_000, stats.orEmpty())
    }

    /** One native report for both checks. A second sample could appear
     * healthy after a timeout and misattribute the gap to the route. Only
     * a relay pair waiting on its own keepalive is read again. */
    suspend fun receptionAndFeedback(): Pair<ForwardedRtpReception, ForwardedAudioFeedback> = sample { active, source, stats ->
        ForwardedRtpReception(lines, stats) to active.feedback(source, System.nanoTime() / 1_000_000, stats.orEmpty())
    }

    /** Called just after the node installs a scheduled login. Keep the
     * current deadline and all media handles until both proofs finish.
     * A different route, failed exchange or unavailable proof ends the trial. */
    suspend fun rotateLogin(broken: Boolean = false, exchange: suspend (String) -> ForwardedRtpAnswer) {
        try {
            check(!closed && verified && media != null && rotating == null && admission.current())
            val peer = checkNotNull(connection)
            val next = lease.allocation()
            val fresh = next.servers.single()
            val old = bound.servers.single()
            check(fresh.urls == old.urls && fresh.username != old.username)
            rotating = next
            recheck()
            fun current(): Boolean {
                if (closed || peer !== connection || rotating !== next || !admission.current() ||
                    bound.remainingMillis() <= 0L || next.remainingMillis() <= 0L) return false
                return runCatching {
                    lease.assertConfiguration(node, audience.local, next.servers, relayOnly = true)
                }.isSuccess
            }
            restartForwardedRtp(NativeRtpRestart(peer, configuration(next.servers)), bound.remainingMillis(),
                ::current, exchange, admission::authenticate, broken)
            check(current())
            bound = next
            rotating = null
            recheck()
        } catch (failure: Throwable) {
            // Whoever mends it says that the connection was lost, and closes this.
            if (!broken) close()
            throw failure
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        releasedOffer = null
        watcher?.cancel()
        watcher = null
        val room = watchedRoom
        watchedRoom = null
        rotating = null
        val peer = connection
        connection = null
        // Retire the transforms even if WebRTC still owns a native reference.
        try {
            try {
                try { preparation?.close() } finally { deadline?.close() }
            } finally { admission.close() }
        } finally {
            try {
                try {
                    try { group.close() } finally { active.keys.toList().forEach(::retire) }
                } finally { media?.close() }
            } finally {
                media = null
                try { peer?.dispose() } finally { try { room?.clearSignedRtpTracks(admission) } finally { onClosed() } }
            }
        }
    }
}
