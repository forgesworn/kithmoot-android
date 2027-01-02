package dev.forgesworn.kithmoot.media

import kotlinx.coroutines.delay
import org.webrtc.PeerConnection

/** The same renewal order as the browser. Only voluntary restarts on
 *  a connected pair wait for their turn. A late timer or a skewed clock
 *  cannot authorise a login or replace the selected-candidate check. */
internal fun relayLoginDelayMs(local: String, remote: String, connected: Boolean, now: Long): Long {
    if (!connected || remote.isEmpty()) return if (local < remote) 2 * ROTATION_POLL_MS else 0L
    val half = 4_000L
    fun prefix(key: String) = key.take(4).toLongOrNull(16) ?: 0L
    val offset = (prefix(local) + prefix(remote)) % half + if (local < remote) half else 0L
    return (offset + 2 * half - now % (2 * half)) % (2 * half)
}

/** How long a restart has to move the call before it is asked for again. */
internal const val LOGIN_MOVE_RETRY_MS = 10_000L
/** Spry renews a login with 90 seconds left. After that the pair-health
 *  ladder repairs whatever the old login's end broke. */
internal const val LOGIN_MOVE_MAX_MS = 85_000L

private val spryTurnUsername = Regex("^([0-9]{1,12}):[a-f0-9]{24}$")

/** Extra time allowed on a connected pair during staggered group renewals,
 *  bounded so fallback replacement can still run before the oldest login expires. */
internal fun proofGraceMs(
    previousServers: List<PeerConnection.IceServer>,
    waitMs: Long,
    nowMillis: Long,
): Long {
    var extra = minOf(8_000L, maxOf(0L, waitMs)) + 2 * ROTATION_PROOF_MAX_MS
    var known = false
    for (server in previousServers) {
        if (server.urls.none { it.startsWith("turn:", ignoreCase = true) || it.startsWith("turns:", ignoreCase = true) }) continue
        val match = spryTurnUsername.matchEntire(server.username.orEmpty()) ?: return 0L
        known = true
        val expiresAtMillis = match.groupValues[1].toLong() * 1_000L
        extra = minOf(extra, expiresAtMillis - nowMillis - ROTATION_MARGIN_MS - ROTATION_PROOF_MAX_MS)
    }
    return if (known) maxOf(0L, extra) else 0L
}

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
 * asks first usually does it for both. Returns false when proof expires while
 * still current so the caller can replace that pair.
 *
 * Leave a working direct call alone. The pair-health ladder handles a
 * connection that has gone down. A pair awaiting its first connection
 * can have no selected candidate at all if its first server failed. In
 * that case the new login has to trigger an offer to get one.
 *
 * [installed] is the local ufrag at the moment the login was installed.
 */
internal suspend fun moveToRelayLogin(
    installed: String?,
    clock: () -> Long,
    current: () -> Boolean,
    selected: suspend () -> SelectedLocal?,
    currentUfrag: () -> String?,
    awaitingFirstConnection: () -> Boolean = { false },
    graceMs: Long = 0L,
    baseWaitMs: Long = LOGIN_MOVE_MAX_MS,
    connected: () -> Boolean = { true },
    restart: suspend () -> Unit,
): Boolean {
    val generations = mutableSetOf<String>()
    fun note() { currentUfrag()?.takeIf { it != installed }?.let { generations += it } }
    val from = clock()
    var asked: Long? = null
    while (current()) {
        val limit = if (graceMs > 0L && connected()) baseWaitMs + graceMs else baseWaitMs
        if (clock() - from >= limit) break
        note()
        val seen = selected()
        note()
        if (!current()) return true
        if (seen != null) {
            if (seen.type != "relay" || seen.ufrag in generations) return true
            // Some engines name the candidate without its ufrag. A new local
            // generation is then the most that can be seen.
            if (seen.ufrag == null && generations.isNotEmpty()) return true
        }
        // Before the first local description the new login will be used
        // by the initial offer or answer without a restart.
        if (seen != null || (installed != null && awaitingFirstConnection())) {
            val last = asked
            if (generations.isEmpty() || last == null || clock() - last >= LOGIN_MOVE_RETRY_MS) {
                // The far end's restart gets the same time to finish as ours.
                if (generations.isEmpty() || last != null) restart()
                asked = clock()
            }
        }
        delay(ROTATION_POLL_MS)
    }
    return !current()
}

/** How [ManagedLink.refreshIce] acts on an ICE configuration update. */
internal enum class IceRefreshAction { NONE, RESTART_ICE, MOVE_TO_RELAY, REBUILD, REBUILD_COLD_OFFER }

/**
 * Decides how a profile-1 link handles updated ICE servers without waking
 * resting pairs on same-relay renewals, while preserving transport refresh on
 * explicit withdrawals or reversions to saved primary and avoiding stranding a
 * cold link in `HAVE_LOCAL_OFFER` when a genuinely new relay arrives.
 */
internal fun decideLegacyIceRefresh(
    hasRelay: Boolean,
    wakeResting: Boolean,
    withdrawn: Boolean,
    connected: Boolean,
    coldLocalOffer: Boolean,
    legacyRecovery: LegacyTransportRecovery,
    now: Long,
): IceRefreshAction {
    if (wakeResting && hasRelay && !connected) {
        if (legacyRecovery.endRest(now)) return IceRefreshAction.REBUILD
        if (coldLocalOffer) return IceRefreshAction.REBUILD_COLD_OFFER
    }
    return if (withdrawn || connected || !legacyRecovery.isResting(now)) IceRefreshAction.RESTART_ICE else IceRefreshAction.NONE
}

/**
 * Decides how a profile-2 link handles updated ICE servers without disturbing
 * resting pairs on same-relay renewals, while keeping withdrawal moves alive
 * if a resting or late-answered pair tries to stay on a removed relay.
 */
internal fun decideProfileTwoIceRefresh(
    hasRelay: Boolean,
    wakeResting: Boolean,
    withdrawn: Boolean,
    connected: Boolean,
    health: PairHealth,
    now: Long,
): IceRefreshAction {
    if (!hasRelay) return IceRefreshAction.NONE
    if (wakeResting && !connected && health.endRest(now)) return IceRefreshAction.REBUILD
    if (!connected && health.resting && !withdrawn) return IceRefreshAction.NONE
    return IceRefreshAction.MOVE_TO_RELAY
}

/** Re-checks inside a queued rebuild coroutine whether the link still needs replacement. */
internal fun shouldRunQueuedRebuild(
    stillCurrent: () -> Boolean,
    connected: () -> Boolean,
    coldOfferStillNeedsRepair: (() -> Boolean)? = null,
): Boolean {
    if (!stillCurrent() || connected()) return false
    return coldOfferStillNeedsRepair == null || coldOfferStillNeedsRepair()
}
