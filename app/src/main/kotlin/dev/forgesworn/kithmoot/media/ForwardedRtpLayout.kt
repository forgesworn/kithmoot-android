package dev.forgesworn.kithmoot.media

import dev.forgesworn.kithmoot.session.Roles
import kotlinx.coroutines.delay

/** Device and role come from the keeper-approved generation. A media id
 * only identifies an already bound transceiver within this connection. */
internal class ForwardedRtpLine(
    val id: String, val mid: String, val device: String, val role: String, val send: Boolean,
    val microphonePacketMs: Int? = null,
) {
    val video = role == Roles.CAMERA || role == Roles.SCREEN
}

private class RtpDescriptionLine(val mid: String, val kind: String, val direction: String, val ptime: String?)

private fun descriptionLines(sdp: String): List<RtpDescriptionLine> {
    require(relayDescription(sdp))
    val sections = mutableListOf(mutableListOf<String>())
    for (line in sdp.lineSequence()) {
        if (line.startsWith("m=")) {
            require(sections.size <= 68)
            sections.add(mutableListOf())
        }
        sections.last().add(line)
    }
    val directions = setOf("a=sendonly", "a=recvonly", "a=inactive", "a=sendrecv")
    val session = sections.first()
    require(session.none { it in directions || it.startsWith("a=mid:") })
    val bundle = session.single { it.startsWith("a=group:BUNDLE ") }.trim().split(Regex("\\s+")).drop(1)
    val lines = sections.drop(1).map { section ->
        val media = section.first().split(' ', limit = 4)
        require(media.size == 4 && media[1].toInt() in 1..65535 && media[2] == "UDP/TLS/RTP/SAVPF")
        require(section.none { it.startsWith("a=group:") })
        val mid = section.single { it.startsWith("a=mid:") }.substringAfter(':')
        require(mid.isNotEmpty() && mid.length <= 64 && mid.none(Char::isWhitespace))
        val ptime = section.singleOrNull { it.startsWith("a=ptime:") }
        RtpDescriptionLine(mid, media[0].removePrefix("m="), section.single { it in directions }.removePrefix("a="), ptime)
    }
    require(bundle.size == bundle.toSet().size && bundle == lines.map { it.mid })
    return lines
}

/** Reject reordered, missing, duplicate, extra or bidirectional slots
 * before handing the operator's answer to native WebRTC. */
internal fun forwardedRtpLayout(
    approved: Map<String, Map<String, String>>, local: String, order: List<String>,
    offer: String, answer: String,
): List<ForwardedRtpLine> {
    require(local in approved && approved.size in 2..32)
    val tracks = buildMap {
        for ((device, roles) in approved) for ((role, id) in roles) {
            require(role in setOf(Roles.MIC, Roles.CAMERA, Roles.SCREEN, Roles.SCREEN_AUDIO))
            require(put(id, device to role) == null)
        }
    }
    require(order.size in 2..68 && order.size == tracks.size && order.toSet() == tracks.keys)
    val offered = descriptionLines(offer)
    val answered = descriptionLines(answer)
    require(offered.size == order.size && answered.size == order.size)
    return order.mapIndexed { i, id ->
        val (device, role) = tracks.getValue(id)
        val a = offered[i]
        val b = answered[i]
        // Stats may omit a media-level packet duration from the codec fmtp.
        // Never borrow it from another device, an offer or presentation sound.
        val packetMs = if (device != local || role != Roles.MIC) null else when (b.ptime) {
            "a=ptime:40" -> 40
            "a=ptime:60" -> 60
            else -> null
        }
        val line = ForwardedRtpLine(id, a.mid, device, role, device == local, packetMs)
        require(a.mid == b.mid && a.kind == b.kind && a.kind == if (line.video) "video" else "audio")
        require(a.direction == if (line.send) "sendonly" else "recvonly")
        require(b.direction == if (line.send) "recvonly" else "sendonly")
        line
    }
}

/** Safe to record without candidate identifiers or addresses. */
internal enum class ForwardedPairStatus {
    CONFIRMED, STATS_TIMEOUT, EMPTY_REPORT, NO_SELECTION, CONFLICT, NO_PAIR, UNSETTLED,
    MISSING_LOCAL, MISSING_REMOTE, UNVERIFIED_LOCAL, UNVERIFIED_REMOTE,
}

/** Only a succeeded, unambiguous relay pair in both directions is evidence
 * for this trial. The mesh also supports other policies and is unchanged. */
internal fun forwardedRelayPair(stats: List<CallRouteStat>): SelectedLocal? =
    inspectForwardedPair(stats).second

/** WebRTC marks even a healthy selected pair as checking from each
 * keepalive until its reply. Look again briefly at that exact pair, and
 * only when both of its candidates are relays. Any other incomplete report
 * is final. A changed selection returns the unsettled report, which never
 * confirms a route. An observation stops after the web client's limits.
 * Setup has its own deadline and may wait longer on a slow path. */
internal suspend fun settledForwardedStats(
    waits: Sequence<Long> = sequenceOf(20, 40, 80, 100), read: suspend () -> List<CallRouteStat>?,
): List<CallRouteStat>? {
    var stats = read() ?: return null
    val selection = checkingRelayPair(stats) ?: return stats
    for (wait in waits) {
        delay(wait)
        val next = read() ?: return null
        if (selectedRelayPair(next) != selection) return stats
        stats = next
        if (checkingRelayPair(stats) == null) break
    }
    return stats
}

private fun checkingRelayPair(stats: List<CallRouteStat>) = selectedRelayPair(stats)
    ?.takeIf { inspectForwardedPair(stats).first == ForwardedPairStatus.UNSETTLED }

/** Compare within one observation only. Never log these identifiers. */
private fun selectedRelayPair(stats: List<CallRouteStat>): List<String>? {
    val settled = stats.map { row ->
        if (row.type == "candidate-pair" && row.members["state"] == "in-progress")
            row.copy(members = row.members + ("state" to "succeeded")) else row
    }
    if (inspectForwardedPair(settled).first != ForwardedPairStatus.CONFIRMED) return null
    val id = settled.singleOrNull { it.type == "transport" && it.members["selectedCandidatePairId"] is String }
        ?.members?.get("selectedCandidatePairId")
    val pair = settled.single { it.type == "candidate-pair" && if (id != null) it.id == id else it.members["selected"] == true }
    return listOf(pair.id, pair.members["localCandidateId"] as String, pair.members["remoteCandidateId"] as String)
}

internal fun inspectForwardedPair(stats: List<CallRouteStat>): Pair<ForwardedPairStatus, SelectedLocal?> {
    if (stats.isEmpty()) return ForwardedPairStatus.EMPTY_REPORT to null
    val transports = stats.filter { it.type == "transport" && it.members["selectedCandidatePairId"] is String }
    val selected = stats.filter { it.type == "candidate-pair" && it.members["selected"] == true }
    val pair = if (transports.isEmpty()) {
        if (selected.isEmpty()) return ForwardedPairStatus.NO_SELECTION to null
        selected.singleOrNull() ?: return ForwardedPairStatus.CONFLICT to null
    } else {
        val id = transports.singleOrNull()?.members?.get("selectedCandidatePairId")
            ?: return ForwardedPairStatus.CONFLICT to null
        if (selected.any { it.id != id }) return ForwardedPairStatus.CONFLICT to null
        stats.singleOrNull { it.id == id && it.type == "candidate-pair" }
            ?: return ForwardedPairStatus.NO_PAIR to null
    }
    if (pair.members["state"] != "succeeded") return ForwardedPairStatus.UNSETTLED to null
    fun candidate(side: String): CallRouteStat? {
        val id = pair.members[side + "CandidateId"] as? String ?: return null
        return stats.singleOrNull { it.type == "$side-candidate" && it.id == id }
    }
    val local = candidate("local") ?: return ForwardedPairStatus.MISSING_LOCAL to null
    if (local.members["candidateType"] != "relay") return ForwardedPairStatus.UNVERIFIED_LOCAL to null
    val remote = candidate("remote") ?: return ForwardedPairStatus.MISSING_REMOTE to null
    if (remote.members["candidateType"] != "relay") return ForwardedPairStatus.UNVERIFIED_REMOTE to null
    val protocol = (local.members["relayProtocol"] as? String)?.lowercase()?.takeIf { it == "udp" || it == "tcp" || it == "tls" }
    return ForwardedPairStatus.CONFIRMED to SelectedLocal("relay", local.members["usernameFragment"] as? String, protocol)
}

/** Capture is owned separately by the local media controller. */
internal class ForwardedSource<T : Any>(
    val track: T, val role: String, val muted: Boolean = false,
    val microphoneOn: Boolean = false, val microphoneMuted: Boolean = false,
)

internal class ForwardedMedia<T : Any, V : Any>(
    val outgoing: Map<String, T>, val gains: Map<String, Double>, val video: Map<String, V>,
)

/** Connections take the approved devices in order. Each pairs sound with the
 * picture it belongs to. The forwarder uses the same order. */
internal fun forwardedRtpOrder(members: List<dev.forgesworn.kithmoot.protocol.RtpEndpoint>): List<String> =
    members.flatMap { member -> listOf(Roles.MIC, Roles.CAMERA, Roles.SCREEN_AUDIO, Roles.SCREEN).mapNotNull { member.tracks[it] } }

/** What this device's captures are in a forwarded call.
 *
 * This phone has one path for sound. While it shares a screen's sound, that
 * path carries the microphone too if it is on. Speech must stay speech, so
 * that sound then takes the microphone's place. While the microphone is off or
 * muted the path holds only the shared sound, and goes with the screen. */
internal fun forwardedCaptures(tracks: List<LocalTrack>): List<LocalTrack> = tracks.map { track ->
    if (track.role != Roles.SCREEN_AUDIO) track
    else if (track.microphoneOn && !track.microphoneMuted) track.copy(role = Roles.MIC, muted = false)
    else track.copy(microphoneOn = false)
}

/** Callers pass only explicitly enabled captures and the current role
 * claims. Gallery paging never changes speaker or presentation rights. */
internal fun <T : Any, V : Any> forwardedMedia(
    lines: List<ForwardedRtpLine>, ownDevices: Set<String>,
    captures: List<ForwardedSource<T>>, microphoneOwner: Boolean, monitorOwner: Boolean,
    shareSound: Boolean, gains: Map<String, Double>, video: Map<String, V>,
): ForwardedMedia<T, V> {
    val outgoing = lines.filter { it.send }.associateBy { it.role }
    val incoming = lines.filterNot { it.send }.associateBy { it.id }
    require(captures.distinctBy { it.role }.size == captures.size)
    require(captures.distinctBy { it.track }.size == captures.size)
    val shared = captures.any { it.role == Roles.SCREEN && !it.muted } && Roles.SCREEN in outgoing
    val audio = captures.filter { it.role == Roles.MIC || it.role == Roles.SCREEN_AUDIO }
    // LocalMedia currently uses one Android recording path. A mix must
    // never follow a share, even when the microphone is presently muted.
    require(audio.size <= 1)
    val enabled = buildMap {
        for (source in captures) {
            val id = outgoing[source.role]?.id ?: continue
            if (source.muted) continue
            when (source.role) {
                Roles.MIC -> if (!microphoneOwner || !source.microphoneOn || source.microphoneMuted) continue
                Roles.SCREEN_AUDIO -> if (!shared || !shareSound || source.microphoneOn) continue
            }
            put(id, source.track)
        }
    }
    val audible = buildMap {
        for ((id, gain) in gains) {
            val line = requireNotNull(incoming[id])
            require(!line.video && gain in 0.0..CallVolume.MAX_GAIN.toDouble())
            if (monitorOwner && line.device !in ownDevices && gain > 0) put(id, gain)
        }
    }
    require(video.values.distinct().size == video.size)
    require(video.keys.all { incoming[it]?.video == true })
    require(video.keys.count { incoming.getValue(it).role == Roles.CAMERA } <= 9)
    require(video.keys.count { incoming.getValue(it).role == Roles.SCREEN } <= 2)
    return ForwardedMedia(enabled, audible, video.toMap())
}
