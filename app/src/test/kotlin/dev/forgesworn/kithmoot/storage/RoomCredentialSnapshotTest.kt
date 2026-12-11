package dev.forgesworn.kithmoot.storage

import dev.forgesworn.kithmoot.protocol.deriveRoom
import dev.forgesworn.kithmoot.protocol.encodeJoinUrl
import dev.forgesworn.kithmoot.session.PrimaryIdentity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class RoomCredentialSnapshotTest {
    private val disk = MemoryStorage()
    private var reads = 0
    private val rooms = RoomRepository(object : RoomStorage by disk {
        override fun read(): ByteArray? {
            reads++
            return disk.read()
        }
    })

    private fun room(seed: Byte, opened: Long): SavedRoom {
        val secret = ByteArray(32) { seed }
        val now = 1_800_000_000L
        val who = PrimaryIdentity.create(deriveRoom(secret).roomId, now + 3600, now)
        val relays = listOf("wss://fixture.invalid/")
        return SavedRoom.create(secret, who, encodeJoinUrl("https://fixture.invalid/j/", secret, relays), relays,
            "Room $seed", now, null, null).opened(opened)
    }

    @Test
    fun `one read preserves all records and the previous list order including ties and retired rooms`() {
        rooms.save(room(1, 10))
        rooms.save(room(2, 20).invitationRetired())
        rooms.save(room(3, 20))
        reads = 0
        val previous = rooms.list().mapNotNull { rooms.get(it.id) }
        assertEquals(4, reads)
        reads = 0
        val snapshot = rooms.roomsForCredentialCheck()
        assertEquals(1, reads)
        assertEquals(3, snapshot.size)
        assertEquals(previous.map { it.json }, snapshot.map { it.json })
    }

    @Test
    fun `unreadable vault still fails the entire credential check`() {
        disk.write("{}".toByteArray())
        assertFailsWith<RoomStorageException> { rooms.roomsForCredentialCheck() }
    }
}
