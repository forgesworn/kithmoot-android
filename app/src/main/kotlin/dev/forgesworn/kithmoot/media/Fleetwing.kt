package dev.forgesworn.kithmoot.media

import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.hexToBytes
import dev.forgesworn.kithmoot.crypto.toHex
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpCapabilities
import org.webrtc.RtpTransceiver

/** Loaded only by an opted-in room. No per-frame callbacks into the JVM. */
internal object FleetwingNative {
    init { System.loadLibrary("kithmoot_fleetwing") }
    external fun create(send: Boolean, video: Boolean): Long
    external fun createDormantSender(video: Boolean): Long
    external fun allowPublication(handle: Long, enabled: Boolean): Boolean
    external fun initialise(handle: Long, send: Boolean, epoch: Int, record: ByteArray, metadata: ByteArray): Boolean
    external fun count(handle: Long, send: Boolean): Long
    external fun retire(handle: Long, send: Boolean)
}

internal class FleetwingCodecs(private val factory: PeerConnectionFactory) {
    private fun codecs(type: MediaStreamTrack.MediaType, name: String): List<RtpCapabilities.CodecCapability> {
        val available = factory.getRtpReceiverCapabilities(type).codecs.filter { it.name.equals(name, true) }
        check(available.isNotEmpty() && factory.getRtpSenderCapabilities(type).codecs.any { it.name.equals(name, true) }) {
            "Fleetwing requires Opus and VP8"
        }
        return available
    }
    private val audio = codecs(MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO, "opus")
    private val video = codecs(MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO, "VP8")
    fun forVideo(isVideo: Boolean) = if (isVideo) video else audio
}

/** The same four independent records as KithMoot web. Each object owns one
 * connection, including ICE restarts and track changes on that connection. */
internal class Fleetwing(
    val binding: String,
    private val local: String,
    private val remote: String,
    private val codecs: FleetwingCodecs,
) : AutoCloseable {
    private val epoch = binding.split('/')[2].toInt()
    private val sending = LongArray(4)
    private val receiving = LongArray(4)
    private val installed = BooleanArray(4)
    private var incoming: String? = null
    private var closed = false
    private var outgoing: String? = null

    init {
        try {
            initialise(true, Entropy.bytes(352))
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    private fun initialise(send: Boolean, bytes: ByteArray) {
        val from = if (send) local else remote
        val to = if (send) remote else local
        try {
            for ((index, role) in SLOT_ORDER.withIndex()) {
                val video = SLOT_KINDS[role] == SlotKind.VIDEO
                if (send) {
                    sending[index] = FleetwingNative.create(true, video)
                    receiving[index] = FleetwingNative.create(false, video)
                }
                val handle = if (send) sending[index] else receiving[index]
                val offset = 32 + index * 80
                val record = ByteArray(112)
                bytes.copyInto(record, 0, 0, 32)
                bytes.copyInto(record, 32, offset, offset + 80)
                try {
                    val metadata = "kithmoot/rtc/v1/$binding/$from/$to/$role/".encodeToByteArray()
                    check(FleetwingNative.initialise(handle, send, epoch, record, metadata)) { "Fleetwing key refused" }
                    if (send) record.copyInto(bytes, offset + 48, 80, 112)
                } finally { record.fill(0) }
            }
            if (send) outgoing = bytes.toHex()
        } finally { bytes.fill(0) }
    }

    @Synchronized fun grant() = checkNotNull(outgoing)

    @Synchronized fun accept(value: String) {
        check(!closed)
        if (incoming == value) return
        try {
            check(incoming == null && value.length == 704)
            initialise(false, value.hexToBytes())
            incoming = value
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    @Synchronized fun install(index: Int, slot: RtpTransceiver) {
        check(!closed && !installed[index])
        val video = SLOT_KINDS.getValue(SLOT_ORDER[index]) == SlotKind.VIDEO
        check(slot.receiver.track()?.kind() == if (video) "video" else "audio")
        check(slot.setCodecPreferences(codecs.forVideo(video)).isSuccess)
        slot.sender.setFrameEncryptor { sending[index] }
        slot.receiver.setFrameDecryptor { receiving[index] }
        installed[index] = true
    }

    @Synchronized fun counters(send: Boolean): List<Long> =
        (if (send) sending else receiving).map { if (closed) 0L else FleetwingNative.count(it, send) }

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        incoming = null
        outgoing = null
        sending.filter { it != 0L }.forEach { FleetwingNative.retire(it, true) }
        receiving.filter { it != 0L }.forEach { FleetwingNative.retire(it, false) }
    }
}

/** The order and role of each transceiver are authenticated by the slot key. */
internal fun validateFleetwingSlots(sdp: String, slots: Map<String, String>?) {
    val mids = sdpMids(sdp).filterNotNull()
    val kinds = sdp.lineSequence().map { it.trim() }.filter { it.startsWith("m=") }
        .map { it.substringBefore(' ') }.toList()
    require(kinds == listOf("m=audio", "m=video", "m=video", "m=audio"))
    require(mids.distinct().size == SLOT_ORDER.size)
    if (slots != null) require(mids.zip(SLOT_ORDER).toMap() == slots)
}
