package dev.forgesworn.kithmoot.node

import dev.forgesworn.kithmoot.account.LocalSigner
import dev.forgesworn.kithmoot.crypto.Digests
import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.protocol.NodeRooms
import dev.forgesworn.kithmoot.protocol.RtpAdmission
import dev.forgesworn.kithmoot.protocol.RtpEndpoint
import dev.forgesworn.kithmoot.protocol.RtpPlan
import dev.forgesworn.kithmoot.protocol.projectRtpRoutes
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
        assertEquals(operator, nodeCallIdentity(client, node, device).operator)
        for (bad in listOf(statement(root.secretKeyForStorage()), statement(service.secretKeyForStorage(), "https://other.example"),
            statement(service.secretKeyForStorage(), named = "33".repeat(32)))) {
            replies += 200 to bad
            assertFailsWith<IllegalArgumentException> { nodeCallIdentity(client, node, device) }
        }
    }

    private val plan = RtpPlan(room, "cd".repeat(16), 0, "11".repeat(32), now, "ab".repeat(16), listOf(4, 6).map { n ->
        RtpEndpoint(LocalSigner(ByteArray(32) { n.toByte() }).pubkey, "$n".repeat(64), "$n".repeat(8), "$n".repeat(32), "signed-rtp-v1", mapOf("mic" to "a$n".repeat(16)))
    })
    private val routes = projectRtpRoutes(node, plan, RtpAdmission.sign(node, plan, root.secretKeyForStorage(), now, now + 200), now)
    private var sequence = 40L
    private val keeper = NodeCallKeeper(client, node, root, { ++sequence })

    @Test fun `the keeper gives each instruction one number however often it is sent`(): Unit = runBlocking {
        refuse("node-busy", 503); replies += 503 to "{}"; refuse("stale-call-instruction")
        keeper.open(routes)
        assertEquals(3, asked.size); assertEquals(1, asked.toSet().size)
        val (path, body) = asked.first()
        assertEquals("/node/v1/call/open", path)
        assertEquals(setOf("room", "digest", "expires", "devices", "sources", "sequence"), body.keys)
        assertEquals(listOf(41L, now + 200), listOf("sequence", "expires").map { body.getValue(it).jsonPrimitive.long })
        assertEquals(routes.devices, body.getValue("devices").jsonArray.map { it.jsonPrimitive.content })
        asked.clear()
        replies += 200 to """{"renewed":true}"""
        keeper.renew(routes.digest, now + 300)
        assertEquals("/node/v1/call/renew" to 42L, asked.single().let { it.first to it.second.getValue("sequence").jsonPrimitive.long })
        replies += 200 to """{"withdrawn":false}"""
        assertFailsWith<NodeRequestException> { keeper.withdraw(routes.digest) }
    }

    @Test fun `an instruction that the node never took is not counted as taken`(): Unit = runBlocking {
        // Another of the owner's devices was there first. Nothing was lost.
        refuse("stale-call-instruction")
        assertEquals("stale-call-instruction", assertFailsWith<NodeRequestException> { keeper.open(routes) }.code)
        refuse("node-busy", 503); refuse("call-already-open")
        assertEquals("call-already-open", assertFailsWith<NodeRequestException> { keeper.open(routes) }.code)
        refuse("call-not-open")
        assertTrue(assertFailsWith<NodeRequestException> { keeper.renew(routes.digest, now + 300) }.callEnded)
        assertFailsWith<IllegalArgumentException> { NodeCallKeeper(client, node, device, { 1 }) }
    }

    @Test fun `the keeper learns whose access ends when`(): Unit = runBlocking {
        replies += 200 to """{"members":[{"device":"${device.pubkey}","expires":${now + 60}}]}"""
        assertEquals(mapOf(device.pubkey to now + 60), keeper.members())
        for (bad in listOf("""{"members":[{"device":"x","expires":1}]}""", """{"members":[{"device":"${device.pubkey}"}]}""")) {
            replies += 200 to bad
            assertFailsWith<IllegalArgumentException> { keeper.members() }
        }
    }

    @Test fun `a room without an end has no forwarded call`(): Unit = runBlocking {
        for (other in listOf(record(null))) assertFailsWith<IllegalArgumentException> { NodeCallMember(client, other, device, digest, label).offer("offer") }
        assertTrue(asked.isEmpty())
    }
}
