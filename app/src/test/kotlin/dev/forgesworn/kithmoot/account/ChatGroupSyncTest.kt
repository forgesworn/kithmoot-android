package dev.forgesworn.kithmoot.account

import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.relay.Filter
import dev.forgesworn.kithmoot.relay.RoomTransport
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Test
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class ChatGroupSyncTest {
    private val signer = LocalSigner(ByteArray(32) { 1 })
    private val today = 1796745600000L
    private class Store : ProjectStorage {
        var data: String? = null
        override suspend fun acquire() = Unit
        override suspend fun release() = Unit
        override suspend fun load() = data
        override suspend fun save(value: String) { data = value }
    }
    private class Relay : RoomTransport {
        val events = MutableSharedFlow<NostrEvent>(replay = 64)
        var accepted = true
        override fun publish(event: NostrEvent) = error("Sync requires acknowledgement")
        override fun subscribe(filters: List<Filter>) = events
        override suspend fun publishConfirmedGuarded(event: NostrEvent, generation: Long, stillAllowed: () -> Boolean, timeoutMs: Long): Boolean {
            if (!accepted || !stillAllowed()) return false
            events.emit(event)
            return true
        }
    }

    @Test fun concurrentMovesAndPinTombstonesSurviveReload() = runTest {
        val relay = Relay()
        val a = Store()
        val b = Store()
        val chatA = "1".repeat(64)
        val chatB = "2".repeat(64)
        var first = ChatLayout()
        var second = ChatLayout()
        val left = ChatGroupSync(signer, a, relay, backgroundScope, { true }, { true }, { first = it }, {}, { today })
        val right = ChatGroupSync(signer, b, relay, backgroundScope, { true }, { true }, { second = it }, {}, { today })
        backgroundScope.launch { left.run() }
        backgroundScope.launch { right.run() }
        runCurrent()
        left.change(ChatGroupEdit.Save(null, "Friends", "#19324d", "#e0f0fc"))
        runCurrent()
        assertEquals(first.groups, second.groups)
        val group = first.groups.single().id
        assertEquals("#19324d", second.groups.single().background)
        relay.accepted = false
        left.change(ChatGroupEdit.Move(chatA, group))
        right.change(ChatGroupEdit.Move(chatB, group))
        right.change(ChatGroupEdit.Pin(chatA, false))
        runCurrent()
        assertTrue(first.waiting)
        assertFalse(second.pins.getValue(chatA))
        relay.accepted = true
        testScheduler.advanceTimeBy(30_000)
        runCurrent()
        assertEquals(mapOf(chatA to group, chatB to group), first.moves)
        assertEquals(first.moves, second.moves)
        assertFalse(first.pins.getValue(chatA))
        left.change(ImportChatPins(setOf(chatA)))
        runCurrent()
        assertFalse(first.pins.getValue(chatA))
        val output = java.io.File("build/interop/chat-groups-android.json")
        output.parentFile.mkdirs()
        output.writeText(JsonArray(relay.events.replayCache.map { it.toJson() }).toString())
        for (event in relay.events.replayCache) {
            assertEquals(30078, event.kind)
            assertFalse(event.tags.flatten().any { it == chatA || it == chatB || it == group })
            assertFalse(event.content.contains("Friends"))
        }
    }

    @Test fun readsBrowserSignedGroupAndAppearance() = runTest {
        val fixture = javaClass.getResourceAsStream("/chat-groups-web.json")!!.bufferedReader().use { Json.parseToJsonElement(it.readText()).jsonObject }
        val relay = Relay()
        relay.events.emit(NostrEvent.fromJson(fixture.getValue("event")))
        var loaded = ChatLayout()
        val listener = ChatGroupSync(signer, Store(), relay, backgroundScope, { true }, { true }, { loaded = it }, {}, { today })
        backgroundScope.launch { listener.run() }
        runCurrent()
        val group = loaded.groups.single()
        assertEquals("Forest café", group.name)
        assertEquals("#123456", group.background)
        assertEquals("#f0f0f0", group.text)
    }

    @Test fun newGroupMovesBothChatsAndKeepsThePinOnTheOtherDevice() = runTest {
        val a = "a".repeat(64)
        val b = "b".repeat(64)
        val relay = Relay()
        var first = ChatLayout()
        var second = ChatLayout()
        val author = ChatGroupSync(signer, Store(), relay, backgroundScope, { true }, { true }, { first = it }, {}, { today })
        val listener = ChatGroupSync(signer, Store(), relay, backgroundScope, { true }, { true }, { second = it }, {}, { today })
        backgroundScope.launch { author.run() }
        backgroundScope.launch { listener.run() }
        runCurrent()
        author.change(ChatGroupEdit.Save(null, "Previous"))
        runCurrent()
        author.change(ChatGroupEdit.Move(a, first.groups.single().id))
        author.change(ChatGroupEdit.Pin(a, true))
        author.change(ChatGroupEdit.Save(null, "Together", chats = setOf(a, b)))
        runCurrent()
        assertEquals(listOf("Previous", "Together"), second.groups.map { it.name })
        val group = second.groups.last().id
        assertEquals(mapOf(a to group, b to group), second.moves)
        assertEquals(mapOf(a to true), second.pins)
    }
}
