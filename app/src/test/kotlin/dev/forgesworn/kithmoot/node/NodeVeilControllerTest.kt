package dev.forgesworn.kithmoot.node

import dev.forgesworn.kithmoot.account.LocalSigner
import dev.forgesworn.kithmoot.crypto.Digests
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.protocol.NodeRooms
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.protocol.VeilDeviceRequest
import dev.forgesworn.kithmoot.session.PrimaryIdentity
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import java.util.Base64
import kotlin.test.*

class NodeVeilControllerTest {
    private val now = 1_900_000_000L
    private val ends = now + 300
    private val room = "37".repeat(32)
    private val device = ByteArray(32) { 0x11 }
    private val identity = PrimaryIdentity.create(room, ends, now, participantSecretKey = ByteArray(32) { 0x21 }, deviceSecretKey = device)
    private val node = requireNotNull(NodeRooms.read(NodeRooms.sign(ByteArray(32) { 3 }, room, "https://node.example",
        LocalSigner(ByteArray(32) { 4 }).pubkey, now, endsAt = ends).toJson(), now))
    private val challenge = buildJsonObject {
        put("applicantPubkey", identity.devicePubkey); put("audience", "wok-room:$room"); put("expiresAt", now + 120)
        put("issuedAt", now); put("nonce", "51".repeat(32)); put("type", "nostr-veil-admission-challenge"); put("version", 1)
    }.let { JsonObject(it + ("id" to JsonPrimitive(Digests.sha256("nostr-veil-admission-challenge:v1\n$it".encodeToByteArray()).toHex()))) }
    private fun prepared() = VeilDeviceRequest.prepare(challenge, room, ends, device, now)
    private fun complete(request: VeilDeviceRequest) = JsonObject(request.wire + ("proof" to buildJsonObject {
        put("c0", "00".repeat(32)); put("keyImage", "02" + "01".repeat(32))
        put("responses", JsonArray(List(2) { JsonPrimitive("02".repeat(32)) }))
    })).toString()

    @Test fun `checks proof before opening the keeper path and signs both HTTP requests with the room device`(): Unit = runBlocking {
        val destinations = mutableListOf<String>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val wire = NostrEvent.fromJson(Json.parseToJsonElement(String(Base64.getDecoder()
                .decode(requireNotNull(request.header("Authorization")).removePrefix("Nostr ")))))
            assertEquals(identity.devicePubkey, wire.pubkey)
            destinations += request.url.encodedPath
            val answer = if (request.url.encodedPath.endsWith("/challenge")) challenge else {
                val posted = Json.parseToJsonElement(Buffer().also { request.body!!.writeTo(it) }.readUtf8()).jsonObject
                assertEquals(room, posted.getValue("room").jsonPrimitive.content)
                assertEquals(challenge, posted.getValue("request").jsonObject.getValue("challenge"))
                buildJsonObject { put("sessionPubkey", identity.devicePubkey); put("expiresAt", ends) }
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                .header("Content-Type", "application/json").body(answer.toString().toResponseBody("application/json".toMediaType())).build()
        }.build()
        val controller = NodeVeilController()
        val authorised = async { controller.authoriseRoomDevice(node, identity, NodeClient(http, { now }), { true }, { now }) }
        val first = withTimeout(5000) { controller.view.filterNotNull().first() }
        assertFalse(authorised.isCompleted)
        controller.submit(first.request, "{}")
        withTimeout(5000) { controller.view.first { it?.message != null } }
        assertEquals(listOf("/node/v1/veil/challenge"), destinations)
        controller.submit(first.request, complete(first.request))
        withTimeout(5000) { authorised.await() }
        assertNull(controller.view.value)
        assertEquals(listOf("/node/v1/veil/challenge", "/node/v1/veil/admit"), destinations)
    }

    @Test fun `refresh and cancellation retire old callbacks and stop an in-flight proof`() = runBlocking {
        val controller = NodeVeilController()
        val first = prepared()
        val refresh = async(start = CoroutineStart.UNDISPATCHED) { controller.awaitProof(first, { now }, { true }) { fail() } }
        controller.refresh(first)
        assertFalse(refresh.await())
        val second = prepared()
        val posting = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val attempt = async(start = CoroutineStart.UNDISPATCHED) {
            controller.awaitProof(second, { now }, { true }) {
                posting.complete(Unit)
                try { awaitCancellation() } finally { stopped.complete(Unit) }
            }
        }
        controller.submit(first, complete(first))
        assertFalse(controller.view.value!!.busy)
        controller.submit(second, complete(second))
        withTimeout(5000) { posting.await() }
        controller.cancel()
        withTimeout(5000) { stopped.await() }
        assertFailsWith<NodeVeilCancelled> { attempt.await() }
        assertNull(controller.view.value)
    }
}
