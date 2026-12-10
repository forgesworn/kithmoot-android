package dev.forgesworn.kithmoot.protocol

import dev.forgesworn.kithmoot.crypto.Digests
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.hexToBytes
import dev.forgesworn.kithmoot.crypto.toHex
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/** The unscoped Veil advisory-motion format used by KithMoot Node. */
object VeilRoomPoll {
    const val MAX_VOTERS = 16
    const val MAX_QUESTION = 280
    const val MAX_SECONDS = 1800
    private const val MAX_TIMESTAMP = 9_007_199_254_740_991L
    private const val MOTION_KIND = 30078
    private const val ROUND_PREFIX = "nostr-veil:advisory-motion:"
    private val round = Regex("[0-9a-z][0-9a-z._-]{0,63}")
    private val hex = Regex("[0-9a-f]{64}")
    private val signature = Regex("[0-9a-f]{128}")
    private val eventFields = setOf("kind", "created_at", "tags", "content", "pubkey", "id", "sig")
    private val motionFields = setOf("d", "circle", "quorum", "endsAt")

    class Circle private constructor(members: List<String>) {
        val members: List<String> = java.util.Collections.unmodifiableList(members)
        val id: String = Digests.sha256(members.joinToString(":").encodeToByteArray()).toHex()

        companion object {
            fun from(members: List<String>): Circle {
                require(members.size in 2..MAX_VOTERS && members.distinct().size == members.size && members.all {
                    hex.matches(it) && Schnorr.liftsToPoint(it.hexToBytes())
                })
                return Circle(members.sorted())
            }
        }
    }

    data class Motion(val event: NostrEvent, val circle: Circle, val closesAt: Long, val quorum: Int)

    fun signMotion(
        authorityKey: ByteArray, circle: Circle, roundId: String, question: String,
        opensAt: Long, closesAt: Long, quorum: Int,
    ): Motion {
        validateMotion(circle, roundId, question, opensAt, closesAt, quorum)
        val event = Events.sign(authorityKey, MOTION_KIND, opensAt, listOf(
            listOf("d", ROUND_PREFIX + roundId), listOf("circle", circle.id),
            listOf("quorum", quorum.toString()), listOf("endsAt", closesAt.toString()),
        ), question)
        return Motion(event, circle, closesAt, quorum)
    }

    fun readMotion(wire: JsonObject, authority: String, circle: Circle, pollId: String): Motion {
        require(wire.keys == eventFields && hex.matches(authority) && hex.matches(pollId))
        require(text(wire["pubkey"]) == authority && text(wire["id"]) == pollId && signature.matches(text(wire["sig"])))
        require((wire["kind"] as? JsonPrimitive)?.let { !it.isString && it.longOrNull == MOTION_KIND.toLong() } == true)
        require((wire["created_at"] as? JsonPrimitive)?.let { !it.isString && it.longOrNull != null } == true)
        val question = text(wire["content"])
        val tags = requireNotNull(wire["tags"] as? JsonArray)
        require(tags.size == motionFields.size)
        val values = tags.associate {
            val tag = requireNotNull(it as? JsonArray)
            require(tag.size == 2)
            text(tag[0]) to text(tag[1])
        }
        require(values.keys == motionFields && values["circle"] == circle.id)
        val roundTag = values.getValue("d")
        require(roundTag.startsWith(ROUND_PREFIX))
        val closingText = values.getValue("endsAt")
        val quorumText = values.getValue("quorum")
        val closesAt = requireNotNull(closingText.toLongOrNull())
        val quorum = requireNotNull(quorumText.toIntOrNull())
        require(closesAt.toString() == closingText && quorum.toString() == quorumText)
        val event = NostrEvent.fromJson(wire)
        validateMotion(circle, roundTag.removePrefix(ROUND_PREFIX), question, event.createdAt, closesAt, quorum)
        require(Events.verify(event))
        return Motion(event, circle, closesAt, quorum)
    }

    private fun text(value: JsonElement?): String =
        requireNotNull((value as? JsonPrimitive)?.takeIf { it.isString }?.content)

    private fun validateMotion(
        circle: Circle, roundId: String, question: String, opensAt: Long, closesAt: Long, quorum: Int,
    ) {
        require(round.matches(roundId) && question.length in 1..MAX_QUESTION && question == question.trim())
        require(opensAt in 0..MAX_TIMESTAMP && closesAt in 0..MAX_TIMESTAMP && closesAt - opensAt in 1..MAX_SECONDS)
        require(quorum in 1..circle.members.size)
    }
}
