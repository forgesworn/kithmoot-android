package dev.forgesworn.kithmoot.protocol

import dev.forgesworn.kithmoot.crypto.Digests
import dev.forgesworn.kithmoot.crypto.hexToBytes
import dev.forgesworn.kithmoot.crypto.toHex
import fr.acinq.secp256k1.Secp256k1
import kotlinx.serialization.json.*
import java.math.BigInteger
import java.nio.ByteBuffer

/** The KithMoot Node advisory tally is a Veil v2 event assertion with binary ballots. */
object VeilPollTally {
    const val KIND = 30383
    private val templateFields = setOf("kind", "created_at", "tags", "content")
    private val proofFields = setOf("c0", "electionId", "message", "responses")
    private val scalarHex = Regex("[0-9a-f]{64}")
    private val imageHex = Regex("0[23][0-9a-f]{64}")

    data class Result(val yes: Int, val no: Int, val eligible: Int)
    data class Draft(val createdAt: Long, val tags: List<List<String>>, val result: Result)

    /** Verify the proof before a keeper signs the Node's draft. */
    fun verifyDraft(wire: JsonObject, motion: VeilRoomPoll.Motion, now: Long): Draft {
        val verified = VeilRoomPoll.readMotion(motion.event.toJson(), motion.event.pubkey, motion.circle, motion.event.id)
        val members = verified.circle.members
        val subject = verified.event.id
        require(wire.keys == templateFields && wire["kind"] == JsonPrimitive(KIND) && wire["content"] == JsonPrimitive(""))
        val at = requireNotNull((wire["created_at"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull)
        require(at in verified.closesAt..now && at <= 9_007_199_254_740_991L)
        val rows = requireNotNull(wire["tags"] as? JsonArray)
        require(rows.size in (7 + verified.quorum)..(7 + members.size))
        val tags = rows.map { requireNotNull(it as? JsonArray).map(::text) }
        val ballotCount = rows.size - 7
        val proof = tags.drop(7)
        require(tags.take(2) == listOf(listOf("d", subject), listOf("e", subject)))
        require(tags[3] == listOf("veil-ring") + members)
        require(tags.subList(4, 7) == listOf(listOf("veil-threshold", ballotCount.toString(), members.size.toString()),
            listOf("veil-agg", "sum"), listOf("veil-version", "2")))
        val election = "veil:v2:${verified.circle.id}:$KIND:e:$subject:$subject"
        val noMessage = ballotMessage(verified.circle.id, subject, 0)
        val yesMessage = ballotMessage(verified.circle.id, subject, 1)
        val ring = RingProof(members, election)
        val images = mutableSetOf<String>()
        var yes = 0
        for (tag in proof) {
            require(tag.size == 3 && tag[0] == "veil-sig" && tag[1].length <= 2048 && imageHex.matches(tag[2]) && images.add(tag[2]))
            val signature = Json.parseToJsonElement(tag[1]).jsonObject
            require(signature.keys == proofFields || signature.keys == proofFields + "domain" && signature["domain"] == JsonPrimitive("lsag-v1"))
            require(signature["electionId"] == JsonPrimitive(election))
            val message = text(signature["message"])
            require(message == noMessage || message == yesMessage)
            val responses = requireNotNull(signature["responses"] as? JsonArray)
            require(responses.size == members.size)
            ring.verify(tag[2], text(signature["c0"]), responses.map(::text), message)
            if (message == yesMessage) yes++
        }
        require(tags[2] == listOf("rank", yes.toString()))
        return Draft(at, tags, Result(yes, ballotCount - yes, members.size))
    }

    fun verifyPublished(wire: JsonObject, motion: VeilRoomPoll.Motion, now: Long): Result {
        require(wire.keys == templateFields + setOf("pubkey", "id", "sig"))
        require(text(wire["pubkey"]) == motion.event.pubkey && scalarHex.matches(text(wire["id"]))
            && Regex("[0-9a-f]{128}").matches(text(wire["sig"])))
        val draft = verifyDraft(JsonObject(wire.filterKeys { it in templateFields }), motion, now)
        require(Events.verify(NostrEvent.fromJson(wire)))
        return draft.result
    }

    private fun text(value: JsonElement?): String = requireNotNull((value as? JsonPrimitive)?.takeIf { it.isString }?.content)

    private fun ballotMessage(circle: String, subject: String, rank: Int) = buildJsonObject {
        put("circleId", circle)
        put("kind", KIND)
        put("metrics", buildJsonObject { put("rank", rank) })
        put("proofVersion", "v2")
        put("subject", subject)
        put("subjectTag", "e")
        put("subjectTagValue", subject)
    }.toString()

    /** Public LSAG verification operations from ring-sig v3, using libsecp256k1 for the curve. */
    private class RingProof(members: List<String>, election: String) {
        private val secp = Secp256k1.get()
        private val order = BigInteger("fffffffffffffffffffffffffffffffebaaedce6af48a03bbfd25e8cd0364141", 16)
        private val ringBytes = members.joinToString("").hexToBytes()
        private val compressed = members.map { ("02" + it).hexToBytes() }
        private val points = compressed.map(secp::pubkeyParse)
        private val electionPoints = compressed.map { hashPoint(it + election.encodeToByteArray()) }

        fun verify(image: String, c0: String, responses: List<String>, message: String) {
            val keyImage = secp.pubkeyParse(image.hexToBytes())
            val initial = scalar(c0)
            var challenge = initial
            val messageBytes = message.encodeToByteArray()
            for (index in points.indices) {
                val response = scalar(responses[index])
                val left = combine(if (response == BigInteger.ZERO) null else secp.pubkeyCreate(bytes(response)), multiply(points[index], challenge))
                val right = combine(multiply(electionPoints[index], response), multiply(keyImage, challenge))
                challenge = BigInteger(1, Digests.sha256(frame("lsag-v1".encodeToByteArray(), messageBytes, ringBytes, left, right))).mod(order)
            }
            require(challenge == initial)
        }

        private fun scalar(hex: String): BigInteger {
            require(scalarHex.matches(hex))
            return BigInteger(hex, 16).also { require(it < order) }
        }

        private fun bytes(value: BigInteger) = value.toString(16).padStart(64, '0').hexToBytes()

        private fun multiply(point: ByteArray, scalar: BigInteger): ByteArray? =
            if (scalar == BigInteger.ZERO) null else secp.pubKeyTweakMul(point, bytes(scalar))

        private fun combine(first: ByteArray?, second: ByteArray?): ByteArray {
            val points = listOfNotNull(first, second)
            require(points.isNotEmpty())
            return secp.pubKeyCompress(if (points.size == 1) points.single() else secp.pubKeyCombine(points.toTypedArray()))
        }

        private fun hashPoint(input: ByteArray): ByteArray {
            val prefix = "secp256k1-hash-to-point-v1".encodeToByteArray() + input
            for (counter in 0..255) {
                val point = byteArrayOf(2) + Digests.sha256(prefix + counter.toByte())
                try { return secp.pubkeyParse(point) } catch (_: Exception) { /* Try the next compressed point. */ }
            }
            throw IllegalArgumentException("Invalid Veil ballot proof point")
        }

        private fun frame(vararg fields: ByteArray): ByteArray = ByteBuffer.allocate(fields.sumOf { 4 + it.size }).apply {
            for (field in fields) { putInt(field.size); put(field) }
        }.array()
    }
}
