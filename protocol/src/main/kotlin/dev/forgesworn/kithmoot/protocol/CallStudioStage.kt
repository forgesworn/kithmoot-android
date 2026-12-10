package dev.forgesworn.kithmoot.protocol

import dev.forgesworn.kithmoot.crypto.Digests
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.hexToBytes
import dev.forgesworn.kithmoot.crypto.toHex
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

const val CALL_STUDIO_CHANNEL = "call-studio"

private const val ROLE_LABEL = "kithmoot/v1/call-studio-roles"
internal const val STUDIO_MAX_SAFE_INTEGER = 9_007_199_254_740_991L
private val ROOM_ROLE_SCOPE = "0".repeat(32)
internal val STUDIO_CALL_ID = Regex("[a-f0-9]{32}")
private val PUBLIC_KEY = Regex("[a-f0-9]{64}")
private val SIGNATURE = Regex("[a-f0-9]{128}")

enum class CallStudioRole(val wireName: String) {
    ADMIN("admin"),
    MODERATOR("moderator"),
    HOST("host"),
    CO_HOST("co-host");

    val canManageStage: Boolean get() = this == ADMIN || this == MODERATOR
}

data class CallStudioRolePolicy(
    val epoch: Long,
    val owner: String,
    val revision: Long,
    val roles: Map<String, CallStudioRole>,
    val signature: String,
)

data class CallStudioStageRequest(
    val call: String,
    val epoch: Long,
    val meetingVersion: Long,
    val participant: String,
    val speaking: Boolean,
)

fun decodeCallStudioRolePolicy(body: String): CallStudioRolePolicy? {
    val fields = studioObject(body) ?: return null
    if (fields.keys != setOf("op", "call", "epoch", "owner", "revision", "roles", "sig")) return null
    if (fields.studioText("op") != "studio-roles" || fields.studioText("call") != ROOM_ROLE_SCOPE) return null
    val epoch = fields.studioInteger("epoch") ?: return null
    val owner = fields.studioText("owner")?.takeIf(PUBLIC_KEY::matches) ?: return null
    val revision = fields.studioInteger("revision") ?: return null
    val signature = fields.studioText("sig")?.takeIf(SIGNATURE::matches) ?: return null
    val entries = (fields["roles"] as? JsonArray)?.takeIf { it.size <= 20 } ?: return null
    val roles = linkedMapOf<String, CallStudioRole>()
    var previous = ""
    for (value in entries) {
        val pair = (value as? JsonArray)?.takeIf { it.size == 2 } ?: return null
        val participant = (pair[0] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        if (!PUBLIC_KEY.matches(participant) || participant <= previous || participant == owner) return null
        val name = (pair[1] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        roles[participant] = CallStudioRole.entries.firstOrNull { it.wireName == name } ?: return null
        previous = participant
    }
    return CallStudioRolePolicy(epoch, owner, revision, roles, signature)
}

/** The pinned room authority signs the canonical room-wide roster. */
fun verifyCallStudioRolePolicy(roomId: String, policy: CallStudioRolePolicy, authority: String): Boolean {
    if (!PUBLIC_KEY.matches(roomId) || !PUBLIC_KEY.matches(authority)) return false
    return runCatching {
        Schnorr.verify(policy.signature.hexToBytes(), studioRoleDigest(roomId, policy), authority.hexToBytes())
    }.getOrDefault(false)
}

fun signInitialCallStudioRolePolicy(roomId: String, epoch: Long, owner: String, revision: Long, authorityKey: ByteArray): CallStudioRolePolicy =
    signCallStudioRolePolicy(roomId, epoch, owner, revision, emptyMap(), authorityKey)

fun signCallStudioRolePolicy(
    roomId: String, epoch: Long, owner: String, revision: Long, roles: Map<String, CallStudioRole>, authorityKey: ByteArray,
): CallStudioRolePolicy {
    require(PUBLIC_KEY.matches(roomId) && PUBLIC_KEY.matches(owner))
    require(epoch in 0..STUDIO_MAX_SAFE_INTEGER && revision in 0..STUDIO_MAX_SAFE_INTEGER)
    require(roles.size <= 20 && roles.keys.all { it != owner && PUBLIC_KEY.matches(it) })
    val unsigned = CallStudioRolePolicy(epoch, owner, revision, roles.toMap(), "")
    return unsigned.copy(signature = Schnorr.sign(studioRoleDigest(roomId, unsigned), authorityKey).toHex())
}

fun encodeCallStudioRolePolicy(policy: CallStudioRolePolicy): String = buildJsonObject {
    put("op", "studio-roles")
    put("call", ROOM_ROLE_SCOPE)
    put("epoch", policy.epoch)
    put("owner", policy.owner)
    put("revision", policy.revision)
    put("roles", studioRoleEntries(policy))
    put("sig", policy.signature)
}.toString()

private fun studioRoleEntries(policy: CallStudioRolePolicy) = JsonArray(
    policy.roles.entries.sortedBy { it.key }.map { (participant, role) ->
        JsonArray(listOf(JsonPrimitive(participant), JsonPrimitive(role.wireName)))
    },
)

private fun studioRoleDigest(roomId: String, policy: CallStudioRolePolicy): ByteArray {
    val canonical = JsonArray(listOf(
        JsonPrimitive(ROLE_LABEL), JsonPrimitive(roomId), JsonPrimitive(ROOM_ROLE_SCOPE),
        JsonPrimitive(policy.epoch), JsonPrimitive(policy.owner), JsonPrimitive(policy.revision), studioRoleEntries(policy),
    ))
    return Digests.sha256(canonical.toString().toByteArray(Charsets.UTF_8))
}

fun decodeCallStudioStageRequest(body: String): CallStudioStageRequest? {
    val fields = studioObject(body) ?: return null
    if (fields.keys != setOf("op", "call", "epoch", "meetingVersion", "participant", "speaking")) return null
    if (fields.studioText("op") != "studio-stage") return null
    val call = fields.studioText("call")?.takeIf(STUDIO_CALL_ID::matches) ?: return null
    val epoch = fields.studioInteger("epoch") ?: return null
    val meetingVersion = fields.studioInteger("meetingVersion") ?: return null
    val participant = fields.studioText("participant")?.takeIf(PUBLIC_KEY::matches) ?: return null
    val speaking = (fields["speaking"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: return null
    return CallStudioStageRequest(call, epoch, meetingVersion, participant, speaking)
}

fun encodeCallStudioStageRequest(request: CallStudioStageRequest): String {
    require(STUDIO_CALL_ID.matches(request.call) && PUBLIC_KEY.matches(request.participant))
    require(request.epoch in 0..STUDIO_MAX_SAFE_INTEGER && request.meetingVersion in 0..STUDIO_MAX_SAFE_INTEGER)
    return buildJsonObject {
        put("op", "studio-stage")
        put("call", request.call)
        put("epoch", request.epoch)
        put("meetingVersion", request.meetingVersion)
        put("participant", request.participant)
        put("speaking", request.speaking)
    }.toString()
}

internal fun studioObject(body: String): JsonObject? {
    if (body.length > 4096) return null
    return runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull()
}

internal fun JsonObject.studioText(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun JsonObject.studioInteger(key: String): Long? =
    (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it in 0..STUDIO_MAX_SAFE_INTEGER }
