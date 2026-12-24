package dev.forgesworn.kithmoot.node

import dev.forgesworn.kithmoot.account.ParticipantSigner
import dev.forgesworn.kithmoot.crypto.Digests
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.hexToBytes
import dev.forgesworn.kithmoot.media.ForwardedRtpAnswer
import dev.forgesworn.kithmoot.protocol.NodeRoomRecord
import dev.forgesworn.kithmoot.protocol.RtpRoutes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlin.random.Random

/** The room's side of a group call that its own node forwards. The keeper
 * opens, renews and withdraws each approved audience. A member exchanges one
 * description, then chooses pages. The node checks each request against the
 * room's grants. No other service is ever tried. */
internal object NodeCallRoutes {
    const val IDENTITY = "/node/v1/call/identity"
    const val OFFER = "/node/v1/call/offer"
    const val SELECT = "/node/v1/call/select"
    const val MEMBERS = "/node/v1/call/members"
    const val OPEN = "/node/v1/call/open"
    const val RENEW = "/node/v1/call/renew"
    const val WITHDRAW = "/node/v1/call/withdraw"
    val all = setOf(IDENTITY, OFFER, SELECT, MEMBERS, OPEN, RENEW, WITHDRAW)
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

/** The key that will sign this room's forwarded answers and the device its
 * forwarder uses at the relay, vouched for by the service key that the room's
 * keeper already pinned. */
internal class NodeCallIdentity(val operator: String, val relayDevice: String)
internal suspend fun nodeCallIdentity(client: NodeClient, node: NodeRoomRecord, device: ParticipantSigner,
    withinMs: Long = 10_000, monotonic: () -> Long = { System.nanoTime() / 1_000_000 }): NodeCallIdentity {
    val body = repeated(withinMs, monotonic) { client.call(node, NodeCallRoutes.IDENTITY, buildJsonObject {}, device) }
    val operator = NodeEvidence.string(body, "operator")
    val relayDevice = NodeEvidence.string(body, "relayDevice")
    val signature = NodeEvidence.string(body, "sig")
    require(NodeEvidence.number(body, "v") == 1L && NodeEvidence.key.matches(operator) && NodeEvidence.key.matches(relayDevice)
        && setOf(operator, relayDevice, node.serviceKey, node.authority).size == 4 && Regex("^[0-9a-f]{128}$").matches(signature))
    val message = buildJsonArray { add("kithmoot-node-call-v1"); add(node.origin); add(node.room); add(operator); add(relayDevice) }
    require(Schnorr.verify(signature.hexToBytes(), Digests.sha256(message.toString().encodeToByteArray()), node.serviceKey.hexToBytes()))
    return NodeCallIdentity(operator, relayDevice)
}

/** What the keeper of a call may tell the room's node. */
internal interface ForwardedCallNode {
    /** Everybody the node would let into a call, and when that ends. */
    suspend fun members(): Map<String, Long>
    /** Before any member hears of the approval, so that nobody asks early. */
    suspend fun open(routes: RtpRoutes)
    /** Before any member receives the later permit. */
    suspend fun renew(digest: String, expires: Long)
    suspend fun withdraw(digest: String)
}

/** Keeper's instructions, one at a time and in order, signed with the room's
 * key. The node refuses any with a number no higher than the last, so
 * [sequence] must keep rising when this device restarts. */
internal class NodeCallKeeper(
    private val client: NodeClient, private val node: NodeRoomRecord, private val authority: ParticipantSigner,
    private val sequence: () -> Long, private val monotonic: () -> Long = { System.nanoTime() / 1_000_000 },
) : ForwardedCallNode {
    private val turn = Mutex()
    init { require(authority.pubkey == node.authority) }

    private suspend fun instruct(path: String, value: Map<String, JsonElement>, done: String) = turn.withLock {
        // One number for one instruction, however often it has to be sent.
        val numbered = JsonObject(value + ("sequence" to JsonPrimitive(sequence())))
        val yes = JsonPrimitive(true)
        var unanswered = false
        val answer = repeated(WITHIN_MS, monotonic) {
            try { client.call(node, path, numbered, authority) }
            catch (late: CancellationException) { unanswered = true; throw late }
            catch (refused: NodeRequestException) {
                // The node took it, and only its reply was lost.
                if (unanswered && refused.code in TAKEN) JsonObject(mapOf(done to yes))
                else { if (refused.code == null && refused.retryable) unanswered = true; throw refused }
            }
        }
        if (answer[done] != yes) throw NodeRequestException(-1)
    }

    override suspend fun members(): Map<String, Long> {
        val rows = repeated(WITHIN_MS, monotonic) { client.call(node, NodeCallRoutes.MEMBERS, buildJsonObject {}, authority) }.getValue("members").jsonArray
        require(rows.size <= 4096)
        return rows.associate { row -> row.jsonObject.let {
            NodeEvidence.string(it, "device").also { device -> require(NodeEvidence.key.matches(device)) } to NodeEvidence.number(it, "expires")
        } }
    }
    override suspend fun open(routes: RtpRoutes) = instruct(NodeCallRoutes.OPEN, mapOf("digest" to JsonPrimitive(routes.digest),
        "expires" to JsonPrimitive(routes.expires), "devices" to JsonArray(routes.devices.map(::JsonPrimitive)), "sources" to routes.sources), "opened")
    override suspend fun renew(digest: String, expires: Long) =
        instruct(NodeCallRoutes.RENEW, mapOf("digest" to JsonPrimitive(digest), "expires" to JsonPrimitive(expires)), "renewed")
    override suspend fun withdraw(digest: String) = instruct(NodeCallRoutes.WITHDRAW, mapOf("digest" to JsonPrimitive(digest)), "withdrawn")
    override fun toString() = "NodeCallKeeper(redacted)"

    private companion object {
        const val WITHIN_MS = 10_000L
        val TAKEN = setOf("stale-call-instruction", "call-already-open")
    }
}

/** One device's place in one approved audience. */
internal class NodeCallMember(
    private val client: NodeClient, private val node: NodeRoomRecord, private val device: ParticipantSigner,
    private val digest: String, private val label: String,
    private val monotonic: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    init { require(NodeEvidence.key.matches(digest) && NodeEvidence.key.matches(label)) }

    private suspend fun send(path: String, withinMs: Long, fields: Map<String, JsonElement>): JsonObject {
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
