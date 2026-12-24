package dev.forgesworn.kithmoot.node

import dev.forgesworn.kithmoot.account.*
import dev.forgesworn.kithmoot.crypto.Digests
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.protocol.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import java.util.Base64
import kotlin.test.*

class NodeClientTest {
    private val now = 1_900_000_000L
    private val owner = LocalSigner(ByteArray(32) { 2 })
    private val root = LocalSigner(ByteArray(32) { 3 })
    private val device = LocalSigner(ByteArray(32) { 4 })
    private val service = LocalSigner(ByteArray(32) { 5 })
    private val node = requireNotNull(NodeRooms.read(NodeRooms.sign(root.secretKeyForStorage(), "ee".repeat(32), "https://node.example", service.pubkey, now).toJson(), now))
    private val pair = NodePair(node.origin, node.serviceKey, owner.pubkey)
    private val requests = mutableListOf<Request>()
    private var answer: JsonObject = buildJsonObject {
        put("v", 1); put("serviceKey", node.serviceKey); put("version", "0.1.0-rc.1"); put("ready", true); put("paired", true)
        put("turnReady", true); put("relayReady", true); put("rooms", 0); put("devices", 0); put("pending", 0)
    }
    private var status = 200
    private val statuses = ArrayDeque<Int>()
    private val answers = ArrayDeque<JsonObject>()
    private var contentType = "application/json"
    private var text: String? = null
    private fun client(allowed: () -> Boolean = { true }) = NodeClient(OkHttpClient.Builder().addInterceptor { chain ->
        requests += chain.request()
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(statuses.removeFirstOrNull() ?: status).message("fixture")
            .header("Content-Type", contentType).body((text ?: (answers.removeFirstOrNull() ?: answer).toString()).toResponseBody(contentType.toMediaType())).build()
    }.build(), { now }, allowed)
    private fun grant(status: String = "active"): JsonObject = Events.sign(root.secretKeyForStorage(), 27541, now,
        listOf(listOf("t", "grant"), listOf("grant", "ab".repeat(16)), listOf("d", node.room), listOf("device", device.pubkey), listOf("server", "node.example"),
            listOf("scope", "turn"), listOf("scope", "relay-read"), listOf("scope", "relay-write"), listOf("status", status), listOf("expiration", (now + 3600).toString())), "").toJson()
    private fun active(): NodeAccess.Active {
        val grant = (parseGroupEvent(grant(), now) as GroupEventVerdict.Ok).parsed as ParsedGrant
        return NodeAccess.Active(grant, "a".repeat(43), now + 3600)
    }
    @Test fun `poll management binds the room authority and exact motion across retries`(): Unit = runBlocking {
        val api = client()
        val circle = VeilRoomPoll.Circle.from(listOf(device.pubkey, owner.pubkey))
        val motion = VeilRoomPoll.signMotion(root.secretKeyForStorage(), circle, "test", "Approve the agenda?", now - 1, now + 60, 2)
        assertFailsWith<IllegalArgumentException> { api.listPolls(node, owner) }
        assertFailsWith<IllegalArgumentException> { api.openPoll(node, device, motion) }
        assertFailsWith<IllegalArgumentException> { api.openPoll(node, root, motion.copy(circle = VeilRoomPoll.Circle.from(listOf(root.pubkey, device.pubkey)))) }
        assertTrue(requests.isEmpty())

        val ticket = "ab".repeat(32)
        val row = buildJsonObject {
            put("id", motion.event.id); put("question", motion.event.content); put("closesAt", motion.closesAt)
            put("phase", "open"); put("ticket", ticket)
        }
        answer = buildJsonObject { put("now", now); put("polls", JsonArray(listOf(row))) }
        val list = api.listPolls(node, root)
        assertEquals(now, list.now)
        assertEquals(NodePollRow(motion.event.id, motion.event.content, motion.closesAt, NodePollPhase.OPEN, ticket), list.polls.single())
        assertFalse(list.toString().contains(ticket))
        answer = JsonObject(answer + ("polls" to JsonArray(listOf(row, row))))
        assertFailsWith<IllegalArgumentException> { api.listPolls(node, root) }

        answer = buildJsonObject { put("poll", "00".repeat(32)) }
        assertFailsWith<IllegalArgumentException> { api.openPoll(node, root, motion) }
        answer = buildJsonObject { put("poll", motion.event.id) }
        assertEquals(motion.event.id, api.openPoll(node, root, motion))
        val bodies = requests.map { request ->
            assertEquals("https://node.example/node/v1/polls/manage", request.url.toString())
            assertNull(request.header("Cookie"))
            val body = Buffer().also { requireNotNull(request.body).writeTo(it) }.readUtf8()
            val event = NostrEvent.fromJson(Json.parseToJsonElement(String(Base64.getDecoder().decode(
                requireNotNull(request.header("Authorization")).removePrefix("Nostr ")
            ))))
            assertTrue(Events.verify(event)); assertEquals(root.pubkey, event.pubkey)
            assertEquals(listOf("payload", Digests.sha256(body.toByteArray()).toHex()), event.tags[2])
            Json.parseToJsonElement(body).jsonObject.also { assertEquals(node.room, it.getValue("room").jsonPrimitive.content) }
        }
        assertEquals(listOf("list", "list", "open", "open"), bodies.map { it.getValue("action").jsonPrimitive.content })
        assertEquals(bodies[2], bodies[3])
        assertEquals(motion.event.toJson(), bodies.last()["motion"])
        assertEquals(JsonArray(circle.members.map(::JsonPrimitive)), bodies.last()["members"])
    }
    @Test fun `reading a private poll sends only the ticket and checks the signed electorate`(): Unit = runBlocking {
        val api = client()
        val circle = VeilRoomPoll.Circle.from(listOf(device.pubkey, owner.pubkey))
        val motion = VeilRoomPoll.signMotion(root.secretKeyForStorage(), circle, "test", "Approve the agenda?", now - 1, now + 60, 2)
        val row = NodePollRow(motion.event.id, motion.event.content, motion.closesAt, NodePollPhase.OPEN, "ab".repeat(32))
        answer = buildJsonObject {
            put("poll", row.id); put("question", row.question); put("closesAt", row.closesAt); put("phase", "closed")
            put("motion", motion.event.toJson()); put("members", JsonArray(circle.members.map(::JsonPrimitive)))
        }
        val detail = api.readPoll(node, row)
        assertEquals(NodePollPhase.CLOSED, detail.phase)
        assertEquals(motion.event, detail.motion.event)
        assertNull(detail.tally)
        val request = requests.single()
        assertEquals("https://node.example/node/v1/polls/view", request.url.toString())
        assertNull(request.header("Authorization")); assertNull(request.header("Cookie")); assertNull(request.header("Referer"))
        val body = Buffer().also { requireNotNull(request.body).writeTo(it) }.readUtf8()
        assertEquals(buildJsonObject { put("poll", row.id); put("ticket", row.ticket) }, Json.parseToJsonElement(body))
        answer = JsonObject(answer + ("members" to JsonArray(listOf(JsonPrimitive(device.pubkey), JsonPrimitive(service.pubkey)))))
        assertFailsWith<IllegalArgumentException> { api.readPoll(node, row) }
    }
    @Test fun `the authority never signs or publishes a tally with no verified ballots`(): Unit = runBlocking {
        val circle = VeilRoomPoll.Circle.from(listOf(device.pubkey, owner.pubkey))
        val motion = VeilRoomPoll.signMotion(root.secretKeyForStorage(), circle, "test", "Approve the agenda?", now - 61, now - 1, 2)
        val row = NodePollRow(motion.event.id, motion.event.content, motion.closesAt, NodePollPhase.CLOSED, "ab".repeat(32))
        answers += buildJsonObject {
            put("poll", row.id); put("question", row.question); put("closesAt", row.closesAt); put("phase", "closed")
            put("motion", motion.event.toJson()); put("members", JsonArray(circle.members.map(::JsonPrimitive)))
        }
        answers += buildJsonObject {
            put("template", buildJsonObject { put("kind", VeilPollTally.KIND); put("created_at", now); put("tags", JsonArray(emptyList())); put("content", "") })
        }
        val signed = mutableListOf<Int>()
        val authority = object : ParticipantSigner by root {
            override suspend fun sign(kind: Int, createdAt: Long, tags: List<List<String>>, content: String): NostrEvent {
                signed += kind
                return root.sign(kind, createdAt, tags, content)
            }
        }
        assertFailsWith<IllegalArgumentException> { client().publishPoll(node, authority, row, now) }
        assertEquals(listOf(27235), signed)
        assertEquals(listOf("/node/v1/polls/view", "/node/v1/polls/manage"), requests.map { it.url.encodedPath })
        assertNull(requests.first().header("Authorization"))
    }
    @Test fun `Veil preflight resumes only this room device and preserves ordinary and older nodes`(): Unit = runBlocking {
        val ends = now + 3600
        val room = requireNotNull(NodeRooms.read(NodeRooms.sign(root.secretKeyForStorage(), node.room, node.origin,
            node.serviceKey, now, endsAt = ends).toJson(), now))
        val api = client()
        assertNull(api.veilChallenge(node, device))
        assertTrue(requests.isEmpty())
        status = 404; text = ""; contentType = "text/plain"
        assertNull(api.veilChallenge(room, device))
        text = null; contentType = "application/json"
        answer = buildJsonObject { put("error", "veil-not-enabled") }
        assertNull(api.veilChallenge(room, device))
        assertFailsWith<NodeJoinRefusal> { api.veilChallenge(room, device, required = true) }
        assertFailsWith<IllegalArgumentException> { api.veilChallenge(node, device, required = true) }
        status = 409; answer = buildJsonObject { put("error", "veil-admission-unavailable") }
        assertEquals(409, assertFailsWith<NodeRequestException> { api.veilChallenge(room, device) }.status)
        status = 200
        answer = buildJsonObject { put("sessionPubkey", owner.pubkey); put("expiresAt", ends) }
        assertFailsWith<IllegalArgumentException> { api.veilChallenge(room, device) }
        answer = buildJsonObject { put("sessionPubkey", device.pubkey); put("expiresAt", ends) }
        assertNull(api.veilChallenge(room, device, required = true))
        assertEquals("/node/v1/veil/challenge", requests.last().url.encodedPath)
        val sent = Buffer().also { requests.last().body!!.writeTo(it) }.readUtf8()
        assertEquals(buildJsonObject { put("room", room.room); put("resume", true) }, Json.parseToJsonElement(sent))
    }
    @Test fun `signed keeper enrolment pins the private Veil roster and room lifetime`(): Unit = runBlocking {
        val end = now + 3600
        val room = requireNotNull(NodeRooms.read(NodeRooms.sign(root.secretKeyForStorage(), node.room, node.origin,
            node.serviceKey, now, endsAt = end).toJson(), now))
        val veil = NodeVeilPolicy.create(now, end, listOf(device.pubkey, owner.pubkey))
        assertFailsWith<IllegalArgumentException> { NodeVeilPolicy.create(now, null, veil.members) }
        assertFailsWith<IllegalArgumentException> { NodeVeilPolicy.create(now, end, listOf(device.pubkey, device.pubkey)) }
        answer = buildJsonObject { put("enrolled", true) }
        client().enrol(NodePair(room.origin, room.serviceKey, owner.pubkey, room.turnPorts), room, owner, veil)
        val sent = Buffer().also { requests.last().body!!.writeTo(it) }.readUtf8()
        val body = Json.parseToJsonElement(sent).jsonObject
        assertEquals(veil.toJson(), body["veil"])
        assertEquals(buildJsonObject {
            put("audience", "wok-room:" + room.room)
            put("endsAt", end)
            put("startsAt", now)
            put("members", JsonArray(veil.members.map(::JsonPrimitive)))
        }, veil.roster(room))
        assertTrue(room.wire.toString().contains("wok-room:").not())
    }

    @Test fun `bounded read retries sign new proofs and stop on explicit refusal or malformed data`(): Unit = runBlocking {
        answer = buildJsonObject { put("urls", JsonArray(node.turnUrls.map(::JsonPrimitive))); put("username", "${now + 300}:${"ab".repeat(12)}")
            put("credential", "a".repeat(27) + "="); put("expiresAt", now + 300); put("accessExpiresAt", now + 3600) }
        val api = client()
        statuses.addAll(listOf(503, 429, 200))
        retryNodeRead { api.turn(node, active(), device) }
        assertEquals(3, requests.size); assertEquals(3, requests.map { it.header("Authorization") }.distinct().size)
        requests.clear(); status = 403
        assertFailsWith<NodeRequestException> { retryNodeRead { api.turn(node, active(), device) } }
        assertEquals(1, requests.size)
        requests.clear(); status = 200; text = "{broken"
        assertFalse(assertFailsWith<NodeRequestException> { retryNodeRead { api.turn(node, active(), device) } }.retryable)
        assertEquals(1, requests.size)
        requests.clear(); text = null; status = 503
        assertFailsWith<NodeRequestException> { retryNodeRead { api.turn(node, active(), device) } }
        assertEquals(3, requests.size)
    }
    @Test fun `pair retains validated custom ports and rejects malformed profiles before consuming code`(): Unit = runBlocking {
        val ports = NodeTurnPorts(34790, 53499)
        answer = buildJsonObject {
            put("v", 1); put("profile", "kithmoot-node/1"); put("origin", node.origin); put("serviceKey", node.serviceKey)
            put("relay", node.relay); put("calls", "relay-only"); put("files", "off"); put("paired", true); put("turnPorts", ports.toJson())
        }
        val link = NodePairLink(node.origin, "a".repeat(43), now + 300)
        assertEquals(pair.copy(turnPorts = ports), client().pair(link, owner))
        assertEquals(listOf("GET", "POST"), requests.map { it.method })
        requests.clear(); answer = JsonObject(answer + ("turnPorts" to JsonNull))
        assertFailsWith<IllegalArgumentException> { client().pair(link, owner) }
        assertEquals(listOf("GET"), requests.map { it.method })
    }
    @Test fun `enrol refuses a paired port mismatch before any request`(): Unit = runBlocking {
        val ports = NodeTurnPorts(34790, 53499); val custom = pair.copy(turnPorts = ports)
        assertFailsWith<IllegalArgumentException> { client().enrol(custom, node, owner) }
        assertTrue(requests.isEmpty())
        val record = requireNotNull(NodeRooms.read(NodeRooms.sign(root.secretKeyForStorage(), node.room, node.origin, node.serviceKey, now, turnPorts = ports).toJson(), now))
        answer = buildJsonObject { put("enrolled", true) }
        client().enrol(custom, record, owner)
        assertEquals(1, requests.size)
    }
    @Test fun `custom room accepts only its pinned four TURN URLs`(): Unit = runBlocking {
        val record = requireNotNull(NodeRooms.read(NodeRooms.sign(root.secretKeyForStorage(), node.room, node.origin, node.serviceKey, now, turnPorts = NodeTurnPorts(34790, 53499)).toJson(), now))
        answer = buildJsonObject { put("urls", JsonArray(record.turnUrls.map(::JsonPrimitive))); put("username", "${now + 300}:${"ab".repeat(12)}")
            put("credential", "a".repeat(27) + "="); put("expiresAt", now + 300); put("accessExpiresAt", now + 3600) }
        assertEquals(record.turnUrls, client().turn(record, active(), device).urls)
        answer = JsonObject(answer + ("urls" to JsonArray(node.turnUrls.map(::JsonPrimitive))))
        assertFailsWith<IllegalArgumentException> { client().turn(record, active(), device) }
    }
    @Test fun `requests bind the exact body origin method and fresh nonce to the current owner`(): Unit = runBlocking {
        val api = client(); val a = api.status(pair, owner); api.status(pair, owner)
        assertTrue(a.ready); assertNull(a.storeBytes); assertEquals(2, requests.size)
        val nonces = requests.map { request ->
            assertEquals("https://node.example/node/v1/status", request.url.toString()); assertEquals("POST", request.method)
            assertNull(request.header("Cookie")); assertNull(request.header("Referer"))
            assertEquals("application/json", request.body?.contentType()?.toString())
            val body = Buffer().also { requireNotNull(request.body).writeTo(it) }.readUtf8(); assertEquals("{}", body)
            val event = NostrEvent.fromJson(Json.parseToJsonElement(String(Base64.getDecoder().decode(request.header("Authorization")!!.removePrefix("Nostr ")))))
            assertTrue(Events.verify(event)); assertEquals(owner.pubkey, event.pubkey); assertEquals(27235, event.kind)
            assertEquals(listOf("u", request.url.toString()), event.tags[0]); assertEquals(listOf("method", "POST"), event.tags[1])
            assertEquals(listOf("payload", Digests.sha256(body.toByteArray()).toHex()), event.tags[2]); assertEquals("nonce", event.tags[3][0]); event.tags[3][1]
        }
        assertNotEquals(nonces[0], nonces[1])
    }
    @Test fun `withdrawal during signer roundtrip and mutated signatures send nothing`(): Unit = runBlocking {
        var allowed = true
        val withdrawn = object : ParticipantSigner by owner {
            override suspend fun sign(kind: Int, createdAt: Long, tags: List<List<String>>, content: String): NostrEvent { allowed = false; return owner.sign(kind, createdAt, tags, content) }
        }
        assertFailsWith<NodeRequestException> { client { allowed }.status(pair, withdrawn) }; assertTrue(requests.isEmpty())
        val mutated = object : ParticipantSigner by owner {
            override suspend fun sign(kind: Int, createdAt: Long, tags: List<List<String>>, content: String) = owner.sign(kind, createdAt, tags + listOf(listOf("extra", "no")), content)
        }
        assertFailsWith<IllegalArgumentException> { client().status(pair, mutated) }; assertTrue(requests.isEmpty())
    }
    @Test fun `redirect non JSON oversized duplicate field and foreign service responses fail closed`(): Unit = runBlocking {
        val api = client()
        status = 302; assertFailsWith<NodeRequestException> { api.status(pair, owner) }
        status = 200; contentType = "text/html"; assertFailsWith<NodeRequestException> { api.status(pair, owner) }
        contentType = "application/json"; text = " ".repeat(65537); assertFailsWith<NodeRequestException> { api.status(pair, owner) }
        text = "{\"v\":1,\"v\":1}"; assertFailsWith<NodeRequestException> { api.status(pair, owner) }
        text = null; answer = JsonObject(answer + ("serviceKey" to JsonPrimitive(device.pubkey)))
        assertFailsWith<IllegalArgumentException> { api.status(pair, owner) }
    }
    @Test fun `own TLS443 is accepted only with the signed node profile and five minute login bound`(): Unit = runBlocking {
        answer = buildJsonObject { put("urls", JsonArray(node.turnUrls.map(::JsonPrimitive))); put("username", "${now + 300}:${"ab".repeat(12)}")
            put("credential", "a".repeat(27) + "="); put("expiresAt", now + 300); put("accessExpiresAt", now + 3600) }
        val api = client(); assertEquals(node.turnUrls, api.turn(node, active(), device).urls)
        assertEquals("turns:turn.node.example:443?transport=tcp", api.turn(node, active(), device).urls.last())
        answer = JsonObject(answer + ("urls" to JsonArray(listOf(JsonPrimitive("turns:foreign.example:443?transport=tcp")))))
        assertFailsWith<IllegalArgumentException> { api.turn(node, active(), device) }
        answer = JsonObject(answer + ("urls" to JsonArray(node.turnUrls.map(::JsonPrimitive))) + ("expiresAt" to JsonPrimitive(now + 301)))
        assertFailsWith<IllegalArgumentException> { api.turn(node, active(), device) }
    }
    @Test fun `authenticated issuance permits small clock skew but never an overlong issued login`(): Unit = runBlocking {
        fun issued(at: Long, end: Long) = buildJsonObject {
            put("urls", JsonArray(node.turnUrls.map(::JsonPrimitive))); put("username", "$end:${"ab".repeat(12)}")
            put("credential", "a".repeat(27) + "="); put("issuedAt", at); put("expiresAt", end); put("accessExpiresAt", now + 3600)
        }
        val api = client()
        answer = issued(now + 1, now + 301); assertEquals(now + 1, api.turn(node, active(), device).issuedAt)
        answer = issued(now + 31, now + 331); assertFailsWith<IllegalArgumentException> { api.turn(node, active(), device) }
        answer = issued(now, now + 301); assertFailsWith<IllegalArgumentException> { api.turn(node, active(), device) }
    }
    @Test fun `only signed explicit closure authorises cold closure while a reset stays a reset`(): Unit = runBlocking {
        val api = client(); val closure = NodeRooms.signClosure(node, root.secretKeyForStorage(), "cd".repeat(16), now)
        answer = buildJsonObject { put("state", "closed"); put("proof", requireNotNull(NodeRooms.readClosure(closure.toJson(), node, now)).toJson()) }
        assertIs<NodeAccess.Closed>(api.access(node, "ab".repeat(16), device))
        answer = buildJsonObject { put("state", "closed"); put("proof", grant()) }
        assertFailsWith<IllegalArgumentException> { api.access(node, "ab".repeat(16), device) }
        val reset = Events.sign(root.secretKeyForStorage(), 27541, now, listOf(listOf("t", "reset"), listOf("d", node.room), listOf("server", "node.example"), listOf("expiration", (now + 3600).toString())), "")
        answer = buildJsonObject { put("state", "reset"); put("event", reset.toJson()) }
        assertIs<NodeAccess.Reset>(api.access(node, "ab".repeat(16), device))
        answer = buildJsonObject { put("state", "removed"); put("event", grant("revoked")) }
        assertIs<NodeAccess.Removed>(api.access(node, "ab".repeat(16), device))
    }
    @Test fun `an access answer says when the node forwards this room's calls`(): Unit = runBlocking {
        val plain = buildJsonObject { put("state", "active"); put("event", grant()); put("offer", buildJsonObject {
            put("v", 1); put("endpoint", node.origin); put("token", "a".repeat(43)); put("expiresAt", now + 3600) }) }
        answer = plain
        assertFalse(assertIs<NodeAccess.Active>(client().access(node, "ab".repeat(16), device)).callForwarding)
        for (value in listOf(JsonPrimitive(1), JsonPrimitive(2), JsonPrimitive(true))) {
            answer = JsonObject(plain + ("callForwarding" to value))
            assertTrue(assertIs<NodeAccess.Active>(client().access(node, "ab".repeat(16), device)).callForwarding)
        }
    }
    @Test fun `a refusal carries only the node's short code, and never its text`(): Unit = runBlocking {
        val event = ((parseGroupEvent(grant(), now) as GroupEventVerdict.Ok).parsed as ParsedGrant).event
        val api = client()
        suspend fun refusal(code: Int, body: String, type: String = "application/json"): NodeRequestException {
            status = code; text = body; contentType = type
            return assertFailsWith<NodeRequestException> { api.postGrant(node, event, root) }
        }
        val granted = refusal(409, "{\"error\":\"device-already-granted\"}")
        assertTrue(granted.alreadyGranted); assertEquals("device-already-granted", granted.code)
        assertEquals("Your KithMoot node is unavailable or refused this request.", granted.message)
        assertEquals("room-closing", refusal(409, "{\"error\":\"room-closing\"}").code)
        assertFalse(refusal(403, "{\"error\":\"device-already-granted\"}").alreadyGranted)
        for (other in listOf(refusal(409, ""), refusal(409, "{\"error\":\"device-already-granted\"}", "text/html"),
            refusal(409, "{\"error\":\"device-already-granted\",\"pad\":\"${"a".repeat(4096)}\"}"),
            refusal(409, "{\"error\":\"Device Already Granted\"}"), refusal(409, "{\"error\":7}"), refusal(409, "[\"device-already-granted\"]"))) {
            assertNull(other.code); assertFalse(other.alreadyGranted); assertEquals(409, other.status)
        }
    }
    @Test fun `pair link is local bounded canonical public data until explicit pair`() {
        val body = buildJsonObject { put("v", 1); put("node", node.origin); put("code", "a".repeat(43)); put("expiresAt", now + 300) }
        val link = "https://app.example/#kithmoot-node=" + Base64.getUrlEncoder().withoutPadding().encodeToString(body.toString().toByteArray())
        val parsed = NodePairLink.parse(link, now); assertEquals(node.origin, parsed.origin); assertTrue(requests.isEmpty())
        assertFalse(parsed.toString().contains("a".repeat(43)))
        assertFailsWith<IllegalArgumentException> { NodePairLink.parse(link, now + 300) }
        val malformed = "https://[broken/#kithmoot-node=" + "s".repeat(43)
        val error = assertFailsWith<IllegalArgumentException> { NodePairLink.parse(malformed, now) }
        assertFalse(error.message!!.contains("s".repeat(43))); assertNull(error.cause)
    }
    @Test fun `an existing room can retrieve its own preauthorised grant without a second keeper message`():Unit=runBlocking {
        val existing=requireNotNull(NodeRooms.read(NodeRooms.sign(root.secretKeyForStorage(),node.room,node.origin,node.serviceKey,now,
            existing=NodeExistingRoomPolicy(false)).toJson(),now))
        answer=buildJsonObject { put("state","active");put("event",grant());put("offer",buildJsonObject {
            put("v",1);put("endpoint",node.origin);put("token","a".repeat(43));put("expiresAt",now+3600) }) }
        assertTrue(client().access(existing,null,device) is NodeAccess.Active)
        val request=requests.single()
        assertEquals(buildJsonObject { put("room",node.room) }.toString(),Buffer().also {requireNotNull(request.body).writeTo(it)}.readUtf8())
        val proof=NostrEvent.fromJson(Json.parseToJsonElement(String(Base64.getDecoder().decode(requireNotNull(request.header("Authorization")).removePrefix("Nostr ")))))
        assertEquals(device.pubkey,proof.pubkey);assertTrue(Events.verify(proof))
        assertFailsWith<IllegalArgumentException>{client().access(node,null,device)}
        assertEquals(1,requests.size)
        assertFailsWith<IllegalArgumentException>{client().access(existing,null,owner)}
    }

}
