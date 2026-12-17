package dev.forgesworn.kithmoot.media

/** The camera encoder is paused. Capture, preview, recording and sharing are independent. */
enum class SpeechPause { CONNECTION, DEVICE, UPLINK }

internal data class SpeechTracks(val mic: String, val camera: String)
internal data class SpeechStat(val id: String, val type: String, val ms: Long, val fields: Map<String, Any?>) {
    fun count(key: String) = (fields[key] as? Number)?.toLong()?.takeIf { it >= 0 }
    val kind get() = fields["kind"] ?: fields["mediaType"]
}

internal data class SpeechReport(
    val mic: String, val time: Long, val packets: Long,
    val packetMs: Int?, val loss: Loss?, val camera: Camera?,
) {
    data class Loss(val id: String, val time: Long, val lost: Long)
    data class Camera(val id: String, val time: Long, val bytes: Long, val target: Double?)
}

private val packetTime = Regex("""(?:^|;)\s*ptime=(\d+)""")
private val dtx = Regex("""(?:^|;)\s*usedtx=1(?:;|$)""")

/** Join by track and RTP id. Never substitute another video (a screen) or the
 * received audio. Timestamps are per statistic, especially the slower RTCP report. */
internal fun speechReport(stats: Collection<SpeechStat>, tracks: SpeechTracks): SpeechReport? {
    fun outgoing(kind: String, track: String): SpeechStat? {
        val source = stats.firstOrNull { it.type == "media-source" && it.kind == kind && it.fields["trackIdentifier"] == track } ?: return null
        return stats.firstOrNull { it.type == "outbound-rtp" && it.kind == kind && it.fields["mediaSourceId"] == source.id }
    }
    val audio = outgoing("audio", tracks.mic) ?: return null
    val packets = audio.count("packetsSent") ?: return null
    val codec = stats.firstOrNull { it.type == "codec" && it.id == audio.fields["codecId"] }
    val fmt = codec?.fields?.get("sdpFmtpLine") as? String ?: ""
    // Silence with discontinuous transmission isn't a struggling phone.
    val interval = if (dtx.containsMatchIn(fmt)) null else
        packetTime.find(fmt)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 10..120 } ?: 20
    val loss = stats.firstOrNull { it.type == "remote-inbound-rtp" && it.kind == "audio" && it.fields["localId"] == audio.id }
        ?.let { report -> report.count("packetsLost")?.let { SpeechReport.Loss(report.id, report.ms, it) } }
    val camera = outgoing("video", tracks.camera)?.let { video ->
        video.count("bytesSent")?.let { SpeechReport.Camera(video.id, video.ms, it, (video.fields["targetBitrate"] as? Number)?.toDouble()) }
    }
    return SpeechReport(audio.id, audio.ms, packets, interval, loss, camera)
}

private const val EXPIRE_MS = 12_000L

/**
 * One call, driven by complete rounds of the existing speaking poll. See the browser's
 * speech-priority.ts. A slow uplink or lossy path stays protected for the call because
 * switching the encoder back on refills the queue. A busy phone can recover.
 */
internal class SpeechPriority(
    val read: (Collection<SpeechStat>, SpeechTracks) -> SpeechReport? = ::speechReport,
) {
    private val paths = mutableMapOf<String, Path>()
    private var uplink = false
    private data class Budget(val bits: Double, val allowed: Double)

    private class Path(val owner: Any) {
        private var last: SpeechReport? = null
        private var receiver: SpeechReport.Loss? = null
        private var sent = 0L
        private var bad = 0
        var lossy = false
        var rated = false
        var busy = false
        private var low = 0
        private var good = 0
        private var lastRate = 0L
        private var restored: Long? = null
        private var hold = 0L
        private var until = 0L
        val budgets = ArrayDeque<Budget>()

        fun update(now: Long, next: SpeechReport?) {
            if (now - lastRate >= EXPIRE_MS) resetRate()
            if (next == null) { budgets.clear(); return }
            val before = last
            if (before != null && next.mic == before.mic && next.time <= before.time) {
                budgets.clear()
                return
            }
            last = next
            if (before == null || next.mic != before.mic || next.packets < before.packets ||
                next.time - before.time >= EXPIRE_MS) {
                receiver = null
                bad = 0
                resetRate()
                budgets.clear()
            } else {
                if (next.packetMs == null || before.packetMs != next.packetMs) resetRate()
                else rate(now, (next.packets - before.packets).toDouble() * next.packetMs / (next.time - before.time))
                budget(before.camera, next.camera)
            }
            loss(next)
        }

        private fun loss(next: SpeechReport) {
            val report = next.loss ?: return
            val previous = receiver
            if (previous != null && previous.id == report.id && report.time <= previous.time) return
            val delta = next.packets - sent
            receiver = report
            sent = next.packets
            val missed = if (previous == null) 0 else report.lost - previous.lost
            // Two fresh reports with at least 3 packets and 5% lost.
            bad = if (previous != null && previous.id == report.id && report.time - previous.time < EXPIRE_MS &&
                missed in 3..delta && missed * 20 >= delta) bad + 1 else 0
            if (bad >= 2) lossy = true
        }

        private fun resetRate() {
            rated = false
            busy = false
            low = 0
            good = 0
        }

        private fun rate(now: Long, ratio: Double) {
            lastRate = now
            rated = true
            low = if (ratio < .6) low + 1 else 0
            good = if (ratio >= .8) good + 1 else 0
            if (!busy && low >= 2) {
                hold = if (restored?.let { now - it < 180_000 } == true) (hold * 2).coerceIn(30_000, 240_000) else 0
                until = now + hold
                busy = true
            } else if (busy && good >= 5 && now >= until) {
                busy = false
                restored = now
            }
        }

        private fun budget(before: SpeechReport.Camera?, next: SpeechReport.Camera?) {
            val target = next?.target
            if (before == null || next == null || before.id != next.id || next.time <= before.time ||
                next.time - before.time >= EXPIRE_MS || next.bytes <= before.bytes ||
                target == null || !target.isFinite() || target <= 0 || target > 40_000) {
                budgets.clear()
                return
            }
            if (budgets.size == 2) budgets.removeFirst()
            budgets.addLast(Budget((next.bytes - before.bytes) * 8.0, target * (next.time - before.time) / 1000))
        }
    }

    /** A replacement starts fresh counters. Pausing for mute clears samples but
     * preserves the decision for that device until it leaves. */
    fun sample(now: Long, owners: Map<String, Any>, reports: Map<String, SpeechReport>, sending: Boolean): Map<String, SpeechPause> {
        paths.keys.retainAll(owners.keys)
        for ((key, owner) in owners) {
            val old = paths[key]
            val path = if (sending && old?.owner === owner) old else
                Path(owner).also { it.lossy = old?.lossy == true; paths[key] = it }
            if (sending) path.update(now, reports[key])
        }
        if (!sending) return emptyMap()
        val rated = paths.values.filter { it.rated }
        val busy = rated.count { it.busy } * 2 > rated.size
        val live = paths.values.filterNot { it.lossy }
        // Require two complete rounds at the encoder floor, across every path.
        if (!busy && live.isNotEmpty() && live.all { it.budgets.size == 2 } && (0..1).all { i ->
                live.sumOf { it.budgets[i].bits } >= 2 * live.sumOf { it.budgets[i].allowed }
            }) uplink = true
        return when {
            uplink -> owners.mapValues { SpeechPause.UPLINK }
            busy -> owners.mapValues { SpeechPause.DEVICE }
            else -> paths.filterValues { it.lossy }.mapValues { SpeechPause.CONNECTION }
        }
    }
}
