package dev.forgesworn.kithmoot.media

import dev.forgesworn.kithmoot.session.Participant
import dev.forgesworn.kithmoot.session.Roles

/**
 * Silence the old microphone as soon as its replacement wins the claim in
 * this call. The old device may still send packets while presence catches up.
 * Keep playing unresolved receivers during negotiation.
 *
 * Shared sound plays only while that device says it is sharing some, as on the
 * web. Android apps up to 0.6.284 also send the microphone in the shared-sound
 * slot, and playing both turns one voice into an echo of itself.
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
    val published = sender?.tracks.orEmpty().filter { it.device == device }.map { it.role }
    if (role == Roles.SCREEN_AUDIO) return Roles.SCREEN_AUDIO in published
    // Android shares its microphone and the app's sound as one track, which
    // leaves the microphone's own slot empty.
    if (role == Roles.MIC && Roles.SCREEN_AUDIO in published && Roles.MIC !in published) return false
    if (role != Roles.MIC || callId == null || sender?.call?.id != callId) return true
    val winner = sender.micDevice ?: return true
    return winner == device || winner !in sender.callDevices
}
