package dev.forgesworn.kithmoot.node

import dev.forgesworn.kithmoot.account.LocalSigner
import dev.forgesworn.kithmoot.crypto.Digests
import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.protocol.NodeRooms
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import kotlin.test.*

class NodeCallsTest {
    private val now = 1_900_000_000L
    private val root = LocalSigner(ByteArray(32) { 3 })
    private val device = LocalSigner(ByteArray(32) { 4 })
    private val service = LocalSigner(ByteArray(32) { 5 })
    private val room = "ee".repeat(32)
    private fun record(ends: Long?) = requireNotNull(NodeRooms.read(NodeRooms.sign(root.secretKeyForStorage(), room,
        "https://node.example", service.pubkey, now, endsAt = ends).toJson(), now))
    private val node = record(now + 3600)
    private val replies = ArrayDeque<Pair<Int, String>>()
    private val asked = mutableListOf<Pair<String, JsonObject>>()
    private val client = NodeClient(OkHttpClient.Builder().addInterceptor { chain ->
        val body = Buffer().also { requireNotNull(chain.request().body).writeTo(it) }.readUtf8()
        asked += chain.request().url.encodedPath to Json.parseToJsonElement(body).jsonObject
        val (code, text) = replies.removeFirst()
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("fixture")
            .header("Content-Type", "application/json").body(text.toResponseBody("application/json".toMediaType())).build()
    }.build(), { now })
    private val digest = "a1".repeat(32); private val label = "b2".repeat(32)
    private val place = NodeCallMember(client, node, device, digest, label)
    private fun refuse(code: String, status: Int = 409) { replies += status to """{"error":"$code"}""" }
    private val proof = "c3".repeat(64)

    @Test fun `the same offer is repeated until the node has an answer`(): Unit = runBlocking {
        refuse("call-opening"); refuse("call-busy", 503); replies += 503 to "{}"
        replies += 200 to """{"answer":"v=0","proof":"$proof"}"""
        val answer = place.offer("offer")
        assertEquals("v=0" to proof, answer.sdp to answer.proof)
        assertEquals(1, asked.toSet().size)
        assertEquals("/node/v1/call/offer", asked.first().first)
        assertEquals(setOf("room", "digest", "label", "offer"), asked.first().second.keys)
    }

    @Test fun `an ended audience and a lost place are told apart and never retried`(): Unit = runBlocking {
        refuse("call-not-open")
        assertTrue(assertFailsWith<NodeRequestException> { place.offer("offer") }.let { it.callEnded && !it.mustRejoinCall })
        refuse("call-rejoin")
        assertTrue(assertFailsWith<NodeRequestException> { place.select(1, listOf("d4".repeat(16))) }.let { it.mustRejoinCall && !it.callEnded })
        refuse("not-a-member", 403)
        assertFailsWith<NodeRequestException> { place.select(1, emptyList()) }
        assertEquals(3, asked.size)
        assertTrue(replies.isEmpty())
    }

    @Test fun `it gives up in time and only an accepted page counts`(): Unit = runBlocking {
        repeat(20) { refuse("call-connecting") }
        val from = System.nanoTime()
        assertEquals("call-connecting", assertFailsWith<NodeRequestException> { place.select(1, emptyList(), 700) }.code)
        assertTrue((System.nanoTime() - from) / 1_000_000 < 1500)
        replies.clear(); replies += 200 to """{"selected":false}"""
        assertEquals("page-refused", assertFailsWith<NodeRequestException> { place.select(1, emptyList()) }.code)
        replies += 200 to """{"selected":true}"""
        place.select(2, listOf("d4".repeat(16)))
        assertEquals(JsonPrimitive(2), asked.last().second["sequence"])
    }

    @Test fun `a large call fits and an answer may not be larger than one`(): Unit = runBlocking {
        val large = "o".repeat(200_000)
        replies += 200 to """{"answer":"${"a".repeat(100_000)}","proof":"$proof"}"""
        assertEquals(100_000, place.offer(large).sdp.length)
        assertFailsWith<IllegalArgumentException> { place.offer("o".repeat(NodeCallRoutes.OFFER_BYTES)) }
        assertEquals(1, asked.size)
        replies += 200 to """{"answer":"${"a".repeat(NodeCallRoutes.ANSWER_BYTES)}","proof":"$proof"}"""
        assertFailsWith<NodeRequestException> { place.offer("offer", 300) }
    }

    @Test fun `the forwarder's key counts only with the room's service key behind it`(): Unit = runBlocking {
        val operator = "11".repeat(32); val relay = "22".repeat(32)
        fun statement(key: ByteArray, origin: String = node.origin, named: String = operator): String {
            val message = JsonArray(listOf("kithmoot-node-call-v1", origin, room, operator, relay).map(::JsonPrimitive)).toString()
            val sig = Schnorr.sign(Digests.sha256(message.encodeToByteArray()), key, Entropy.bytes(32)).toHex()
            return """{"v":1,"operator":"$named","relayDevice":"$relay","sig":"$sig"}"""
        }
        replies += 200 to statement(service.secretKeyForStorage())
        assertEquals(operator, nodeCallOperator(client, node, device))
        for (bad in listOf(statement(root.secretKeyForStorage()), statement(service.secretKeyForStorage(), "https://other.example"),
            statement(service.secretKeyForStorage(), named = "33".repeat(32)))) {
            replies += 200 to bad
            assertFailsWith<IllegalArgumentException> { nodeCallOperator(client, node, device) }
        }
    }

    @Test fun `a room without an end has no forwarded call`(): Unit = runBlocking {
        for (other in listOf(record(null))) assertFailsWith<IllegalArgumentException> { NodeCallMember(client, other, device, digest, label).offer("offer") }
        assertTrue(asked.isEmpty())
    }
}
