package dev.forgesworn.kithmoot.media

import dev.forgesworn.kithmoot.protocol.ForwardedAudience
import dev.forgesworn.kithmoot.protocol.ForwardedRtpGroup
import dev.forgesworn.kithmoot.protocol.NodeRoomRecord
import dev.forgesworn.kithmoot.protocol.NostrEvent
import org.webrtc.CryptoOptions
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpTransceiver

/** Isolated trial only. One connection per approved generation. The room
 * controller owns admission, operator pinning, signalling, capture and
 * immediate withdrawal on change. A TURN login alone never admits a group.
 * Use on the call executor. No ordinary mesh entry point invokes this. */
internal class ForwardedRtpSlots(
    private val audience: ForwardedAudience,
    approved: Map<String, Map<String, String>>,
    private val node: NodeRoomRecord,
    private val lease: NodeCallLease,
    private val currentApproval: () -> Boolean,
) : AutoCloseable {
    private class Slot(val handle: Long, val send: Boolean, val video: Boolean)
    private val active = mutableMapOf<String, Slot>()
    private var connection: PeerConnection? = null
    private var closed = false
    private val group = ForwardedRtpGroup(audience, approved, ::install)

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
            check(!closed && node.room == audience.room && currentApproval())
            val servers = lease.servers()
            lease.assertConfiguration(node, audience.local, servers, relayOnly = true)
            return action(servers).also { check(!closed && currentApproval() && lease.permitted()) }
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    fun publish(deviceSecret: ByteArray) = authorised { group.publish(deviceSecret, roomEnds = node.endsAt) }

    fun receive(event: NostrEvent, deviceSecret: ByteArray, publisher: String) = authorised {
        group.receive(event, deviceSecret, publisher)
    }

    /** The approved publication order, never a remote SDP, assigns identity.
     * This side creates the offer. All callbacks precede negotiation and
     * attachment of the first track. Do not retain Java transceiver wrappers. */
    fun open(factory: PeerConnectionFactory, observer: PeerConnection.Observer, order: List<String>): PeerConnection =
        authorised { servers ->
            check(connection == null && group.ready())
            require(order.size == active.size && order.toSet() == active.keys)
            val codecs = FleetwingCodecs(factory)
            val configuration = PeerConnection.RTCConfiguration(servers).apply {
                cryptoOptions = CryptoOptions.builder().setRequireFrameEncryption(true).createCryptoOptions()
                iceTransportsType = PeerConnection.IceTransportsType.RELAY
                sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
                bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
                rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
            }
            val peer = checkNotNull(factory.createPeerConnection(configuration, observer))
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
            peer
        }

    override fun close() {
        if (closed) return
        closed = true
        val peer = connection
        connection = null
        // Retire the transforms even if WebRTC still owns a native reference.
        try { group.close() } finally { peer?.dispose() }
    }
}
