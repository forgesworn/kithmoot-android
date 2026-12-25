package dev.forgesworn.kithmoot.storage

import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.protocol.buildGroupToken
import dev.forgesworn.kithmoot.session.mediaAuthorisation
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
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
    private val disk = MemoryStorage()
    private val asked = mutableListOf<Triple<String, String, NostrEvent>>()
    private val deleted = mutableSetOf<String>()
    private var liveAnswers = true

    /** A new one each time, as the app makes them: only what is stored carries over. */
    private fun ledger(own: ByteArray? = fileKey) = MediaUploadLedger(disk, { own?.copyOf() }, { now },
        deleteFile = { origin, hash, permission ->
            asked += Triple(origin, hash, permission)
            (origin == live && liveAnswers).also { if (it) deleted += hash }
        },
        deleteGroupFile = { url, permission -> asked += Triple("group", url, permission); deleted += url; true })

    private fun hash(n: Int) = n.toString(16).padStart(64, '0')
    private fun record(n: Int, origin: String = live, inRoom: String = room, key: ByteArray = deviceKey, ends: Long = now + 31_536_000) =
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

    @Test fun `a full journal lets go only of permissions nobody can use`() {
        record(1, ends = now + 60)
        for (n in 2..1_000) record(n)
        assertFailsWith<IllegalArgumentException> { record(1_001) }
        now += 61
        record(1_001)
        assertEquals(1_000, ledger().sentFrom(room))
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
