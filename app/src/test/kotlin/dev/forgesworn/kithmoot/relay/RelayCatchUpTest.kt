package dev.forgesworn.kithmoot.relay

import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.session.CHAT_CATCH_UP_SKEW_SECONDS
import dev.forgesworn.kithmoot.session.CHAT_RETENTION_SECONDS
import dev.forgesworn.kithmoot.session.ChatMessage
import dev.forgesworn.kithmoot.session.Fixtures
import dev.forgesworn.kithmoot.session.KIND_CHAT
import dev.forgesworn.kithmoot.session.encodeChatEvent
import dev.forgesworn.kithmoot.session.resolveConversation
import dev.forgesworn.kithmoot.session.session
import dev.forgesworn.kithmoot.support.FakeRelay
import dev.forgesworn.kithmoot.support.FakeSocketFactory
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class RelayCatchUpTest {

    private val working = "wss://working.example"
    private val silent = "wss://silent.example"
    private val refused = "wss://refused.example"
    private val start = 1_800_000_000L
    private val roomTag = "ee".repeat(32)
    private var serial = 0

    private fun TestScope.nowSeconds() = start + currentTime / 1_000L

    private fun chatEvent(createdAt: Long, idSuffix: String? = null) = NostrEvent(
        kind = KIND_CHAT,
        createdAt = createdAt,
        tags = listOf(listOf("d", roomTag)),
        content = "opaque",
        pubkey = "aa".repeat(32),
        id = (idSuffix ?: (++serial).toString(16)).padStart(64, '0'),
        sig = "cc".repeat(64),
    )

    private fun TestScope.pool(urls: List<String>, sockets: FakeSocketFactory) =
        RelayPool(urls, sockets, backgroundScope, now = { start * 1_000L + currentTime }, random = Random(1))
            .also { it.start(); runCurrent() }

    @Test
    fun `responsive relay stays usable while silent and refusing relays trigger targeted recovery without disturbing working relays`() = runTest {
        val sockets = FakeSocketFactory()
        val pool = pool(listOf(working, silent, refused), sockets)
        sockets.openAll(); runCurrent()

        val received = mutableListOf<NostrEvent>()
        var control: CatchUpSubscriptionControl? = null
        var completeCount = 0
        val controller = HistoryCatchUpController(
            relays = listOf(working, silent, refused),
            scope = backgroundScope,
            onRetry = { urls, force -> control?.retryRelays(urls, force) },
            retryDelaysMs = listOf(3_000L, 8_000L, 20_000L),
            now = { nowSeconds() },
        )

        val job = backgroundScope.launch {
            pool.subscribeCatchingUpMonitored(
                filters = { listOf(Filter(kinds = listOf(KIND_CHAT), tags = mapOf("#d" to listOf(roomTag)), since = nowSeconds() - CHAT_RETENTION_SECONDS)) },
                skewSeconds = CHAT_CATCH_UP_SKEW_SECONDS,
                onRelay = { controller.onRelayUpdate(it) },
                onControl = { control = it },
                onComplete = { completeCount++ },
            ).collect { received += it }
        }
        runCurrent()

        val workingSock = sockets.forUrl(working).single()
        val silentSock = sockets.forUrl(silent).single()
        val refusedSock = sockets.forUrl(refused).single()
        val subId = workingSock.requestedSubscriptions().single()

        // Working relay delivers immediately and reaches genuine EOSE.
        val tiedAt = nowSeconds() - 10
        val workingEvent = chatEvent(tiedAt, "1111")
        workingSock.deliverEvent(subId, workingEvent)
        workingSock.deliverRaw("[\"EOSE\",\"$subId\"]")
        // Refusing relay sends permanent CLOSED.
        refusedSock.deliverRaw("[\"CLOSED\",\"$subId\",\"restricted: membership required\"]")
        runCurrent()

        assertEquals(listOf(workingEvent.id), received.map { it.id })
        assertEquals(HistoryCatchUpStatus.PARTIALLY_SYNCHRONISED, controller.view.value.status)
        assertFalse(controller.view.value.canShowEmptyChat)
        assertEquals(0, completeCount)

        // Advance past EOSE deadline (8s): silent relay times out.
        advanceTimeBy(8_000L); runCurrent()
        assertEquals(HistoryCatchUpStatus.PARTIALLY_SYNCHRONISED, controller.view.value.status)
        assertEquals("1 of 3 relays checked. Some messages may be missing.", controller.view.value.detail)
        assertTrue("silent.example" in controller.view.value.relayDetail)
        assertTrue("refused.example" in controller.view.value.relayDetail)
        assertTrue(controller.view.value.canRetry)

        // Unrelated live message arriving on working relay never clears Partially synchronised.
        val liveEvent = chatEvent(nowSeconds(), "9999")
        workingSock.deliverEvent(subId, liveEvent)
        runCurrent()
        assertTrue(liveEvent.id in received.map { it.id })
        assertEquals(HistoryCatchUpStatus.PARTIALLY_SYNCHRONISED, controller.view.value.status)

        val workingReqsBeforeRetries = workingSock.sent.count { it.startsWith("[\"REQ\"") }
        val refusedReqsBeforeAuto = refusedSock.sent.count { it.startsWith("[\"REQ\"") }
        val silentReqsBeforeAuto = silentSock.sent.count { it.startsWith("[\"REQ\"") }

        // Bounded auto-retries retry ONLY transient silent relay (3 times max), never working or permanent refusal.
        advanceTimeBy(60_000L); runCurrent()
        assertEquals(workingReqsBeforeRetries, workingSock.sent.count { it.startsWith("[\"REQ\"") })
        assertEquals(refusedReqsBeforeAuto, refusedSock.sent.count { it.startsWith("[\"REQ\"") })
        assertEquals(silentReqsBeforeAuto + 3, silentSock.sent.count { it.startsWith("[\"REQ\"") })
        // After budget exhausted, advancing another minute causes ZERO further auto-retries.
        advanceTimeBy(60_000L); runCurrent()
        assertEquals(silentReqsBeforeAuto + 3, silentSock.sent.count { it.startsWith("[\"REQ\"") })

        // Explicit manual Retry re-requests ONLY unfinished relays (silent + refused), leaving working untouched!
        val retried = controller.retryUnfinished()
        runCurrent()
        assertEquals(setOf(silent, refused), retried)
        assertEquals(workingReqsBeforeRetries, workingSock.sent.count { it.startsWith("[\"REQ\"") })
        assertEquals(refusedReqsBeforeAuto + 1, refusedSock.sent.count { it.startsWith("[\"REQ\"") })
        assertEquals(silentReqsBeforeAuto + 4, silentSock.sent.count { it.startsWith("[\"REQ\"") })

        // Silent relay now releases held tied-timestamp message AND a duplicate of workingEvent + genuine EOSE.
        val heldTiedEvent = chatEvent(tiedAt, "2222")
        silentSock.deliverEvent(subId, workingEvent)
        silentSock.deliverEvent(subId, heldTiedEvent)
        silentSock.deliverRaw("[\"EOSE\",\"$subId\"]")
        refusedSock.deliverRaw("[\"EOSE\",\"$subId\"]")
        runCurrent()

        assertEquals(HistoryCatchUpStatus.UP_TO_DATE, controller.view.value.status)
        assertTrue(controller.view.value.canShowEmptyChat)
        assertFalse(controller.view.value.canRetry)
        assertEquals(1, completeCount)
        assertEquals(listOf(workingEvent.id, liveEvent.id, heldTiedEvent.id), received.map { it.id })

        controller.close()
        job.cancel()
        pool.stop()
    }

    @Test
    fun `capped filter response never marks Up to date even after genuine EOSE`() = runTest {
        val sockets = FakeSocketFactory()
        val pool = pool(listOf(working), sockets)
        sockets.openAll(); runCurrent()

        var completeCount = 0
        val controller = HistoryCatchUpController(
            relays = listOf(working),
            scope = backgroundScope,
            onRetry = { _, _ -> },
            now = { nowSeconds() },
        )

        val job = backgroundScope.launch {
            pool.subscribeCatchingUpMonitored(
                filters = { listOf(Filter(kinds = listOf(KIND_CHAT), tags = mapOf("#d" to listOf(roomTag)), limit = 2)) },
                skewSeconds = CHAT_CATCH_UP_SKEW_SECONDS,
                onRelay = { controller.onRelayUpdate(it) },
                onComplete = { completeCount++ },
            ).collect { }
        }
        runCurrent()

        val sock = sockets.forUrl(working).single()
        val subId = sock.requestedSubscriptions().single()
        sock.deliverEvent(subId, chatEvent(nowSeconds() - 2))
        sock.deliverEvent(subId, chatEvent(nowSeconds() - 1))
        sock.deliverRaw("[\"EOSE\",\"$subId\"]")
        runCurrent()

        assertEquals(HistoryCatchUpStatus.PARTIALLY_SYNCHRONISED, controller.view.value.status)
        assertFalse(controller.view.value.canShowEmptyChat)
        assertTrue("reached page limit" in controller.view.value.relayDetail)
        assertEquals(0, completeCount)

        controller.close()
        job.cancel()
        pool.stop()
    }

    @Test
    fun `only relay details name public hosts and only the node is named for node rooms`() {
        val entries = listOf(
            RelayCheckState(working, RelayCatchUpPhase.COMPLETE),
            RelayCheckState("$refused/secret?code=123", RelayCatchUpPhase.REFUSED, "authentication required"),
            RelayCheckState("invalid url", RelayCatchUpPhase.REFUSED, "untrusted detail"),
        )
        val partial = computeHistoryCatchUpView(entries)
        assertEquals("1 of 3 relays checked. Some messages may be missing.", partial.detail)
        assertEquals("refused.example (authentication required)\nUnknown relay (refused)", partial.relayDetail)
        val node = computeHistoryCatchUpView(entries, nodeBacked = true)
        assertEquals("The check on this room’s node is incomplete. Some messages may be missing.", node.detail)
        assertTrue(node.relayDetail.isEmpty())
        val lost = computeHistoryCatchUpView(listOf(RelayCheckState(silent, RelayCatchUpPhase.DISCONNECTED)), nodeBacked = true)
        assertTrue("Lost contact with this room’s node" in lost.detail)
        assertTrue(lost.relayDetail.isEmpty())
    }

    @Test
    fun `a completed read becomes offline on socket loss and a silent reconnect gets its own deadline`() = runTest {
        val sockets = FakeSocketFactory()
        val pool = pool(listOf(working), sockets)
        sockets.openAll(); runCurrent()
        val controller = HistoryCatchUpController(listOf(working), backgroundScope, { _, _ -> },
            retryDelaysMs = emptyList(), now = { nowSeconds() })
        val job = backgroundScope.launch {
            pool.subscribeCatchingUpMonitored(
                filters = { listOf(Filter(kinds = listOf(KIND_CHAT))) },
                skewSeconds = CHAT_CATCH_UP_SKEW_SECONDS,
                onRelay = controller::onRelayUpdate,
            ).collect { }
        }
        runCurrent()
        val socket = sockets.forUrl(working).single()
        val id = socket.requestedSubscriptions().single()
        socket.deliverRaw("[\"EOSE\",\"$id\"]")
        runCurrent()
        assertEquals(HistoryCatchUpStatus.UP_TO_DATE, controller.view.value.status)
        socket.drop(); runCurrent()
        assertEquals(HistoryCatchUpStatus.OFFLINE, controller.view.value.status)
        assertFalse(controller.view.value.canShowEmptyChat)
        advanceTimeBy(5_000); runCurrent()
        val again = sockets.forUrl(working).last()
        again.open(); runCurrent()
        assertEquals(HistoryCatchUpStatus.CATCHING_UP, controller.view.value.status)
        advanceTimeBy(8_000); runCurrent()
        assertEquals(RelayCatchUpPhase.TIMEOUT, controller.view.value.relays.single().phase)
        again.deliverRaw("[\"EOSE\",\"$id\"]"); runCurrent()
        assertEquals(HistoryCatchUpStatus.UP_TO_DATE, controller.view.value.status)
        controller.close(); job.cancel(); pool.stop()
    }

    @Test
    fun `a fresh connection cannot inherit the previous success or consume the next retry budget`() = runTest {
        val retries = mutableListOf<Set<String>>()
        val controller = HistoryCatchUpController(listOf(working), backgroundScope,
            { targets, _ -> retries.add(targets) }, retryDelaysMs = listOf(100L), now = { nowSeconds() })
        controller.onRelayUpdate(RelayCatchUpUpdate(working, RelayCatchUpPhase.TIMEOUT))
        advanceTimeBy(100); runCurrent()
        assertEquals(1, retries.size)
        controller.onRelayUpdate(RelayCatchUpUpdate(working, RelayCatchUpPhase.COMPLETE))
        controller.setOnline(false)
        controller.onRelayUpdate(RelayCatchUpUpdate(working, RelayCatchUpPhase.COMPLETE))
        assertEquals(HistoryCatchUpStatus.OFFLINE, controller.view.value.status)
        assertFalse(controller.view.value.canRetry)
        assertTrue(controller.retryUnfinished().isEmpty())
        controller.setOnline(true)
        assertEquals(HistoryCatchUpStatus.CATCHING_UP, controller.view.value.status)
        assertEquals(2, retries.size)
        controller.onRelayUpdate(RelayCatchUpUpdate(working, RelayCatchUpPhase.TIMEOUT))
        advanceTimeBy(100); runCurrent()
        assertEquals(3, retries.size)
        controller.onRelayUpdate(RelayCatchUpUpdate(working, RelayCatchUpPhase.COMPLETE))
        controller.onRelayUpdate(RelayCatchUpUpdate(working, RelayCatchUpPhase.TIMEOUT))
        advanceTimeBy(100); runCurrent()
        assertEquals(4, retries.size)
        controller.close()
    }

    @Test
    fun `no relay answering reports Offline and route or account reset cancels pending retries`() = runTest {
        val retried = mutableListOf<Set<String>>()
        val controller = HistoryCatchUpController(
            relays = listOf(working, silent),
            scope = backgroundScope,
            onRetry = { urls, _ -> retried += urls },
            retryDelaysMs = listOf(3_000L, 8_000L),
            initialLastConfirmedAt = start - 120,
            now = { nowSeconds() },
        )

        // All relays disconnect (no relay answers).
        controller.onRelayUpdate(RelayCatchUpUpdate(working, RelayCatchUpPhase.DISCONNECTED, 0, "disconnected"))
        controller.onRelayUpdate(RelayCatchUpUpdate(silent, RelayCatchUpPhase.DISCONNECTED, 0, "disconnected"))
        assertEquals(HistoryCatchUpStatus.OFFLINE, controller.view.value.status)
        assertFalse(controller.view.value.canShowEmptyChat)
        assertTrue("Last confirmed check" in controller.view.value.detail)
        assertTrue(controller.view.value.canRetry)

        // Resetting for a new route/epoch/account cancels all pending auto-retries immediately.
        controller.reset(listOf(working), relayBacked = true)
        advanceTimeBy(30_000L); runCurrent()
        assertTrue(retried.isEmpty(), "Reset must cancel previously scheduled retries")

        // Scheduling a retry and then closing cancels it cleanly too.
        controller.onRelayUpdate(RelayCatchUpUpdate(working, RelayCatchUpPhase.TIMEOUT, 0, "timed out"))
        controller.close()
        advanceTimeBy(30_000L); runCurrent()
        assertTrue(retried.isEmpty(), "Close must cancel scheduled retries")
    }

    @Test
    fun `RoomSession catch-up recovers tied-timestamp messages with zero duplicates and suppresses newly blocked senders`() = runTest {
        val room = Fixtures.room(seed = 37)
        val me = Fixtures.primary(room, 1, 2)
        val sender = Fixtures.primary(room, 55, 56)
        val blockedSender = Fixtures.primary(room, 66, 67)
        var isBlocked = false
        val sockets = FakeSocketFactory()
        val pool = pool(listOf(working, silent), sockets)
        sockets.openAll(); runCurrent()

        val roomSession = session(
            room = room,
            identity = me,
            relay = FakeRelay(),
            transport = pool,
            blockedParticipant = { p -> isBlocked && p == blockedSender.participant },
        )
        roomSession.join()
        runCurrent()

        val workingSock = sockets.forUrl(working).single()
        val silentSock = sockets.forUrl(silent).single()
        val chatSubId = workingSock.requestedSubscriptions().first { id ->
            workingSock.sent.any { it.startsWith("[\"REQ\",\"$id\"") && "\"kinds\":[$KIND_CHAT]" in it }
        }

        val tiedAt = 5L
        val msgB = encodeChatEvent("Second by id", sender.participant, sender.credential, room.roomId, room.roomKey,
            sender.deviceSecretKey, sentAt = tiedAt, id = "bbbb2222bbbb2222bbbb2222bbbb2222")
        val msgA = encodeChatEvent("First by id", sender.participant, sender.credential, room.roomId, room.roomKey,
            sender.deviceSecretKey, sentAt = tiedAt, id = "aaaa1111aaaa1111aaaa1111aaaa1111")
        val delayedFromBlocked = encodeChatEvent("Should be suppressed", blockedSender.participant, blockedSender.credential,
            room.roomId, room.roomKey, blockedSender.deviceSecretKey, sentAt = tiedAt + 1, id = "cccc3333cccc3333cccc3333cccc3333")

        // Working relay delivers msgB and EOSE; silent relay stays quiet past deadline.
        workingSock.deliverEvent(chatSubId, msgB)
        workingSock.deliverRaw("[\"EOSE\",\"$chatSubId\"]")
        advanceTimeBy(8_000L); runCurrent()

        assertEquals(HistoryCatchUpStatus.PARTIALLY_SYNCHRONISED, roomSession.historyCatchUp.value.status)
        assertEquals(listOf("bbbb2222bbbb2222bbbb2222bbbb2222"), roomSession.chat.value.map { it.id })

        // User blocks blockedSender BEFORE the delayed relay answers!
        isBlocked = true

        // Targeted retry via RoomSession recovers msgA (and duplicate msgB) while suppressing blockedSender's delayed message.
        roomSession.retryUnfinishedChatRelays()
        runCurrent()
        silentSock.deliverEvent(chatSubId, msgB)
        silentSock.deliverEvent(chatSubId, msgA)
        silentSock.deliverEvent(chatSubId, delayedFromBlocked)
        silentSock.deliverRaw("[\"EOSE\",\"$chatSubId\"]")
        runCurrent()

        assertEquals(HistoryCatchUpStatus.UP_TO_DATE, roomSession.historyCatchUp.value.status)
        assertEquals(
            setOf("aaaa1111aaaa1111aaaa1111aaaa1111", "bbbb2222bbbb2222bbbb2222bbbb2222"),
            roomSession.chat.value.map { it.id }.toSet(),
        )
        assertEquals(2, roomSession.chat.value.size)
        assertEquals(
            listOf("aaaa1111aaaa1111aaaa1111aaaa1111", "bbbb2222bbbb2222bbbb2222bbbb2222"),
            resolveConversation(roomSession.chat.value).stream.map { it.original.id },
        )

        roomSession.leave()
        pool.stop()
    }
}
