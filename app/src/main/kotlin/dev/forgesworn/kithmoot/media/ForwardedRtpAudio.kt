package dev.forgesworn.kithmoot.media

import dev.forgesworn.kithmoot.protocol.RtpPresence
import dev.forgesworn.kithmoot.protocol.TrackRef
import dev.forgesworn.kithmoot.session.Participant
import dev.forgesworn.kithmoot.session.Roles

/** Stable room references are independent of the signed publication IDs.
 * Withdraw both presentation adverts on stop. Retain a muted microphone. */
internal fun forwardedRtpAdverts(references: Map<String, String>, live: Set<String>): List<TrackRef> {
    require(references.keys.containsAll(live))
    require(Roles.SCREEN_AUDIO !in live || Roles.SCREEN in live)
    return references.mapNotNull { (role, id) ->
        when {
            role in live -> TrackRef(id, role)
            role == Roles.MIC -> TrackRef(id, role, true)
            else -> null
        }
    }
}

internal class ForwardedRtpAudio(
    val microphoneOwner: Boolean, val monitorOwner: Boolean, val audible: Set<String>,
    // Keyed by the approved video and optional sound publications. Both
    // follow the same presentation even when the listener hides the video.
    val presentations: Map<String, String>,
)

/** Local narrowing only. Presence track IDs are unrelated to the private
 * publications. A role change must never add a role to a signed decision. */
internal fun forwardedRtpAudio(
    local: String, current: RtpPresence, approved: Map<String, Map<String, String>>, people: List<Participant>,
    retired: Map<String, Set<String>> = emptyMap(),
): ForwardedRtpAudio {
    // Somebody who has just come is not in the audience, and stays silent.
    require(current.devices.keys.containsAll(approved.keys))
    val mine = current.devices.getValue(local).participant
    val byAccount = people.associateBy { it.participant }
    require(byAccount.size == people.size)
    val owner = byAccount.getValue(mine)
    val monitor = owner.monitorDevice == local
    val audible = mutableSetOf<String>()
    val presentations = mutableMapOf<String, String>()
    for ((device, member) in current.devices.filterKeys { it in approved }) {
        val person = byAccount.getValue(member.participant)
        val entry = person.devices.single { it.device == device }
        require(!person.agent && !entry.left && entry.participant == member.participant &&
            person.call?.id == current.call && entry.call?.id == current.call &&
            entry.sid == member.sid && entry.callJoin == member.join)
        if (device == local) continue
        val tracks = approved.getValue(device)
        val previous = retired[device].orEmpty()
        fun live(role: String) = entry.tracks.singleOrNull { it.role == role }
            ?.takeIf { it.muted != true && it.trackId.isNotBlank() && it.trackId !in previous }?.trackId
        val screen = live(Roles.SCREEN)?.takeIf { Roles.SCREEN in tracks }
        if (screen != null) presentations[tracks.getValue(Roles.SCREEN)] = screen
        if (member.participant == mine || !monitor) continue
        if (person.micDevice == device && live(Roles.MIC) != null) tracks[Roles.MIC]?.let { audible.add(it) }
        if (screen != null && live(Roles.SCREEN_AUDIO) != null) tracks[Roles.SCREEN_AUDIO]?.let {
            audible.add(it)
            presentations[it] = screen
        }
    }
    return ForwardedRtpAudio(owner.micDevice == local && Roles.MIC in approved.getValue(local), monitor, audible, presentations)
}
