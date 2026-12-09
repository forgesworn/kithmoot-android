package dev.forgesworn.kithmoot.protocol

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

const val CALL_STUDIO_MASTER = "room"

enum class CallStudioControl(
    val wireName: String,
    val range: IntRange,
    val default: Int = 0,
) {
    GAIN("gain", -24..12),
    GATE("gate", -71..-20, -71),
    LOW("low", -12..12),
    MID("mid", -12..12),
    HIGH("high", -12..12),
    COMPRESSOR("compressor", -48..0),
    MUTE("mute", 0..1),
    SCENE("scene", 0..2),
}

data class CallStudioMixScope(
    val call: String,
    val epoch: Long,
    val moderated: Boolean,
    val roleRevision: Long,
)

data class CallStudioMixChange(
    val scope: CallStudioMixScope,
    val source: String,
    val control: CallStudioControl,
    val value: Int,
)

private val sourceId = Regex("[a-f0-9]{64}:(mic|screen-audio)")
private val fields = setOf("op", "call", "epoch", "moderated", "roleRevision", "source", "control", "value")

fun decodeCallStudioMixChange(body: String): CallStudioMixChange? {
    val json = studioObject(body) ?: return null
    if (json.keys != fields || json.studioText("op") != "studio-mix") return null
    val call = json.studioText("call")?.takeIf(STUDIO_CALL_ID::matches) ?: return null
    val epoch = json.studioInteger("epoch") ?: return null
    val moderated = (json["moderated"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: return null
    val revision = json.studioInteger("roleRevision") ?: return null
    val source = json.studioText("source") ?: return null
    val control = CallStudioControl.entries.firstOrNull { it.wireName == json.studioText("control") } ?: return null
    val raw = (json["value"] as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toIntOrNull() ?: return null
    if (!validMixControl(source, control, raw)) return null
    return CallStudioMixChange(CallStudioMixScope(call, epoch, moderated, revision), source, control, raw)
}

fun encodeCallStudioMixChange(change: CallStudioMixChange): String {
    val (scope, source, control, value) = change
    require(STUDIO_CALL_ID.matches(scope.call) && scope.epoch in 0..STUDIO_MAX_SAFE_INTEGER && scope.roleRevision in 0..STUDIO_MAX_SAFE_INTEGER)
    require(validMixControl(source, control, value))
    return buildJsonObject {
        put("op", "studio-mix")
        put("call", scope.call)
        put("epoch", scope.epoch)
        put("moderated", scope.moderated)
        put("roleRevision", scope.roleRevision)
        put("source", source)
        put("control", control.wireName)
        put("value", value)
    }.toString()
}

private fun validMixControl(source: String, control: CallStudioControl, value: Int): Boolean =
    value in control.range && (source == CALL_STUDIO_MASTER || (control != CallStudioControl.SCENE && sourceId.matches(source)))

/** The same shared control permissions as the web call studio. The owner's
 * personal microphone and every listener's headphone gain have their own controls. */
fun CallStudioRolePolicy?.permitsMix(moderated: Boolean, participant: String, control: CallStudioControl): Boolean {
    if (!moderated) return true
    val policy = this ?: return false
    if (policy.owner == participant) return true
    return when (policy.roles[participant]) {
        CallStudioRole.ADMIN, CallStudioRole.HOST, CallStudioRole.CO_HOST -> true
        CallStudioRole.MODERATOR -> control == CallStudioControl.MUTE
        null -> false
    }
}
