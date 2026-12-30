package dev.forgesworn.kithmoot.media

import kotlinx.coroutines.delay

/** How long a restart has to move the call before it is asked for again. */
internal const val LOGIN_MOVE_RETRY_MS = 10_000L
/** Spry renews a login with 90 seconds left. After that the pair-health
 *  ladder repairs whatever the old login's end broke. */
internal const val LOGIN_MOVE_MAX_MS = 85_000L

/**
 * Moves one connected fixed-slot call onto a relay login that has just been
 * installed. The relay ends an allocation with the login it was made with, so
 * until ICE restarts the call is living on borrowed time.
 *
 * A fixed-slot connection ignores WebRTC's own request to negotiate, so the
 * restart has to be offered explicitly, and [restart] declines while another
 * offer is unanswered. This asks until the call has really moved: the selected
 * relay candidate belongs to a local ICE generation begun after the login was
 * installed. A restart from the far end begins one too, so whichever device
 * asks first usually does it for both.
 *
 * A call that is not using this device's relay is left alone, and one that is
 * down belongs to the pair-health ladder. Mirrors `app/src/spry-renewal.ts` in
 * the web client.
 *
 * [installed] is the local ufrag at the moment the login was installed.
 */
internal suspend fun moveToRelayLogin(
    installed: String?,
    clock: () -> Long,
    current: () -> Boolean,
    selected: suspend () -> SelectedLocal?,
    currentUfrag: () -> String?,
    restart: suspend () -> Unit,
) {
    val generations = mutableSetOf<String>()
    fun note() { currentUfrag()?.takeIf { it != installed }?.let { generations += it } }
    val from = clock()
    var asked: Long? = null
    while (current() && clock() - from < LOGIN_MOVE_MAX_MS) {
        note()
        val seen = selected()
        note()
        if (!current()) return
        if (seen != null) {
            if (seen.type != "relay" || seen.ufrag in generations) return
            // Some engines name the candidate without its ufrag. A new local
            // generation is then the most that can be seen.
            if (seen.ufrag == null && generations.isNotEmpty()) return
            val last = asked
            if (generations.isEmpty() || last == null || clock() - last >= LOGIN_MOVE_RETRY_MS) {
                // The far end's restart gets the same time to finish as ours.
                if (generations.isEmpty() || last != null) restart()
                asked = clock()
            }
        }
        delay(ROTATION_POLL_MS)
    }
}
