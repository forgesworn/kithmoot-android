package dev.forgesworn.kithmoot.node

import dev.forgesworn.kithmoot.account.LocalSigner
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.protocol.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import kotlin.test.*

class NodeDeviceAccessTest {
    private val now = 1_900_000_000L
    private val person = LocalSigner(ByteArray(32) { 2 }); private val root = LocalSigner(ByteArray(32) { 3 })
    private val device = LocalSigner(ByteArray(32) { 4 }); private val service = LocalSigner(ByteArray(32) { 5 })
    private val secret = ByteArray(32) { 6 }; private val room = deriveRoom(secret).roomId
    private val node = requireNotNull(NodeRooms.read(NodeRooms.sign(root.secretKeyForStorage(), room, "https://node.example", service.pubkey, now).toJson(), now))
    private val grant = buildGrant(root.secretKeyForStorage(), room, device.pubkey, "node.example", listOf("turn", "relay-read", "relay-write"), null, "ab".repeat(16), now, now + 3600)
    private val memory = NodeMemoryStorage(); private val store = NodeStore(NodeMemoryStorage(), memory, NodeMemoryStorage())
    private var result: NodeAccess = NodeAccess.Active((parseGroupEvent(grant.toJson(), now) as GroupEventVerdict.Ok).parsed as ParsedGrant, "a".repeat(43), now + 3600)
    private var allowed = true; private var unavailable = 0; private var removed = 0; private var closed = 0; private var offline = false
    private var duringQuery: () -> Unit = {}
    private fun controller(clock: () -> Long = { now + 2 }) = NodeDeviceAccess(node, person.pubkey, device.pubkey, store, { id ->
        assertEquals("ab".repeat(16), id); duringQuery(); if (offline) throw NodeRequestException(); result
    }, { allowed }, { unavailable++ }, { removed++ }, { closed++ }, clock)
    private fun prepare() {
        val credential = Events.sign(person.secretKeyForStorage(), KIND_DEVICE_CREDENTIAL, now, listOf(listOf("d", room), listOf("device", device.pubkey), listOf("expiration", (now + 3600).toString())), "")
        store.save(NodeCustody.read(buildJsonObject { put("v", 1); put("node", node.wire); put("participant", person.pubkey); put("deviceKey", device.secretKeyForStorage().toHex()); put("credential", credential.toJson()); put("secret", secret.toHex()); put("phase", "admitted"); put("grant", grant.toJson()) }))
    }
    @Test fun `an offline meeting ends locally while the same guest keeps the other room on this node`(): Unit = runBlocking {
        prepare()
        var clock = now + 2
        val ongoing = controller { clock }
        val end = now + 600
        val meetingSecret = ByteArray(32) { 7 }
        val meetingId = deriveRoom(meetingSecret).roomId
        val guest = LocalSigner(ByteArray(32) { 8 })
        val timed = requireNotNull(NodeRooms.read(NodeRooms.sign(root.secretKeyForStorage(),
            meetingId, node.origin, service.pubkey, now, endsAt = end).toJson(), now))
        val event = buildGrant(root.secretKeyForStorage(), meetingId, guest.pubkey, "node.example",
            listOf("turn", "relay-read", "relay-write"), null, "cd".repeat(16), now, end)
        val proof = (parseGroupEvent(event.toJson(), now) as GroupEventVerdict.Ok).parsed as ParsedGrant
        val credential = Events.sign(person.secretKeyForStorage(), KIND_DEVICE_CREDENTIAL, now,
            listOf(listOf("d", meetingId), listOf("device", guest.pubkey), listOf("expiration", end.toString())), "")
        store.save(NodeCustody.read(buildJsonObject {
            put("v", 1)
            put("node", timed.wire)
            put("participant", person.pubkey)
            put("deviceKey", guest.secretKeyForStorage().toHex())
            put("credential", credential.toJson())
            put("secret", meetingSecret.toHex())
            put("phase", "admitted")
            put("grant", event.toJson())
        }))
        var polls = 0
        var ended = false
        val meeting = NodeDeviceAccess(timed, person.pubkey, guest.pubkey, store, { id ->
            assertEquals(proof.grantId, id)
            if (++polls > 1) throw NodeRequestException(503)
            NodeAccess.Active(proof, "b".repeat(43), end)
        }, { true }, {}, { fail("Unexpected removal") }, { ended = true; store.forgetRoom(meetingId) }, { clock })
        try {
            assertIs<NodeAccess.Active>(ongoing.refresh())
            assertIs<NodeAccess.Active>(meeting.refresh())
            clock = end - 1
            assertFailsWith<NodeRequestException> { meeting.refresh() }
            assertTrue(meeting.permitted())
            clock = end
            assertFalse(meeting.permitted())
            assertIs<NodeAccess.Ended>(meeting.refresh())
            assertTrue(ended)
            assertEquals(2, polls)
            assertNull(store.custody(person.pubkey, meetingId))
            assertNotNull(store.custody(person.pubkey, room)?.grant)
            assertTrue(ongoing.permitted())
            assertIs<NodeAccess.Active>(ongoing.refresh())
            assertEquals(0, removed + closed + unavailable)
        } finally {
            meeting.close()
            ongoing.close()
        }
    }

    @Test fun `identical active polls work and a failed commit never releases access`(): Unit = runBlocking {
        prepare(); val access = controller(); assertIs<NodeAccess.Active>(access.refresh()); assertTrue(access.permitted())
        assertIs<NodeAccess.Active>(access.refresh()); assertNotNull(store.custody(person.pubkey, room)?.receiver)
        memory.refuse = true; assertFailsWith<IllegalStateException> { access.refresh() }; assertFalse(access.permitted()); assertTrue(unavailable > 0)
        assertEquals(0, removed + closed)
    }
    @Test fun `restart refuses stale active grant after terminal own revocation`(): Unit = runBlocking {
        prepare(); controller().refresh()
        val revoke = buildGrant(root.secretKeyForStorage(), room, device.pubkey, "node.example", listOf("turn", "relay-read", "relay-write"), null, "ab".repeat(16), now + 1, now + 3600, "revoked")
        result = NodeAccess.Removed((parseGroupEvent(revoke.toJson(), now + 2) as GroupEventVerdict.Ok).parsed as ParsedGrant)
        assertIs<NodeAccess.Removed>(controller().refresh()); assertEquals(1, removed)
        result = NodeAccess.Active((parseGroupEvent(grant.toJson(), now) as GroupEventVerdict.Ok).parsed as ParsedGrant, "a".repeat(43), now + 3600)
        val restarted = controller(); assertFailsWith<IllegalArgumentException> { restarted.refresh() }; assertFalse(restarted.permitted()); assertEquals(0, closed)
    }
    @Test fun `offline retains admission while signed reset blocks and explicit closure wipes`(): Unit = runBlocking {
        prepare(); val access = controller(); access.refresh(); offline = true
        assertFailsWith<NodeRequestException> { access.refresh() }; assertTrue(access.permitted()); assertEquals(0, removed + closed)
        offline = false
        result = NodeAccess.Reset((parseGroupEvent(buildReset(root.secretKeyForStorage(), room, "node.example", now + 1).toJson(), now + 2) as GroupEventVerdict.Ok).parsed as ParsedReset)
        assertIs<NodeAccess.Reset>(access.refresh()); assertFalse(access.permitted()); assertEquals(0, removed + closed)
        result = NodeAccess.Closed(NodeRooms.signClosure(node, root.secretKeyForStorage(), "cd".repeat(16), now + 1))
        assertIs<NodeAccess.Closed>(access.refresh()); assertEquals(1, closed); assertEquals(0, removed)
    }
    @Test fun `polling merges into current custody and never recreates a concurrently forgotten room`(): Unit = runBlocking {
        prepare()
        duringQuery = { store.update(person.pubkey, room) { it.changed { put("epochHint", 7) } } }
        val access = controller(); access.refresh()
        assertEquals(7, requireNotNull(store.custody(person.pubkey, room)).epochHint)
        duringQuery = { store.forgetRoom(room) }
        assertFailsWith<IllegalArgumentException> { access.refresh() }
        assertNull(store.custody(person.pubkey, room)); assertFalse(access.permitted()); assertEquals(0, removed + closed)
    }
    @Test fun `withdrawn owner permission does not query or release previous access`(): Unit = runBlocking {
        prepare(); val access = controller(); access.refresh(); allowed = false
        assertFalse(access.permitted()); assertFailsWith<IllegalStateException> { access.refresh() }; assertEquals(0, removed + closed)
    }
    @Test fun `temporary poll failures retain only the previously validated unexpired admission`(): Unit = runBlocking {
        prepare(); var clock = now + 2; var failure = 0
        val access = NodeDeviceAccess(node, person.pubkey, device.pubkey, store, {
            if (failure != 0) throw NodeRequestException(failure)
            result
        }, { allowed }, { unavailable++ }, { removed++ }, { closed++ }, { clock })
        access.refresh()
        for (status in listOf(408, 425, 429, 500, 503)) {
            failure = status
            assertFailsWith<NodeRequestException> { access.refresh() }
            assertTrue(access.permitted(), "HTTP $status must not revoke an unexpired admission")
            assertEquals(0, unavailable + removed + closed)
        }
        clock = now + 3600
        assertFailsWith<NodeRequestException> { access.refresh() }
        assertFalse(access.permitted()); assertEquals(1, unavailable)
    }
    @Test fun `explicit refusal blocks an existing admission without authorising destruction`(): Unit = runBlocking {
        prepare(); var refuse = false
        val access = NodeDeviceAccess(node, person.pubkey, device.pubkey, store, {
            if (refuse) throw NodeRequestException(403)
            result
        }, { allowed }, { unavailable++ }, { removed++ }, { closed++ }, { now + 2 })
        access.refresh(); refuse = true
        assertFailsWith<NodeRequestException> { access.refresh() }
        assertFalse(access.permitted()); assertEquals(1, unavailable); assertEquals(0, removed + closed)
    }
    @Test fun `a room whose node forwards its calls is never called directly, now or after a restart`(): Unit = runBlocking {
        prepare(); val access = controller(); val plain = result as NodeAccess.Active
        access.refreshForCall(); assertTrue(access.mayCallDirectly())
        result = plain.copy(callForwarding = true)
        assertFailsWith<ForwardedCallUnsupported> { access.refreshForCall() }
        assertTrue(access.permitted()); assertFalse(access.mayCallDirectly())
        // The room itself still opens, and an answer without the flag does not undo it.
        result = plain
        assertIs<NodeAccess.Active>(access.refresh()); assertFalse(access.mayCallDirectly())
        assertTrue(requireNotNull(store.custody(person.pubkey, room)).callForwarding)
        val restarted = controller()
        assertFailsWith<ForwardedCallUnsupported> { restarted.refreshForCall() }
        assertFalse(restarted.mayCallDirectly()); assertTrue(restarted.permitted())
        assertEquals(0, removed + closed + unavailable)
    }
    @Test fun `forwarding holds even when it could not be saved`(): Unit = runBlocking {
        prepare(); val access = controller(); access.refresh()
        result = (result as NodeAccess.Active).copy(callForwarding = true); memory.refuse = true
        assertFailsWith<IllegalStateException> { access.refresh() }
        memory.refuse = false
        assertFailsWith<ForwardedCallUnsupported> { access.refreshForCall() }
    }
}
