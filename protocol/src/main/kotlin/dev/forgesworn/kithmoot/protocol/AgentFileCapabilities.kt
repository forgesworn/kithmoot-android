package dev.forgesworn.kithmoot.protocol

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Agent file-processing capabilities and pre-Send staged attachment guidance (G9).
 *
 * Pure and offline: determines support solely from declared agent capabilities
 * and local staged file metadata. Never fetches files or contacts third parties,
 * and keeps human recipients visible. Mirrors `src/agent-file-capabilities.ts`.
 */
const val MAX_AGENT_FILE_CAPABILITY_TYPES = 32
const val MAX_AGENT_FILE_CAPABILITY_TYPE_LENGTH = 96
const val AGENT_CAPABILITY_STALE_SECONDS = 3_600L

private val EXACT_OR_WILDCARD_MIME = Regex("^([a-z0-9][a-z0-9!#\$&^_.+-]{0,40})/(\\*|[a-z0-9][a-z0-9!#\$&^_.+-]{0,50})$")
private val EXACT_MIME = Regex("^([a-z0-9][a-z0-9!#\$&^_.+-]{0,40})/([a-z0-9][a-z0-9!#\$&^_.+-]{0,50})$")
private const val MAX_SAFE_INTEGER = 9_007_199_254_740_991L

data class AgentFileCapabilities(
    val accepts: List<String>,
    val maxBytes: Long? = null,
    val updatedAt: Long,
) {
    fun toJson(): JsonObject = buildJsonObject {
        put("accepts", buildJsonArray { accepts.forEach { add(JsonPrimitive(it)) } })
        maxBytes?.let { put("maxBytes", it) }
        put("updatedAt", updatedAt)
    }
}

data class StagedFileInfo(
    val name: String,
    val type: String? = null,
    val size: Long? = null,
)

data class RoomAgentCapabilitySubject(
    val participant: String,
    val name: String? = null,
    val present: Boolean,
    val targeted: Boolean = false,
    val capabilities: AgentFileCapabilities? = null,
)

enum class AgentFileSupport(val wire: String) {
    SUPPORTED("supported"),
    UNSUPPORTED("unsupported"),
    UNKNOWN("unknown"),
}

enum class AgentFileSupportReason(val wire: String) {
    MATCHES_TYPE("matches-type"),
    UNSUPPORTED_TYPE("unsupported-type"),
    EXCEEDS_SIZE("exceeds-size"),
    NO_DECLARED_TYPES("no-declared-types"),
    CAPABILITIES_MISSING("capabilities-missing"),
    CAPABILITIES_STALE("capabilities-stale"),
    AGENT_ABSENT("agent-absent"),
    UNKNOWN_FILE_TYPE("unknown-file-type"),
}

data class AgentFileVerdict(
    val agentParticipant: String,
    val agentName: String,
    val fileName: String,
    val fileType: String? = null,
    val support: AgentFileSupport,
    val reason: AgentFileSupportReason,
)

data class StagedAgentGuidance(
    val verdicts: List<AgentFileVerdict>,
    val hasWarning: Boolean,
    val hasHumanRecipients: Boolean,
    val lines: List<String>,
    val memberNotice: String? = null,
)

fun normaliseMimeType(raw: String?, allowWildcard: Boolean = false): String? {
    if (raw == null) return null
    val base = raw.substringBefore(';').trim().lowercase()
    if (base.isEmpty() || base.length > MAX_AGENT_FILE_CAPABILITY_TYPE_LENGTH) return null
    val pattern = if (allowWildcard) EXACT_OR_WILDCARD_MIME else EXACT_MIME
    return base.takeIf(pattern::matches)
}

private fun JsonElement?.strictPositiveSafeLong(): Long? {
    val prim = this as? JsonPrimitive ?: return null
    if (prim.isString) return null
    val num = prim.content.toDoubleOrNull() ?: return null
    if (!num.isFinite() || num <= 0.0 || num > MAX_SAFE_INTEGER.toDouble() || num % 1.0 != 0.0) return null
    return num.toLong()
}

fun sanitiseAgentFileCapabilities(raw: JsonElement?, maxUpdatedAt: Long? = null): AgentFileCapabilities? {
    val obj = raw as? JsonObject ?: return null
    val acceptsArr = obj["accepts"] as? JsonArray ?: return null
    val updatedAt = obj["updatedAt"].strictPositiveSafeLong() ?: return null
    if (maxUpdatedAt != null && updatedAt > maxUpdatedAt) return null

    val accepts = mutableListOf<String>()
    val seen = LinkedHashSet<String>()
    for (item in acceptsArr) {
        val str = (item as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
        val clean = normaliseMimeType(str, allowWildcard = true) ?: continue
        if (seen.add(clean)) {
            accepts += clean
            if (accepts.size >= MAX_AGENT_FILE_CAPABILITY_TYPES) break
        }
    }

    val maxBytes = if ("maxBytes" in obj) {
        obj["maxBytes"].strictPositiveSafeLong() ?: return null
    } else null

    return AgentFileCapabilities(accepts = accepts, maxBytes = maxBytes, updatedAt = updatedAt)
}

fun mimeMatchesCapability(fileMime: String, declared: Collection<String>): Boolean {
    val clean = normaliseMimeType(fileMime, allowWildcard = false) ?: return false
    val wildcard = "${clean.substringBefore('/')}/*"
    return declared.any { it == clean || it == wildcard }
}

fun assessFileForAgent(
    file: StagedFileInfo,
    agent: RoomAgentCapabilitySubject,
    nowSeconds: Long,
    staleAfterSeconds: Long = AGENT_CAPABILITY_STALE_SECONDS,
): AgentFileVerdict {
    val agentName = agent.name?.trim()?.takeIf { it.isNotEmpty() } ?: agent.participant.take(8)
    val fileType = normaliseMimeType(file.type, allowWildcard = false)
    val fileName = file.name.ifEmpty { "File" }
    fun verdict(support: AgentFileSupport, reason: AgentFileSupportReason) = AgentFileVerdict(
        agentParticipant = agent.participant,
        agentName = agentName,
        fileName = fileName,
        fileType = fileType,
        support = support,
        reason = reason,
    )

    if (!agent.present) return verdict(AgentFileSupport.UNKNOWN, AgentFileSupportReason.AGENT_ABSENT)
    val caps = agent.capabilities ?: return verdict(AgentFileSupport.UNKNOWN, AgentFileSupportReason.CAPABILITIES_MISSING)
    if (nowSeconds - caps.updatedAt > staleAfterSeconds || caps.updatedAt > nowSeconds + 300L) {
        return verdict(AgentFileSupport.UNKNOWN, AgentFileSupportReason.CAPABILITIES_STALE)
    }
    if (caps.accepts.isEmpty()) return verdict(AgentFileSupport.UNSUPPORTED, AgentFileSupportReason.NO_DECLARED_TYPES)
    if (fileType == null) return verdict(AgentFileSupport.UNKNOWN, AgentFileSupportReason.UNKNOWN_FILE_TYPE)
    if (!mimeMatchesCapability(fileType, caps.accepts)) {
        return verdict(AgentFileSupport.UNSUPPORTED, AgentFileSupportReason.UNSUPPORTED_TYPE)
    }
    if (caps.maxBytes != null && file.size != null && file.size > caps.maxBytes) {
        return verdict(AgentFileSupport.UNSUPPORTED, AgentFileSupportReason.EXCEEDS_SIZE)
    }
    return verdict(AgentFileSupport.SUPPORTED, AgentFileSupportReason.MATCHES_TYPE)
}

fun assessStagedFilesForAgents(
    files: List<StagedFileInfo>,
    agents: List<RoomAgentCapabilitySubject>,
    nowSeconds: Long,
    humanRecipientCount: Int = 0,
    staleAfterSeconds: Long = AGENT_CAPABILITY_STALE_SECONDS,
): StagedAgentGuidance {
    val hasHumanRecipients = humanRecipientCount > 0
    if (files.isEmpty() || agents.isEmpty()) {
        return StagedAgentGuidance(emptyList(), hasWarning = false, hasHumanRecipients = hasHumanRecipients, lines = emptyList())
    }
    val targeted = agents.filter { it.targeted }
    val relevant = targeted.ifEmpty { agents }
    val verdicts = buildList {
        for (agent in relevant) {
            for (file in files) {
                add(assessFileForAgent(file, agent, nowSeconds, staleAfterSeconds))
            }
        }
    }

    val lines = mutableListOf<String>()
    var hasWarning = false
    for (agent in relevant) {
        val mine = verdicts.filter { it.agentParticipant == agent.participant }
        val label = agent.name?.trim()?.takeIf { it.isNotEmpty() } ?: agent.participant.take(8)
        val supported = mine.filter { it.support == AgentFileSupport.SUPPORTED }
        val unsupported = mine.filter { it.support == AgentFileSupport.UNSUPPORTED }
        val unknown = mine.filter { it.support == AgentFileSupport.UNKNOWN }
        if (unsupported.isNotEmpty() || unknown.isNotEmpty()) hasWarning = true

        if (supported.size == mine.size) {
            lines += if (mine.size == 1) "$label reports support for ${mine[0].fileName}."
            else "$label reports support for all ${mine.size} staged files."
            continue
        }
        val parts = mutableListOf<String>()
        if (supported.isNotEmpty()) parts += "supports ${supported.joinToString(", ") { it.fileName }}"
        if (unsupported.isNotEmpty()) {
            val sizeOnly = unsupported.all { it.reason == AgentFileSupportReason.EXCEEDS_SIZE }
            parts += if (sizeOnly) "cannot process ${unsupported.joinToString(", ") { it.fileName }} (over its size limit)"
            else "does not report support for ${unsupported.joinToString(", ") { it.fileName }}"
        }
        if (unknown.isNotEmpty()) {
            val stale = unknown.all { it.reason == AgentFileSupportReason.CAPABILITIES_STALE }
            val absent = unknown.all { it.reason == AgentFileSupportReason.AGENT_ABSENT }
            parts += when {
                stale -> "file support is unknown (stale capabilities) for ${unknown.joinToString(", ") { it.fileName }}"
                absent -> "file support is unknown (currently offline) for ${unknown.joinToString(", ") { it.fileName }}"
                else -> "file support is unknown for ${unknown.joinToString(", ") { it.fileName }}"
            }
        }
        lines += "$label: ${parts.joinToString("; ")}."
    }

    val memberNotice = if (hasWarning) {
        if (hasHumanRecipients) {
            "An agent that cannot process a file may still receive it as a room member. People in this room can still receive every file."
        } else {
            "An agent that cannot process a file may still receive it as a room member."
        }
    } else null

    return StagedAgentGuidance(verdicts, hasWarning, hasHumanRecipients, lines, memberNotice)
}
