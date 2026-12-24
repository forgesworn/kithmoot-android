package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.support.FakeRelay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ChatFloodGuardTest {

    @Test
    fun `bounds pre-crypto work across a 5000-event #d-tag flood, preserves valid dedup, and delivers member chat`() = runTest {
        val room = Fixtures.room()
        val relay = FakeRelay()
        val me = Fixtures.primary(room, 1, 2)
        val alice = Fixtures.primary(room, 10, 11)
        val bob = Fixtures.primary(room, 20, 21)
        val mine = session(room, me, relay)
        val stream = ChatEvents.Stream(room.roomId, room.roomKey)

        val cryptoCalls = AtomicInteger(0)
        mine.chatEventDecoder = { event, id, key, now, policy, channel, credentialRoomId, timers ->
            cryptoCalls.incrementAndGet()
            decodeChatEvent(event, id, key, now, policy, channel, credentialRoomId, timers)
        }

        mine.join()
        advanceTimeBy(1_000)
        runCurrent()

        val early = ChatEvents.v1(room, alice, stream, id = "alice-early", sentAt = 1L, text = "before flood")
        mine.onChatEvent(early)
        assertEquals(listOf("alice-early"), mine.chat.value.map { it.id })
        assertEquals(1, cryptoCalls.get())

        // Flood 5,000 bogus #d-tag events from distinct random pubkeys.
        cryptoCalls.set(0)
        for (i in 0 until 5_000) {
            val pubkey = (i + 100).toString(16).padStart(64, '0')
            val eventId = (i + 10_000).toString(16).padStart(64, '0')
            val bogus = NostrEvent(
                id = eventId,
                pubkey = pubkey,
                createdAt = 1L,
                kind = KIND_CHAT,
                tags = listOf(listOf("d", stream.id)),
                content = "bogus-$i",
                sig = "00".repeat(64),
            )
            mine.onChatEvent(bogus)
        }
        assertTrue(cryptoCalls.get() <= 128, "Expected bounded crypto work, saw ${cryptoCalls.get()}")

        // Re-delivering Alice's valid earlier event must not re-run crypto or be evicted by bogus IDs.
        cryptoCalls.set(0)
        mine.onChatEvent(early)
        assertEquals(0, cryptoCalls.get(), "Valid event dedup was evicted by bogus flood")

        // Legitimate member chat from Alice during the flood still arrives uninterrupted.
        val during = ChatEvents.v1(room, alice, stream, id = "alice-during", sentAt = 2L, text = "during flood")
        mine.onChatEvent(during)
        assertEquals(listOf("alice-early", "alice-during"), mine.chat.value.map { it.id })

        // After the 20s flood window rolls over, even a previously unseen member arrives cleanly.
        advanceTimeBy(25_000)
        runCurrent()
        val after = ChatEvents.v1(room, bob, stream, id = "bob-after", sentAt = 26L, text = "after window")
        mine.onChatEvent(after)
        assertEquals(listOf("alice-early", "alice-during", "bob-after"), mine.chat.value.map { it.id })
    }

    @Test
    fun `preserves full 500-message EOSE history burst and caps single-pubkey flood`() = runTest {
        val room = Fixtures.room()
        val relay = FakeRelay()
        val me = Fixtures.primary(room, 1, 2)
        val mine = session(room, me, relay)
        val stream = ChatEvents.Stream(room.roomId, room.roomKey)

        val cryptoCalls = AtomicInteger(0)
        mine.chatEventDecoder = { event, id, key, now, policy, channel, credentialRoomId, timers ->
            cryptoCalls.incrementAndGet()
            decodeChatEvent(event, id, key, now, policy, channel, credentialRoomId, timers)
        }

        mine.join()
        advanceTimeBy(1_000)
        runCurrent()

        // 500 valid messages across 25 members (20 each).
        for (memberIndex in 0 until 25) {
            val sender = Fixtures.primary(room, 40 + memberIndex * 2, 41 + memberIndex * 2)
            for (msgIndex in 0 until 20) {
                val ev = ChatEvents.v1(
                    room,
                    sender,
                    stream,
                    id = "hist-$memberIndex-$msgIndex",
                    sentAt = 1L + memberIndex,
                    text = "history $memberIndex-$msgIndex",
                )
                mine.onChatEvent(ev)
            }
        }
        assertEquals(500, mine.chat.value.size)

        // Single attacker pubkey sends 5,000 bogus #d-tag events.
        cryptoCalls.set(0)
        val attackerKey = Schnorr.publicKeyHex(Fixtures.key(200))
        for (i in 0 until 5_000) {
            val bogus = NostrEvent(
                id = (i + 50_000).toString(16).padStart(64, '0'),
                pubkey = attackerKey,
                createdAt = 1L,
                kind = KIND_CHAT,
                tags = listOf(listOf("d", stream.id)),
                content = "spam-$i",
                sig = "11".repeat(64),
            )
            mine.onChatEvent(bogus)
        }
        assertTrue(cryptoCalls.get() <= 8, "Expected <= 8 crypto calls for single attacker, saw ${cryptoCalls.get()}")
    }
}
