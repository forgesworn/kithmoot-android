package dev.forgesworn.kithmoot.media

/** A local observation only. Keep native receiver identifiers inside
 * the snapshot. A missing delta is unknown, never evidence of zero loss. */
internal class ForwardedRtpReception(lines: List<ForwardedRtpLine>, stats: List<CallRouteStat>?) {
    private class Input(
        val line: ForwardedRtpLine, val receiver: String, val source: Any?, val packets: Long,
    )

    // null is reserved for the deadline. An unusable report and a
    // report without a selected pair are distinct observations.
    val pairStatus = stats?.let { inspectForwardedPair(it).first } ?: ForwardedPairStatus.STATS_TIMEOUT
    val relayConfirmed = pairStatus == ForwardedPairStatus.CONFIRMED
    private val inputs: Map<String, Input>

    init {
        val inbound = stats.orEmpty().filter { it.type == "inbound-rtp" && it.members["isRemote"] != true }
            .groupBy { it.members["mid"] }
        inputs = buildMap {
            for (line in lines) {
                if (line.send) continue
                val row = inbound[line.mid]?.singleOrNull() ?: continue
                val kind = row.members["kind"] ?: row.members["mediaType"]
                if (kind != (if (line.video) "video" else "audio")) continue
                val packets = (row.members["packetsReceived"] as? Number)?.toDouble() ?: continue
                if (packets < 0 || packets > 9_007_199_254_740_991.0 || packets != packets.toLong().toDouble()) continue
                put(line.id, Input(line, row.id, row.members["ssrc"], packets.toLong()))
            }
        }
    }

    fun receivedSince(before: ForwardedRtpReception, publication: String): Long? {
        val a = before.inputs[publication] ?: return null
        val b = inputs[publication] ?: return null
        if (a.line !== b.line || a.receiver != b.receiver || a.source != b.source || b.packets < a.packets) return null
        return b.packets - a.packets
    }
}
