package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.protocol.AnnotationPoint
import dev.forgesworn.kithmoot.protocol.KIND_SIGNAL_WRAP
import dev.forgesworn.kithmoot.protocol.KindredTier
import dev.forgesworn.kithmoot.protocol.RoomPolicy
import dev.forgesworn.kithmoot.protocol.MAX_SIGNALS_PER_WINDOW
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.protocol.Events
import dev.forgesworn.kithmoot.protocol.ScreenAnnotation
import dev.forgesworn.kithmoot.protocol.SIGNAL_MAX_AGE_SECONDS
import dev.forgesworn.kithmoot.protocol.SignalBody
import dev.forgesworn.kithmoot.protocol.TrackRef
import dev.forgesworn.kithmoot.protocol.UnwrappedSignal
import dev.forgesworn.kithmoot.protocol.wrapSignal
import dev.forgesworn.kithmoot.protocol.issueKindredProof
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.support.FakeRelay
import dev.forgesworn.kithmoot.relay.RoomTransport
import dev.forgesworn.kithmoot.storage.RoomStorage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class RoomSessionTest {

    @Test
    fun `remote device observers see its authenticated call profile before opening media`() = runTest {
        val room = Fixtures.room()
        val relay = FakeRelay()
        val mine = session(room, Fixtures.primary(room, 1, 2), relay)
        val other = Fixtures.primary(room, 70, 71)
        val theirs = session(room, other, relay, seed = 11)
        val observed = mutableListOf<Boolean>()
        // Model the independent media dispatcher waking as soon as a device
        // appears. Waiting until after recompute hides this ordering race.
        val watching = backgroundScope.launch(Dispatchers.Unconfined) {
            mine.remoteDevices.collect { devices ->
                if (other.devicePubkey in devices) observed += other.devicePubkey in mine.profileTwoDevices.value
            }
        }
        mine.join(); theirs.join(); advanceTimeBy(2_000); runCurrent()
        assertTrue(observed.isNotEmpty())
        assertTrue(observed.all { it }, "A profile-2 device must not first open a legacy connection")
        watching.cancel()
    }

    @Test
    fun `rapid listening handover wins within one second and sharing leaves it alone`() = runTest {
        val room = Fixtures.room()
        val relay = FakeRelay()
        val owner = Fixtures.primary(room, 1, 2)
        val phone = Fixtures.secondary(room, owner, 30)
        val timing = Fixtures.QUIET.copy(announceJitterMs = 0)
        val desktop = session(room, owner, relay, timing = timing)
        val mobile = session(room, phone, relay, timing = timing)
        desktop.join(); mobile.join(); advanceTimeBy(2_000); runCurrent()
        mobile.claim(Roles.MONITOR); runCurrent()
        assertTrue(mobile.localRoles.value.holdsMonitor)
        desktop.setTracks(listOf(TrackRef("screen", Roles.SCREEN))); runCurrent()
        assertTrue(mobile.localRoles.value.holdsMonitor)
        desktop.claim(Roles.MONITOR); runCurrent()
        assertTrue(desktop.localRoles.value.holdsMonitor)
        mobile.claim(Roles.MONITOR); runCurrent()
        assertTrue(mobile.localRoles.value.holdsMonitor)
        assertFalse(desktop.localRoles.value.holdsMonitor)
    }

    @Test
    fun `a gated member refuses an unproved roster publisher`() = runTest {
        val room = Fixtures.room()
        val relay = FakeRelay()
        val hostKey = Fixtures.key(90)
        val memberIdentity = Fixtures.primary(room, 1, 2)
        val policy = RoomPolicy(KindredTier.KITH, listOf(Schnorr.publicKeyHex(hostKey)))
        val proof = issueKindredProof(
            issuerSecretKey = hostKey,
            participant = memberIdentity.participant,
            tier = KindredTier.KITH,
            roomId = room.roomId,
            expiresAt = 10_000,
        )
        val member = session(room, memberIdentity, relay, policy = policy, proof = proof)
        val gatecrasher = session(room, Fixtures.primary(room, 70, 71), relay, seed = 11)

        member.join()
        advanceTimeBy(1_000)
        gatecrasher.join()
        advanceTimeBy(2_000)
        runCurrent()

        assertEquals(listOf(memberIdentity.participant), member.participants.value.map { it.participant })
    }

    @Test
    fun `a role claim moves between a person's devices and both agree`() = runTest {
        val room = Fixtures.room()
        val relay = FakeRelay()
        val owner = Fixtures.primary(room, 1, 2)
        val phone = Fixtures.secondary(room, owner, 30)

        val laptopSession = session(room, owner, relay)
        val phoneSession = session(room, phone, relay, seed = 11)
        laptopSession.join()
        advanceTimeBy(2_000)
        runCurrent()
        phoneSession.join()
        advanceTimeBy(2_000)
        runCurrent()

        assertEquals(setOf(phone.devicePubkey), laptopSession.remoteDevices.value)
        assertEquals(setOf(owner.devicePubkey), phoneSession.remoteDevices.value)

        laptopSession.claim(Roles.MIC)
        advanceTimeBy(2_000)
        runCurrent()
        assertTrue(laptopSession.localRoles.value.holdsMic)
        assertEquals(owner.devicePubkey, phoneSession.localRoles.value.micDevice)

        // Time has to move on, or the two claims share a second and the tiebreak
        // decides instead of the timestamp.
        advanceTimeBy(2_000)
        phoneSession.claim(Roles.MIC)
        advanceTimeBy(2_000)
        runCurrent()

        // Both devices reach the same answer independently, with nothing
        // coordinating them.
        assertTrue(phoneSession.localRoles.value.holdsMic)
        assertEquals(false, laptopSession.localRoles.value.holdsMic)
        assertEquals(phone.devicePubkey, laptopSession.localRoles.value.micDevice)
    }

    @Test
    fun `releasing a role gives it up`() = runTest {
        val room = Fixtures.room()
        val relay = FakeRelay()
        val owner = Fixtures.primary(room, 1, 2)
        val laptopSession = session(room, owner, relay)
        laptopSession.join()
        advanceTimeBy(1_000)
        runCurrent()

        laptopSession.claim(Roles.MIC)
        advanceTimeBy(1_000)
        runCurrent()
        assertTrue(laptopSession.localRoles.value.holdsMic)

        laptopSession.release(Roles.MIC)
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(false, laptopSession.localRoles.value.holdsMic)
        assertEquals(null, laptopSession.localRoles.value.micDevice)
    }

    @Test
    fun `published tracks reach the room grouped under the person`() = runTest {
        val room = Fixtures.room()
        val relay = FakeRelay()
        val owner = Fixtures.primary(room, 1, 2)
        val stranger = Fixtures.primary(room, 70, 71)

        val mine = session(room, owner, relay)
        val theirs = session(room, stranger, relay, seed = 11)
        mine.join()
        advanceTimeBy(1_000)
        runCurrent()
        theirs.join()
        advanceTimeBy(2_000)
        runCurrent()

        mine.setTracks(listOf(TrackRef("cam-1", Roles.CAMERA), TrackRef("screen-1", Roles.SCREEN)))
        advanceTimeBy(2_000)
        runCurrent()

        val me = theirs.participants.value.single { it.participant == owner.participant }
        assertEquals(setOf("cam-1", "screen-1"), me.tracks.map { it.trackId }.toSet())
    }

    @Test
    fun `chat round-trips and is attributed to the person`() = runTest {
        val room = Fixtures.room()
        val relay = FakeRelay()
        val owner = Fixtures.primary(room, 1, 2)
        val stranger = Fixtures.primary(room, 70, 71)

        val mine = session(room, owner, relay)
        val theirs = session(room, stranger, relay, seed = 11)
        mine.join()
        advanceTimeBy(1_000)
        runCurrent()
        theirs.join()
        advanceTimeBy(2_000)
        runCurrent()

        mine.sendChat("  Room's open. Send the link.  ")
        advanceTimeBy(1_000)
        runCurrent()

        assertEquals(1, theirs.chat.value.size)
        assertEquals("Room's open. Send the link.", theirs.chat.value.single().body)
        assertEquals(owner.participant, theirs.chat.value.single().participant)

        // Our own copy is shown at once and de-duplicated against the relay's echo.
        assertEquals(1, mine.chat.value.size)
    }

    @Test
    fun `only an accepted own chat retains its verified outer event`() = runTest {
        val room = Fixtures.room()
        val relay = FakeRelay()
        val owner = Fixtures.primary(room, 1, 2)
        val stranger = Fixtures.primary(room, 70, 71)
        val retained = mutableListOf<NostrEvent>()
        val mine = session(room, owner, relay, onVerifiedOwnEvent = retained::add)
        val theirs = session(room, stranger, relay, seed = 11)
        mine.join()
        advanceTimeBy(1_000)
        runCurrent()
        theirs.join()
        advanceTimeBy(2_000)
        runCurrent()

        theirs.sendChat("Not this account")
        advanceTimeBy(1_000)
        runCurrent()
        assertTrue(retained.isEmpty())

        mine.sendChat("A local record")
        advanceTimeBy(1_000)
        runCurrent()

        assertEquals(1, retained.size)
        assertEquals(relay.published.last { it.kind == KIND_CHAT }.id, retained.single().id)
        assertEquals(owner.devicePubkey, retained.single().pubkey)
        assertEquals(2, theirs.chat.value.size)
    }

    @Test
    fun `an accepted own chat echoed from another device retains its verified outer event`() = runTest {
        val room = Fixtures.room()
        val relay = FakeRelay()
        val owner = Fixtures.primary(room, 1, 2)
        val secondDevice = Fixtures.secondary(room, owner, 30)
        val retained = mutableListOf<NostrEvent>()
        val first = session(room, owner, relay, onVerifiedOwnEvent = retained::add)
        val second = session(room, secondDevice, relay, seed = 11)
        first.join()
        advanceTimeBy(1_000)
        runCurrent()
        second.join()
        advanceTimeBy(2_000)
        runCurrent()

        second.sendChat("From my other device")
        advanceTimeBy(1_000)
        runCurrent()

        assertEquals(1, first.chat.value.size)
        assertEquals(1, retained.size)
        assertEquals(relay.published.last { it.kind == KIND_CHAT }.id, retained.single().id)
        assertEquals(owner.participant, first.chat.value.single().participant)
    }

    @Test
    fun `an empty chat line is not published`() = runTest {
        val room = Fixtures.room()
        val relay = FakeRelay()
        val mine = session(room, Fixtures.primary(room, 1, 2), relay)
        mine.join()
        advanceTimeBy(1_000)
        runCurrent()

        mine.sendChat("   ")
        advanceTimeBy(1_000)
        runCurrent()

        assertEquals(0, relay.countOfKind(KIND_CHAT))
    }

    @Test
    fun `confirmed chat is shown only after a relay accepts it`() = runTest {
        val room = Fixtures.room()
        val relay = FakeRelay()
        val mine = session(room, Fixtures.primary(room, 1, 2), relay)
        mine.join()
        advanceTimeBy(1_000)
        runCurrent()

        relay.confirmsPublications = false
        assertFalse(mine.sendChatConfirmed("Keep this"))
        assertTrue(mine.chat.value.isEmpty())

        relay.confirmsPublications = true
        assertTrue(mine.sendChatConfirmed("Keep this"))
        assertEquals("Keep this", mine.chat.value.single().body)
    }

    @Test
    fun `durable retry publishes the same event and displays one message`() = runTest {
        val room = Fixtures.room()
        val owner = Fixtures.primary(room, 1, 2)
        val relay = FakeRelay()
        val store = object : RoomStorage {
            var value: ByteArray? = null
            override fun read() = value?.clone()
            override fun write(value: ByteArray) { this.value = value.clone() }
            override fun reset() { value = null }
        }
        val outbox = PendingChatOutbox(store, room.roomId, owner.participant, owner.devicePubkey, io = kotlin.coroutines.EmptyCoroutineContext)
        val mine = session(room, owner, relay, chatOutbox = outbox)
        mine.join(); advanceTimeBy(1_000); runCurrent()
        relay.confirmsPublications = false
        val artwork = listOf(catalogueArtwork(searchMediaCatalogue("coffee", false).single { it.slug == "coffee" }))
        assertFalse(mine.sendChatDurable("Keep this", artwork = artwork))
        val id = outbox.pending()!!.event.id
        assertTrue(mine.chat.value.isEmpty())
        relay.confirmsPublications = true
        assertTrue(mine.retryPendingChat())
        runCurrent()
        assertEquals(id, relay.published.single { it.kind == KIND_CHAT }.id)
        assertEquals(1, mine.chat.value.size)
        assertEquals(artwork, mine.chat.value.single().artwork)
        relay.publish(relay.published.single { it.kind == KIND_CHAT })
        runCurrent()
        assertEquals(1, mine.chat.value.size)
        assertFalse(mine.pendingChat())
    }

    @Test
    fun `durable send refuses publication when journal write fails`() = runTest {
        val room = Fixtures.room()
        val owner = Fixtures.primary(room, 1, 2)
        val relay = FakeRelay()
        val outbox = PendingChatOutbox(object : RoomStorage {
            override fun read(): ByteArray? = null
            override fun write(value: ByteArray): Unit = error("disk unavailable")
            override fun reset() = Unit
        }, room.roomId, owner.participant, owner.devicePubkey, io = kotlin.coroutines.EmptyCoroutineContext)
        val mine = session(room, owner, relay, chatOutbox = outbox)
        mine.join(); advanceTimeBy(1_000); runCurrent()
        var failed = false
        try { mine.sendChatDurable("Do not publish") } catch (_: IllegalStateException) { failed = true }
        assertTrue(failed)
        assertEquals(0, relay.countOfKind(KIND_CHAT))
    }

    @Test
    fun `guarded pending retry cannot invert the session and transport locks`() = runTest {
        val room = Fixtures.room()
        val owner = Fixtures.primary(room, 1, 2)
        val relay = FakeRelay()
        val delegate = relay.transport()
        val transportLock = Any()
        val armed = AtomicBoolean(false)
        val guardEntered = CountDownLatch(1)
        val announcementWaiting = CountDownLatch(1)
        val releaseGuard = CountDownLatch(1)
        val transport = object : RoomTransport by delegate {
            override fun publish(event: NostrEvent) {
                if (armed.get()) announcementWaiting.countDown()
                synchronized(transportLock) { delegate.publish(event) }
            }

            override suspend fun publishConfirmedGuarded(event: NostrEvent, generation: Long,
                stillAllowed: () -> Boolean, timeoutMs: Long): Boolean {
                if (armed.get()) synchronized(transportLock) {
                    guardEntered.countDown()
                    check(releaseGuard.await(5, TimeUnit.SECONDS))
                    check(stillAllowed())
                }
                return delegate.publishConfirmedGuarded(event, generation, stillAllowed, timeoutMs)
            }
        }
        val store = object : RoomStorage {
            var value: ByteArray? = null
            override fun read() = value?.clone()
            override fun write(value: ByteArray) { this.value = value.clone() }
            override fun reset() { value = null }
        }
        val outbox = PendingChatOutbox(store, room.roomId, owner.participant, owner.devicePubkey, io = kotlin.coroutines.EmptyCoroutineContext)
        val mine = session(room, owner, relay, chatOutbox = outbox, transport = transport)
        mine.join(); advanceTimeBy(1_000); runCurrent()
        relay.confirmsPublications = false
        assertFalse(mine.sendChatDurable("Keep this pending"))
        relay.confirmsPublications = true
        armed.set(true)
        val retry = CompletableFuture.supplyAsync { runBlocking { mine.retryPendingChat() } }
        assertTrue(guardEntered.await(5, TimeUnit.SECONDS), "retry must reach its guarded transport")
        val announcement = CompletableFuture<Unit>()
        val announcer = thread(isDaemon = true, name = "session-announcement-lock-order") {
            runCatching { mine.announce() }.fold(announcement::complete, announcement::completeExceptionally)
        }
        try {
            assertTrue(announcementWaiting.await(5, TimeUnit.SECONDS),
                "announcement must reach transport while holding the session lock")
            releaseGuard.countDown()
            assertTrue(retry.get(5, TimeUnit.SECONDS), "guarded retry must finish without a lock cycle")
            announcement.get(5, TimeUnit.SECONDS)
        } finally {
            releaseGuard.countDown()
            announcer.join(5_000)
        }
        assertFalse(announcer.isAlive, "announcement must finish without a lock cycle")
    }

    @Test
    fun `retry holds a message when current admission has expired`() = runTest {
        val room = Fixtures.room()
        val owner = Fixtures.primary(room, 1, 2)
        val issuer = Fixtures.key(90)
        val policy = RoomPolicy(KindredTier.KITH, listOf(Schnorr.publicKeyHex(issuer)))
        val proof = issueKindredProof(issuer, owner.participant, KindredTier.KITH, room.roomId, expiresAt = 10_000)
        val relay = FakeRelay()
        val store = object : RoomStorage {
            var value: ByteArray? = null
            override fun read() = value?.clone()
            override fun write(value: ByteArray) { this.value = value.clone() }
            override fun reset() { value = null }
        }
        val outbox = PendingChatOutbox(store, room.roomId, owner.participant, owner.devicePubkey, io = kotlin.coroutines.EmptyCoroutineContext)
        val mine = session(room, owner, relay, policy = policy, proof = proof, chatOutbox = outbox)
        mine.join(); advanceTimeBy(1_000); runCurrent()
        relay.confirmsPublications = false
        assertFalse(mine.sendChatDurable("Held"))
        advanceTimeBy(10_001_000)
        relay.confirmsPublications = true
        assertFalse(mine.retryPendingChat())
        assertEquals(PendingChatState.MOVED, mine.pendingChats.value.single().state)
        assertEquals(0, relay.countOfKind(KIND_CHAT))
        // Never sent as it stands, so it may be deleted, and nobody sees it.
        assertTrue(mine.deletePendingChat(mine.pendingChats.value.single().id))
        assertFalse(mine.pendingChat())
    }

    @Test
    fun `retry never republishes a message from another room epoch`() = runTest {
        val room = Fixtures.room()
        val owner = Fixtures.primary(room, 1, 2)
        val relay = FakeRelay()
        val store = object : RoomStorage {
            var value: ByteArray? = null
            override fun read() = value?.clone()
            override fun write(value: ByteArray) { this.value = value.clone() }
            override fun reset() { value = null }
        }
        val outbox = PendingChatOutbox(store, room.roomId, owner.participant, owner.devicePubkey, io = kotlin.coroutines.EmptyCoroutineContext)
        val stale = Events.sign(owner.deviceSecretKey, KIND_CHAT, 1,
            listOf(listOf("d", "old-epoch")), "old ciphertext", ByteArray(32))
        outbox.retain("old-epoch", stale)
        val mine = session(room, owner, relay, chatOutbox = outbox)
        mine.join(); advanceTimeBy(1_000); runCurrent()
        assertFalse(mine.retryPendingChat())
        assertTrue(mine.pendingChat())
        assertEquals(PendingChatState.MOVED, outbox.pending()!!.state)
        assertEquals(0, relay.countOfKind(KIND_CHAT))
    }

    private fun kotlinx.coroutines.test.TestScope.queueSession(room: dev.forgesworn.kithmoot.protocol.Room, owner: RoomIdentity, relay: FakeRelay): Pair<RoomSession, PendingChatOutbox> {
        val store = object : RoomStorage {
            var value: ByteArray? = null
            override fun read() = value?.clone()
            override fun write(value: ByteArray) { this.value = value.clone() }
            override fun reset() { value = null }
        }
        val outbox = PendingChatOutbox(store, room.roomId, owner.participant, owner.devicePubkey, io = kotlin.coroutines.EmptyCoroutineContext)
        return session(room, owner, relay, chatOutbox = outbox) to outbox
    }

    @Test
    fun `two sends while offline are both kept and go in order as the same events`() = runTest {
        val room = Fixtures.room()
        val owner = Fixtures.primary(room, 1, 2)
        val relay = FakeRelay()
        val (mine, outbox) = queueSession(room, owner, relay)
        mine.join(); advanceTimeBy(1_000); runCurrent()
        relay.reachable = false
        assertFalse(mine.sendChatDurable("first"))
        assertFalse(mine.sendChatDurable("second"))
        val kept = outbox.items()
        assertEquals(listOf("first", "second"), kept.map { it.text })
        assertTrue(kept.all { it.state == PendingChatState.WAITING })
        assertEquals(0, relay.countOfKind(KIND_CHAT))
        relay.reachable = true
        assertTrue(mine.retryPendingChat())
        assertEquals(kept.map { it.event.id }, relay.published.filter { it.kind == KIND_CHAT }.map { it.id })
        assertEquals(kept.map { it.event }, relay.published.filter { it.kind == KIND_CHAT })
        assertFalse(mine.pendingChat())
        assertEquals(listOf("first", "second"), mine.chat.value.map { it.body })
    }

    @Test
    fun `a refused send can be edited and the original is never published`() = runTest {
        val room = Fixtures.room()
        val owner = Fixtures.primary(room, 1, 2)
        val relay = FakeRelay()
        val (mine, outbox) = queueSession(room, owner, relay)
        mine.join(); advanceTimeBy(1_000); runCurrent()
        relay.confirmsPublications = false
        assertFalse(mine.sendChatDurable("Helo"))
        val refused = mine.pendingChats.value.single()
        assertEquals(PendingChatState.REFUSED, refused.state)
        assertEquals("Helo", mine.editPendingChat(refused.id))
        assertFalse(mine.pendingChat())
        relay.confirmsPublications = true
        assertTrue(mine.sendChatDurable("Hello"))
        val sent = relay.published.filter { it.kind == KIND_CHAT }
        assertEquals(1, sent.size)
        assertTrue(sent.single().id != refused.id)
        assertEquals(listOf("Hello"), mine.chat.value.map { it.body })
        assertNull(outbox.pending())
    }

    @Test
    fun `a send no relay answered cannot be edited or deleted only removed from the list`() = runTest {
        val room = Fixtures.room()
        val owner = Fixtures.primary(room, 1, 2)
        val relay = FakeRelay()
        val (mine, _) = queueSession(room, owner, relay)
        mine.join(); advanceTimeBy(1_000); runCurrent()
        relay.timesOut = true
        assertFalse(mine.sendChatDurable("Maybe"))
        val unknown = mine.pendingChats.value.single()
        assertEquals(PendingChatState.UNKNOWN, unknown.state)
        assertNull(mine.editPendingChat(unknown.id))
        assertFalse(mine.deletePendingChat(unknown.id))
        assertTrue(mine.pendingChat())
        // A later refusal does not turn a possibly-sent message into one never sent.
        relay.timesOut = false; relay.confirmsPublications = false
        assertFalse(mine.retryPendingChat())
        assertEquals(PendingChatState.UNKNOWN, mine.pendingChats.value.single().state)
        assertTrue(mine.removePendingChat(unknown.id))
        assertFalse(mine.pendingChat())
    }

    @Test
    fun `a message the room already shows leaves the pending list`() = runTest {
        val room = Fixtures.room()
        val owner = Fixtures.primary(room, 1, 2)
        val relay = FakeRelay()
        val (mine, outbox) = queueSession(room, owner, relay)
        mine.join(); advanceTimeBy(1_000); runCurrent()
        relay.timesOut = true
        assertFalse(mine.sendChatDurable("It got there"))
        val id = mine.pendingChats.value.single().messageId
        assertTrue(id.isNotEmpty())
        relay.timesOut = false
        // The echo of the very event, as a relay that had it after all would send.
        relay.publish(outbox.items().single().event)
        runCurrent()
        mine.reconcilePendingChats()
        assertTrue(mine.chat.value.any { it.id == id })
        assertTrue(mine.pendingChats.value.isEmpty())
    }

    @Test
    fun `a signal from a device in the roster is delivered`() = runTest {
        val room = Fixtures.room()
        val relay = FakeRelay()
        val owner = Fixtures.primary(room, 1, 2)
        val stranger = Fixtures.primary(room, 70, 71)

        val mine = session(room, owner, relay)
        val theirs = session(room, stranger, relay, seed = 11)
        val received = mutableListOf<UnwrappedSignal>()
        backgroundScope.launch { mine.signals.collect { received += it } }

        mine.join()
        advanceTimeBy(1_000)
        runCurrent()
        theirs.join()
        advanceTimeBy(2_000)
        runCurrent()

        theirs.sendSignal(owner.devicePubkey, SignalBody("offer", room.roomId, sdp = "v=0"))
        advanceTimeBy(1_000)
        runCurrent()

        assertEquals(1, received.size)
        assertEquals(stranger.devicePubkey, received.single().from)
        assertEquals("v=0", received.single().body.sdp)
    }

    @Test
    fun `a signal leaves without this device's local network addresses`() = runTest {
        val room = Fixtures.room()
        val relay = FakeRelay()
        val owner = Fixtures.primary(room, 1, 2)
        val stranger = Fixtures.primary(room, 70, 71)

        val mine = session(room, owner, relay)
        val theirs = session(room, stranger, relay, seed = 11)
        val received = mutableListOf<UnwrappedSignal>()
        backgroundScope.launch { mine.signals.collect { received += it } }

        mine.join()
        advanceTimeBy(1_000)
        runCurrent()
        theirs.join()
        advanceTimeBy(2_000)
        runCurrent()

        val srflx = "candidate:2 1 udp 1 203.0.113.7 40000 typ srflx raddr 192.168.1.20 rport 54321"
        theirs.sendSignal(owner.devicePubkey, SignalBody("offer", room.roomId,
            sdp = "v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\nc=IN IP4 192.168.1.20\r\n" +
                "a=candidate:1 1 udp 1 192.168.1.20 54321 typ host\r\na=$srflx\r\n"))
        theirs.sendSignal(owner.devicePubkey, SignalBody("ice", room.roomId, candidate = "candidate:1 1 udp 1 10.0.0.4 5 typ host"))
        theirs.sendSignal(owner.devicePubkey, SignalBody("ice", room.roomId, candidate = srflx))
        advanceTimeBy(1_000)
        runCurrent()

        assertEquals(3, received.size, "host candidates are sent again")
        val offer = received[0].body.sdp!!
        assertTrue(offer.contains("a=candidate:1 1 udp 1 192.168.1.20 54321 typ host") && offer.contains("raddr 0.0.0.0 rport 0"), offer)
        assertFalse(offer.contains("raddr 192.168.1.20"), offer)
        assertEquals("candidate:1 1 udp 1 10.0.0.4 5 typ host", received[1].body.candidate)
        assertEquals("candidate:2 1 udp 1 203.0.113.7 40000 typ srflx raddr 0.0.0.0 rport 0", received[2].body.candidate)
    }

    @Test
    fun `a valid annotation from a device in the roster is delivered, attributed to their participant`() = runTest {
        val room = Fixtures.room()
        val relay = FakeRelay()
        val owner = Fixtures.primary(room, 1, 2)
        val stranger = Fixtures.primary(room, 70, 71)

        val mine = session(room, owner, relay)
        val theirs = session(room, stranger, relay, seed = 11)
        val signals = mutableListOf<UnwrappedSignal>()
        val marks = mutableListOf<RemoteAnnotation>()
        backgroundScope.launch { mine.signals.collect { signals += it } }
        backgroundScope.launch { mine.annotations.collect { marks += it } }

        mine.join()
        advanceTimeBy(1_000)
        runCurrent()
        theirs.join()
        advanceTimeBy(2_000)
        runCurrent()

        val stroke = ScreenAnnotation(
            op = "stroke",
            shareId = "screen-track",
            strokeId = "s1",
            points = listOf(AnnotationPoint(0.1, 0.2), AnnotationPoint(0.8, 0.7)),
        )
        theirs.sendSignal(owner.devicePubkey, SignalBody("annotation", room.roomId, annotation = stroke))
        advanceTimeBy(1_000)
        runCurrent()

        assertEquals(1, marks.size)
        assertEquals(stranger.participant, marks.single().participant)
        assertEquals(stranger.devicePubkey, marks.single().device)
        assertEquals(stroke, marks.single().annotation)
        // Drawing never falls through to ordinary negotiation traffic.
        assertTrue(signals.isEmpty())
        repeat(480) { index ->
            theirs.sendSignal(owner.devicePubkey, SignalBody("annotation", room.roomId,
                annotation = stroke.copy(strokeId = "segment-$index")))
            runCurrent()
        }
        assertEquals(480, marks.size)
        theirs.sendSignal(owner.devicePubkey, SignalBody("offer", room.roomId, sdp = "v=0"))
        runCurrent()
        assertEquals(1, signals.size, "Drawing must not consume the negotiation allowance")
    }

    @Test
    fun `an annotation outside the documented bounds is discarded`() = runTest {
        val room = Fixtures.room()
        val relay = FakeRelay()
        val owner = Fixtures.primary(room, 1, 2)
        val stranger = Fixtures.primary(room, 70, 71)

        val mine = session(room, owner, relay)
        val theirs = session(room, stranger, relay, seed = 11)
        val marks = mutableListOf<RemoteAnnotation>()
        backgroundScope.launch { mine.annotations.collect { marks += it } }

        mine.join()
        advanceTimeBy(1_000)
        runCurrent()
        theirs.join()
        advanceTimeBy(2_000)
        runCurrent()

        // A single-point "stroke" is invalid (2 to 128 points required).
        val invalid = ScreenAnnotation(
            op = "stroke",
            shareId = "screen-track",
            strokeId = "s1",
            points = listOf(AnnotationPoint(0.1, 0.2)),
        )
        theirs.sendSignal(owner.devicePubkey, SignalBody("annotation", room.roomId, annotation = invalid))
        advanceTimeBy(1_000)
        runCurrent()

        assertTrue(marks.isEmpty())
    }

    @Test
    fun `an annotation from a device that is not in the room is refused`() = runTest {
        val room = Fixtures.room()
        val relay = FakeRelay()
        val owner = Fixtures.primary(room, 1, 2)

        val mine = session(room, owner, relay)
        val marks = mutableListOf<RemoteAnnotation>()
        backgroundScope.launch { mine.annotations.collect { marks += it } }
        mine.join()
        advanceTimeBy(1_000)
        runCurrent()

        val outsider = Fixtures.key(90)
        relay.publish(
            wrapSignal(
                body = SignalBody(
                    "annotation",
                    room.roomId,
                    annotation = ScreenAnnotation(
                        "stroke", "screen-track", "s1",
                        points = listOf(AnnotationPoint(0.1, 0.2), AnnotationPoint(0.8, 0.7)),
                    ),
                ),
                senderSecretKey = outsider,
                recipientPubkey = owner.devicePubkey,
                createdAt = currentTime / 1000,
            ).wrap,
        )
        advanceTimeBy(1_000)
        runCurrent()

        assertTrue(marks.isEmpty())
    }

    private val relayTestEndpoint = "spry://1b84c5567b126440995d3ed5aaba0565d71e1834604819ff9c17f5e9d5dd078f?relay=wss%3A%2F%2Frelay.example%2F"

    @Test
    fun `a relay test from a device in the roster arrives on its own budget and never as negotiation`() = runTest {
        val room = Fixtures.room()
        val relay = FakeRelay()
        val owner = Fixtures.primary(room, 1, 2)
        val stranger = Fixtures.primary(room, 70, 71)

        val mine = session(room, owner, relay)
        val theirs = session(room, stranger, relay, seed = 11)
        val signals = mutableListOf<UnwrappedSignal>()
        val tests = mutableListOf<RemoteRelayTest>()
        backgroundScope.launch { mine.signals.collect { signals += it } }
        backgroundScope.launch { mine.relayTests.collect { tests += it } }

        mine.join()
        advanceTimeBy(1_000)
        runCurrent()
        theirs.join()
        advanceTimeBy(2_000)
        runCurrent()

        val request = dev.forgesworn.kithmoot.protocol.RelayTestRequest("0123456789abcdef", relayTestEndpoint).toJson()
        // No media connection exists between the two: the roster alone admits it.
        assertTrue(theirs.sendRelayTest(owner.devicePubkey, "relay-test", request))
        runCurrent()
        assertEquals(1, tests.size)
        assertEquals(stranger.participant, tests.single().participant)
        assertEquals(stranger.devicePubkey, tests.single().device)
        assertEquals("relay-test", tests.single().type)
        assertEquals(request, tests.single().relayTest)
        assertTrue(signals.isEmpty(), "a relay test is never negotiation")

        repeat(10) { index ->
            theirs.sendRelayTest(owner.devicePubkey, "relay-test",
                dev.forgesworn.kithmoot.protocol.RelayTestRequest("%016x".format(index + 1), relayTestEndpoint).toJson())
            runCurrent()
        }
        assertEquals(8, tests.size, "eight relay-test signals per sender per window")
        theirs.sendSignal(owner.devicePubkey, SignalBody("offer", room.roomId, sdp = "v=0"))
        runCurrent()
        assertEquals(1, signals.size, "relay tests must not consume the negotiation allowance")
    }

    @Test
    fun `a relay test is sent only to a device in the roster`() = runTest {
        val room = Fixtures.room()
        val relay = FakeRelay()
        val owner = Fixtures.primary(room, 1, 2)
        val mine = session(room, owner, relay)
        mine.join()
        advanceTimeBy(1_000)
        runCurrent()
        val request = dev.forgesworn.kithmoot.protocol.RelayTestRequest("0123456789abcdef", relayTestEndpoint).toJson()
        assertFalse(mine.sendRelayTest(Fixtures.primary(room, 70, 71).devicePubkey, "relay-test", request))
        assertFalse(mine.sendRelayTest(owner.devicePubkey, "relay-test", request), "never to this device itself")
    }

    @Test
    fun `a relay test from a device that is not in the room is refused`() = runTest {
        val room = Fixtures.room()
        val relay = FakeRelay()
        val owner = Fixtures.primary(room, 1, 2)

        val mine = session(room, owner, relay)
        val tests = mutableListOf<RemoteRelayTest>()
        backgroundScope.launch { mine.relayTests.collect { tests += it } }
        mine.join()
        advanceTimeBy(1_000)
        runCurrent()

        relay.publish(
            wrapSignal(
                body = SignalBody("relay-test", room.roomId,
                    relayTest = dev.forgesworn.kithmoot.protocol.RelayTestRequest("0123456789abcdef", relayTestEndpoint).toJson()),
                senderSecretKey = Fixtures.key(90),
                recipientPubkey = owner.devicePubkey,
                createdAt = currentTime / 1000,
            ).wrap,
        )
        advanceTimeBy(1_000)
        runCurrent()

        assertTrue(tests.isEmpty())
    }

    @Test
    fun `a signal from a device that is not in the room is refused`() = runTest {
        val room = Fixtures.room()
        val relay = FakeRelay()
        val owner = Fixtures.primary(room, 1, 2)

        val mine = session(room, owner, relay)
        val received = mutableListOf<UnwrappedSignal>()
        backgroundScope.launch { mine.signals.collect { received += it } }
        mine.join()
        advanceTimeBy(1_000)
        runCurrent()

        // A well-formed, correctly encrypted offer from somebody who never
        // announced themselves. Answering it would mean opening a peer
        // connection to a stranger who is not in the room.
        val outsider = Fixtures.key(90)
        relay.publish(
            wrapSignal(
                body = SignalBody("offer", room.roomId, sdp = "v=0"),
                senderSecretKey = outsider,
                recipientPubkey = owner.devicePubkey,
                // Stamped on the session's own clock: otherwise this is
                // refused for staleness and the test proves nothing about
                // whether the sender is in the room.
                createdAt = currentTime / 1000,
            ).wrap,
        )
        advanceTimeBy(1_000)
        runCurrent()

        assertEquals(0, received.size)
        assertTrue(relay.countOfKind(KIND_SIGNAL_WRAP) > 0, "the wrap really was published")
    }

    @Test
    fun `BUG (I5)- a replayed signal is delivered once, however many times a relay sends it`() = runTest {
        // Publishing to every relay means hearing the same wrap from every
        // relay, and a relay that means harm can send it again later.
        val room = Fixtures.room()
        val relay = FakeRelay()
        val owner = Fixtures.primary(room, 1, 2)
        val stranger = Fixtures.primary(room, 70, 71)

        val mine = session(room, owner, relay)
        val theirs = session(room, stranger, relay, seed = 11)
        val received = mutableListOf<UnwrappedSignal>()
        backgroundScope.launch { mine.signals.collect { received += it } }

        mine.join()
        advanceTimeBy(1_000)
        runCurrent()
        theirs.join()
        advanceTimeBy(2_000)
        runCurrent()

        val wrap = wrapSignal(
            body = SignalBody("offer", room.roomId, sdp = "v=0"),
            senderSecretKey = stranger.deviceSecretKey,
            recipientPubkey = owner.devicePubkey,
            createdAt = currentTime / 1000,
        ).wrap
        relay.publish(wrap)
        advanceTimeBy(1_000)
        runCurrent()
        relay.publish(wrap)
        advanceTimeBy(1_000)
        runCurrent()

        assertEquals(1, received.size)
    }

    @Test
    fun `BUG (I5)- a stale signal is refused`() = runTest {
        val room = Fixtures.room()
        val relay = FakeRelay()
        val owner = Fixtures.primary(room, 1, 2)
        val stranger = Fixtures.primary(room, 70, 71)

        val mine = session(room, owner, relay)
        val theirs = session(room, stranger, relay, seed = 11)
        val received = mutableListOf<UnwrappedSignal>()
        backgroundScope.launch { mine.signals.collect { received += it } }

        mine.join()
        advanceTimeBy(1_000)
        runCurrent()
        theirs.join()
        advanceTimeBy(2_000)
        runCurrent()

        // A wrap captured a minute ago and played back now.
        relay.publish(
            wrapSignal(
                body = SignalBody("offer", room.roomId, sdp = "v=0"),
                senderSecretKey = stranger.deviceSecretKey,
                recipientPubkey = owner.devicePubkey,
                createdAt = currentTime / 1000 - SIGNAL_MAX_AGE_SECONDS - 40,
            ).wrap,
        )
        advanceTimeBy(1_000)
        runCurrent()

        assertEquals(0, received.size)
        assertTrue(relay.countOfKind(KIND_SIGNAL_WRAP) > 0, "the wrap really was published")
    }

    @Test
    fun `BUG (I5)- one device cannot flood the room with signals`() = runTest {
        val room = Fixtures.room()
        val relay = FakeRelay()
        val owner = Fixtures.primary(room, 1, 2)
        val stranger = Fixtures.primary(room, 70, 71)

        val mine = session(room, owner, relay)
        val theirs = session(room, stranger, relay, seed = 11)
        val received = mutableListOf<UnwrappedSignal>()
        backgroundScope.launch { mine.signals.collect { received += it } }

        mine.join()
        advanceTimeBy(1_000)
        runCurrent()
        theirs.join()
        advanceTimeBy(2_000)
        runCurrent()

        for (i in 0 until MAX_SIGNALS_PER_WINDOW + 25) {
            relay.publish(
                wrapSignal(
                    body = SignalBody("ice", room.roomId, candidate = "candidate:$i"),
                    senderSecretKey = stranger.deviceSecretKey,
                    recipientPubkey = owner.devicePubkey,
                    createdAt = currentTime / 1000,
                ).wrap,
            )
        }
        runCurrent()

        assertEquals(MAX_SIGNALS_PER_WINDOW, received.size)
    }

    @Test
    fun `a signal from our own other device negotiates its camera`() = runTest {
        val room = Fixtures.room()
        val relay = FakeRelay()
        val owner = Fixtures.primary(room, 1, 2)
        val phone = Fixtures.secondary(room, owner, 30)

        val laptopSession = session(room, owner, relay)
        val phoneSession = session(room, phone, relay, seed = 11)
        val received = mutableListOf<UnwrappedSignal>()
        backgroundScope.launch { laptopSession.signals.collect { received += it } }
        laptopSession.join()
        advanceTimeBy(1_000)
        runCurrent()
        phoneSession.join()
        advanceTimeBy(2_000)
        runCurrent()

        phoneSession.sendSignal(owner.devicePubkey, SignalBody("offer", room.roomId, sdp = "v=0"))
        advanceTimeBy(1_000)
        runCurrent()

        // Own sibling cameras need a real offer too.
        assertEquals(1, received.size)
    }

    @Test
    fun `leaving releases the microphone, and takes the device with it`() = runTest {
        val room = Fixtures.room()
        val relay = FakeRelay()
        val owner = Fixtures.primary(room, 1, 2)
        val stranger = Fixtures.primary(room, 70, 71)

        val mine = session(room, owner, relay)
        val theirs = session(room, stranger, relay, seed = 11)
        mine.join()
        advanceTimeBy(1_000)
        runCurrent()
        theirs.join()
        advanceTimeBy(2_000)
        runCurrent()
        mine.claim(Roles.MIC)
        mine.setTracks(listOf(TrackRef("mic-1", Roles.MIC)))
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(owner.devicePubkey, theirs.participants.value.single { it.participant == owner.participant }.micDevice)

        mine.leave()
        advanceTimeBy(2_000)
        runCurrent()

        // The farewell is marked `left`, so the device does not linger until
        // its presence lapses: it is gone at once, and its microphone and
        // tracks - the part that would otherwise be audible - with it.
        assertEquals(null, theirs.participants.value.singleOrNull { it.participant == owner.participant })
        assertEquals(1, theirs.participants.value.size)
    }

    @Test
    fun `a stale roster entry does not overwrite a newer one`() = runTest {
        val room = Fixtures.room()
        val relay = FakeRelay()
        val owner = Fixtures.primary(room, 1, 2)
        val stranger = Fixtures.primary(room, 70, 71)

        val mine = session(room, owner, relay)
        val theirs = session(room, stranger, relay, seed = 11)
        mine.join()
        advanceTimeBy(1_000)
        runCurrent()
        theirs.join()
        advanceTimeBy(2_000)
        runCurrent()

        val staleEvent = relay.published.first { it.pubkey == stranger.devicePubkey }
        advanceTimeBy(5_000)
        theirs.setTracks(listOf(TrackRef("cam-1", Roles.CAMERA)))
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(1, mine.participants.value.single { it.participant == stranger.participant }.tracks.size)

        // A relay replaying an old entry must not be able to undo a newer one.
        relay.publish(staleEvent)
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(1, mine.participants.value.single { it.participant == stranger.participant }.tracks.size)
    }
}
