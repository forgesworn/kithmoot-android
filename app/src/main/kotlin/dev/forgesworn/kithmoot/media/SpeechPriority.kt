package dev.forgesworn.kithmoot.media

/** The camera encoder is paused. Capture, preview, recording and sharing are independent. */
enum class SpeechPause { CONNECTION, DEVICE, UPLINK }

internal data class SpeechNotice(val reason: SpeechPause, val devices: Set<String>)
data class SpeechCamera(val paused: Boolean = false, val limit: SpeechLimit? = null)

internal data class SpeechTracks(val mic: String, val camera: String, val microphonePacketMs: Int? = null)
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
        packetTime.find(fmt)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 10..120 }
            ?: tracks.microphonePacketMs?.takeIf { it == 40 || it == 60 } ?: 20
    val loss = stats.firstOrNull { it.type == "remote-inbound-rtp" && it.kind == "audio" && it.fields["localId"] == audio.id }
        ?.let { report -> report.count("packetsLost")?.let { SpeechReport.Loss(report.id, report.ms, it) } }
    val camera = outgoing("video", tracks.camera)?.let { video ->
        video.count("bytesSent")?.let { SpeechReport.Camera(video.id, video.ms, it, (video.fields["targetBitrate"] as? Number)?.toDouble()) }
    }
    return SpeechReport(audio.id, audio.ms, packets, interval, loss, camera)
}

private const val EXPIRE_MS = 12_000L

private const val STEP_MS = 10_000L
private const val MAX_RETRY_MS = 80_000L

enum class SpeechLimit(val bitrate: Int, val fps: Int) {
    LOW(120_000, 10), MEDIUM(300_000, 15)
}

/** A mute or replacement retains the decision, never the measurements.
 * Only fresh microphone reports can earn a step up. A failed trial gives
 * speech the link back immediately and doubles the next clean window. */
private class Recovery {
    var pause: SpeechPause? = null
        private set
    var limit: SpeechLimit? = null
        private set
    private var bad = false
    private var trial = false
    private var clean = 0
    private var elapsed = 0L
    private var retry = STEP_MS

    fun resetSamples() {
        bad = false
        clean = 0
        elapsed = 0
    }

    fun stop(reason: SpeechPause) {
        if (trial) retry = minOf(MAX_RETRY_MS, retry * 2)
        pause = reason
        limit = null
        trial = false
        resetSamples()
    }

    fun observe(sent: Long, lost: Long, ms: Long, canStart: Boolean) {
        val pressure = lost >= 3 && lost * 20 >= sent
        if (pressure && pause == null) {
            if (bad || trial) return stop(SpeechPause.CONNECTION)
            limit = SpeechLimit.LOW
        }
        bad = pressure
        if ((pause == null && limit == null && !trial) || lost * 50 > sent) {
            clean = 0
            elapsed = 0
            return
        }
        elapsed += ms
        clean++
        if (clean < 5 || elapsed < (if (pause != null) retry else STEP_MS)) return
        when {
            pause != null -> {
                if (!canStart) return
                pause = null
                limit = SpeechLimit.LOW
                trial = true
            }
            limit == SpeechLimit.LOW -> limit = SpeechLimit.MEDIUM
            // Keep monitoring for one window after restoring the group budget.
            limit == SpeechLimit.MEDIUM -> limit = null
            else -> {
                trial = false
                retry = STEP_MS
            }
        }
        resetSamples()
    }
}

/** One call, driven by complete rounds of the existing speaking poll.
 * Keep the thresholds in sync with the browser's speech-priority.ts. */
internal class SpeechPriority(
    val read: (Collection<SpeechStat>, SpeechTracks) -> SpeechReport? = ::speechReport,
) {
    private val paths = mutableMapOf<String, Path>()
    private var uplink = false
    private var deviceBusy = false
    private var nextProbe = 0L
    fun limit(key: String): SpeechLimit? = paths[key]?.recovery?.limit
    private data class Budget(val bits: Double, val allowed: Double)

    private class Path(val owner: Any, val recovery: Recovery) {
        private var last: SpeechReport? = null
        private var receiver: SpeechReport.Loss? = null
        private var sent = 0L
        var rated = false
        var busy = false
        private var low = 0
        private var good = 0
        private var lastRate = 0L
        private var restored: Long? = null
        private var hold = 0L
        private var until = 0L
        val budgets = ArrayDeque<Budget>()

        fun update(now: Long, next: SpeechReport?, canStart: Boolean, deviceBusy: Boolean) {
            if (now - lastRate >= EXPIRE_MS) resetRate()
            if (next == null) {
                budgets.clear()
                receiver = null
                recovery.resetSamples()
                return
            }
            val before = last
            if (before != null && next.mic == before.mic && next.time <= before.time) {
                budgets.clear()
                return
            }
            last = next
            if (before == null || next.mic != before.mic || next.packets < before.packets ||
                next.time - before.time >= EXPIRE_MS) {
                receiver = null
                recovery.resetSamples()
                resetRate()
                budgets.clear()
            } else {
                if (next.packetMs == null || before.packetMs != next.packetMs) resetRate()
                else rate(now, (next.packets - before.packets).toDouble() * next.packetMs / (next.time - before.time))
                if (deviceBusy || recovery.pause != null) budgets.clear() else budget(before.camera, next.camera)
            }
            val report = next.loss
            val previous = receiver
            if (report != null && previous != null && previous.id == report.id && report.time <= previous.time) return
            val delta = next.packets - sent
            receiver = report
            sent = next.packets
            if (deviceBusy || report == null || previous == null || previous.id != report.id ||
                report.time - previous.time >= EXPIRE_MS || delta <= 0 || report.lost - previous.lost !in 0..delta) {
                recovery.resetSamples()
                return
            }
            recovery.observe(delta, report.lost - previous.lost, report.time - previous.time, canStart)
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
            val path = if (sending && old?.owner === owner) old else {
                val recovery = old?.recovery ?: Recovery()
                recovery.resetSamples()
                if (uplink && recovery.pause == null) recovery.stop(SpeechPause.UPLINK)
                Path(owner, recovery).also { paths[key] = it }
            }
            if (!sending) continue
            val paused = path.recovery.pause != null
            path.update(now, reports[key], now >= nextProbe, deviceBusy)
            if (paused && path.recovery.pause == null) {
                // Stagger simultaneous restarts on a shared uplink.
                nextProbe = now + STEP_MS
                uplink = false
            }
        }
        if (owners.isEmpty()) uplink = false
        val rated = paths.values.filter { it.rated }
        deviceBusy = sending && rated.count { it.busy } * 2 > rated.size
        if (!sending) return emptyMap()
        if (deviceBusy) return owners.mapValues { SpeechPause.DEVICE }
        val live = paths.values.filter { it.recovery.pause == null }
        // Require two complete rounds of aggregate overshoot at the floor.
        if (live.isNotEmpty() && live.all { it.budgets.size == 2 } && (0..1).all { i ->
                live.sumOf { it.budgets[i].bits } >= 2 * live.sumOf { it.budgets[i].allowed }
            }) {
            uplink = true
            for (path in live) {
                path.recovery.stop(SpeechPause.UPLINK)
                path.budgets.clear()
            }
        }
        return paths.mapNotNull { (key, path) -> path.recovery.pause?.let { key to it } }.toMap()
    }
}
