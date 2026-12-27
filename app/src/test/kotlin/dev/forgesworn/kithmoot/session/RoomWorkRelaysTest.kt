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
        assertEquals(RoomRelaysAsked.EVERYONE, work().askRoomToUse(asked)); runCurrent()
        assertEquals(listOf(asked), got)
    }

    @Test fun nobodyElseCanPostOne() = runTest {
        var moved = false
        assertFailsWith<IllegalArgumentException> { work().askRoomToUse(record(150, "wss://nostr.data.haus", key = Entropy.bytes(32)), adopt = { moved = true }) }
        assertFalse(moved)
        assertTrue(events.replayCache.isEmpty())
    }

    @Test fun anUnconfirmedPostSaysSo() = runTest {
        confirms = false
        var moved = false
        assertEquals(RoomRelaysAsked.NOBODY, work().askRoomToUse(record(150, "wss://nostr.data.haus"), adopt = { moved = true }) { error("Nothing was sent to look for") })
        assertTrue(moved, "This phone still uses the relay it was told to")
    }

    /** Moving first would let the relay being added answer for the whole
     *  room, when nobody else is reading it yet. */
    @Test fun theRoomIsAskedBeforeThisPhoneUsesTheRelay() = runTest {
        val order = mutableListOf<String>()
        val asked = work().askRoomToUse(record(150, "wss://nostr.data.haus"), adopt = { order += "adopted" }) { id ->
            assertEquals(listOf(id), events.replayCache.map { it.id })
            order += "heard"; true
        }
        assertEquals(RoomRelaysAsked.EVERYONE, asked)
        assertEquals(listOf("heard", "adopted"), order)
    }

    @Test fun aRelayOnlyThisPhoneUsesIsNotEverybody() = runTest {
        var moved = false
        assertEquals(RoomRelaysAsked.SOME, work().askRoomToUse(record(150, "wss://nostr.data.haus"), adopt = { moved = true }) { false })
        assertTrue(moved)
    }
}
