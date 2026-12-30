package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.protocol.RosterEntry

/** Null binding denotes ordinary media. An absent device cannot negotiate. */
internal data class MediaRoster(
    val ordinary: Set<String> = emptySet(),
    val signed: Map<String, String> = emptyMap(),
    val call: String? = null,
    val mismatch: Boolean = false,
) {
    fun bindings(epoch: Int?): Map<String, String?> = buildMap {
        for (device in ordinary) put(device, null)
        if (epoch != null) for ((device, joins) in signed) put(device, "fleetwing-signed-v1/$call/$epoch/$joins")
    }
}

internal fun mediaRosterFor(remote: List<RosterEntry>, local: String, call: String?, join: String?,
    requireFleetwing: Boolean, node: Boolean, fleetwingReady: Boolean = false): MediaRoster {
    val ordinary = mutableSetOf<String>()
    val signed = mutableMapOf<String, String>()
    var mismatch = false
    for (entry in remote) {
        if (entry.left || entry.device == local) continue
        val sameCall = call != null && call == entry.call?.id
        val remoteJoin = entry.callJoin
        if (requireFleetwing || entry.fleetwing == 1) {
            if (!sameCall || join == null) continue
            // An older strict peer only understands a corresponding
            // requirement, never mere readiness. Wait for that commitment.
            val compatible = if (requireFleetwing) entry.fleetwing == 1 || entry.fleetwingReady == 1
                else fleetwingReady && entry.fleetwingReady == 1
            if (!compatible || entry.callProfile != CALL_PROFILE_2 || remoteJoin == null) {
                mismatch = true
                continue
            }
            signed[entry.device] = if (local < entry.device) "$join/$remoteJoin" else "$remoteJoin/$join"
        } else if (!node || sameCall) ordinary += entry.device
    }
    return MediaRoster(ordinary, signed, call, mismatch)
}
