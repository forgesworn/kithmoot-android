package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.protocol.*
import dev.forgesworn.kithmoot.relay.Filter
import dev.forgesworn.kithmoot.relay.RoomTransport
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*

/** The room's owner adding a relay for everybody, from this phone to a member's. */
@OptIn(ExperimentalCoroutinesApi::class)
class RoomWorkRelaysTest {
    private val secret = Entropy.bytes(32)
    private val room = deriveRoom(secret)
    private val host = createRoomInvitation(true)
    private val events = MutableSharedFlow<NostrEvent>(replay = 8)
    private var confirms = true
    private val transport = object : RoomTransport {
        override fun publish(event: NostrEvent) { events.tryEmit(event) }
        override fun subscribe(filters: List<Filter>) = events
        override suspend fun queryStored(filters: List<Filter>, timeoutMs: Long) = emptyList<NostrEvent>()
        override suspend fun publishConfirmed(event: NostrEvent, timeoutMs: Long) = confirms.also { if (it) publish(event) }
    }
    private fun TestScope.work(got: (RoomRelaysRecord) -> Unit = {}) = RoomWork(room.roomId, room.roomKey,
        PrimaryIdentity.create(room.roomId, 1000, 100), transport,
        object : AssignmentStorage { override suspend fun load(): String? = null; override suspend fun save(encrypted: String) {} },
        backgroundScope, now = { 200L }, authority = host.invitation.canonicalInviter, onRoomRelays = { record, _ -> got(record) })
    private fun record(version: Long, vararg relays: String, key: ByteArray = host.inviterSecretKey) =
        canonicalRoomRelays(relays.toList()).let { RoomRelaysRecord(it, version, signRoomRelays(room.roomId, version, it, key)) }

    @Test fun aMemberTakesTheOwnersList() = runTest {
        val got = mutableListOf<RoomRelaysRecord>()
        val member = work { got += it }
        member.open(); runCurrent()
        val asked = record(150, "wss://nostr.data.haus")
        assertTrue(work().postRoomRelays(asked)); runCurrent()
        assertEquals(listOf(asked), got)
    }

    @Test fun nobodyElseCanPostOne() = runTest {
        assertFailsWith<IllegalArgumentException> { work().postRoomRelays(record(150, "wss://nostr.data.haus", key = Entropy.bytes(32))) }
        assertTrue(events.replayCache.isEmpty())
    }

    @Test fun anUnconfirmedPostSaysSo() = runTest {
        confirms = false
        assertFalse(work().postRoomRelays(record(150, "wss://nostr.data.haus")))
    }
}
