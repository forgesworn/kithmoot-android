package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.protocol.verifyAudioMeeting

import dev.forgesworn.kithmoot.protocol.HAND_TTL_SECONDS
import dev.forgesworn.kithmoot.protocol.MeetingPolicy
import dev.forgesworn.kithmoot.protocol.RecordingNotice
import dev.forgesworn.kithmoot.protocol.RecordingView
import dev.forgesworn.kithmoot.protocol.SignedMeetingPolicy
import dev.forgesworn.kithmoot.protocol.SignedRecordingNotice
import dev.forgesworn.kithmoot.protocol.SignedRecordingCaptureNotice
import dev.forgesworn.kithmoot.protocol.LiveRecordingState
import dev.forgesworn.kithmoot.protocol.verifyLiveRecordingState
import dev.forgesworn.kithmoot.protocol.verifyParticipantRecordingState
import dev.forgesworn.kithmoot.protocol.RecordingCaptureNotice
import dev.forgesworn.kithmoot.protocol.decodeRecordingCaptureOp
import dev.forgesworn.kithmoot.protocol.verifyRecordingCaptureNotice
import dev.forgesworn.kithmoot.protocol.decodeHandOp
import dev.forgesworn.kithmoot.protocol.decodeMeetingOp
import dev.forgesworn.kithmoot.protocol.decodeRecordingOp
import dev.forgesworn.kithmoot.protocol.meetingAllows
import dev.forgesworn.kithmoot.protocol.recordingView
import dev.forgesworn.kithmoot.protocol.verifyMeetingPolicy
import dev.forgesworn.kithmoot.protocol.verifyRecordingNotice
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** A verified recording notice, when this device first saw it running and
 *  when it last saw it posted, unix seconds. */
data class HeardRecording(val signed: SignedRecordingNotice, val since: Long, val heardAt: Long,
    val episodeVersion: Long = signed.notice.version) {
    val notice: RecordingNotice get() = signed.notice
}

data class RecordingWarning(val view: RecordingView, val capture: RecordingCaptureNotice?,
    val call: String? = null, val recorder: String? = null, val device: String? = null,
    val episodeVersion: Long = 0)

data class HeardParticipantRecording(val state: LiveRecordingState, val since: Long, val heardAt: Long,
    val episodeVersion: Long = state.recording.notice.version)

/** Everything a room's control log has said about meeting mode and recording. */
data class MeetingSnapshot(
    val policy: SignedMeetingPolicy? = null,
    val recording: HeardRecording? = null,
    val capture: SignedRecordingCaptureNotice? = null,
    val participantRecordings: Map<String, HeardParticipantRecording> = emptyMap(),
    /** Raised hands: participant -> unix seconds raised. */
    val hands: Map<String, Long> = emptyMap(),
) {
    val meeting: MeetingPolicy? get() = policy?.policy
    val liveAudio: Boolean get() = policy?.audio != null
    /** What the room should be told about recording at [now]. */
    fun recordingView(now: Long, calls: Set<String>? = null): RecordingView {
        val views = listOf(recordingView(recording?.notice, recording?.since ?: 0, recording?.heardAt ?: 0, now)) +
            participantRecordings.values.filter { calls == null || it.state.call in calls }.map { recordingView(it.state.recording.notice, it.since, it.heardAt, now) }
        return views.firstOrNull { it is RecordingView.On } ?: views.firstOrNull { it is RecordingView.Unconfirmed } ?: RecordingView.Off
    }
    fun activeRecording(id: String, now: Long, device: String? = null): Boolean =
        (recording?.notice?.id == id && (device == null || capture?.notice?.device == device) && recordingView(recording.notice, recording.since, recording.heardAt, now) is RecordingView.On) ||
            participantRecordings.values.any { it.state.recording.notice.id == id && (device == null || it.state.device == device) &&
                recordingView(it.state.recording.notice, it.since, it.heardAt, now) is RecordingView.On }
    /** Capture permission belongs to this exact device, call and notice;
     * another recorder choosing the same public ID cannot replace it. */
    fun activeRecording(notice: RecordingNotice, now: Long, device: String, call: String): Boolean =
        (recording?.notice == notice && capture?.notice?.device == device &&
            recordingView(recording.notice, recording.since, recording.heardAt, now) is RecordingView.On) ||
            participantRecordings.values.any { it.state.device == device && it.state.call == call &&
                it.state.recording.notice == notice &&
                recordingView(it.state.recording.notice, it.since, it.heardAt, now) is RecordingView.On }
    fun recordingCaptures(now: Long, calls: Set<String>? = null): List<RecordingCaptureNotice> =
        listOfNotNull(recordingCapture()) + participantRecordings.values.filter {
            (calls == null || it.state.call in calls) && recordingView(it.state.recording.notice, it.since, it.heardAt, now) != RecordingView.Off
        }.mapNotNull { it.state.capture?.notice }
    /** Details never describe another id/version or make an off notice live. */
    fun recordingCapture(): RecordingCaptureNotice? = capture?.notice?.takeIf {
        recording?.notice?.on == true && it.id == recording.notice.id && it.version == recording.notice.version
    }

    fun recordingWarnings(now: Long, activeCalls: Set<String>? = null): List<RecordingWarning> = buildList {
        val legacy = recordingView(recording?.notice, recording?.since ?: 0, recording?.heardAt ?: 0, now)
        if (legacy != RecordingView.Off) add(RecordingWarning(legacy, recordingCapture(), recorder = recordingCapture()?.recorder, device = recordingCapture()?.device, episodeVersion = recording?.episodeVersion ?: 0))
        for ((_, heard) in participantRecordings.toSortedMap()) {
            val live = heard.state
            if (activeCalls != null && live.call !in activeCalls) continue
            val view = recordingView(live.recording.notice, heard.since, heard.heardAt, now)
            if (view != RecordingView.Off)
                add(RecordingWarning(view, live.capture?.notice, live.call, live.recorder, live.device, heard.episodeVersion))
        }
    }

    /** Consent covers every currently advertised recorder, not just whichever
     * warning happens to be first. Heartbeat/version refreshes do not re-ask. */
    fun recordingConsentKey(now: Long, activeCalls: Set<String>? = null): String? =
        recordingWarnings(now, activeCalls).map { warning ->
            val id = when (val view = warning.view) {
                is RecordingView.On -> view.id
                is RecordingView.Unconfirmed -> view.id
                RecordingView.Off -> error("An off warning cannot require consent")
            }
            "${warning.call.orEmpty()}:${warning.recorder.orEmpty()}:${warning.device.orEmpty()}:${warning.capture?.capture.orEmpty()}:$id:${warning.episodeVersion}"
        }.sorted().takeIf { it.isNotEmpty() }?.joinToString("|")
}

/** Something worth a line in the room's chat: said only for a change read
 *  as it happened, not for one found in the log's history. */
enum class MeetingNews { MeetingOn, MeetingOff, RecordingOn, RecordingOff }

/**
 * The room's meeting policy, recording notice and raised hands, read from
 * its control channel. Mirrors `ingestMeeting`, `ingestRecording` and
 * `ingestHand` in the web client's `app/src/main.ts`.
 *
 * The policy and the notice are believed on [authority]'s signature alone,
 * never on who posted them: any member may repost either. A room with no
 * pinned authority has no meeting mode. A hand is the sender's own, and
 * needs no signature.
 */
class RoomMeeting(
    private val roomId: String,
    private val authority: String?,
    private val now: () -> Long = { System.currentTimeMillis() / 1000 },
    private val onNews: (MeetingNews) -> Unit = {},
) {
    private val mutable = MutableStateFlow(MeetingSnapshot())
    val state: StateFlow<MeetingSnapshot> = mutable.asStateFlow()
    /** The newest hand message per participant, up or down, so an old "up"
     *  read after a newer "down" changes nothing. */
    private val handsAt = HashMap<String, Long>()

    /** Takes one control message body, sent by [participant] at [sentAt].
     *  Returns whether it was a meeting, recording or hand op at all. */
    fun receive(body: String, participant: String, sentAt: Long): Boolean {
        decodeMeetingOp(body)?.let { ingestMeeting(it, sentAt); return true }
        decodeRecordingOp(body)?.let { ingestRecording(it, sentAt); return true }
        decodeRecordingCaptureOp(body)?.let { ingestCapture(it); return true }
        decodeHandOp(body)?.let { hand(participant, it, sentAt); return true }
        return false
    }

    private fun fresh(sentAt: Long) = sentAt >= now() - 60

    /** Admission and outer roster authentication happened in RoomSession;
     * recheck the complete warning against that exact publisher here. */
    fun receiveParticipant(received: ReceivedLiveRecording): Boolean {
        val state = received.state
        val participant = received.participant ?: return false
        val device = received.device ?: return false
        if (!verifyParticipantRecordingState(roomId, state, participant, device, received.call)) return false
        var news: MeetingNews? = null
        synchronized(this) {
            val key = "${state.call}:$device"
            val before = mutable.value.participantRecordings[key]
            if (before != null && before.state.recording.notice.version > state.recording.notice.version) return false
            if (before != null && before.state.recording.notice.version == state.recording.notice.version && (before.state.recording.notice != state.recording.notice || before.state.capture?.notice != state.capture?.notice ||
                    before.state.call != state.call || before.state.recorder != state.recorder || before.state.device != state.device)) return false
            val same = before?.state?.recording?.notice?.on == true && state.recording.notice.on &&
                before.state.recording.notice.id == state.recording.notice.id
            val next = HeardParticipantRecording(state, if (same) before!!.since else received.sentAt,
                maxOf(received.sentAt, before?.heardAt ?: 0),
                if (same) before!!.episodeVersion else state.recording.notice.version)
            mutable.update { it.copy(participantRecordings = it.participantRecordings + (key to next)) }
            if (fresh(received.sentAt) && (before?.state?.recording?.notice?.on == true) != state.recording.notice.on)
                news = if (state.recording.notice.on) MeetingNews.RecordingOn else MeetingNews.RecordingOff
        }
        news?.let { runCatching { onNews(it) } }
        return true
    }

    /** Adopt the complete live warning atomically; neither half authorises the other. */
    fun receiveLive(state: LiveRecordingState, sentAt: Long): Boolean {
        val auth = authority ?: return false
        if (!verifyLiveRecordingState(roomId, state, auth)) return false
        var news: MeetingNews? = null
        synchronized(this) {
            val snapshot = mutable.value
            val before = snapshot.recording
            val next = state.recording.notice
            if (before != null && before.notice.version > next.version) return false
            if (before != null && before.notice.version == next.version && before.notice != next) return false
            if (before?.notice?.version == next.version && snapshot.capture?.notice?.let {
                it.id == next.id && it.version == next.version && it != state.capture?.notice
            } == true) return false
            val same = before?.notice?.on == true && next.on && before.notice.id == next.id
            val since = if (same) before!!.since else sentAt
            val heardAt = if (before?.notice?.version == next.version) maxOf(before.heardAt, sentAt) else sentAt
            mutable.value = snapshot.copy(recording = HeardRecording(state.recording, since, heardAt, if (same) before!!.episodeVersion else next.version), capture = state.capture)
            if (fresh(sentAt) && (before?.notice?.on == true) != next.on)
                news = if (next.on) MeetingNews.RecordingOn else MeetingNews.RecordingOff
        }
        news?.let { runCatching { onNews(it) } }
        return true
    }

    private fun ingestCapture(signed: SignedRecordingCaptureNotice) {
        val auth = authority ?: return
        if (!verifyRecordingCaptureNotice(roomId, signed.notice, signed.sig, auth)) return
        synchronized(this) {
            val before = mutable.value.capture
            if (before != null && before.notice.version >= signed.notice.version) return
            mutable.update { it.copy(capture = signed) }
        }
    }

    private fun ingestMeeting(signed: SignedMeetingPolicy, sentAt: Long) {
        val auth = authority ?: return
        if (!verifyMeetingPolicy(roomId, signed.policy, signed.sig, auth)) return
        val audio = signed.audio?.takeIf {
            signed.policy.on && verifyAudioMeeting(roomId, signed.policy.version, it, auth)
        }
        var news: MeetingNews? = null
        synchronized(this) {
            val before = mutable.value.policy
            if (before != null && before.policy.version >= signed.policy.version) {
                if (before.policy == signed.policy && before.audio == null && audio != null) {
                    mutable.update { it.copy(policy = before.copy(audio = audio)) }
                }
                return
            }
            mutable.update { snapshot ->
                // A speaker's own raised hand has been answered.
                snapshot.copy(policy = signed.copy(audio = audio), hands = snapshot.hands.filterKeys { !(signed.policy.on && it in signed.policy.speakers) })
            }
            if (fresh(sentAt) && (before?.policy?.on == true) != signed.policy.on) {
                news = if (signed.policy.on) MeetingNews.MeetingOn else MeetingNews.MeetingOff
            }
        }
        news?.let { runCatching { onNews(it) } }
    }

    private fun ingestRecording(signed: SignedRecordingNotice, sentAt: Long) {
        val auth = authority ?: return
        if (!verifyRecordingNotice(roomId, signed.notice, signed.sig, auth)) return
        var news: MeetingNews? = null
        synchronized(this) {
            val before = mutable.value.recording
            val next = signed.notice
            if (before != null && before.notice.version > next.version) return
            if (before != null && before.notice.version == next.version) {
                if (sentAt > before.heardAt) mutable.update { it.copy(recording = before.copy(heardAt = sentAt)) }
                return
            }
            val same = next.on && before?.notice?.on == true && before.notice.id == next.id
            val since = if (same) before!!.since else sentAt
            mutable.update { it.copy(recording = HeardRecording(signed, since, sentAt,
                if (same) before!!.episodeVersion else next.version)) }
            if (fresh(sentAt) && (before?.notice?.on == true) != next.on) {
                news = if (next.on) MeetingNews.RecordingOn else MeetingNews.RecordingOff
            }
        }
        news?.let { runCatching { onNews(it) } }
    }

    /** [participant]'s hand went up or down at [at]: read, or raised here. */
    fun hand(participant: String, up: Boolean, at: Long) = synchronized(this) {
        if ((handsAt[participant] ?: 0) > at) return
        handsAt[participant] = at
        val meeting = mutable.value.meeting
        // A hand from somebody already on the stage asks for nothing.
        val speaker = meeting?.on == true && meetingAllows(meeting, participant)
        val keep = up && at > now() - HAND_TTL_SECONDS && !speaker
        mutable.update { snapshot -> snapshot.copy(hands = if (keep) snapshot.hands + (participant to at) else snapshot.hands - participant) }
    }
}
