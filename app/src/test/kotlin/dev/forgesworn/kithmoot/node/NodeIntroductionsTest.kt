package dev.forgesworn.kithmoot.node

import dev.forgesworn.kithmoot.account.LocalSigner
import dev.forgesworn.kithmoot.protocol.NodeRooms
import dev.forgesworn.kithmoot.storage.RoomStorage
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.*

class NodeIntroductionsTest {
    private val now = 1_900_000_000L
    private val root = ByteArray(32) { 3 }
    private val sponsor = LocalSigner(ByteArray(32) { 2 })
    private val applicant = LocalSigner(ByteArray(32) { 4 }).pubkey
    private val service = LocalSigner(ByteArray(32) { 5 }).pubkey

    private fun room(id: String = "ee".repeat(32), endsAt: Long? = null) = requireNotNull(
        NodeRooms.read(NodeRooms.sign(root, id, "https://node.example", service, now, endsAt).toJson(), now),
    )

    @Test fun webBotEnvelopeAndAndroidRoundTrip() = runBlocking<Unit> {
        val fixture = checkNotNull(javaClass.getResourceAsStream("/node-introduction-web-vector.json"))
            .bufferedReader().use { Json.parseToJsonElement(it.readText()).jsonObject }
        val node = requireNotNull(NodeRooms.read(fixture.getValue("descriptor"), now))
        val envelope = fixture.getValue("envelope").jsonPrimitive.content
        val read = assertNotNull(NodeIntroductionWire.open(node, root, envelope))
        assertEquals(fixture.getValue("sponsor").jsonPrimitive.content, read.sponsor)
        assertEquals(applicant, read.applicant)
        assertTrue(read.bot)
        assertFalse(read.active(now + 3600))
        assertNull(NodeIntroductionWire.open(room("ff".repeat(32), now + 3600), root, envelope))
        assertNull(NodeIntroductionWire.open(node, ByteArray(32) { 8 }, envelope))

        val created = NodeIntroductionWire.create(node, sponsor, applicant, now, false)
        assertFalse(assertNotNull(NodeIntroductionWire.open(node, root, created)).bot)
        assertFailsWith<IllegalArgumentException> { NodeIntroductionWire.create(room(), sponsor, applicant, now, true) }
    }

    @Test fun keeperRechecksScopeExpiryAndCurrentGroup() = runBlocking {
        val node = room()
        val envelope = NodeIntroductionWire.create(node, sponsor, applicant, now, false)
        val memory = Memory()
        var members = listOf(sponsor.pubkey)
        val store = NodeIntroductions(memory, node) { if (it == "group") members else emptyList() }
        assertFailsWith<IllegalArgumentException> { store.add(envelope, root, now) { true } }
        val group = NodeSponsors(group = NodeSponsorGroup("group", members))
        store.saveSponsors(store.sponsors(), group, root, now) { true }
        assertTrue(store.add(envelope, root, now) { true })
        assertFalse(store.add(envelope, root, now) { true })
        assertEquals(applicant, store.list(root, now).single().applicant)
        assertFalse(memory.bytes!!.decodeToString().contains(applicant))
        assertFailsWith<IllegalStateException> { store.add(envelope, root, now) { false } }
        assertTrue(store.list(root, now + 86400).isEmpty())
        members = listOf(applicant)
        assertTrue(store.list(root, now).isEmpty())
        assertFailsWith<IllegalArgumentException> { store.saveSponsors(group, group, root, now) { true } }
        store.forget()
        assertNull(memory.bytes)
    }

    private class Memory : RoomStorage {
        var bytes: ByteArray? = null
        override fun read() = bytes?.copyOf()
        override fun write(value: ByteArray) { bytes = value.copyOf() }
        override fun reset() { bytes = null }
    }
}
