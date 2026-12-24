package dev.forgesworn.kithmoot.node

import dev.forgesworn.kithmoot.account.LocalSigner
import dev.forgesworn.kithmoot.crypto.Digests
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.epoch.EpochVault
import dev.forgesworn.kithmoot.protocol.*
import dev.forgesworn.kithmoot.storage.SavedRoom
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import kotlin.test.*

class NodeRoomCreatorTest {
    private val now = 1_900_000_000L
    private val owner = LocalSigner(ByteArray(32) { 2 }); private val service = LocalSigner(ByteArray(32) { 5 })
    private val pair = NodePair("https://node.example", service.pubkey, owner.pubkey)
    private val store = NodeStore(NodeMemoryStorage(), NodeMemoryStorage(), NodeMemoryStorage())
    private val identities = NodeJoinIdentityStore(NodeMemoryStorage())
    private val grants = mutableListOf<JsonObject>(); private var enrolments = 0; private var fail = false
    private var offers = true; private var reserves = true; private val reserved = mutableListOf<String?>()
    private val operator = LocalSigner(ByteArray(32) { 7 }).pubkey; private val relayDevice = LocalSigner(ByteArray(32) { 8 }).pubkey
    private val api = NodeClient(OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request(); val body = request.body?.let { sent -> Json.parseToJsonElement(Buffer().also(sent::writeTo).readUtf8()).jsonObject } ?: JsonObject(emptyMap())
        var status = 200
        val result = when (request.url.encodedPath) {
            "/node/v1/info" -> buildJsonObject { put("v", 1); put("profile", "kithmoot-node/1"); put("origin", pair.origin); put("serviceKey", service.pubkey); if (offers) put("callForwarding", 1) }
            "/node/v1/call/identity" -> { val room = NodeEvidence.string(body, "room")
                val vouched = buildJsonArray { add("kithmoot-node-call-v1"); add(pair.origin); add(room); add(operator); add(relayDevice) }
                buildJsonObject { put("v", 1); put("operator", operator); put("relayDevice", relayDevice)
                    put("sig", Schnorr.sign(Digests.sha256(vouched.toString().encodeToByteArray()), ByteArray(32) { 5 }).toHex()) } }
            "/node/v1/enrol" -> { enrolments++; assertNotNull(store.custody(owner.pubkey, NodeEvidence.string(body, "room")))
                reserved += (body["forwarderDevice"] as? JsonPrimitive)?.content
                buildJsonObject { put("enrolled", true); if (reserves && "forwarderDevice" in body) put("forwarderReserved", true) } }
            "/groups/v1/events" -> { grants += body; val room = NostrEvent.fromJson(body).tags.single { it[0] == "d" }[1]
                if (NostrEvent.fromJson(body).tags.single { it[0] == "device" }[1] != relayDevice) assertTrue(NodeKeeperState.read(requireNotNull(store.custody(owner.pubkey, room)).keeper, requireNotNull(store.custody(owner.pubkey, room)).node).devices.any { it.grant.event.id == NodeEvidence.string(body, "id") })
                if (fail) status = 503; buildJsonObject { put("accepted", true) } }
            else -> error("Unexpected request")
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status).message("fixture").header("Content-Type", "application/json")
            .body(result.toString().toResponseBody("application/json".toMediaType())).build()
    }.build(), { now })
    private fun creator() = NodeRoomCreator(store, identities, api, { true }, { now })
    @Test fun `authority and device are durable before enrolment and owner local key is not copied into the saved node room`(): Unit = runBlocking {
        val custody = creator().prepare(pair, owner)
        assertEquals(0, enrolments); assertTrue(grants.isEmpty()); assertEquals("creating", store.custody(owner.pubkey, custody.node.room)!!.phase)
        val made = creator().complete(custody.node.room, owner)
        assertEquals("admitted", made.custody.phase); assertEquals(1, enrolments); assertEquals(1, grants.size)
        val saved = made.saved("https://app.example/j/", "Room", now)
        assertNull(saved.pendingModerationAt)
        assertFalse(saved.pendingLiveAudio)
        assertTrue(saved.viaAccount); assertFalse(saved.json.getValue("identity").jsonObject.containsKey("participantKey"))
        assertEquals(custody.device, saved.devicePubkey); assertEquals(custody.node.event.id, saved.nodeRoom!!.event.id)
        assertEquals(custody.node.event.id, NodeRooms.parseLink(saved.joinUrl, now)!!.event.id)
    }
    @Test fun `lost grant ACK retains the descriptor signed grant and live audio choice`(): Unit = runBlocking {
        val custom = pair.copy(turnPorts = NodeTurnPorts(34790, 53499))
        val pendingModerationAt = now * 1000
        val custody = creator().prepare(custom, owner, pendingModerationAt = pendingModerationAt, pendingLiveAudio = true)
        fail = true
        assertEquals(custom.turnPorts, custody.node.turnPorts)
        assertFailsWith<NodeRequestException> { creator().complete(custody.node.room, owner) }
        val pending = store.recoverableCreations(owner.pubkey).single()
        assertEquals("creating", pending.phase)
        assertEquals(pendingModerationAt, pending.pendingModerationAt)
        assertTrue(pending.pendingLiveAudio)
        val original = grants.single(); fail = false
        val made = creator().complete(custody.node.room, owner)
        assertEquals(custom.turnPorts, made.custody.node.turnPorts)
        assertEquals(custody.node.event, made.custody.node.event); assertEquals(custody.device, made.identity.devicePubkey)
        assertEquals(listOf(original, original), grants)
        val reopened = creator().complete(custody.node.room, owner)
        val saved = reopened.saved("https://app.example/j/", "Room", now)
        assertEquals(pendingModerationAt, saved.pendingModerationAt)
        assertTrue(saved.pendingLiveAudio)
        assertFalse(saved.withPendingModeration(null).pendingLiveAudio)
        assertEquals(2, enrolments)
    }

    @Test fun `a room whose calls the node forwards keeps one reservation through a lost answer`(): Unit = runBlocking {
        val custody = creator().prepare(pair, owner, endsAt = now + 1_800, forwardCalls = true)
        assertTrue(custody.callForwarding); assertEquals(0, enrolments)
        val grant = requireNotNull(custody.forwarderGrant)
        assertEquals(listOf(relayDevice, listOf("turn"), now + 1_800), listOf(grant.device, grant.scopes, grant.expiration))
        fail = true
        assertFailsWith<NodeRequestException> { creator().complete(custody.node.room, owner) }
        fail = false
        val made = creator().complete(custody.node.room, owner)
        assertEquals(listOf<String?>(relayDevice, relayDevice), reserved)
        // The forwarder's grant, again after the lost answer, then this device's own.
        assertEquals(listOf(grant.event.toJson(), grant.event.toJson()), grants.take(2)); assertEquals(3, grants.size)
        assertEquals("admitted", made.custody.phase)
        assertTrue(made.custody.callForwarding); assertNull(made.custody.forwarderGrant)
    }

    @Test fun `a room whose calls the node forwards keeps its seal keys when it is read again`(): Unit = runBlocking {
        val prepared = creator().prepare(pair, owner, endsAt = now + 1_800, forwardCalls = true)
        val saved = requireNotNull(store.custody(owner.pubkey, prepared.node.room))
        assertTrue(saved.callForwarding); assertNotNull(saved.forwarderGrant)
        assertTrue(saved.sealKeys.isNotEmpty()); assertTrue(saved.pqSealKeys.isNotEmpty())
        val made = creator().complete(prepared.node.room, owner)
        val again = NodeCustody.read(Json.parseToJsonElement(requireNotNull(store.custody(owner.pubkey, prepared.node.room)).wire.toString()))
        assertTrue(again.callForwarding); assertNull(again.forwarderGrant)
        assertEquals(saved.sealKeys.map { it.toHex() }, again.sealKeys.map { it.toHex() })
        assertEquals(saved.pqSealKeys.map { it.pqSeed.toHex() }, again.pqSealKeys.map { it.pqSeed.toHex() })
        assertEquals(saved.sealKeys.map { it.toHex() }, made.identity.sealKeys.map { it.toHex() })
    }

    @Test fun `only a timed room on a node that offers it has its calls forwarded`(): Unit = runBlocking {
        assertFalse(creator().prepare(pair, owner, forwardCalls = true).callForwarding)
        assertFalse(creator().prepare(pair, owner, endsAt = now + 1_800).callForwarding)
        offers = false
        val custody = creator().prepare(pair, owner, endsAt = now + 1_800, forwardCalls = true)
        assertFalse(custody.callForwarding)
        assertFalse(creator().complete(custody.node.room, owner).custody.callForwarding)
        assertEquals(listOf<String?>(null), reserved)
    }

    @Test fun `a node that did not reserve the forwarder makes no room`(): Unit = runBlocking {
        reserves = false
        val custody = creator().prepare(pair, owner, endsAt = now + 1_800, forwardCalls = true)
        assertFails { creator().complete(custody.node.room, owner) }
        assertTrue(grants.isEmpty())
        assertEquals("creating", store.custody(owner.pubkey, custody.node.room)!!.phase)
        // Nor may the saved room lose its grant and be made as an ordinary one.
        store.update(owner.pubkey, custody.node.room) { it.without("forwarderGrant") }
        reserves = true
        assertFailsWith<IllegalStateException> { creator().complete(custody.node.room, owner) }
        assertEquals(1, enrolments)
    }

    @Test fun `the keeper's signed link resumes this device without enrolling or granting it again`(): Unit = runBlocking {
        val custody = creator().prepare(pair, owner, endsAt = now + 1_800)
        val made = creator().complete(custody.node.room, owner)
        val saved = made.saved("https://app.example/j/", "Room", now)
        val link = requireNotNull(NodeRooms.parseLink(saved.joinUrl, now + 60))

        val admission = requireNotNull(savedNodeAdmission(link, saved, owner.pubkey, now + 60, store::custody))
        assertEquals(saved.devicePubkey, admission.device)
        assertEquals(made.custody.grant, admission.grant)
        val missingEntry = requireNotNull(savedNodeAdmission(link, null, owner.pubkey, now + 60, store::custody))
        val restored = creator().complete(missingEntry.node.room, owner)
        assertEquals(made.custody.node.event.id, restored.custody.node.event.id)
        assertEquals(saved.devicePubkey, restored.identity.devicePubkey)
        assertEquals(made.custody.grant, restored.custody.grant)
        assertEquals(1, enrolments)
        assertEquals(1, grants.size)
    }

    @Test fun `a different persona, descriptor, closed room or missing keeper cannot resume custody`(): Unit = runBlocking {
        val custody = creator().prepare(pair, owner, endsAt = now + 1_800)
        val made = creator().complete(custody.node.room, owner)
        val saved = made.saved("https://app.example/j/", "Room", now)
        val node = made.custody.node
        val otherAccount = LocalSigner(ByteArray(32) { 6 }).pubkey
        assertNull(savedNodeAdmission(node, saved, otherAccount, now, store::custody))
        assertNull(savedNodeAdmission(node, saved, null, now, store::custody))
        assertNull(savedNodeAdmission(node, saved, owner.pubkey, now + 1_800, store::custody))
        val otherDescriptor = requireNotNull(NodeRooms.read(NodeRooms.sign(requireNotNull(made.custody.rootKey),
            node.room, node.origin, node.serviceKey, now, endsAt = now + 900).toJson(), now))
        assertNull(savedNodeAdmission(otherDescriptor, saved, owner.pubkey, now, store::custody))
        assertNull(savedNodeAdmission(otherDescriptor, null, owner.pubkey, now, store::custody))

        val guest = made.custody.without("rootKey", "keeper")
        assertNull(savedNodeAdmission(node, null, owner.pubkey, now) { _, _ -> guest })
        val closing = made.custody.changed { put("pendingClose", buildJsonObject {
            put("room", node.room); put("operation", "02".repeat(16))
        }) }
        assertNull(savedNodeAdmission(node, saved, owner.pubkey, now) { _, _ -> closing })
        assertNull(savedNodeAdmission(node, null, owner.pubkey, now) { _, _ -> closing })
    }

    @Test fun `freshly created node room retains seal keys and decrypts its own root epoch grant`(): Unit = runBlocking {
        val custody = creator().prepare(pair, owner)
        val made = creator().complete(custody.node.room, owner)
        val saved = made.saved("https://app.example/j/", "Room", now)

        assertTrue(made.identity.sealKeys.isNotEmpty(), "completed creator identity must keep classical seal keys")
        assertTrue(made.identity.pqSealKeys.isNotEmpty(), "completed creator identity must keep PQ seal keys")
        assertNotNull(made.identity.activePqSealEk, "completed creator identity must expose active PQ encapsulation key")
        assertTrue(saved.sealSecretKeys().isNotEmpty(), "saved node room must persist classical seal keys")
        assertTrue(saved.pqSealDecryptKeys().isNotEmpty(), "saved node room must persist PQ seal keys")

        val vault = EpochVault(NodeMemoryStorage())
        val secret = made.custody.roomSecret
        val room = deriveRoom(secret)
        try {
            vault.initialise(made.custody.node.room, made.custody.node.authority, secret, now)
            val desk = NodeRootEpochDesk(made.custody.node, owner.pubkey, store, vault, { true }, { now })
            val reopened = SavedRoom.decode(saved.json).identity(now, owner)

            val pqRequest = encodeEpochRequest(room.roomId, made.custody.node.authority, room.roomKey,
                reopened.deviceSecretKey, reopened.credential, now, pqSeal = reopened.activePqSealEk)
            val pqAnswer = requireNotNull(desk.answer(pqRequest))
            val pqGrant = decodeEpochGrant(pqAnswer, room.roomId, made.custody.node.authority,
                reopened.deviceSecretKey, pqRequest.id, now, sealSks = reopened.sealKeys, pqSealKeys = reopened.pqSealKeys)
            assertTrue(pqGrant is EpochGrant.Current && pqGrant.epoch == 0)

            val classicalRequest = encodeEpochRequest(room.roomId, made.custody.node.authority, room.roomKey,
                reopened.deviceSecretKey, reopened.credential, now + 1)
            val classicalAnswer = requireNotNull(desk.answer(classicalRequest))
            val classicalGrant = decodeEpochGrant(classicalAnswer, room.roomId, made.custody.node.authority,
                reopened.deviceSecretKey, classicalRequest.id, now + 1, sealSks = reopened.sealKeys, pqSealKeys = reopened.pqSealKeys)
            assertTrue(classicalGrant is EpochGrant.Current && classicalGrant.epoch == 0)
        } finally {
            secret.fill(0)
            room.roomKey.fill(0)
        }
    }

    @Test fun `resuming legacy seal-less custody from complete heals seal keys`(): Unit = runBlocking {
        val custody = creator().prepare(pair, owner)
        store.update(owner.pubkey, custody.node.room) { it.without("sealKeys", "pqSealKeys") }
        val made = creator().complete(custody.node.room, owner)
        val saved = made.saved("https://app.example/j/", "Room", now)

        assertTrue(made.identity.sealKeys.isNotEmpty())
        assertTrue(made.identity.pqSealKeys.isNotEmpty())
        assertTrue(saved.sealSecretKeys().isNotEmpty())
        assertTrue(saved.pqSealDecryptKeys().isNotEmpty())
        val storedAfter = requireNotNull(store.custody(owner.pubkey, custody.node.room))
        assertTrue("sealKeys" in storedAfter.wire)
        assertTrue("pqSealKeys" in storedAfter.wire)
    }
}
