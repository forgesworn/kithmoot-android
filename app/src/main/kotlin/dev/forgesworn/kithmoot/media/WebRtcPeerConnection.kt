package dev.forgesworn.kithmoot.media

import android.util.Log
import kotlinx.coroutines.suspendCancellableCoroutine
import org.webrtc.IceCandidate
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.RtpSender
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.VideoTrack
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * The real peer connection, behind the interface the negotiation machine is
 * written against.
 *
 * Everything here is mechanical: turning libwebrtc's four-method callback
 * observer into suspending functions, and mapping two enums. All the judgement -
 * who gives way in a collision, what to do with a candidate that arrived early -
 * lives in [PeerLink], where it can be tested without any of this.
 */
class WebRtcPeerConnection(
    private val connection: PeerConnection,
    /**
     * Re-read the remote tracks and their transceiver `currentDirection`.
     *
     * `currentDirection` only settles once an answer is applied - ours or the
     * far end's - so this fires after both [setRemoteDescription] (the far
     * end's answer, or its offer on the answering side) and, from
     * [setLocalDescription], our own answer. Skipping either leaves a track
     * that arrived on that description marked "not receiving".
     */
    private val onDescriptionApplied: () -> Unit = {},
    /**
     * What this connection is sending, by track id.
     *
     * Read from the caller's own record of the senders it added rather than
     * from `connection.senders`, which mints Java wrappers around native
     * objects on every read - the same disposal hazard `withTransceiver` exists
     * for. The caller already knows; asking libwebrtc would only be a way of
     * being told again, expensively.
     */
    private val localMedia: () -> Set<String>? = { null },
    /** The camera sender's bitrate ceiling at the moment a slot binds it; 0 for none. See [VideoLadder]. */
    private val cameraBitrate: () -> Int = { 0 },
    private val speechCamera: () -> SpeechCamera = { SpeechCamera() },
) : PeerConnectionHandle {

    private val lifetime = NativePeerLifetime(connection)
    internal var fleetwing: Fleetwing? = null
    private var installedSlots = 0
    private var boundMids: List<String?>? = null

    private fun <T> readNative(fallback: T, action: () -> T): T =
        runCatching { lifetime.use(action) }.getOrDefault(fallback)

    override fun localMedia(): Set<String>? = runCatching { localMedia.invoke() }.getOrNull()

    override fun signalingState(): SignalingState = readNative(SignalingState.CLOSED) {
        when (connection.signalingState()) {
            PeerConnection.SignalingState.STABLE -> SignalingState.STABLE
            PeerConnection.SignalingState.HAVE_LOCAL_OFFER -> SignalingState.HAVE_LOCAL_OFFER
            PeerConnection.SignalingState.HAVE_REMOTE_OFFER -> SignalingState.HAVE_REMOTE_OFFER
            PeerConnection.SignalingState.HAVE_LOCAL_PRANSWER -> SignalingState.HAVE_LOCAL_PRANSWER
            PeerConnection.SignalingState.HAVE_REMOTE_PRANSWER -> SignalingState.HAVE_REMOTE_PRANSWER
            PeerConnection.SignalingState.CLOSED, null -> SignalingState.CLOSED
        }
    }

    override suspend fun setLocalDescription(): SdpData {
        awaitSet { observer -> lifetime.use { connection.setLocalDescription(observer) } }
        // Only now does a sender have a stream to stop: on the answering side
        // it gets one when the answer is applied, not when its slot is bound.
        settleAudioSenders()
        val local = lifetime.use { connection.localDescription } ?: throw IllegalStateException("no local description after setting one")
        // A transceiver's current direction only settles when an answer is
        // applied. On the answering side that answer is our own, so the
        // remote tracks must be re-read here too - otherwise a far-end offer
        // leaves its new tracks marked "not receiving" and the tile never
        // gets its video.
        if (local.type == SessionDescription.Type.ANSWER) onDescriptionApplied()
        return SdpData(local.type.canonicalForm(), local.description)
    }

    override suspend fun setRemoteDescription(sdp: SdpData) {
        val mids = if (fleetwing == null) emptyList() else sdpMids(sdp.sdp).also {
            require(boundMids == null || boundMids == it) { "Fleetwing slot identifiers changed" }
        }
        val description = SessionDescription(SessionDescription.Type.fromCanonicalForm(sdp.type), sdp.sdp)
        awaitSet { observer -> lifetime.use { connection.setRemoteDescription(observer, description) } }
        fleetwing?.let { cipher ->
            lifetime.use {
                val slots = connection.transceivers
                check(slots.size == SLOT_ORDER.size && slots.map { it.mid } == mids)
                boundMids = mids
                if (installedSlots == 0) {
                    for ((index, mid) in mids.withIndex()) {
                        cipher.install(index, slots.single { it.mid == mid })
                        installedSlots++
                    }
                }
                check(installedSlots == SLOT_ORDER.size)
            }
        }
        onDescriptionApplied()
    }

    override suspend fun rollbackLocalDescription() {
        val rollback = SessionDescription(SessionDescription.Type.ROLLBACK, "")
        awaitSet { observer -> lifetime.use { connection.setLocalDescription(observer, rollback) } }
    }

    override suspend fun addIceCandidate(candidate: IceCandidateData) {
        // Preserve the browser's media-section identifiers, including nonzero
        // indices when audio, camera and screen sharing negotiate together.
        val added = lifetime.use {
            connection.addIceCandidate(IceCandidate(candidate.sdpMid, candidate.sdpMLineIndex, candidate.candidate))
        }
        if (!added) throw IllegalStateException("the candidate was refused")
    }

    override fun addSlotTransceiver(kind: SlotKind) = lifetime.use {
        val type = when (kind) {
            SlotKind.AUDIO -> MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO
            SlotKind.VIDEO -> MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO
        }
        // A single stream id for everything this device sends, exactly as the
        // add-a-track path uses, so a receiver can still tell one device's
        // media from another's.
        val slot = connection.addTransceiver(
            type,
            RtpTransceiver.RtpTransceiverInit(
                RtpTransceiver.RtpTransceiverDirection.SEND_RECV,
                listOf(STREAM_ID),
            ),
        )
        fleetwing?.let { cipher ->
            cipher.install(installedSlots, checkNotNull(slot))
            installedSlots++
        }
        Unit
    }

    override fun setSlotDirection(mid: String): Boolean =
        withTransceiver(mid) { it.direction = RtpTransceiver.RtpTransceiverDirection.SEND_RECV; true }

    override fun setSlotTrack(mid: String, media: Any?): Boolean {
        // The one cast in the slot machine, and it lives here because this is
        // the mechanical layer. A track that is not a native one cannot be
        // sent, and saying so marks the slot broken rather than pretending.
        if (media != null && media !is MediaStreamTrack) return false
        // `takeOwnership = false`: the track belongs to LocalMedia and outlives
        // any one connection, so the sender must not dispose it.
        return withTransceiver(mid) {
            val bound = it.sender.setTrack(media as MediaStreamTrack?, false)
            if (bound && media is VideoTrack && isCameraTrackId(media.id())) capSender(it.sender, cameraBitrate(), speechCamera())
            if (bound && it.mediaType == MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO) settleAudioSender(it.sender, media != null)
            bound
        }
    }

    /**
     * Stop every audio stream that has no track, and start every one that has.
     *
     * libwebrtc starts an audio stream whether or not it has a track, and
     * Android's audio device feeds the one microphone to all of them. A slot
     * left empty would send a second copy of the voice beside the real one.
     */
    private fun settleAudioSenders() = readNative(Unit) {
        for (transceiver in connection.transceivers) {
            if (transceiver.mediaType != MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO) continue
            settleAudioSender(transceiver.sender, transceiver.sender.track() != null)
        }
    }

    /** A sender with no stream yet has no encodings, and nothing to stop. */
    private fun settleAudioSender(sender: RtpSender, sending: Boolean) {
        val parameters = sender.parameters
        if (parameters.encodings.all { it.active == sending }) return
        for (encoding in parameters.encodings) encoding.active = sending
        if (!sender.setParameters(parameters)) Log.w("KithMootMedia", "audio stream could not be ${if (sending) "started" else "stopped"}")
    }

    /**
     * Bound every camera sender on this connection; see [VideoLadder].
     *
     * The transceivers are read once and never held, for the reason
     * [withTransceiver] gives.
     */
    fun capCameraSenders(maxBitrateBps: Int): Boolean = readNative(false) {
        val cameras = connection.transceivers.filter {
            val track = it.sender.track()
            track is VideoTrack && isCameraTrackId(track.id())
        }
        cameras.isNotEmpty() && cameras.all { capSender(it.sender, maxBitrateBps, speechCamera()) }
    }

    internal fun capLegacyCamera(sender: org.webrtc.RtpSender, maxBitrateBps: Int) =
        readNative(false) { capSender(sender, maxBitrateBps, speechCamera()) }

    /**
     * Do one thing with the transceiver at this mid, and never hold it.
     *
     * `getTransceivers()` disposes every Java wrapper a previous read returned,
     * including the ones `addTransceiver` handed back, so a wrapper kept across
     * calls is a use-after-free waiting for the next remote track event. Every
     * native object's life begins and ends inside this method.
     */
    private fun withTransceiver(mid: String, action: (RtpTransceiver) -> Boolean): Boolean = readNative(false) {
        val transceiver = connection.transceivers.firstOrNull { it.mid == mid } ?: return@readNative false
        action(transceiver)
    }

    override fun localDescription(): SdpData? = readNative<SdpData?>(null) {
        connection.localDescription?.let { SdpData(it.type.canonicalForm(), it.description) }
    }

    fun hasNegotiatedDescriptions(): Boolean = readNative(false) {
        connection.signalingState() == PeerConnection.SignalingState.STABLE &&
            connection.localDescription != null && connection.remoteDescription != null
    }

    override fun restartIce(): Boolean = readNative(false) { connection.restartIce(); true }

    /** Null once the native connection has been disposed, which means "do not
     *  wait": the safe side. */
    override fun iceGatheringState(): IceGathering? = readNative<IceGathering?>(null) {
        when (connection.iceGatheringState()) {
            PeerConnection.IceGatheringState.NEW -> IceGathering.NEW
            PeerConnection.IceGatheringState.GATHERING -> IceGathering.GATHERING
            PeerConnection.IceGatheringState.COMPLETE -> IceGathering.COMPLETE
            null -> null
        }
    }

    override fun transceivers(): List<String> =
        readNative(emptyList()) { connection.transceivers.mapNotNull { it.mid } }

    /**
     * One statistics report, reduced to the two counters the ladder reads.
     *
     * Per media section by `mid`, which libwebrtc puts on both `inbound-rtp`
     * and `remote-inbound-rtp`; a report that omits it is skipped rather than
     * guessed at, because attributing a counter to the wrong slot would have
     * the ladder rebuild a connection that was working.
     *
     * Inbound progress is `framesDecoded` for video and `packetsReceived` for
     * audio - packets alone would count a stream that is arriving and failing
     * to decode as healthy. Outbound is `remote-inbound-rtp`: the far end's own
     * report of what it is getting from us, which is the feedback path amendment
     * A3 chose, and `roundTripTimeMeasurements` is the field that advances only
     * while it is genuinely hearing us.
     */
    override suspend fun getStats(): List<RtpProgress> = suspendCancellableCoroutine { continuation ->
        val started = readNative(false) {
            connection.getStats { report ->
                val progress = report.statsMap.values.mapNotNull { stats ->
                    val mid = stats.members["mid"] as? String ?: return@mapNotNull null
                    when (stats.type) {
                        "inbound-rtp" -> {
                            val frames = number(stats.members["framesDecoded"])
                            val counter = frames ?: number(stats.members["packetsReceived"]) ?: return@mapNotNull null
                            RtpProgress(mid, RtpFlow.INBOUND, counter)
                        }
                        "remote-inbound-rtp" -> {
                            val counter = number(stats.members["roundTripTimeMeasurements"])
                                ?: number(stats.members["packetsReceived"])
                                ?: stats.timestampUs.toLong()
                            RtpProgress(mid, RtpFlow.REMOTE_INBOUND, counter)
                        }
                        else -> null
                    }
                }
                if (continuation.isActive) continuation.resume(progress)
            }
            true
        }
        if (!started && continuation.isActive) continuation.resume(emptyList())
    }

    /** libwebrtc hands counters back as whichever boxed number the native side
     *  chose, so every one of them is read the same way. */
    private fun number(value: Any?): Long? = (value as? Number)?.toLong()

    override fun close() = lifetime.close {
        runCatching { connection.close() }
        runCatching { connection.dispose() }
        Unit
    }

    private suspend fun awaitSet(action: (SdpObserver) -> Unit) = suspendCancellableCoroutine { continuation ->
        action(
            object : SdpObserver {
                override fun onSetSuccess() {
                    if (continuation.isActive) continuation.resume(Unit)
                }

                override fun onSetFailure(error: String?) {
                    if (continuation.isActive) continuation.resumeWithException(IllegalStateException(error ?: "set failed"))
                }

                // Only reached by the create-then-set form, which is not used
                // here: the implicit setLocalDescription does both at once,
                // which closes the window where the state changes in between.
                override fun onCreateSuccess(description: SessionDescription?) = Unit

                override fun onCreateFailure(error: String?) {
                    if (continuation.isActive) continuation.resumeWithException(IllegalStateException(error ?: "create failed"))
                }
            },
        )
    }
}
