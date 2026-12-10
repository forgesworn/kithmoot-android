package dev.forgesworn.kithmoot.protocol

import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.Nip44
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.hexToBytes
import dev.forgesworn.kithmoot.crypto.toHex
import kotlinx.serialization.json.*

/** Private moderator requests and endorsements shared with the browser and desktop clients. */
object ModeratorEndorsements {
    private const val REQUEST_KIND = 20479
    private const val PROOF_KIND = 30382
    private const val PURPOSE = "kithmoot-moderator-endorsement-v1"
    private const val REQUEST = "kithmoot-endorse-request1:"
    private const val REPLY = "kithmoot-endorsement1:"
    private const val MAX_AGE = 900L
    const val MAX_ENVELOPE = 16_384
    private val key = Regex("[a-f0-9]{64}")
    private val image = Regex("0[23][a-f0-9]{64}")
    private val proofFields = setOf("keyImage", "c0", "responses", "ring", "message", "electionId")

    data class Call(val id: String, val epoch: Long, val revision: Long)
    data class Request(val event: NostrEvent, val call: Call, val candidate: String, val members: List<String>, val expires: Long)

    fun members(input: List<String>): List<String> {
        require(input.size in 2..16 && input.toSet().size == input.size &&
            input.all { key.matches(it) && Schnorr.liftsToPoint(it.hexToBytes()) }) {
            "Choose 2 to 16 distinct public endorsement keys."
        }
        return input.sorted()
    }

    fun start(node: NodeRoomRecord, call: Call, candidate: String, members: List<String>, authority: ByteArray, now: Long): Request {
        val content = buildJsonArray {
            add(PURPOSE)
            add(node.event.id)
            add(call.id)
            add(call.epoch)
            add(call.revision)
            add(candidate)
            add(Entropy.bytes(32).toHex())
            add(minOf(now + MAX_AGE, node.endsAt ?: Long.MAX_VALUE))
            add(buildJsonArray { members(members).forEach { add(it) } })
        }
        return read(node, Events.sign(authority, REQUEST_KIND, now, emptyList(), content.toString()), now)
    }

    fun read(node: NodeRoomRecord, event: NostrEvent, now: Long): Request {
        require(event.pubkey == node.authority && event.kind == REQUEST_KIND && event.tags.isEmpty() &&
            event.content.length <= 3000 && event.createdAt in 0..(now + 60) && Events.verify(event)) {
            "Invalid request from the room keeper."
        }
        val parts = Json.parseToJsonElement(event.content).jsonArray
        require(parts.size == 9 && parts[0] == JsonPrimitive(PURPOSE) && parts[1] == JsonPrimitive(node.event.id))
        val call = Call(text(parts[2]), number(parts[3]), number(parts[4]))
        val candidate = text(parts[5])
        val nonce = text(parts[6])
        val expires = number(parts[7])
        val members = members(parts[8].jsonArray.map(::text))
        require(call.id.length in 1..128 && key.matches(candidate) && key.matches(nonce) &&
            expires > event.createdAt && now < expires &&
            expires <= minOf(event.createdAt + MAX_AGE, node.endsAt ?: Long.MAX_VALUE) &&
            candidate !in members && event.id !in members) { "Use a current moderator request for this room." }
        return Request(event, call, candidate, members, expires)
    }

    fun sealRequest(request: Request, recipient: String): String {
        require(recipient in request.members) { "Choose an approved endorsement key." }
        return seal(REQUEST, request.event.toJson(), recipient)
    }

    fun review(node: NodeRoomRecord, envelope: String, endorsementKey: ByteArray, now: Long): Request {
        val request = read(node, NostrEvent.fromJson(open(REQUEST, envelope, endorsementKey)), now)
        require(Schnorr.publicKeyHex(endorsementKey) in request.members) { "This key is outside the requested endorsement group." }
        return request
    }

    fun endorse(node: NodeRoomRecord, request: Request, endorsementKey: ByteArray, now: Long): String {
        val checked = read(node, request.event, now)
        val index = checked.members.indexOf(Schnorr.publicKeyHex(endorsementKey))
        require(index >= 0) { "This key is outside the requested endorsement group." }
        val ballot = Ballot(checked)
        val proof = ballot.ring.sign(index, endorsementKey, ballot.message)
        val value = buildJsonObject {
            put("signature", buildJsonObject {
                put("keyImage", proof.keyImage)
                put("c0", proof.c0)
                put("responses", buildJsonArray { proof.responses.forEach { add(it) } })
                put("ring", buildJsonArray { checked.members.forEach { add(it) } })
                put("message", ballot.message)
                put("electionId", ballot.election)
            })
            put("keyImage", proof.keyImage)
            put("metrics", metrics())
        }
        return seal(REPLY, value, node.authority)
    }

    /** Return an anonymous key image only after authenticating and checking the entire proof. */
    fun verify(request: Request, envelope: String, authority: ByteArray): String {
        val ballot = Ballot(request)
        val value = open(REPLY, envelope, authority).jsonObject
        require(value.keys == setOf("keyImage", "metrics", "signature") && value["metrics"] == metrics())
        val keyImage = text(value["keyImage"])
        require(image.matches(keyImage))
        val proof = requireNotNull(value["signature"]).jsonObject
        require(proof.keys == proofFields || proof.keys == proofFields + "domain" && proof["domain"] == JsonPrimitive("lsag-v1"))
        require(proof["keyImage"] == JsonPrimitive(keyImage) && proof["message"] == JsonPrimitive(ballot.message) &&
            proof["electionId"] == JsonPrimitive(ballot.election) &&
            proof["ring"] == buildJsonArray { request.members.forEach { add(it) } })
        val responses = requireNotNull(proof["responses"]).jsonArray
        require(responses.size == request.members.size)
        ballot.ring.verify(keyImage, text(proof["c0"]), responses.map(::text), ballot.message)
        return keyImage
    }

    private class Ballot(request: Request) {
        private val subject = request.event.id
        val election = "veil:v2:$subject:$PROOF_KIND:p:$subject:$subject"
        val message = buildJsonObject {
            put("circleId", VeilRoomPoll.Circle.from(request.members).id)
            put("kind", PROOF_KIND)
            put("metrics", metrics())
            put("proofVersion", "v2")
            put("subject", subject)
            put("subjectTag", "p")
            put("subjectTagValue", subject)
        }.toString()
        val ring = VeilRingProof(request.members, election)
    }

    private fun metrics() = buildJsonObject { put("rank", 1) }

    private fun seal(prefix: String, value: JsonElement, recipient: String): String {
        val secret = VeilRingProof.newSecret()
        try {
            val shared = Nip44.conversationKey(secret, recipient.hexToBytes())
            try {
                return prefix + Schnorr.publicKeyHex(secret) + ":" + Nip44.encrypt(value.toString(), shared)
            } finally { shared.fill(0) }
        } finally { secret.fill(0) }
    }

    private fun open(prefix: String, envelope: String, keyBytes: ByteArray): JsonElement {
        val text = envelope.trim()
        require(text.length <= MAX_ENVELOPE && text.startsWith(prefix)) { "Use the complete sealed text." }
        val parts = text.removePrefix(prefix).split(':', limit = 3)
        require(parts.size == 2 && key.matches(parts[0]) && parts[1].isNotEmpty()) { "Use the complete sealed text." }
        val shared = Nip44.conversationKey(keyBytes, parts[0].hexToBytes())
        try { return Json.parseToJsonElement(Nip44.decrypt(parts[1], shared)) }
        finally { shared.fill(0) }
    }

    private fun text(value: JsonElement?): String = requireNotNull((value as? JsonPrimitive)?.takeIf { it.isString }?.content)
    private fun number(value: JsonElement): Long =
        requireNotNull((value as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull)
            .also { require(it in 0..9_007_199_254_740_991L) }
}
