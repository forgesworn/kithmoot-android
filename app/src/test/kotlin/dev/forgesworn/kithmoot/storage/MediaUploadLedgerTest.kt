package dev.forgesworn.kithmoot.storage

import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.protocol.buildGroupToken
import dev.forgesworn.kithmoot.session.mediaAuthorisation
import dev.forgesworn.kithmoot.session.sentFileDeletionEnds
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The queue of files this phone asks servers to delete, against servers that answer, refuse and are not there. */
class MediaUploadLedgerTest {
    private val room = "aa".repeat(32)
    private val other = "bb".repeat(32)
    private val dead = "https://gone.example"
    private val live = "https://files.example"
    private val deviceKey = Entropy.bytes(32)
    private val fileKey = Entropy.bytes(32)
    private var now = 1_800_000_000L
    private val disk = CountingStorage()
    private var mostBytes = MediaUploadLedger.MOST_BYTES
    private var schedule = MediaUploadLedger.Schedule()
    private val asked = mutableListOf<Triple<String, String, NostrEvent>>()
    private val deleted = mutableSetOf<String>()
    private var liveAnswers = true

    /** A new one each time, as the app makes them: only what is stored carries over. */
    private fun ledger(own: ByteArray? = fileKey) = MediaUploadLedger(disk, { own?.copyOf() }, { now }, mostBytes = mostBytes, schedule = schedule,
        deleteFile = { origin, hash, permission ->
            asked += Triple(origin, hash, permission)
            (origin == live && liveAnswers).also { if (it) deleted += hash }
        },
        deleteGroupFile = { url, permission -> asked += Triple("group", url, permission); deleted += url; true })

    private fun hash(n: Int) = n.toString(16).padStart(64, '0')
    private fun record(n: Int, origin: String = live, inRoom: String = room, key: ByteArray = deviceKey, ends: Long = sentFileDeletionEnds(now, null)) =
        ledger().record(inRoom, origin, hash(n), mediaAuthorisation("delete", hash(n), origin, key, now, ends))
    /** What the app does every few seconds while it runs. */
    private fun run(seconds: Long, own: ByteArray? = fileKey) = runBlocking { val end = now + seconds; while (now < end) { now += 15; ledger(own).retry() } }

    @Test fun `eight files on a server that has gone do not hold up the others`() {
        for (n in 1..8) record(n, dead)
        record(9)
        ledger().due(room = room)
        run(300)
        assertEquals(setOf(hash(9)), deleted)
    }

    @Test fun `a server that does not answer is asked less and less often, and still asked`() {
        record(1)
        liveAnswers = false
        ledger().due(room = room)
        run(86_400)
        assertTrue(asked.size in 10..40, "asked ${asked.size} times in a day")
        liveAnswers = true
        run(86_400)
        assertEquals(setOf(hash(1)), deleted)
        val before = asked.size
        run(86_400)
        assertEquals(before, asked.size, "a file that has gone is not asked about again")
    }

    @Test fun `a permission that has run out is dropped unless the file key can sign a new one`() {
        record(1, dead, ends = now + 60)
        record(2, ends = now + 60, key = fileKey)
        now += 3_600
        assertEquals(1, ledger().sentFrom(room), "only a file that can still be asked for is counted")
        assertEquals(1, ledger().due(room = room))
        run(600)
        assertEquals(listOf(hash(2)), asked.map { it.second })
        assertEquals(setOf(hash(2)), deleted)
    }

    @Test fun `counts and deletes one room's files and no other's`() {
        record(1); record(2); record(3, inRoom = other)
        assertEquals(2, ledger().sentFrom(room))
        assertEquals(2, ledger().due(room = room))
        assertEquals(0, ledger().sentFrom(room))
        run(300)
        assertEquals(setOf(hash(1), hash(2)), deleted)
        assertEquals(1, ledger().sentFrom(other))
    }

    @Test fun `leaves a file that a waiting message still needs`() {
        record(1); record(2)
        assertEquals(1, ledger().due(room = room, keep = setOf(hash(2))))
        run(300)
        assertEquals(setOf(hash(1)), deleted)
        assertEquals(1, ledger().sentFrom(room))
    }

    /** Room for [files] files like the one [record] writes, and not for one more. */
    private fun roomFor(files: Int) {
        val before = disk.value; disk.value = null
        record(0xfff); val row = disk.value!!.size - 2
        disk.value = before; schedule = MediaUploadLedger.Schedule()
        mostBytes = 2 + files * row + (files - 1)
    }
    private fun held() = disk.value!!.toString(Charsets.UTF_8).let { text -> Regex("\"hash\":\"([0-9a-f]{64})\"").findAll(text).map { it.groupValues[1].toInt(16) }.toList() }

    @Test fun `a full list never stops a file being sent, and lets go of the oldest`() {
        roomFor(3)
        for (n in 1..5) record(n)
        assertEquals(listOf(3, 4, 5), held())
        assertTrue(disk.value!!.size <= mostBytes)
    }

    @Test fun `a full list lets go first of a permission nobody can use, and of no more than it must`() {
        roomFor(4)
        record(1); record(2, ends = now + 60); record(3, ends = now + 60); record(4)
        now += 61
        record(5)
        assertEquals(listOf(1, 3, 4, 5), held())
    }

    @Test fun `files somebody asked to delete outlast the ones nobody did`() {
        roomFor(3)
        record(1, dead); record(2); ledger().due(hash = hash(1))
        for (n in 3..6) record(n)
        assertTrue(1 in held(), "a delete somebody asked for is still owed")
        assertTrue(6 in held())
    }

    @Test fun `files in a room that ends outlast older and newer ones in rooms that do not`() {
        roomFor(3)
        val ends = now + 7L * 86_400
        record(1, inRoom = other, ends = sentFileDeletionEnds(now, ends))
        for (n in 2..6) record(n)
        assertEquals(listOf(1, 5, 6), held())
        // Its self-destruct still finds the file.
        assertEquals(1, ledger().due(room = other))
    }

    @Test fun `with only owed deletes left, the one that failed most makes way`() {
        roomFor(2)
        record(1, dead); record(2)
        liveAnswers = false
        ledger().due(hash = hash(1)); run(3_600); ledger().due(hash = hash(2))
        record(3)
        assertEquals(listOf(2, 3), held())
    }

    @Test fun `a file on its way is never let go`() {
        roomFor(2)
        ledger().begin(hash(1))
        try {
            record(1)
            for (n in 2..5) record(n)
            assertEquals(listOf(1, 5), held())
        } finally { ledger().finish(hash(1)) }
    }

    @Test fun `long addresses count for what they take, not as one file each`() {
        mostBytes = 20_000
        for (n in 1..40) {
            val url = "https://node.example/${"room/".repeat(60)}${hash(n)}"
            ledger().recordGroup(room, url, hash(n), buildGroupToken("delete", hash(n), "node.example", now, deviceKey, target = url))
            assertTrue(disk.value!!.size <= mostBytes)
        }
        assertEquals(40, held().last())
        assertFalse(1 in held())
    }

    @Test fun `the real list holds more than two thousand files`() {
        val row = run { record(1); disk.value!!.size }
        assertTrue(mostBytes / row > 2_000, "one file takes $row bytes")
    }

    @Test fun `looking for something to delete reads the list only when something is due`() {
        for (n in 1..3) record(n)
        runBlocking { ledger().retry() }
        val before = disk.reads
        run(3_600)
        assertEquals(before, disk.reads, "240 looks with nothing due")
        ledger().due(hash = hash(2))
        run(300)
        assertEquals(setOf(hash(2)), deleted)
        val after = disk.reads
        run(3_600)
        assertEquals(after, disk.reads, "nothing is due again")
    }

    @Test fun `a restart still finds what was already due`() {
        record(1)
        ledger().due(room = room)
        schedule = MediaUploadLedger.Schedule()
        run(300)
        assertEquals(setOf(hash(1)), deleted)
    }

    @Test fun `a list that could not be saved is read again`() {
        record(1)
        runBlocking { ledger().retry() }
        disk.failWrites = true
        runCatching { ledger().due(room = room) }
        disk.failWrites = false
        val before = disk.reads
        runBlocking { ledger().retry() }
        assertTrue(disk.reads > before)
    }

    @Test fun `nothing is deleted until somebody asks`() {
        record(1)
        run(86_400)
        assertEquals(emptyList(), asked)
        assertEquals(1, ledger().sentFrom(room))
    }

    @Test fun `a group file older than its week is deleted with a permission signed now`() {
        val url = "https://node.example/${hash(1)}"
        fun token() = buildGroupToken("delete", hash(1), "node.example", now, deviceKey, target = url)
        ledger().recordGroup(room, url, hash(1), token())
        now += 30L * 86_400
        val later = "https://node.example/${hash(2)}"
        ledger().recordGroup(other, later, hash(2), buildGroupToken("delete", hash(2), "node.example", now, deviceKey, target = later))
        assertEquals(1, ledger().sentFrom(room))
        assertEquals(1, ledger().due(room = room, renew = { _, _ -> token() }))
        run(300)
        assertEquals(setOf(url), deleted)
        assertEquals(Schnorr.publicKeyHex(deviceKey), asked.single().third.pubkey)
    }
}

private class CountingStorage : RoomStorage {
    private val disk = MemoryStorage()
    var reads = 0
    var value by disk::value
    var failWrites by disk::failWrites
    override fun read(): ByteArray? { reads++; return disk.read() }
    override fun write(value: ByteArray) = disk.write(value)
    override fun reset() = disk.reset()
}
