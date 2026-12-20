package dev.forgesworn.kithmoot.mls

import dev.forgesworn.kithmoot.storage.MemoryStorage
import dev.forgesworn.kithmoot.storage.RoomStorage
import java.nio.ByteBuffer
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VmlsRoomHistoryTest {
    private val alice = "aa".repeat(32)
    private val bob = "bb".repeat(32)
    private val session = "12".repeat(32)
    private val other = "34".repeat(32)
    private val storage = MemoryStorage()
    private val mine = VmlsMessageView(true, alice, "First", 12)
    private val theirs = VmlsMessageView(false, bob, "Café ☕", 13)

    private fun open(persona: String = alice, id: String = session) = VmlsRoomHistory(persona, id) { storage }

    @Test fun `only a live Admin2 room with the selected storage can reopen history`() {
        val legacy = VmlsRoom(alice, session, "Test", other, VmlsRole.GUEST, joined = true)
        val opened = legacy.copy(admin2 = true)
        val saved = VmlsRoomStore(MemoryStorage())
        saved.put(opened)
        val restored = checkNotNull(saved.room(alice, session))
        assertFalse(restored.admin2)
        val selected = VmlsRoomHistory.forRoom(opened) { _, _ -> storage }
        selected.append(listOf(mine))
        assertEquals(VmlsHistoryMode.LOCAL, selected.snapshot.mode)
        for (room in listOf(legacy, restored)) {
            val preview = VmlsRoomHistory.forRoom(room) { _, _ -> error("preview touched the history file") }
            assertEquals(VmlsHistoryMode.MEMORY, preview.snapshot.mode)
            assertTrue(preview.snapshot.messages.isEmpty())
            preview.append(listOf(theirs))
        }
        assertEquals(VmlsHistoryMode.MEMORY, VmlsRoomHistory.forRoom(opened, null).snapshot.mode)
        assertEquals(listOf(mine), VmlsRoomHistory.forRoom(opened) { _, _ -> storage }.snapshot.messages)
    }

    @Test fun `cancellation after a released message persists it once without starting an update`() = runBlocking {
        val events = ReleasedRoomEvents()
        var finished = 0
        val first = launch {
            events.collectRound<Unit>({
                events.add(listOf(theirs))
                awaitCancellation()
            }) { released ->
                yield()
                open().append(released.filterIsInstance<VmlsMessageView>())
            }
            finished++
        }
        yield()
        first.cancelAndJoin()
        assertTrue(first.isCancelled)
        assertEquals(0, finished)
        assertEquals(listOf(theirs), open().snapshot.messages)
        events.collectRound({ events.add(listOf(mine)) }) { released ->
            open().append(released.filterIsInstance<VmlsMessageView>())
        }
        finished++
        assertEquals(1, finished)
        assertEquals(listOf(theirs, mine), open().snapshot.messages)
    }

    @Test fun `cancellation as round returns persists once and skips follow up work`() = runBlocking {
        val events = ReleasedRoomEvents()
        var followedUp = false
        val job = launch {
            events.collectRound({
                events.add(listOf(theirs))
                cancel()
            }) { released ->
                yield()
                open().append(released.filterIsInstance<VmlsMessageView>())
            }
            followedUp = true
        }
        job.join()
        assertTrue(job.isCancelled)
        assertFalse(followedUp)
        assertEquals(listOf(theirs), open().snapshot.messages)
        events.collectRound({ }) { error("Already persisted") }
    }

    @Test fun `one box cannot carry callbacks between rooms`() = runBlocking {
        val events = ReleasedRoomEvents()
        events.collectRound({ events.add(listOf(theirs)) }) { released ->
            open().append(released.filterIsInstance<VmlsMessageView>())
        }
        assertFailsWith<IllegalStateException> { events.add(listOf(theirs)) }
        events.collectRound({ events.add(listOf(mine)) }) { released ->
            assertEquals(listOf<Any>(mine), released)
        }
        assertEquals(listOf(theirs), open().snapshot.messages)
    }

    @Test fun `a single oversized decoded message cannot erase the existing window`() {
        val oversized = String(ByteArray(400 * 1024) { 0xff.toByte() }, Charsets.UTF_8)
        open().append(listOf(mine))
        open().append(listOf(theirs.copy(body = oversized)))
        assertEquals(listOf(mine), open().snapshot.messages)
        open().append(listOf(theirs.copy(body = oversized), theirs))
        assertEquals(listOf(mine, theirs), open().snapshot.messages)
    }

    @Test fun `reopen preserves both directions order timestamp and legitimate repeated text`() {
        assertTrue(open().snapshot.messages.isEmpty())
        assertNull(storage.value)
        open().append(listOf(mine, theirs))
        open().append(listOf(theirs))
        val restored = open().snapshot
        assertEquals(VmlsHistoryMode.LOCAL, restored.mode)
        assertEquals(listOf(mine, theirs, theirs), restored.messages)
        storage.reset()
        assertTrue(open().snapshot.messages.isEmpty())
    }

    @Test fun `account and session have distinct aliases and neither accepts a swapped record`() {
        assertNotEquals(VmlsRoomHistory.alias(alice, session), VmlsRoomHistory.alias(bob, session))
        assertNotEquals(VmlsRoomHistory.alias(alice, session), VmlsRoomHistory.alias(alice, other))
        assertFalse(alice in VmlsRoomHistory.alias(alice, session))
        assertFailsWith<IllegalArgumentException> { VmlsRoomHistory.alias(alice, "") }
        open().append(listOf(theirs))
        val original = storage.value!!.copyOf()
        for (room in listOf(open(bob), open(id = other))) {
            assertEquals(VmlsHistoryMode.UNAVAILABLE, room.snapshot.mode)
            assertTrue(room.snapshot.messages.isEmpty())
            room.append(listOf(theirs.copy(body = "later")))
            assertContentEquals(original, storage.value)
        }
    }

    @Test fun `at the count limit new messages replace only the oldest ones`() {
        val all = (0..514).map { mine.copy(at = it.toLong()) }
        open().append(all.take(512))
        assertEquals(all.take(512), open().snapshot.messages)
        open().append(all.drop(512))
        assertEquals(all.drop(3), open().snapshot.messages)
    }

    @Test fun `the byte limit measures UTF-8 and never cuts a message`() {
        val large = theirs.copy(body = "🍎".repeat(262143))
        val pair = mine.copy(body = "éé")
        open().append(listOf(large, pair))
        assertEquals(listOf(large, pair), open().snapshot.messages)
        open().append(listOf(mine.copy(body = "x")))
        assertEquals(listOf(pair, mine.copy(body = "x")), open().snapshot.messages)
        val exact = theirs.copy(body = "x".repeat(1024 * 1024))
        open().append(listOf(exact))
        assertEquals(listOf(exact), open().snapshot.messages)
    }

    @Test fun `a failed write leaves the durable window intact and a later append catches up once`() {
        val room = open()
        room.append(listOf(mine))
        storage.failWrites = true
        room.append(listOf(theirs))
        assertEquals(VmlsHistoryMode.UNAVAILABLE, room.snapshot.mode)
        assertEquals(listOf(mine, theirs), room.snapshot.messages)
        assertEquals(listOf(mine), open().snapshot.messages)
        storage.failWrites = false
        room.append(listOf(mine))
        assertEquals(VmlsHistoryMode.LOCAL, room.snapshot.mode)
        assertEquals(listOf(mine, theirs, mine), open().snapshot.messages)
    }

    @Test fun `bad version count direction length UTF-8 truncation and trailing bytes never get overwritten`() {
        open().append(listOf(theirs))
        val bytes = storage.value!!
        val bad = listOf(
            bytes.copyOf().apply { this[3] = 2 },
            bytes.copyOf().apply { ByteBuffer.wrap(this).putInt(68, Int.MAX_VALUE) },
            bytes.copyOf().apply { this[72] = 2 },
            bytes.copyOf().apply { ByteBuffer.wrap(this).putInt(113, Int.MAX_VALUE) },
            bytes.copyOf().apply { this[lastIndex] = 0xff.toByte() },
            bytes.copyOf(bytes.size - 1), bytes + 0.toByte(), ByteArray(VmlsRoomHistory.MAX_ENCODING + 1),
        )
        for (invalid in bad) {
            storage.value = invalid
            val held = open()
            assertEquals(VmlsHistoryMode.UNAVAILABLE, held.snapshot.mode)
            assertTrue(held.snapshot.messages.isEmpty())
            held.append(listOf(mine))
            assertContentEquals(invalid, storage.value)
        }
    }

    @Test fun `temporary plaintext returned by or passed to storage is cleared`() {
        var written: ByteArray? = null
        var read: ByteArray? = null
        val spy = object : RoomStorage by storage {
            override fun read() = storage.read().also { read = it }
            override fun write(value: ByteArray) { written = value; storage.write(value) }
        }
        VmlsRoomHistory(alice, session) { spy }.append(listOf(theirs))
        assertTrue(written!!.all { it == 0.toByte() })
        assertEquals(listOf(theirs), VmlsRoomHistory(alice, session) { spy }.snapshot.messages)
        assertTrue(read!!.all { it == 0.toByte() })
    }

    @Test fun `a build without local storage retains only the last 200 messages in this process`() {
        val room = VmlsRoomHistory(alice, session, null)
        val all = (0..201).map { mine.copy(at = it.toLong()) }
        room.append(all)
        assertEquals(VmlsHistoryMode.MEMORY, room.snapshot.mode)
        assertEquals(all.takeLast(200), room.snapshot.messages)
        assertTrue(VmlsRoomHistory(alice, session, null).snapshot.messages.isEmpty())
    }
}
