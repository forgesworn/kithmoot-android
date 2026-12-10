package dev.forgesworn.kithmoot.node

import dev.forgesworn.kithmoot.protocol.NodeRoomRecord
import kotlinx.serialization.json.*

/** Private enrolment configuration, stored only in keeper custody. */
internal class NodeVeilPolicy private constructor(val startsAt: Long, val members: List<String>) {
    fun toJson() = buildJsonObject {
        put("startsAt", startsAt)
        put("members", JsonArray(members.map(::JsonPrimitive)))
    }

    fun roster(node: NodeRoomRecord): JsonObject = buildJsonObject {
        put("audience", "wok-room:" + node.room)
        put("endsAt", requireNotNull(node.endsAt))
        toJson().forEach { (key, value) -> put(key, value) }
    }

    override fun toString() = "NodeVeilPolicy(redacted)"

    companion object {
        val memberCount = 2..64

        fun create(startsAt: Long, endsAt: Long?, members: List<String>): NodeVeilPolicy {
            require(endsAt != null && startsAt in 0 until endsAt) { "Choose a lifetime for the Veil room." }
            require(members.size in memberCount && members.all(NodeEvidence.key::matches) && members.toSet().size == members.size) {
                "Choose a group with 2 to 64 distinct public enrolment keys."
            }
            return NodeVeilPolicy(startsAt, members.sorted())
        }

        fun read(value: JsonObject, endsAt: Long?): NodeVeilPolicy {
            require(value.keys == setOf("startsAt", "members"))
            val members = value["members"] as? JsonArray ?: error("Missing Veil members")
            require(members.size in memberCount)
            return create(NodeEvidence.number(value, "startsAt"), endsAt, members.map {
                val member = it as? JsonPrimitive
                require(member != null && member.isString)
                member.content
            })
        }
    }
}
