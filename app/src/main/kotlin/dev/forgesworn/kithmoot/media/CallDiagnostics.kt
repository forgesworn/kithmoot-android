package dev.forgesworn.kithmoot.media

import java.time.Instant

/** Only fixed labels, short ids and numeric counters leave the engine.
 * Never copy native stats maps, network addresses, SDP or track ids. */
internal data class CallSample(
    val at: Long,
    val audioIn: Long?,
    val audioOut: Long?,
    val videoIn: Long?,
    val videoDecoded: Long?,
    val videoOut: Long?,
    val videoEncoded: Long?,
    val fleetwingAccepted: List<Long>? = null,
) {
    fun describe() = "${Instant.ofEpochMilli(at)} audioPacketsIn=${audioIn ?: "?"} audioPacketsOut=${audioOut ?: "?"} " +
        "framesIn=${videoIn ?: "?"} decoded=${videoDecoded ?: "?"} framesOut=${videoOut ?: "?"} encoded=${videoEncoded ?: "?"}" +
        fleetwingAccepted?.let { counts ->
            " Fleetwing accepted " + SLOT_ORDER.zip(counts).joinToString(" ") { (role, count) -> "$role=$count" }
        }.orEmpty()
}

internal fun callSample(at: Long, entries: List<StatsEntry>, fleetwingAccepted: List<Long>? = null): CallSample {
    fun total(type: String, kind: String, key: String): Long? = entries.mapNotNull { entry ->
        if (entry.type != type || (entry.members["kind"] ?: entry.members["mediaType"]) != kind) null
        else (entry.members[key] as? Number)?.toLong()?.takeIf { it >= 0 }
    }.takeIf { it.isNotEmpty() }?.sum()
    return CallSample(at, total("inbound-rtp", "audio", "packetsReceived"), total("outbound-rtp", "audio", "packetsSent"),
        total("inbound-rtp", "video", "framesReceived"), total("inbound-rtp", "video", "framesDecoded"),
        total("outbound-rtp", "video", "framesSent"), total("outbound-rtp", "video", "framesEncoded"), fleetwingAccepted)
}

internal fun diagnosticId(value: String?): String =
    value?.takeIf { it.matches(Regex("[0-9a-fA-F]{8,128}")) }?.take(8) ?: "?"

/** How this device stands in a call that the room's node forwards. It then has
 * one connection for everybody, and none to another device. */
internal data class ForwardedCallFacts(val phase: ForwardedCallState.Phase?, val trouble: ForwardedCallState.Trouble?,
    /** Everybody approved as the call is now, and those not heard yet. */
    val people: Int, val unheard: Int, val keeper: ForwardedKeeperState.Phase? = null) {
    fun describe() = "Forwarded call ${phase ?: "STARTING"} people=$people unheard=$unheard trouble=${trouble ?: "none"} keeper=${keeper ?: "no"}"
}

internal data class CallPeerSnapshot(
    val device: String,
    val state: String?,
    val generation: Long,
    val signalsStarted: Int,
    val signalsCompleted: Int,
    val healthReports: Int,
    val tracksRestored: Int,
    val recoveryAsked: Boolean,
    val samples: List<CallSample>,
) {
    fun describe() = buildString {
        val status = state?.takeIf { it in setOf("new", "connecting", "connected", "disconnected", "failed", "closed") } ?: "unknown"
        append("Peer ${diagnosticId(device)} state=$status generation=$generation signalsStarted=$signalsStarted ")
        append("signalsCompleted=$signalsCompleted healthReports=$healthReports tracksRestored=$tracksRestored recoveryAsked=$recoveryAsked")
        for (sample in samples) append("\n  ${sample.describe()}")
        if (samples.isEmpty()) append("\n  No media sample yet")
    }
}
