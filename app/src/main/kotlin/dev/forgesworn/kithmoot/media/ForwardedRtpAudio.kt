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
)

/** Local narrowing only. Presence track IDs are unrelated to the private
 * publications. A role change must never add a role to a signed decision. */
internal fun forwardedRtpAudio(
    local: String, current: RtpPresence, approved: Map<String, Map<String, String>>, people: List<Participant>,
): ForwardedRtpAudio {
    require(approved.keys == current.devices.keys)
    val mine = current.devices.getValue(local).participant
    val byAccount = people.associateBy { it.participant }
    require(byAccount.size == people.size)
    val owner = byAccount.getValue(mine)
    val monitor = owner.monitorDevice == local
    val audible = mutableSetOf<String>()
    for ((device, member) in current.devices) {
        val person = byAccount.getValue(member.participant)
        val entry = person.devices.single { it.device == device }
        require(!person.agent && !entry.left && entry.participant == member.participant &&
            person.call?.id == current.call && entry.call?.id == current.call &&
            entry.sid == member.sid && entry.callJoin == member.join)
        if (member.participant == mine || !monitor) continue
        val tracks = approved.getValue(device)
        fun live(role: String) = entry.tracks.singleOrNull { it.role == role }?.let { it.muted != true } == true
        if (person.micDevice == device && live(Roles.MIC)) tracks[Roles.MIC]?.let { audible.add(it) }
        if (Roles.SCREEN in tracks && live(Roles.SCREEN) && live(Roles.SCREEN_AUDIO))
            tracks[Roles.SCREEN_AUDIO]?.let { audible.add(it) }
    }
    return ForwardedRtpAudio(owner.micDevice == local && Roles.MIC in approved.getValue(local), monitor, audible)
}
