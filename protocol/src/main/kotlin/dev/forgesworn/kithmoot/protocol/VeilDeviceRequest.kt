package dev.forgesworn.kithmoot.protocol

import dev.forgesworn.kithmoot.crypto.Digests
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.toHex
import kotlinx.serialization.json.*

private const val CHALLENGE_TYPE = "nostr-veil-admission-challenge"
private const val PRESENTATION_TYPE = "nostr-veil-admission-presentation"
private val HEX64 = Regex("[0-9a-f]{64}")
private val KEY_IMAGE = Regex("0[23][0-9a-f]{64}")

/** The public half of a Veil admission prepared by a room device. */
class VeilDeviceRequest private constructor(val wire: JsonObject, val expiresAt: Long) {
    override fun toString() = "VeilDeviceRequest(redacted)"

    /** Bind the enrolment signer's reply to the exact challenge and device presentation. */
    fun complete(input: String, now: Long): JsonObject {
        require(input.length <= MAX_PROOF_LENGTH && now < expiresAt)
        val reply = requireNotNull(Json.parseToJsonElement(input) as? JsonObject)
        require(reply.keys == setOf("challenge", "presentation", "proof"))
        require(reply["challenge"] == wire["challenge"] && reply["presentation"] == wire["presentation"])
        val proof = requireNotNull(reply["proof"] as? JsonObject)
        val responses = requireNotNull(proof["responses"] as? JsonArray)
        require(proof.keys == setOf("c0", "keyImage", "responses") && KEY_IMAGE.matches(text(proof, "keyImage"))
            && HEX64.matches(text(proof, "c0")) && responses.size in 2..64
            && responses.all { it is JsonPrimitive && it.isString && HEX64.matches(it.content) })
        return JsonObject(wire + ("proof" to proof))
    }

    companion object {
        const val MAX_PROOF_LENGTH = 16384

        fun prepare(challenge: JsonObject, room: String, roomEndsAt: Long, deviceKey: ByteArray, now: Long): VeilDeviceRequest {
            require(HEX64.matches(room))
            val applicant = Schnorr.publicKeyHex(deviceKey)
            val audience = "wok-room:$room"
            val issuedAt = number(challenge, "issuedAt")
            val expiresAt = number(challenge, "expiresAt")
            val nonce = text(challenge, "nonce")
            require(issuedAt <= now + 30 && expiresAt > now && expiresAt <= roomEndsAt && expiresAt - issuedAt in 1..120)
            require(HEX64.matches(nonce))
            val payload = buildJsonObject {
                put("applicantPubkey", applicant); put("audience", audience); put("expiresAt", expiresAt)
                put("issuedAt", issuedAt); put("nonce", nonce); put("type", CHALLENGE_TYPE); put("version", 1)
            }
            val id = digest(CHALLENGE_TYPE, payload).toHex()
            val exactChallenge = JsonObject(payload + ("id" to JsonPrimitive(id)))
            require(challenge == exactChallenge)

            // The validated Node issued this challenge at its own clock. This
            // timestamp lets the device sign within the challenge despite clock skew.
            val unsigned = buildJsonObject {
                put("applicantPubkey", applicant); put("audience", audience); put("challengeId", id)
                put("createdAt", issuedAt); put("type", PRESENTATION_TYPE); put("version", 1)
            }
            val signature = Schnorr.sign(digest(PRESENTATION_TYPE, unsigned), deviceKey).toHex()
            return VeilDeviceRequest(buildJsonObject {
                put("challenge", exactChallenge)
                put("presentation", JsonObject(unsigned + ("signature" to JsonPrimitive(signature))))
            }, expiresAt)
        }

        private fun text(obj: JsonObject, key: String) = requireNotNull((obj[key] as? JsonPrimitive)?.takeIf { it.isString }?.content)

        private fun number(obj: JsonObject, key: String) = requireNotNull((obj[key] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull)
            .also { require(it in 0..9_007_199_254_740_991L) }

        private fun digest(type: String, payload: JsonObject) =
            Digests.sha256(("$type:v1\n" + JsonObject(payload.toSortedMap()).toString()).encodeToByteArray())
    }
}
