package dev.forgesworn.kithmoot.media

import dev.forgesworn.kithmoot.session.Participant
import dev.forgesworn.kithmoot.session.Roles

/**
 * Silence the old microphone as soon as its replacement wins the claim in
 * this call. The old device may still send packets while presence catches up.
 * Keep playing shared sound and unresolved receivers during negotiation.
 */
fun shouldPlayRemoteAudio(
    device: String,
    myDevices: Set<String>,
    listeningHere: Boolean,
    sender: Participant?,
    role: String?,
    callId: String?,
): Boolean {
    if (!listeningHere || device in myDevices) return false
    if (role != Roles.MIC || callId == null || sender?.call?.id != callId) return true
    val winner = sender.micDevice ?: return true
    return winner == device || winner !in sender.callDevices
}
