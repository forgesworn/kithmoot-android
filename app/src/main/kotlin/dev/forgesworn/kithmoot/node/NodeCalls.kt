package dev.forgesworn.kithmoot.node

import dev.forgesworn.kithmoot.account.ParticipantSigner
import dev.forgesworn.kithmoot.crypto.Digests
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.hexToBytes
import dev.forgesworn.kithmoot.media.ForwardedRtpAnswer
import dev.forgesworn.kithmoot.protocol.NodeRoomRecord
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.put
import kotlin.random.Random

/** A member's side of a group call that the room's own node forwards. The
 * node checks each request against the room's grants. No other service is
 * ever tried. */
internal object NodeCallRoutes {
    const val IDENTITY = "/node/v1/call/identity"
    const val OFFER = "/node/v1/call/offer"
    const val SELECT = "/node/v1/call/select"
    val all = setOf(IDENTITY, OFFER, SELECT)
    /** Room for 32 people and a kept connection's retired sections. */
    const val OFFER_BYTES = 262_144
    const val ANSWER_BYTES = 131_072
}

/** The node is not ready for this yet. Asking again changes nothing, because
 * it either did not begin or remembers what it answered. */
private val AGAIN = setOf("call-opening", "call-busy", "call-connecting", "node-busy", "node-reconciling",
    "spry-budget", "spry-unavailable", "request-limit")
/** One attempt may not use up the time for the rest. */
private const val ATTEMPT_MS = 4_000L

/** The keeper has to admit this device again before it can take part. */
internal val Throwable.mustRejoinCall get() = this is NodeRequestException && code == "call-rejoin"
/** This audience is over: withdrawn, replaced, expired, or the node restarted. */
internal val Throwable.callEnded get() = this is NodeRequestException && code == "call-not-open"

private suspend fun repeated(withinMs: Long, monotonic: () -> Long, send: suspend () -> JsonObject): JsonObject {
    val until = monotonic() + withinMs
    var wait = 150.0
    while (true) {
        val failure = try {
            withTimeoutOrNull((until - monotonic()).coerceIn(1, ATTEMPT_MS)) { send() }?.let { return it }
            NodeRequestException()
        } catch (refused: NodeRequestException) { refused }
        // No word from the node itself, only from something in front of it, or
        // word that it is not ready yet.
        if (!(failure.code == null && failure.retryable || failure.code in AGAIN)) throw failure
        // Spread out members who were all told to ask again at once.
        val pause = (wait * (0.75 + Random.nextDouble() / 2)).toLong()
        if (monotonic() + pause >= until) throw failure
        delay(pause)
        wait = minOf(1000.0, wait * 1.7)
    }
}

/** The key that will sign this room's forwarded answers, vouched for by the
 * service key that the room's keeper already pinned. */
internal suspend fun nodeCallOperator(client: NodeClient, node: NodeRoomRecord, device: ParticipantSigner,
    withinMs: Long = 10_000, monotonic: () -> Long = { System.nanoTime() / 1_000_000 }): String {
    val body = repeated(withinMs, monotonic) { client.call(node, NodeCallRoutes.IDENTITY, buildJsonObject {}, device) }
    val operator = NodeEvidence.string(body, "operator")
    val relayDevice = NodeEvidence.string(body, "relayDevice")
    val signature = NodeEvidence.string(body, "sig")
    require(NodeEvidence.number(body, "v") == 1L && NodeEvidence.key.matches(operator) && NodeEvidence.key.matches(relayDevice)
        && setOf(operator, relayDevice, node.serviceKey, node.authority).size == 4 && Regex("^[0-9a-f]{128}$").matches(signature))
    val message = buildJsonArray { add("kithmoot-node-call-v1"); add(node.origin); add(node.room); add(operator); add(relayDevice) }
    require(Schnorr.verify(signature.hexToBytes(), Digests.sha256(message.toString().encodeToByteArray()), node.serviceKey.hexToBytes()))
    return operator
}

/** One device's place in one approved audience. */
internal class NodeCallMember(
    private val client: NodeClient, private val node: NodeRoomRecord, private val device: ParticipantSigner,
    private val digest: String, private val label: String,
    private val monotonic: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    init { require(NodeEvidence.key.matches(digest) && NodeEvidence.key.matches(label)) }

    private suspend fun send(path: String, withinMs: Long, fields: Map<String, kotlinx.serialization.json.JsonElement>): JsonObject {
        val body = JsonObject(mapOf("digest" to JsonPrimitive(digest), "label" to JsonPrimitive(label)) + fields)
        return repeated(withinMs, monotonic) { client.call(node, path, body, device) }
    }

    /** The first description or a relay restart. Repeats exactly this offer
     * until the node answers. The answer is not trusted here: the approval's
     * owner checks the forwarder's signature over both descriptions. */
    suspend fun offer(offer: String, withinMs: Long = 10_000): ForwardedRtpAnswer {
        val body = send(NodeCallRoutes.OFFER, withinMs, mapOf("offer" to JsonPrimitive(offer)))
        val answer = NodeEvidence.string(body, "answer")
        val proof = NodeEvidence.string(body, "proof")
        require(answer.isNotEmpty() && Regex("^[0-9a-f]{128}$").matches(proof))
        return ForwardedRtpAnswer(answer, proof)
    }

    suspend fun select(sequence: Long, ids: List<String>, withinMs: Long = 10_000) {
        val body = send(NodeCallRoutes.SELECT, withinMs, mapOf("sequence" to JsonPrimitive(sequence), "ids" to JsonArray(ids.map(::JsonPrimitive))))
        if (body["selected"] != JsonPrimitive(true)) throw NodeRequestException(409, "page-refused")
    }
    override fun toString() = "NodeCallMember(redacted)"
}
