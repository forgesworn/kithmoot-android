package dev.forgesworn.kithmoot.media

import dev.forgesworn.kithmoot.protocol.SignedRtpCall
import dev.forgesworn.kithmoot.protocol.ForwardedRtpGroup
import dev.forgesworn.kithmoot.protocol.NodeRoomRecord
import dev.forgesworn.kithmoot.protocol.NostrEvent
import org.webrtc.CryptoOptions
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription

/** Isolated trial only. One connection per approved generation. The room
 * controller owns admission, operator pinning, signalling, capture and
 * immediate withdrawal on change. A TURN login alone never admits a group.
 * Use on the call executor. No ordinary mesh entry point invokes this. */
internal class ForwardedRtpSlots(
    private val admission: SignedRtpCall.Active,
    private val node: NodeRoomRecord,
    private val lease: NodeCallLease,
    // Schedule and cancel on the same serial call executor as the peer.
    private val schedule: (Long, () -> Unit) -> AutoCloseable,
) : AutoCloseable {
    private class Slot(val handle: Long, val send: Boolean, val video: Boolean)
    private val active = mutableMapOf<String, Slot>()
    private var connection: PeerConnection? = null
    private var closed = false
    private var verified = false
    private lateinit var bound: NodeCallLease.Allocation
    private var rotating: NodeCallLease.Allocation? = null
    private val audience = admission.audience
    private val group = ForwardedRtpGroup(audience, admission.tracks, ::install)
    private var deadline: AutoCloseable? = null

    init {
        require(admission.nodeId == node.event.id)
        admission.onRetire(::close)
        recheck()
    }

    /** Call immediately on a room, access, route or roster notification.
     * The timer also handles silent credential expiry without a notification. */
    fun recheck() {
        if (closed) return
        try {
            deadline?.close()
            deadline = null
            check(admission.current() && lease.permitted())
            if (!::bound.isInitialized) bound = lease.allocation()
            lease.assertConfiguration(node, audience.local, (rotating ?: bound).servers, relayOnly = true)
            val left = minOf(admission.remainingMillis(), lease.remainingMillis(), bound.remainingMillis())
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
        check(!closed && publication !in active)
        val handle = FleetwingNative.create(send, video)
        check(handle != 0L)
        try {
            check(FleetwingNative.initialise(handle, send, epoch, record, metadata))
            active[publication] = Slot(handle, send, video)
            return AutoCloseable {
                active.remove(publication)
                FleetwingNative.retire(handle, send)
            }
        } catch (failure: Throwable) {
            FleetwingNative.retire(handle, send)
            throw failure
        }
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

    fun publish(deviceSecret: ByteArray) = authorised { group.publish(deviceSecret, roomEnds = admission.expiresAt) }

    fun receive(event: NostrEvent, deviceSecret: ByteArray, publisher: String) = authorised {
        group.receive(event, deviceSecret, publisher)
    }

    private fun configuration(servers: List<PeerConnection.IceServer>) =
        PeerConnection.RTCConfiguration(servers).apply {
            cryptoOptions = CryptoOptions.builder().setRequireFrameEncryption(true).createCryptoOptions()
            iceTransportsType = PeerConnection.IceTransportsType.RELAY
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
        }

    /** The approved publication order, never a remote SDP, assigns identity.
     * This side creates the offer. All callbacks precede negotiation and
     * attachment of the first track. Do not retain Java transceiver wrappers. */
    fun open(factory: PeerConnectionFactory, observer: PeerConnection.Observer, order: List<String>, local: SdpObserver) =
        authorised { servers ->
            check(connection == null && group.ready())
            require(order.size == active.size && order.toSet() == active.keys)
            val codecs = FleetwingCodecs(factory)
            val peer = checkNotNull(factory.createPeerConnection(configuration(servers), observer))
            connection = peer
            for (id in order) {
                val slot = active.getValue(id)
                val kind = if (slot.video) MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO else MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO
                val direction = if (slot.send) RtpTransceiver.RtpTransceiverDirection.SEND_ONLY
                    else RtpTransceiver.RtpTransceiverDirection.RECV_ONLY
                val transceiver = checkNotNull(peer.addTransceiver(kind,
                    RtpTransceiver.RtpTransceiverInit(direction, emptyList())))
                check(transceiver.mediaType == kind && transceiver.direction == direction)
                check(transceiver.setCodecPreferences(codecs.forVideo(slot.video)).isSuccess)
                if (slot.send) transceiver.sender.setFrameEncryptor { slot.handle }
                else transceiver.receiver.setFrameDecryptor { slot.handle }
            }
            peer.setLocalDescription(local)
        }

    private fun relaySdp(sdp: String): String {
        require(relayDescription(sdp))
        return sdp
    }

    /** Non-trickle offer. Neither a remote call id nor a forwarded SDP
     * selects the local device, the approved publications or the keys. */
    fun offer(): String = authorised {
        val peer = checkNotNull(connection)
        check(!verified && peer.iceGatheringState() == PeerConnection.IceGatheringState.COMPLETE)
        val local = checkNotNull(peer.localDescription)
        check(local.type == SessionDescription.Type.OFFER)
        relaySdp(local.description)
    }

    fun answer(sdp: String, proof: String, observer: SdpObserver) = authorised {
        val local = offer()
        check(admission.authenticate(local, relaySdp(sdp), proof))
        verified = true
        checkNotNull(connection).setRemoteDescription(observer, SessionDescription(SessionDescription.Type.ANSWER, sdp))
    }

    /** Only the peer with the signed answer may be used for capture. */
    fun readyPeer(): PeerConnection = authorised {
        val peer = checkNotNull(connection)
        check(verified && peer.remoteDescription?.type == SessionDescription.Type.ANSWER &&
            peer.signalingState() == PeerConnection.SignalingState.STABLE)
        peer
    }

    /** Called just after the node installs a scheduled login. Keep the
     * current deadline and all media handles until both proofs finish.
     * A different route, failed exchange or unavailable proof ends the trial. */
    suspend fun rotateLogin(exchange: suspend (String) -> ForwardedRtpAnswer) {
        try {
            check(!closed && verified && rotating == null && admission.current())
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
                ::current, exchange, admission::authenticate)
            check(current())
            bound = next
            rotating = null
            recheck()
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        rotating = null
        val peer = connection
        connection = null
        // Retire the transforms even if WebRTC still owns a native reference.
        try {
            try { deadline?.close() } finally { admission.close() }
        } finally {
            try { group.close() } finally { peer?.dispose() }
        }
    }
}
