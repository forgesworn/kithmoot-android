package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.protocol.CALL_STUDIO_MASTER
import dev.forgesworn.kithmoot.protocol.CallStudioControl
import dev.forgesworn.kithmoot.protocol.CallStudioMixChange
import dev.forgesworn.kithmoot.protocol.CallStudioMixScope
import dev.forgesworn.kithmoot.protocol.CallStudioRolePolicy
import dev.forgesworn.kithmoot.protocol.permitsMix
import kotlin.math.pow

data class RoomMix(
    val scope: CallStudioMixScope,
    val controls: Map<Pair<String, CallStudioControl>, Int>,
    val editable: Set<CallStudioControl>,
) {
    fun value(source: String, control: CallStudioControl): Int =
        controls[source to control] ?: control.default

    /** Gain into the existing WebRTC playout. Its track volume ceiling is 10. */
    internal fun playbackGain(source: String?, personalGain: Double): Double {
        val sourceMute = source != null && value(source, CallStudioControl.MUTE) == 1
        if (value(CALL_STUDIO_MASTER, CallStudioControl.MUTE) == 1 || sourceMute) return 0.0
        val sourceGain = source?.let { value(it, CallStudioControl.GAIN) } ?: 0
        val sharedGain = value(CALL_STUDIO_MASTER, CallStudioControl.GAIN) + sourceGain
        return (10.0.pow(sharedGain / 20.0) * personalGain).coerceAtMost(10.0)
    }
}

internal data class ReceivedMixEdit(
    val change: CallStudioMixChange,
    val participant: String,
    val sentAt: Long,
    val id: String,
)

internal val mixEditOrder = compareBy<ReceivedMixEdit>({ it.sentAt }, { it.id })

/** Derive the current mix from the same signed roles and ordered changes as
 * web. The ordinary mix survives a temporary switch into moderated mode. */
internal fun roomMix(
    scope: CallStudioMixScope,
    roles: CallStudioRolePolicy?,
    history: List<ReceivedMixEdit>,
    participant: String,
    ownsRoom: Boolean,
): RoomMix {
    val controls = mutableMapOf<Pair<String, CallStudioControl>, Int>()
    val currentRoles = roles?.takeIf { it.epoch == scope.epoch && it.revision == scope.roleRevision }
    for ((change, author) in history) {
        val received = change.scope
        if (received.call != scope.call || received.epoch != scope.epoch || received.moderated != scope.moderated ||
            (scope.moderated && received.roleRevision != scope.roleRevision) ||
            !currentRoles.permitsMix(scope.moderated, author, change.control)
        ) continue
        controls[change.source to change.control] = change.value
    }
    val editable = CallStudioControl.entries.filterTo(mutableSetOf()) {
        (ownsRoom && currentRoles == null) || currentRoles.permitsMix(scope.moderated, participant, it)
    }
    return RoomMix(scope, controls, editable)
}
