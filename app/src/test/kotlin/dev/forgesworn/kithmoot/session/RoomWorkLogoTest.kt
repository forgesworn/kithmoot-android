package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.account.LocalSigner
import dev.forgesworn.kithmoot.node.NodeDoor
import dev.forgesworn.kithmoot.node.NodeRoomTransport
import dev.forgesworn.kithmoot.protocol.*
import dev.forgesworn.kithmoot.relay.Filter
import dev.forgesworn.kithmoot.relay.RoomTransport
import dev.forgesworn.kithmoot.support.FakeSocketFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.delay
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import kotlin.test.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

@OptIn(ExperimentalCoroutinesApi::class)
class RoomWorkLogoTest {
    private val room = "a".repeat(64); private val key = ByteArray(32) { 9 }
    private val nextRoom = "b".repeat(64); private val nextKey = ByteArray(32) { 7 }
    private val person = PrimaryIdentity.create(room, 2_000, 100, ByteArray(32) { 1 }, ByteArray(32) { 4 })
    private val other = PrimaryIdentity.create(room, 2_000, 100, ByteArray(32) { 2 }, ByteArray(32) { 5 })
    private val image = requireNotNull(LogoImages.read(Json.parseToJsonElement(requireNotNull(javaClass
        .getResourceAsStream("/room-logo-chat-v1.json")).bufferedReader().use { it.readText() }).jsonObject
        .getValue("vectors").jsonArray.first().jsonObject.getValue("expected").jsonObject.getValue("roomLogo")))
    private val id = "0123456789abcdef0123456789abcdef"
    private val storage get() = object : AssignmentStorage {
        var data: String? = null
        override suspend fun load() = data
        override suspend fun save(encrypted: String) { data = encrypted }
    }

    private class Transport : RoomTransport {
        val incoming = MutableSharedFlow<NostrEvent>(extraBufferCapacity = 32)
        val sent = mutableListOf<NostrEvent>()
        var gate: CompletableDeferred<Unit>? = null
        val waiting = CompletableDeferred<Unit>()
        override fun publish(event: NostrEvent) { error("Unconfirmed send") }
        override fun subscribe(filters: List<Filter>) = incoming
        override suspend fun queryStored(filters: List<Filter>, timeoutMs: Long) = emptyList<NostrEvent>()
        override suspend fun publishConfirmed(event: NostrEvent, timeoutMs: Long): Boolean { sent += event; return true }
        override suspend fun publishConfirmedGuarded(event: NostrEvent, generation: Long, stillAllowed: () -> Boolean, timeoutMs: Long): Boolean {
            waiting.complete(Unit); gate?.await()
            if (!stillAllowed()) return false
            sent += event
            return true
        }
    }

    private fun control(logo: LogoImage?, at: Long = 199_500, sent: Long = at / 1000) = encodeChatEvent(
        encodeRoomLogoOp(roomLogoOp(logo, at, id)), other.participant, other.credential, room, key,
        other.deviceSecretKey, sent, channel = "control", roomLogo = RoomLogoPayload(logo),
    )

    @Test fun `a removal callback cannot overtake an earlier image callback`() = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val removalDelivered = CountDownLatch(1)
        val displayed = AtomicReference<LogoImage?>()
        val clock = AtomicLong(200_000)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val work = RoomWork(room, key, person, Transport(), storage, scope,
            now = { 200 }, nowMs = { clock.getAndIncrement() }, onRoomLogo = { record, _ ->
                if (record?.image != null) {
                    entered.countDown()
                    check(release.await(10, TimeUnit.SECONDS)) { "Image callback was not released" }
                }
                displayed.set(record?.image)
                if (record != null && record.image == null) removalDelivered.countDown()
            })
        try {
            work.open()
            val imageWrite = async(Dispatchers.Default) { work.replaceRoomLogo(image) }
            assertTrue(entered.await(5, TimeUnit.SECONDS), "Image callback must be in flight")
            val removalWrite = async(Dispatchers.Default) { work.replaceRoomLogo(null) }
            withTimeout(5_000) {
                while (work.roomLogo()?.image != null) delay(1)
            }
            // The authority has accepted removal while display of the older
            // image is still delayed. It must deliver observers in order.
            val overtook = removalDelivered.await(2, TimeUnit.SECONDS)
            release.countDown()
            withTimeout(5_000) { imageWrite.await(); removalWrite.await() }
            assertFalse(overtook, "Removal delivery overtook an older callback still in flight")
            assertNull(displayed.get(), "A delayed image must not resurrect removed artwork")
            assertNull(assertNotNull(work.roomLogo()).image)
        } finally {
            release.countDown()
            work.close()
            scope.cancel()
        }
    }

    @Test fun `received images and removals update metadata once without ordinary chat`() = runTest {
        val transport = Transport(); val changes = mutableListOf<RoomLogoRecord?>()
        val work = RoomWork(room, key, person, transport, storage, backgroundScope, now = { 200 }, onRoomLogo = { logo, _ -> changes += logo })
        work.open()
        val event = control(image)
        transport.incoming.emit(event); runCurrent()
        transport.incoming.emit(event); runCurrent()
        assertEquals(1, changes.size)
        assertEquals(image.sha256, work.roomLogo()?.image?.sha256)
        assertEquals(other.participant, changes.single()?.by)
        transport.incoming.emit(control(null, 200_000)); runCurrent()
        assertEquals(2, changes.size)
        assertNull(assertNotNull(work.roomLogo()).image)
        assertNull(decodeChatEvent(event, room, key, 200))
        work.close()
    }

    @Test fun `a strict node room accepts an inline logo and publishes its removal to the room door`() = runTest {
        val service = LocalSigner(ByteArray(32) { 6 })
        val node = assertNotNull(NodeRooms.read(
            NodeRooms.sign(ByteArray(32) { 3 }, room, "https://node.example", service.pubkey, 100, endsAt = 500).toJson(), 200,
        ))
        val sockets = FakeSocketFactory()
        val transport = NodeRoomTransport.create(node, LocalSigner(person.deviceSecretKey), NodeDoor.ROOM, sockets,
            backgroundScope, now = { 200 })
        val work = RoomWork(room, key, person, transport, storage, backgroundScope, authority = node.authority,
            ends = node.endsAt, now = { 200 }, nowMs = { 200_250 }, nodeRoom = node)
        try {
            transport.start()
            runCurrent()
            val socket = sockets.opened.single()
            socket.onSend = { frame ->
                val values = Json.parseToJsonElement(frame).jsonArray
                backgroundScope.launch {
                    when (values.first().jsonPrimitive.content) {
                        "AUTH", "EVENT" -> socket.deliverOk(NostrEvent.fromJson(values[1]).id, true)
                        "REQ" -> socket.deliverRaw("[\"EOSE\",${values[1]}]")
                    }
                }
            }
            socket.open()
            socket.deliverAuth("node room logo")
            runCurrent()
            assertEquals(setOf(node.relay), transport.connected.value)
            work.open()
            runCurrent()

            val event = encodeChatEvent(
                encodeRoomLogoOp(roomLogoOp(image, 199_500, id)), other.participant, other.credential, room, key,
                other.deviceSecretKey, 199, channel = "control", roomEnds = node.endsAt, roomLogo = RoomLogoPayload(image),
            )
            val controlFilter = deriveChatChannel(room, key, "control").id
            val controlSubscription = socket.sent.asSequence()
                .map { Json.parseToJsonElement(it).jsonArray }
                .first { frame ->
                    frame.first().jsonPrimitive.content == "REQ" &&
                        frame[2].jsonObject["#d"]?.jsonArray?.singleOrNull()?.jsonPrimitive?.content == controlFilter
                }[1].jsonPrimitive.content
            socket.deliverEvent(controlSubscription, event)
            runCurrent()
            assertEquals(image.sha256, work.roomLogo()?.image?.sha256)

            assertNull(work.replaceRoomLogo(null).image)
            val sent = NostrEvent.fromJson(Json.parseToJsonElement(socket.publishedFrames().last()).jsonArray[1])
            assertEquals(listOf("expiration", "500"), sent.tags.single { it.first() == "expiration" })
            val decoded = assertNotNull(decodeChatEvent(sent, room, key, 200, channel = "control"))
            assertNull(assertNotNull(decoded.roomLogo).image)
            assertEquals(node.relay, socket.url)
        } finally {
            work.close()
            transport.close()
        }
    }

    @Test fun `a confirmed local override and removal are immediately available`() = runTest {
        val transport = Transport(); var time = 200_250L
        val work = RoomWork(room, key, person, transport, storage, backgroundScope, now = { 200 }, nowMs = { time })
        work.open()
        val chosen = work.replaceRoomLogo(image)
        assertEquals(chosen, work.roomLogo())
        assertEquals(person.participant, chosen.by)
        val decoded = assertNotNull(decodeChatEvent(transport.sent.last(), room, key, 200, channel = "control"))
        assertEquals(time, decoded.sentAtMs)
        assertEquals(image.toJson(), decoded.roomLogo?.image?.toJson())
        time++
        work.replaceRoomLogo(null)
        assertNull(assertNotNull(work.roomLogo()).image)
        work.close()
    }

    @Test fun `a delayed write is refused when the room closes`() = runTest {
        val transport = Transport(); transport.gate = CompletableDeferred()
        val work = RoomWork(room, key, person, transport, storage, backgroundScope, now = { 200 }, nowMs = { 200_000 })
        work.open()
        val writing = async { runCatching { work.replaceRoomLogo(image) } }
        transport.waiting.await(); work.close(); transport.gate!!.complete(Unit)
        assertIs<IllegalStateException>(writing.await().exceptionOrNull())
        assertEquals(1, transport.sent.size, "Only discovery was sent; the logo was never offered")
        assertNull(work.roomLogo())
    }

    @Test fun `a delayed write cannot cross the rekey into new traffic keys`() = runTest {
        val transport = Transport(); transport.gate = CompletableDeferred()
        val work = RoomWork(room, key, person, transport, storage, backgroundScope, now = { 200 }, nowMs = { 200_000 })
        work.open()
        val writing = async { runCatching { work.replaceRoomLogo(image) } }
        transport.waiting.await(); work.rekey(nextRoom, nextKey, 1); transport.gate!!.complete(Unit)
        assertIs<IllegalStateException>(writing.await().exceptionOrNull())
        assertEquals(1, transport.sent.size)
        assertNull(work.roomLogo())
        work.close()
    }

    @Test fun `cancelling the editor before dispatch sends no logo`() = runTest {
        val transport = Transport(); transport.gate = CompletableDeferred()
        val work = RoomWork(room, key, person, transport, storage, backgroundScope, now = { 200 }, nowMs = { 200_000 })
        work.open()
        var editorOpen = true
        val writing = async { runCatching { work.replaceRoomLogo(image) { editorOpen } } }
        transport.waiting.await(); editorOpen = false; transport.gate!!.complete(Unit)
        assertIs<IllegalStateException>(writing.await().exceptionOrNull())
        assertEquals(1, transport.sent.size, "Only discovery was sent")
        assertNull(work.roomLogo()); work.close()
    }

    @Test fun `an already invalid editor does not enter publication`() = runTest {
        val transport = Transport()
        val work = RoomWork(room, key, person, transport, storage, backgroundScope, now = { 200 })
        work.open()
        assertFailsWith<IllegalStateException> { work.replaceRoomLogo(null) { false } }
        assertFalse(transport.waiting.isCompleted); assertEquals(1, transport.sent.size)
        work.close()
    }

    @Test fun `a removed epoch logo disappears and is not carried into the new epoch`() = runTest {
        val transport = Transport(); val changes = mutableListOf<RoomLogoRecord?>()
        val rekeys = mutableMapOf<Int, Long>()
        val work = RoomWork(room, key, person, transport, storage, backgroundScope, now = { 1_000 },
            rekeyedAt = { rekeys[it] }, onRoomLogo = { logo, _ -> changes += logo })
        work.open(); transport.incoming.emit(control(image, 900_000)); runCurrent()
        assertNotNull(work.roomLogo())
        rekeys[1] = 200; work.rekey(nextRoom, nextKey, 1)
        assertNull(work.roomLogo()); assertNull(changes.last())
        assertFalse(work.carryLogoIfDue())
        work.close()
    }

    @Test fun `a cached removal survives rekey and a carried copy retains its original order`() = runTest {
        val transport = Transport(); val kept = RoomLogoRecord(null, id, 100_000, 100)
        val changes = mutableListOf<Pair<RoomLogoRecord?, Int>>()
        val work = RoomWork(room, key, person, transport, storage, backgroundScope, now = { 200 },
            initialRoomLogo = kept, initialRoomLogoEpoch = 0, onRoomLogo = { logo, epoch -> changes += logo to epoch })
        work.open(); work.rekey(nextRoom, nextKey, 1)
        assertEquals(listOf(0, 1), changes.map { it.second })
        assertTrue(changes.all { it.first?.id == kept.id })
        assertTrue(work.carryLogoIfDue())
        val carried = assertNotNull(decodeChatEvent(transport.sent.last(), nextRoom, nextKey, 200,
            channel = "control", credentialRoomId = room))
        assertNull(assertNotNull(carried.roomLogo).image)
        val op = assertNotNull(decodeRoomLogoOp(carried.body))
        assertEquals(100_000, op.at); assertEquals(id, op.id); assertTrue(op.carried)
        assertFalse(work.carryLogoIfDue())
        work.close()
    }

    @Test fun `opening after rekey reports an invalidated cached seed with the current epoch`() = runTest {
        val transport = Transport(); val changes = mutableListOf<Pair<RoomLogoRecord?, Int>>()
        val kept = RoomLogoRecord(image, id, 900_000, 900)
        val work = RoomWork(room, key, person, transport, storage, backgroundScope, now = { 1_000 },
            initialEpoch = 1, initialRoomLogo = kept, initialRoomLogoEpoch = 0,
            rekeyedAt = { 200 }, onRoomLogo = { logo, epoch -> changes += logo to epoch })
        work.open()
        assertEquals(listOf<Pair<RoomLogoRecord?, Int>>(null to 1), changes)
        assertNull(work.roomLogo()); assertFalse(work.carryLogoIfDue())
        work.close()
    }
}
