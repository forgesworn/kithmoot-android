package dev.forgesworn.kithmoot.media

import dev.forgesworn.kithmoot.session.Roles
import org.webrtc.AudioTrack
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.RtpParameters
import org.webrtc.RtpSender
import org.webrtc.RtpTransceiver
import org.webrtc.VideoSink
import org.webrtc.VideoTrack

/** Detaching a WebRTC sink leaves the previous picture on some surfaces.
 * The renderer must also discard pending frames before blanking the tile. */
internal interface ForwardedPresentationSink : VideoSink {
    fun clearPresentation()
}

/** Asks for a picture that the app's own tiles draw, from [ForwardedRtpMedia.pictures]. */
internal class ForwardedTile : ForwardedPresentationSink {
    override fun onFrame(frame: org.webrtc.VideoFrame) = Unit
    override fun clearPresentation() = Unit
}

/** Serial call dispatcher only. Borrow local tracks. Own independent
 * references for displayed receivers, never a WebRTC transceiver wrapper. */
internal class ForwardedRtpMedia(
    private val peer: PeerConnection,
    private val lines: List<ForwardedRtpLine>,
    private val ownDevices: Set<String>,
    private val label: String,
    private val allowPublication: (String, Boolean) -> Unit,
) : AutoCloseable {
    private val publishing = mutableMapOf<String, MediaStreamTrack>()
    private val upload = ForwardedRtpUpload(lines.singleOrNull { it.send && it.role == Roles.MIC }?.microphonePacketMs)
    val source get() = upload.source
    private var applied = SpeechCamera()
    private var cameraPaused = false
    fun sendingRoles(): Set<String> = lines.filter {
        it.send && it.id in publishing && !(it.role == Roles.CAMERA && cameraPaused)
    }.map { it.role }.toSet()
    var presentationVersion = 0L
        private set
    private var presentations = emptyMap<String, String>()
    private val displays = mutableMapOf<String, Display>()
    private val gallery = ForwardedRtpGallery()
    private val cameras = lines.filter { !it.send && it.role == Roles.CAMERA }.map { it.id }.toSet()
    private var audible = emptySet<String>()
    private var playing = false
    private var recording = false
    private var closed = false

    private class Display(val track: RetainedVideoTrack, val sink: VideoSink) : AutoCloseable {
        override fun close() {
            try { track.removeSink(sink) } finally {
                try { track.dispose() } finally { (sink as? ForwardedPresentationSink)?.clearPresentation() }
            }
        }
    }

    // Native setEnabled can return false for a no-op. Check the actual
    // state after a change, including when withdrawing playout permission.
    private fun AudioTrack.requireEnabled(wanted: Boolean) {
        if (enabled() != wanted) setEnabled(wanted)
        check(enabled() == wanted)
        if (wanted) check(state() == MediaStreamTrack.State.LIVE)
    }

    /** A missing track alone does not silence a reserved native sender. */
    private fun RtpSender.requireSending(wanted: Boolean) {
        val current = parameters
        check(current.encodings.isNotEmpty())
        if (current.encodings.any { it.active != wanted }) {
            current.encodings.forEach { it.active = wanted }
            check(setParameters(current))
            val applied = parameters.encodings
            check(applied.isNotEmpty() && applied.all { it.active == wanted })
        }
    }

    private fun RtpSender.presentation(budget: ForwardedPresentationBudget) {
        val current = parameters
        check(current.encodings.isNotEmpty())
        if (current.degradationPreference == RtpParameters.DegradationPreference.MAINTAIN_RESOLUTION &&
            current.encodings.all { it.active && it.maxFramerate == budget.fps && it.maxBitrateBps == budget.bitrate }) return
        current.degradationPreference = RtpParameters.DegradationPreference.MAINTAIN_RESOLUTION
        for (encoding in current.encodings) {
            encoding.active = true
            encoding.maxFramerate = budget.fps
            encoding.maxBitrateBps = budget.bitrate
        }
        check(setParameters(current))
    }

    /** Only an authenticated offer/answer and selected relay pair can
     * reach this method. Re-read exactly one snapshot per update. */
    fun apply(
        captures: List<LocalTrack>, microphoneOwner: Boolean, monitorOwner: Boolean, shareSound: Boolean,
        gains: Map<String, Double>, video: Map<String, VideoSink>, camera: SpeechCamera,
        room: ForwardedRtpAudio? = null,
    ): ForwardedCameraSelection? {
        check(!closed)
        val permitted = forwardedMedia(lines, ownDevices, captures.map {
            ForwardedSource(it.track, it.role, it.muted, it.microphoneOn, it.microphoneMuted)
        }, microphoneOwner, monitorOwner, shareSound, gains, video)
        // Input order puts the pinned or current speaker first. Only
        // the approved cameras on this page can survive the reduction.
        val page = gallery.page(permitted.video.keys.filter { it in cameras })
        if (room != null) {
            restrict(room)
            require(permitted.video.all { (id, sink) -> id in cameras || sink is ForwardedPresentationSink })
        }
        // A capture can stop or be muted while this runs. Its owner says so
        // next, and it goes silent here meanwhile.
        val chosen = ForwardedMedia(permitted.outgoing.filterValues { track ->
            runCatching { track.state() == MediaStreamTrack.State.LIVE && track.enabled() }.getOrDefault(false)
        }, permitted.gains,
            permitted.video.filterKeys { if (it in cameras) it in page else room == null || it in room.presentations })
        val live = peer.transceivers
        val byMid = live.associateBy { it.mid }
        check(live.size == lines.size && byMid.size == live.size)
        val slots = lines.map { line ->
            val slot = byMid.getValue(line.mid)
            val kind = if (line.video) MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO else MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO
            val direction = if (line.send) RtpTransceiver.RtpTransceiverDirection.SEND_ONLY
                else RtpTransceiver.RtpTransceiverDirection.RECV_ONLY
            check(slot.mediaType == kind && slot.direction == direction && slot.currentDirection == direction)
            line to slot
        }

        fun trackId(role: String) = lines.singleOrNull { it.send && it.role == role }
            ?.let { chosen.outgoing[it.id]?.id() }
        upload.bind(trackId(Roles.MIC), trackId(Roles.CAMERA))
        val effective = upload.camera(camera)
        // Revoke signing first. A reserved audio slot can receive samples
        // from the same recorder as an unrelated microphone.
        for ((line, _) in slots) {
            if (line.send && (line.id !in chosen.outgoing || publishing[line.id] !== chosen.outgoing[line.id] ||
                    (line.role == Roles.CAMERA && effective.paused))) allowPublication(line.id, false)
        }
        // Remove the old role and sinks before attaching their replacements.
        // A screen replacing the mic may use the very same capture object.
        val audioChanges = lines.any { it.send && !it.video && publishing[it.id] !== chosen.outgoing[it.id] }
        if (recording && audioChanges) {
            peer.setAudioRecording(false)
            recording = false
        }
        if (playing && chosen.gains.isEmpty()) {
            peer.setAudioPlayout(false)
            playing = false
        }
        for ((line, slot) in slots) {
            if (line.send) {
                if (line.id !in chosen.outgoing || publishing[line.id] !== chosen.outgoing[line.id]) {
                    slot.sender.requireSending(false)
                    if (publishing.remove(line.id) != null) check(slot.sender.setTrack(null, false))
                }
            } else if (line.video) {
                val old = displays[line.id] ?: continue
                val track = slot.receiver.track() as VideoTrack
                if (chosen.video[line.id] !== old.sink || !old.track.refersTo(track))
                    displays.remove(line.id)?.close()
            } else if (line.id !in chosen.gains) {
                (slot.receiver.track() as AudioTrack).requireEnabled(false)
            }
        }
        for ((line, slot) in slots) {
            if (line.send) {
                val track = chosen.outgoing[line.id] ?: continue
                check(if (line.video) track is VideoTrack else track is AudioTrack)
                if (publishing[line.id] !== track) {
                    check(slot.sender.setTrack(track, false))
                    publishing[line.id] = track
                    if (line.role == Roles.SCREEN) presentationVersion++
                }
                when (line.role) {
                    Roles.CAMERA -> {
                        val recipients = lines.map { it.device }.distinct().size - 1
                        check(capSender(slot.sender, VideoLadder.rungFor(recipients).maxBitrateBps, effective))
                    }
                    Roles.SCREEN -> slot.sender.presentation(upload.presentation())
                    else -> slot.sender.requireSending(true)
                }
                allowPublication(line.id, line.role != Roles.CAMERA || !effective.paused)
            } else if (line.video) {
                val track = slot.receiver.track() as VideoTrack
                val sink = chosen.video[line.id]
                track.setShouldReceive(sink != null)
                if (sink == null || line.id in displays) continue
                val display = Display(RetainedVideoTrack.retain(track, track.id()), sink)
                displays[line.id] = display
                display.track.addSink(sink)
            } else {
                val gain = chosen.gains[line.id] ?: continue
                val track = slot.receiver.track() as AudioTrack
                track.setVolume(gain)
                track.requireEnabled(true)
            }
        }
        if (!recording && lines.any { it.send && !it.video && it.id in publishing }) {
            peer.setAudioRecording(true)
            recording = true
        }
        if (!playing && chosen.gains.isNotEmpty()) {
            peer.setAudioPlayout(true)
            playing = true
        }
        applied = upload.pressure
        cameraPaused = effective.paused
        audible = lines.filter { it.id in chosen.gains }.map { it.mid }.toSet()
        presentations = room?.presentations.orEmpty()
        return gallery.selection(label, page)
    }

    /** A roster notification can withdraw an old role without waiting
     * for the UI. Only the next explicit capture and gain snapshot may
     * start a microphone or attach a newly eligible listener. */
    fun restrict(roles: ForwardedRtpAudio) {
        check(!closed)
        val mic = lines.singleOrNull { it.send && it.role == Roles.MIC }
            ?.takeIf { !roles.microphoneOwner && it.id in publishing }
        fun changed(id: String) = presentations[id] != roles.presentations[id]
        val removed = lines.filter { !it.send && !it.video && it.mid in audible &&
            (!roles.monitorOwner || it.id !in roles.audible || changed(it.id)) }
        val stopped = lines.filter { it.role == Roles.SCREEN && it.id in displays && changed(it.id) }
        if (mic == null && removed.isEmpty() && stopped.isEmpty()) return
        if (mic != null) {
            allowPublication(mic.id, false)
            peer.setAudioRecording(false)
            recording = false
        }
        val remaining = audible - removed.map { it.mid }.toSet()
        if (playing && remaining.isEmpty()) {
            peer.setAudioPlayout(false)
            playing = false
        }
        val live = peer.transceivers
        if (mic != null) {
            val sender = live.single { it.mid == mic.mid }.sender
            sender.requireSending(false)
            check(sender.setTrack(null, false))
            publishing.remove(mic.id)
            upload.bind(null, null)
        }
        for (line in removed) (live.single { it.mid == line.mid }.receiver.track() as AudioTrack).requireEnabled(false)
        audible = remaining
        for (line in stopped) {
            (live.single { it.mid == line.mid }.receiver.track() as VideoTrack).setShouldReceive(false)
            displays.remove(line.id)?.close()
        }
    }

    /** The pictures that are arriving for display, by publication. A picture
     * that is withdrawn leaves here, and a new presentation is a new object. */
    fun pictures(): Map<String, VideoTrack> = displays.mapValues { it.value.track }

    fun feedback(before: Any, nowMs: Long, stats: List<CallRouteStat>): ForwardedAudioFeedback {
        check(!closed)
        upload.sample(before, nowMs, stats)
        val changed = gallery.sample(nowMs, audible, stats, lines.filterNot { it.send }.associate { it.mid to it.device },
            lines.filter { !it.send && it.video && it.role == Roles.CAMERA }.mapTo(mutableSetOf()) { it.mid }) || applied != upload.pressure
        return ForwardedAudioFeedback(changed, gallery.countersFor(lines, audible), upload.pressure, upload.reportedLoss)
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { peer.setAudioRecording(false) }
        runCatching { peer.setAudioPlayout(false) }
        for (display in displays.values) runCatching { display.close() }
        displays.clear()
        publishing.clear()
        // The owning generation immediately disposes the peer. Never dispose
        // the local sources, which can still be held by the capture owner.
    }
}
