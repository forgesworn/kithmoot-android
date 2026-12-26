package dev.forgesworn.kithmoot.media

/** Sender decisions are per admitted transport. A new track forgets
 * observations, not a decision to protect speech. Only a fresh local
 * capture snapshot can apply a changed budget. */
internal class ForwardedRtpUpload(private val microphonePacketMs: Int? = null) {
    private val speech = SpeechPriority(judgeCuts = false)
    private var microphone: String? = null
    private var camera: String? = null
    private var lastPoll: Long? = null
    var source = Any()
        private set
    var pressure = SpeechCamera()
        private set
    var reportedLoss: Long? = null
        private set

    fun bind(mic: String?, video: String?) {
        if (microphone == mic && camera == video) return
        microphone = mic
        camera = video
        source = Any()
        lastPoll = null
        reportedLoss = null
        speech.sample(0, mapOf(PUBLISHER to source), emptyMap(), sending = false)
    }

    fun sample(before: Any, now: Long, stats: List<CallRouteStat>) {
        val mic = microphone ?: return
        if (source !== before || lastPoll?.let { now - it < 900 } == true) return
        lastPoll = now
        // The native timestamp of a remote receiver report may stay fixed
        // across polls. A local poll time cannot stand in for that timestamp.
        val rows = stats.mapNotNull { stat ->
            val time = stat.timestampMs ?: return@mapNotNull null
            if (stat.type !in speechTypes) return@mapNotNull null
            SpeechStat(stat.id, stat.type, time, stat.members)
        }
        val report = speechReport(rows, SpeechTracks(mic, camera.orEmpty(), microphonePacketMs))
        reportedLoss = report?.loss?.lost
        val reports = if (report == null) emptyMap() else mapOf(PUBLISHER to report)
        val pauses = speech.sample(now, mapOf(PUBLISHER to source), reports, sending = true)
        pressure = SpeechCamera(PUBLISHER in pauses, speech.limit(PUBLISHER))
    }

    /** A local pause or ceiling must survive automatic recovery. */
    fun camera(requested: SpeechCamera): SpeechCamera {
        val auto = if (microphone == null) SpeechCamera() else pressure
        val limit = listOfNotNull(requested.limit, auto.limit).minByOrNull { it.bitrate }
        return SpeechCamera(requested.paused || auto.paused, limit)
    }

    /** A presentation is never paused by the camera policy. */
    fun presentation(): ForwardedPresentationBudget = when {
        microphone == null -> normal
        pressure.paused -> paused
        pressure.limit == SpeechLimit.LOW -> low
        pressure.limit == SpeechLimit.MEDIUM -> medium
        else -> normal
    }

    private companion object {
        const val PUBLISHER = "publisher"
        val speechTypes = setOf("media-source", "outbound-rtp", "remote-inbound-rtp", "codec")
        val normal = ForwardedPresentationBudget(2_500_000, 12)
        val medium = ForwardedPresentationBudget(1_600_000, 8)
        val low = ForwardedPresentationBudget(800_000, 4)
        val paused = ForwardedPresentationBudget(400_000, 2)
    }
}

internal data class ForwardedPresentationBudget(val bitrate: Int, val fps: Int)
