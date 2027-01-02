package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.protocol.*
import dev.forgesworn.kithmoot.relay.*
import dev.forgesworn.kithmoot.storage.RoomStorage
import dev.forgesworn.kithmoot.support.FakeRelay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class PreparedRoomChatTest {
    @Test fun retainedLongTextWaitsForAnInternetRouteWithoutBlockingShortMessages() = runTest {
        val room = Fixtures.room()
        val owner = Fixtures.primary(room, 1, 2)
        val relay = FakeRelay()
        val outbox = PendingChatOutbox(Store(), room.roomId, owner.participant, owner.devicePubkey, io = kotlin.coroutines.EmptyCoroutineContext)
        val first = RoomSession(room, owner, relay.transport(), backgroundScope, timing = Fixtures.QUIET, now = { 100L })
        first.join(); advanceTimeBy(1_000); runCurrent()
        val prompt = "Original prompt. ".repeat(1_500)
        val prepared = requireNotNull(first.prepareChatForSend(prompt))
        first.leave()
        outbox.retainPrepared(prepared.pending)
        val constrained = RoomSession(room, owner, relay.transport(), backgroundScope, timing = Fixtures.QUIET,
            now = { 101L }, chatOutbox = outbox, constrainedChatTransport = true)
        constrained.join(); advanceTimeBy(1_000); runCurrent()
        assertFailsWith<IllegalArgumentException> { constrained.prepareChatForSend(prompt) }
        assertFailsWith<IllegalArgumentException> { constrained.sendPreparedChatConfirmed(prepared) { true } }
        assertTrue(constrained.sendChatDurable("Short message"))
        assertEquals(prompt, outbox.items().single().text)
        constrained.leave()
        val reopened = RoomSession(room, owner, relay.transport(), backgroundScope, timing = Fixtures.QUIET,
            now = { 102L }, chatOutbox = outbox)
        reopened.join(); advanceTimeBy(1_000); runCurrent()
        reopened.retryPendingChat(pressed = true)
        assertTrue(outbox.items().isEmpty())
        reopened.leave()
    }

    @Test fun aPastedPromptSurvivesSignSaveReopenAndReplayWithoutAFileServer() = runTest {
        val room = Fixtures.room()
        val owner = Fixtures.primary(room, 1, 2)
        val relay = FakeRelay()
        val live = RoomSession(room, owner, relay.transport(), backgroundScope,
            timing = Fixtures.QUIET, now = { 100L })
        live.join(); advanceTimeBy(1_000); runCurrent()
        val prompt = "  " + "print('🦊')\n".repeat(2_000) + "END  \n"
        val prepared = requireNotNull(live.prepareChatForSend(prompt))
        val restored = preparedRoomChatFromJson(prepared.toJson())
        assertEquals(prompt, restored.pending.text)
        val event = restored.pending.event
        assertEquals(prepared.pending.event.id, event.id)
        assertTrue(event.toJson().toString().encodeToByteArray().size < 65_536)
        val message = assertNotNull(decodeChatEvent(event, room.roomId, room.roomKey, 100))
        assertEquals(prompt, message.body)
        assertTrue(message.attachments.isEmpty())
        assertFailsWith<IllegalArgumentException> { live.prepareChatForSend("a".repeat(MAX_INLINE_CHAT_BYTES + 1)) }
        live.leave()
    }

    @Test fun `recording confirmation waits for the advertised quiet cadence`() = runTest {
        val room = Fixtures.room(); val owner = Fixtures.primary(room, 1, 2)
        var observedTimeout = 0L
        val relay = FakeRelay()
        val transport = object : RoomTransport by relay.transport() {
            override fun guardedConfirmationTimeoutMs(kind: Int) = 615_000L
            override suspend fun publishConfirmedGuarded(event: NostrEvent, generation: Long,
                stillAllowed: () -> Boolean, timeoutMs: Long): Boolean {
                observedTimeout = timeoutMs
                return withTimeoutOrNull(timeoutMs) {
                    delay(180_000)
                    assertTrue(stillAllowed())
                    true
                } ?: false
            }
        }
        val live = RoomSession(room, owner, transport, backgroundScope,
            timing = Fixtures.QUIET, now = { 1L + testScheduler.currentTime / 1000 })
        live.join(); advanceTimeBy(1_000); runCurrent()
        val prepared = requireNotNull(live.prepareChatForSend("Recording in a five-minute quiet slot"))
        val sending = async { live.sendPreparedChatConfirmed(prepared) { true } }
        runCurrent(); advanceTimeBy(90_000); runCurrent()
        assertFalse(sending.isCompleted, "A valid quiet publication must not inherit the immediate-chat timeout")
        advanceTimeBy(90_000); runCurrent()
        assertTrue(sending.await())
        assertEquals(615_000L, observedTimeout)
        assertEquals(1, live.chat.value.size)
        assertFalse(live.pendingChat())
        live.leave()
    }

    @Test fun `quiet recording wait cannot extend its original room deadline`() = runTest {
        val room = Fixtures.room(); val owner = Fixtures.primary(room, 1, 2)
        var observedTimeout = 0L
        var delivered = false
        val relay = FakeRelay()
        val transport = object : RoomTransport by relay.transport() {
            override fun guardedConfirmationTimeoutMs(kind: Int) = Long.MAX_VALUE
            override suspend fun publishConfirmedGuarded(event: NostrEvent, generation: Long,
                stillAllowed: () -> Boolean, timeoutMs: Long): Boolean {
                observedTimeout = timeoutMs
                return withTimeoutOrNull(timeoutMs) {
                    delay(180_000)
                    if (!stillAllowed()) throw PublicationNotOfferedException()
                    delivered = true
                    true
                } ?: false
            }
        }
        val live = RoomSession(room, owner, transport, backgroundScope, ends = 40L,
            timing = Fixtures.QUIET, now = { 1L + testScheduler.currentTime / 1000 })
        live.join(); advanceTimeBy(1_000); runCurrent()
        val prepared = requireNotNull(live.prepareChatForSend("Recording with original room deadline"))
        assertFalse(live.sendPreparedChatConfirmed(prepared) { true })
        assertEquals(38_000L, observedTimeout)
        assertFalse(delivered)
        assertTrue(live.chat.value.isEmpty())
        live.leave()
    }

    @Test fun `restored messages retain their original signed admission and room end deadlines`() = runTest {
        for (admission in listOf(false, true)) {
            val room = Fixtures.room(); val owner = Fixtures.primary(room, 1, 2)
            val issuer = Fixtures.key(8)
            val policy = if (admission) RoomPolicy(KindredTier.KITH,
                listOf(dev.forgesworn.kithmoot.crypto.Schnorr.publicKeyHex(issuer))) else null
            fun proof(expiry: Long) = if (admission) issueKindredProof(issuer, owner.participant,
                KindredTier.KITH, room.roomId, expiresAt = expiry) else null
            val relay = FakeRelay(); var offers = 0
            val transport = object : RoomTransport by relay.transport() {
                override suspend fun publishConfirmedGuarded(event: NostrEvent, generation: Long,
                    stillAllowed: () -> Boolean, timeoutMs: Long): Boolean {
                    assertTrue(stillAllowed()); offers++; return true
                }
            }
            val first = RoomSession(room, owner, transport, backgroundScope, timing = Fixtures.QUIET,
                now = { 1L }, policy = policy, proof = proof(5), ends = if (admission) null else 5L)
            first.join(); advanceTimeBy(1_000); runCurrent()
            val prepared = requireNotNull(first.prepareChatForSend("Synthetic original recording"))
            first.leave()
            val outbox = PendingChatOutbox(Store(), room.roomId, owner.participant, owner.devicePubkey, io = kotlin.coroutines.EmptyCoroutineContext)
            val second = RoomSession(room, owner, transport, backgroundScope, timing = Fixtures.QUIET,
                now = { 6L }, policy = policy, proof = proof(100), ends = if (admission) null else 100L,
                chatOutbox = outbox)
            second.join(); advanceTimeBy(1_000); runCurrent()
            assertFailsWith<IllegalStateException> { second.sendPreparedChatConfirmed(prepared) { true } }
            assertFalse(second.sendPreparedChatDurable(prepared))
            // Its own authority has ended: kept unsent for Retry, which signs it afresh, and never offered as it is.
            assertEquals(PendingChatState.WAITING, outbox.items().single().state)
            assertEquals(5L, second.pendingChats.value.single().autoUntil)
            assertEquals(prepared.pending.event, outbox.items().single().event)
            assertEquals(0, offers)
            val fresh = requireNotNull(second.prepareChatForSend("Explicit new message with current authority"))
            assertTrue(second.sendPreparedChatConfirmed(fresh) { true })
            assertEquals(1, offers)
            second.leave()
        }
    }

    @Test fun `fresh credentials cannot renew the authority inside an old recording message`() = runTest {
        val room = Fixtures.room()
        fun identity(expiry: Long) = PrimaryIdentity.create(room.roomId, expiry, 0,
            Fixtures.key(1), Fixtures.key(2))
        val original = identity(5); val refreshed = identity(100)
        val relay = FakeRelay(); var offers = 0
        val transport = object : RoomTransport by relay.transport() {
            override suspend fun publishConfirmedGuarded(event: NostrEvent, generation: Long,
                stillAllowed: () -> Boolean, timeoutMs: Long): Boolean { offers++; return true }
        }
        val first = RoomSession(room, original, transport, backgroundScope, timing = Fixtures.QUIET, now = { 1L })
        first.join(); advanceTimeBy(1_000); runCurrent()
        val prepared = requireNotNull(first.prepareChatForSend("Synthetic original recording"))
        first.leave()
        val outbox = PendingChatOutbox(Store(), room.roomId, refreshed.participant, refreshed.devicePubkey, io = kotlin.coroutines.EmptyCoroutineContext)
        val second = RoomSession(room, refreshed, transport, backgroundScope, timing = Fixtures.QUIET,
            now = { 6L }, chatOutbox = outbox)
        second.join(); advanceTimeBy(1_000); runCurrent()
        assertFailsWith<IllegalStateException> { second.sendPreparedChatConfirmed(prepared) { true } }
        assertFalse(second.sendPreparedChatDurable(prepared))
        // Its own credential has ended: kept unsent for Retry, which signs it afresh, and never offered as it is.
        assertEquals(PendingChatState.WAITING, outbox.items().single().state)
        assertEquals(5L, second.pendingChats.value.single().autoUntil)
        assertEquals(prepared.pending.event, outbox.items().single().event)
        assertEquals(0, offers)
        assertTrue(second.chat.value.isEmpty())
        second.leave()
    }

    @Test fun `original embedded credential expiry fences acknowledgement despite a refreshed session`() = runTest {
        val room = Fixtures.room()
        fun identity(expiry: Long) = PrimaryIdentity.create(room.roomId, expiry, 0,
            Fixtures.key(1), Fixtures.key(2))
        var time = 1L
        val relay = FakeRelay(); var offers = 0
        val transport = object : RoomTransport by relay.transport() {
            override suspend fun publishConfirmedGuarded(event: NostrEvent, generation: Long,
                stillAllowed: () -> Boolean, timeoutMs: Long): Boolean {
                assertTrue(stillAllowed()); offers++; time = 5L
                assertFalse(stillAllowed(), "The original signed credential must fence the late ACK")
                return false
            }
        }
        val first = RoomSession(room, identity(5), transport, backgroundScope, timing = Fixtures.QUIET, now = { time })
        first.join(); advanceTimeBy(1_000); runCurrent()
        val prepared = requireNotNull(first.prepareChatForSend("Synthetic original recording"))
        first.leave()
        val second = RoomSession(room, identity(100), transport, backgroundScope, timing = Fixtures.QUIET, now = { time })
        second.join(); advanceTimeBy(1_000); runCurrent()
        assertFalse(second.sendPreparedChatConfirmed(prepared) { true })
        assertEquals(1, offers); assertTrue(second.chat.value.isEmpty())
        second.leave()
    }

    private class Store : RoomStorage {
        private var bytes: ByteArray? = null
        override fun read() = bytes?.clone()
        override fun write(value: ByteArray) { bytes = value.clone() }
        override fun reset() { bytes = null }
    }

    @Test fun `an interrupted offer restores its exact unknown message into a new session`() = runTest {
        val room = Fixtures.room(); val owner = Fixtures.primary(room, 1, 2)
        val relay = FakeRelay(); val offers = mutableListOf<NostrEvent>(); var interrupted = true
        val transport = object : RoomTransport by relay.transport() {
            override suspend fun publishConfirmedGuarded(event: NostrEvent, generation: Long,
                stillAllowed: () -> Boolean, timeoutMs: Long): Boolean {
                assertTrue(stillAllowed()); offers += event
                if (interrupted) throw CancellationException("Synthetic interruption after offer")
                return true
            }
        }
        val journal = Store()
        fun outbox() = PendingChatOutbox(journal, room.roomId, owner.participant, owner.devicePubkey, io = kotlin.coroutines.EmptyCoroutineContext)
        val first = RoomSession(room, owner, transport, backgroundScope, timing = Fixtures.QUIET,
            now = { 1L }, chatOutbox = outbox())
        first.join(); advanceTimeBy(1_000); runCurrent()
        val attachment = ChatAttachment("https://private.example/${"ab".repeat(32)}", "ab".repeat(32),
            "cd".repeat(32), "Synthetic interrupted recording.mp4", "video/mp4", 100L)
        val prepared = requireNotNull(first.prepareChatForSend(attachment.name!!, attachments = listOf(attachment)))
        assertFailsWith<CancellationException> { first.sendPreparedChatDurable(prepared) }
        assertEquals(PendingChatState.UNKNOWN, outbox().items().single().state)
        first.leave()
        // Rebuild both objects from their persisted owners, rather than reuse
        // the live session or the prepared object from before interruption.
        val restored = preparedRoomChatFromJson(prepared.toJson())
        val second = RoomSession(room, owner, transport, backgroundScope, timing = Fixtures.QUIET,
            now = { 1L }, chatOutbox = outbox())
        second.join(); advanceTimeBy(1_000); runCurrent()
        assertEquals(PendingChatState.UNKNOWN, outbox().items().single().state)
        interrupted = false
        assertTrue(second.sendPreparedChatDurable(restored))
        assertTrue(outbox().items().isEmpty())
        assertTrue(offers.size >= 2)
        assertTrue(offers.all { it == prepared.pending.event })
        assertEquals(listOf(attachment), second.chat.value.single().attachments)
        assertEquals(prepared.pending.messageId, second.chat.value.single().id)
        second.leave()
    }

    @Test fun `reopened secure state keeps an old recording unsent without offering replacement ciphertext`() = runTest {
        val room = Fixtures.room(); val owner = Fixtures.primary(room, 1, 2)
        val relay = FakeRelay(); var offers = 0
        val transport = object : RoomTransport by relay.transport() {
            override suspend fun publishConfirmedGuarded(event: NostrEvent, generation: Long,
                stillAllowed: () -> Boolean, timeoutMs: Long): Boolean { offers++; return true }
        }
        val first = RoomSession(room, owner, transport, backgroundScope, timing = Fixtures.QUIET, now = { 1L })
        first.join(); advanceTimeBy(1_000); runCurrent()
        val prepared = requireNotNull(first.prepareChatForSend("Synthetic old recording"))
        first.leave()
        val journal = Store()
        val outbox = PendingChatOutbox(journal, room.roomId, owner.participant, owner.devicePubkey, io = kotlin.coroutines.EmptyCoroutineContext)
        val second = RoomSession(room, owner, transport, backgroundScope, timing = Fixtures.QUIET, now = { 1L },
            initialEpoch = deriveEpoch(RoomEpoch(1, ByteArray(32) { 19 })), chatOutbox = outbox)
        second.join(); advanceTimeBy(1_000); runCurrent()
        assertFalse(second.sendPreparedChatDurable(prepared))
        assertEquals(prepared.pending.copy(state = PendingChatState.MOVED), outbox.items().single())
        assertEquals(PendingChatState.MOVED, second.pendingChats.value.single().state)
        assertFalse(second.sendPreparedChatDurable(prepared))
        assertEquals(0, offers); assertTrue(second.chat.value.isEmpty())
        assertFailsWith<IllegalStateException> { second.sendPreparedChatConfirmed(prepared) { true } }
        assertEquals(0, offers)
        second.leave()
    }

    @Test fun `non retaining confirmation retries the exact message without an outbox`() = runTest {
        val room = Fixtures.room(); val owner = Fixtures.primary(room, 1, 2)
        val relay = FakeRelay(); val offers = mutableListOf<NostrEvent>(); var confirm = false
        val transport = object : RoomTransport by relay.transport() {
            override suspend fun publishConfirmedGuarded(event: NostrEvent, generation: Long,
                stillAllowed: () -> Boolean, timeoutMs: Long): Boolean {
                assertTrue(stillAllowed()); offers += event; return confirm
            }
        }
        val live = RoomSession(room, owner, transport, backgroundScope, timing = Fixtures.QUIET, now = { 1L })
        live.join(); advanceTimeBy(1_000); runCurrent()
        val prepared = requireNotNull(live.prepareChatForSend("Synthetic quiet recording"))
        assertFalse(live.sendPreparedChatConfirmed(prepared) { true })
        assertTrue(live.chat.value.isEmpty()); assertFalse(live.pendingChat())
        confirm = true
        assertTrue(live.sendPreparedChatConfirmed(prepared) { true })
        assertEquals(listOf(prepared.pending.event, prepared.pending.event), offers)
        assertEquals(1, live.chat.value.size); assertFalse(live.pendingChat())
        assertFailsWith<IllegalStateException> { live.sendPreparedChatConfirmed(prepared) { false } }
        assertEquals(2, offers.size)
        live.leave()
    }

    @Test fun `non retaining publication rechecks ownership at the transport boundary`() = runTest {
        val room = Fixtures.room(); val owner = Fixtures.primary(room, 1, 2)
        val relay = FakeRelay(); var owned = true
        val transport = object : RoomTransport by relay.transport() {
            override suspend fun publishConfirmedGuarded(event: NostrEvent, generation: Long,
                stillAllowed: () -> Boolean, timeoutMs: Long): Boolean {
                owned = false; assertFalse(stillAllowed()); throw PublicationNotOfferedException()
            }
        }
        val live = RoomSession(room, owner, transport, backgroundScope, timing = Fixtures.QUIET, now = { 1L })
        live.join(); advanceTimeBy(1_000); runCurrent()
        val prepared = requireNotNull(live.prepareChatForSend("Synthetic quiet recording"))
        assertFailsWith<PublicationNotOfferedException> { live.sendPreparedChatConfirmed(prepared) { owned } }
        assertTrue(live.chat.value.isEmpty()); assertFalse(live.pendingChat())
        live.leave()
    }

    @Test fun `prepare is offline and failed draft cleanup retries the same signed recording without duplicate chat`() = runTest {
        val room = Fixtures.room(); val owner = Fixtures.primary(room, 1, 2)
        val relay = FakeRelay(); val offers = mutableListOf<NostrEvent>()
        val transport = object : RoomTransport by relay.transport() {
            override suspend fun publishConfirmedGuarded(event: NostrEvent, generation: Long,
                stillAllowed: () -> Boolean, timeoutMs: Long): Boolean {
                assertTrue(stillAllowed()); offers += event; return true
            }
        }
        val storage = Store(); val outbox = PendingChatOutbox(storage, room.roomId, owner.participant, owner.devicePubkey, io = kotlin.coroutines.EmptyCoroutineContext)
        val live = RoomSession(room, owner, transport, backgroundScope, timing = Fixtures.QUIET, now = { 1L }, chatOutbox = outbox)
        live.join(); advanceTimeBy(1_000); runCurrent()
        val attachment = ChatAttachment("https://private.example/${"ab".repeat(32)}", "ab".repeat(32),
            "cd".repeat(32), "Synthetic recording.mp4", "video/mp4", 100L)
        val prepared = requireNotNull(live.prepareChatForSend(attachment.name!!, attachments = listOf(attachment)))
        assertFalse(prepared.pending.editable)
        assertTrue(outbox.items().isEmpty()); assertTrue(offers.isEmpty())
        assertFailsWith<IllegalStateException> {
            live.sendPreparedChatDurable(prepared, onRetained = { error("Synthetic draft cleanup failed") })
        }
        assertEquals(prepared.pending, PendingChatOutbox(storage, room.roomId, owner.participant, owner.devicePubkey, io = kotlin.coroutines.EmptyCoroutineContext).items().single())
        assertTrue(offers.isEmpty())
        assertTrue(live.sendPreparedChatDurable(prepared))
        assertEquals(listOf(prepared.pending.event), offers)
        assertEquals(listOf(attachment), live.chat.value.single().attachments)
        assertTrue(outbox.items().isEmpty())
        // Confirmation can remove the outbox row before a draft owner records
        // its cleanup. A further recovery retry still offers the same event.
        assertTrue(live.sendPreparedChatDurable(prepared))
        assertEquals(listOf(prepared.pending.event, prepared.pending.event), offers)
        assertEquals(1, live.chat.value.size)
        assertEquals(prepared.pending.messageId, live.chat.value.single().id)
        live.leave()
    }

    @Test fun `another original room or identity and revoked draft guard cannot hand off or publish`() = runTest {
        val room = Fixtures.room(); val owner = Fixtures.primary(room, 1, 2)
        val relay = FakeRelay(); var offers = 0
        val transport = object : RoomTransport by relay.transport() {
            override suspend fun publishConfirmedGuarded(event: NostrEvent, generation: Long,
                stillAllowed: () -> Boolean, timeoutMs: Long): Boolean { offers++; return true }
        }
        val outbox = PendingChatOutbox(Store(), room.roomId, owner.participant, owner.devicePubkey, io = kotlin.coroutines.EmptyCoroutineContext)
        val live = RoomSession(room, owner, transport, backgroundScope, timing = Fixtures.QUIET, now = { 1L }, chatOutbox = outbox)
        live.join(); advanceTimeBy(1_000); runCurrent()
        val prepared = requireNotNull(live.prepareChatForSend("Synthetic recording"))
        assertFailsWith<IllegalArgumentException> { live.sendPreparedChatDurable(prepared.copy(room = "ef".repeat(32))) }
        assertFailsWith<IllegalArgumentException> { live.sendPreparedChatDurable(prepared.copy(participant = "ef".repeat(32))) }
        assertFailsWith<IllegalStateException> {
            live.sendPreparedChatDurable(prepared, commitGuard = { error("Original recording forgotten") })
        }
        assertTrue(outbox.items().isEmpty()); assertEquals(0, offers)
        live.leave()
    }
}
