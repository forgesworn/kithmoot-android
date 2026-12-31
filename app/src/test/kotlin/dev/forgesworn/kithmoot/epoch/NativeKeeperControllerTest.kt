package dev.forgesworn.kithmoot.epoch

import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.protocol.*
import dev.forgesworn.kithmoot.relay.*
import dev.forgesworn.kithmoot.service.OwedNoticeSweep
import dev.forgesworn.kithmoot.session.*
import dev.forgesworn.kithmoot.storage.OwedNotices
import dev.forgesworn.kithmoot.storage.RoomStorage
import dev.forgesworn.kithmoot.storage.RoomRepository
import dev.forgesworn.kithmoot.storage.SavedRoom
import dev.forgesworn.kithmoot.support.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.json.*
import org.junit.Test
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class NativeKeeperControllerTest {
    private class Store : RoomStorage {
        var bytes: ByteArray? = null; var fail = false
        var writes = 0
        var onWrite: () -> Unit = {}
        override fun read() = bytes?.clone()
        override fun write(value: ByteArray) { if (fail) error("Disk unavailable"); onWrite(); bytes = value.clone(); writes += 1 }
        override fun reset() = error("Do not reset retry or authority debt")
    }

    @Test fun actual_keeper_registers_independent_invitation_and_epoch_filters_on_only_selected_lanes() = runTest {
        for (route in RoomRoute.entries) {
            val r = Rig(this, route)
            try {
                r.start()
                assertIs<NativeKeeperController.State.Ready>(r.controller!!.state.value)
                val invitationId = deriveInvitationId(r.invitation)
                val observed = mutableListOf<JsonObject>()
                r.link.offered.mapNotNull(RoomMeshWire::decode).filter { it.first == RoomMeshWire.QUERY }.forEach {
                    it.second.getValue("filters").jsonArray.map { f -> f.jsonObject }
                        .filter { f -> f["kinds"]?.jsonArray?.any { k -> k.jsonPrimitive.int in setOf(20466,20468) } == true }
                        .also { filters -> if (filters.isNotEmpty()) {
                            assertEquals(1, filters.size); observed += filters.single()
                        } }
                }
                val meshFilters = observed.toList(); observed.clear()
                r.sockets.opened.flatMap { it.sent }.filter { it.startsWith("[\"REQ\"") }.forEach {
                    val filters = Json.parseToJsonElement(it).jsonArray.drop(2).map { f -> f.jsonObject }
                        .filter { f -> f["kinds"]?.jsonArray?.any { k -> k.jsonPrimitive.int in setOf(20466,20468) } == true }
                    if (filters.isNotEmpty()) { assertEquals(1, filters.size); observed += filters.single() }
                }
                for ((selected, filters) in listOf(route.nearby to meshFilters, route.internet to observed.toList())) {
                    assertEquals(if (selected) 2 else 0, filters.size)
                    if (selected) {
                        assertEquals(setOf(20466,20468), filters.map { it.getValue("kinds").jsonArray.single().jsonPrimitive.int }.toSet())
                        assertEquals(setOf(invitationId,r.room.roomId), filters.map { it.getValue("#d").jsonArray.single().jsonPrimitive.content }.toSet())
                        assertTrue(filters.all { it.getValue("#p").jsonArray.single() == JsonPrimitive(r.binding.authority) })
                    }
                }
            } finally { r.stop() }
        }
    }

    @Test fun failed_actual_reader_registration_keeps_the_native_source_unchanged_and_startup_held() = runTest {
        val r = Rig(this, RoomRoute.NEARBY)
        try {
            val original = r.sourceStore.bytes!!.clone()
            r.link.onOffer = { bytes ->
                val decoded = RoomMeshWire.decode(bytes)
                if (decoded?.first == RoomMeshWire.QUERY) {
                    val filters = decoded.second.getValue("filters").jsonArray
                    if (filters.size == 1 && filters.single().jsonObject["kinds"]?.jsonArray?.singleOrNull()
                            ?.jsonPrimitive?.int in setOf(20466,20468)) error("query offer unavailable")
                }
            }
            assertFailsWith<IllegalStateException> { r.start() }
            runCurrent()
            assertTrue(original.contentEquals(r.sourceStore.bytes), "Listener registration must not mutate or re-sign the source")
            assertTrue(r.link.events().none { it.kind in setOf(KIND_INVITATION_GRANT,KIND_EPOCH_GRANT,KIND_ROOM_REKEY,KIND_INVITATION_RETIREMENT) })
            assertFails { r.live.sendChat("Failed local registration cannot release startup") }
        } finally { r.link.onOffer = null; r.stop() }
    }
    private class Link(private val scope: String) : RoomMeshLink {
        var receive: ((ByteArray, String) -> Unit)? = null
        val offered = mutableListOf<ByteArray>()
        var onOffer: ((ByteArray) -> Unit)? = null
        var up = true
        override fun subscribe(receive: (ByteArray, String) -> Unit): AutoCloseable {
            this.receive = receive
            return AutoCloseable { this.receive = null }
        }
        override fun offer(bytes: ByteArray, to: String?) { offered += bytes.clone(); if (up) onOffer?.invoke(bytes.clone()) }
        override suspend fun resetQueued() = Unit
        override fun reachable() = up
        override fun close() { up = false }
        fun inject(event: NostrEvent) { receive?.invoke(RoomMeshWire.encode(RoomMeshWire.EVENT,
            buildJsonObject { put("scope", scope); put("event", event.toJson()) }), "fixture-peer") }
        fun events() = offered.mapNotNull { RoomMeshWire.decode(it)?.second?.get("event")?.jsonObject?.let(NostrEvent::fromJson) }
    }
    private class Rig(val test: TestScope, val route: RoomRoute, createdAt: Long = 0) {
        val creation = NativeKeeperCreation.fresh(createdAt)
        val secret = creation.roomSecret(); val invitation = creation.invitation()
        val room = deriveRoom(secret); val owner = Fixtures.primary(room, 5, 6); val member = Fixtures.primary(room, 1, 2)
        val binding = NativeKeeperBinding(room.roomId, creation.authority, owner.participant, owner.devicePubkey,
            route, if (route.internet) listOf("wss://fixture.invalid/") else emptyList())
        val queueBinding = RoomRekeyBinding(room.roomId, binding.authority, owner.devicePubkey, binding.meshScope, binding.relays, route)
        val sourceStore = Store(); val receiverStore = Store(); val queueStore = Store()
        val vault = EpochVault(receiverStore).also { it.initialise(room.roomId, binding.authority, secret, 0) }
        val link = Link(RoomNearbyDiscovery.scope(room.roomId))
        val mesh = if (route.nearby) RoomMeshTransport(RoomNearbyDiscovery.scope(room.roomId), link) { test.currentTime / 1000 } else null
        val sockets = FakeSocketFactory()
        val internet = if (route.internet) RelayPool(binding.relays, sockets, test.backgroundScope, now = { test.currentTime }) else null
        val transport: RoomTransport = when (route) {
            RoomRoute.NEARBY -> requireNotNull(mesh)
            RoomRoute.INTERNET -> requireNotNull(internet)
            RoomRoute.MIXED -> HybridRoomTransport(requireNotNull(mesh), requireNotNull(internet)) { test.currentTime / 1000 }
        }
        var live = newSession()
        var whenHeld: () -> Unit = {}
        var beforeFollowing: suspend () -> Unit = {}
        fun newSession() = test.session(room, owner, FakeRelay(), authority = binding.authority, transport = transport,
            initialEpoch = vault.get(room.roomId)!!.let { deriveEpoch(RoomEpoch(it.currentEpoch, it.currentSecret)) },
            initialRemoved = vault.get(room.roomId)!!.removed, onEpochBlocked = { whenHeld() },
            epochGate = { event, notice ->
                beforeFollowing()
                if (notice.closed) vault.terminal(room.roomId, notice.epoch - 1, notice, event.id, test.currentTime / 1000)
                else assertNotNull(vault.follow(room.roomId, notice, event.id, test.currentTime / 1000))
                EpochGateResult.COMMITTED
            })
        var source = NativeKeeperJournal.create(sourceStore, binding, creation, owner.credential) { test.currentTime / 1000 }
        var ledger = RoomRekeyLedger(queueStore, queueBinding, { test.currentTime }, true)
        var selected = true
        var controller: NativeKeeperController? = null
        val indexStore = Store()
        val index = RoomRepository(indexStore)
        var replacementIndexEnabled = false
        fun enableReplacement() {
            source.recordCourierCreated(ledger)
            index.save(SavedRoom.create(secret, owner, encodeInvitationUrl("https://fixture.invalid/join", invitation, binding.relays),
                binding.relays, "Generation fixture", 0, host = null, authority = binding.authority, route = route).withNativeAuthority(source))
            replacementIndexEnabled = true
        }
        suspend fun start(parent: CoroutineScope = test.backgroundScope) {
            internet?.start(); test.runCurrent(); sockets.openAll(); test.runCurrent()
            live.join(); test.runCurrent()
            controller = if (replacementIndexEnabled) NativeKeeperController.startForRoom(source, vault, live, ledger,
                NativeKeeperEndpoints(queueBinding, mesh, internet), parent, { selected }, index, StandardTestDispatcher(test.testScheduler))
            else NativeKeeperController.start(source, vault, live, ledger, NativeKeeperEndpoints(queueBinding, mesh, internet),
                parent, { selected }, StandardTestDispatcher(test.testScheduler))
            test.runCurrent()
        }
        fun events(lane: RekeyLane): List<NostrEvent> = if (lane == RekeyLane.NEARBY) link.events()
            else sockets.opened.flatMap { it.publishedFrames() }.map { NostrEvent.fromJson(Json.parseToJsonElement(it).jsonArray[1]) }
        fun inject(event: NostrEvent, lane: RekeyLane) {
            if (lane == RekeyLane.NEARBY) link.inject(event)
            else sockets.opened.last().let { socket -> socket.requestedSubscriptions().forEach { socket.deliverEvent(it, event) } }
        }
        fun acknowledge() { events(RekeyLane.INTERNET).forEach { sockets.opened.last().deliverOk(it.id, true) } }
        suspend fun stop() {
            controller?.stop() ?: run { source.close(); ledger.close() }
            live.leave(); mesh?.close(); internet?.stop(); secret.fill(0); invitation.bearer.fill(0)
        }
    }

    /** Control only the actual lock, never a source, epoch or readiness value. */
    private fun RoomSession.retryTestEpochMutex(): Mutex =
        RoomSession::class.java.getDeclaredField("epochMutex").apply { isAccessible = true }.get(this) as Mutex

    private suspend fun TestScope.reopenedReplacementForRetry(route: RoomRoute): Rig {
        val r = Rig(this, route)
        try {
            r.enableReplacement(); r.start(); r.acknowledge(); runCurrent()
            r.controller!!.rekey(listOf(r.owner.credential)); runCurrent(); r.acknowledge(); runCurrent()
            assertEquals(NativeKeeperController.State.Ready(1, KeeperPhase.ACTIVE), r.controller!!.state.value)
            val replacing = async { r.controller!!.replaceObservedInvitation(r.controller!!.hosting.value) }
            runCurrent()
            repeat(4) { r.acknowledge(); runCurrent() }
            assertTrue(replacing.isCompleted, "Actual selected lanes must acknowledge the exact replacement originals")
            replacing.await(); runCurrent()
            assertEquals(1, r.source.snapshot().invitationGeneration)
            assertNull(r.source.snapshot().replacement)
            val previousOwner = r.controller!!.hosting.value.ownerGeneration
            r.controller!!.stop(); r.controller = null; r.live.leave()
            r.source = NativeKeeperJournal.open(r.sourceStore, r.binding) { currentTime / 1000 }
            r.ledger = RoomRekeyLedger(r.queueStore, r.queueBinding, { currentTime }, false)
            r.live = r.newSession(); r.start(); r.acknowledge(); runCurrent()
            assertNotEquals(previousOwner, r.controller!!.hosting.value.ownerGeneration)
            assertEquals(NativeKeeperController.State.Ready(1, KeeperPhase.ACTIVE), r.controller!!.state.value)
            assertEquals(KeeperPhase.ACTIVE, r.source.verifyReceiver(r.vault, r.live))
            r.index.get(r.binding.room)!!.verifyNativeAuthority(r.source)
            return r
        } catch (failure: Throwable) {
            try { r.stop() } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
            throw failure
        }
    }

    private suspend fun TestScope.matchingEpochContentionKeepsTheOwnerRecoverable(route: RoomRoute) {
        val r = reopenedReplacementForRetry(route)
        val mutex = r.live.retryTestEpochMutex()
        var held = false
        try {
            val keys = r.live.epochKeys()
            val original = r.source.snapshot().epochCause
            val owner = r.controller!!.hosting.value.ownerGeneration
            val source = r.sourceStore.bytes!!.clone(); val courier = r.queueStore.bytes!!.clone()
            val receiver = r.receiverStore.bytes!!.clone(); val index = r.indexStore.bytes!!.clone()
            assertTrue(r.live.keeperEpochMatches(keys, emptyList()))
            assertTrue(mutex.tryLock()); held = true
            assertFalse(r.live.keeperEpochMatches(keys, emptyList()), "The real tryLock branch must refuse a matching epoch")
            assertIs<RoomEpochState.Active>(r.live.epochState.value)
            assertEquals(1, r.live.epochKeys().epoch)
            r.controller!!.retry(); runCurrent()
            val state = r.controller!!.state.value
            assertTrue(state !is NativeKeeperController.State.Ready && state != NativeKeeperController.State.Failed,
                "Matching receiver contention must hold the owner recoverably; actual=" + state)
            assertEquals(owner, r.controller!!.hosting.value.ownerGeneration)
            assertTrue(source.contentEquals(r.sourceStore.bytes), "No source write during incomplete verification")
            assertTrue(courier.contentEquals(r.queueStore.bytes), "No courier write during incomplete verification")
            assertTrue(receiver.contentEquals(r.receiverStore.bytes), "No receiver write during incomplete verification")
            assertTrue(index.contentEquals(r.indexStore.bytes), "No index write during incomplete verification")
            assertFails { r.controller!!.rekeyObservedMembers(r.controller!!.hosting.value) }
            assertFails { r.live.sendChat("Unverified owner must keep startup traffic held") }
            mutex.unlock(); held = false
            advanceTimeBy(5_000); runCurrent()
            assertEquals(NativeKeeperController.State.Ready(1, KeeperPhase.ACTIVE), r.controller!!.state.value)
            assertEquals(owner, r.controller!!.hosting.value.ownerGeneration)
            assertEquals(original, r.source.snapshot().epochCause)
            assertEquals(original, r.vault.get(r.room.roomId)!!.activationCause)
            assertEquals(1, r.source.snapshot().invitationGeneration)
            assertNull(r.source.snapshot().replacement)
            assertEquals(KeeperPhase.ACTIVE, r.source.verifyReceiver(r.vault, r.live))
            r.live.sendChat("Same approved epoch after the receiver lock releases"); runCurrent()
        } finally { if (held) mutex.unlock(); r.stop() }
    }

    @Test fun receiverRetry_matchingEpochContentionNearbyKeepsTheOwnerRecoverable() = runTest {
        matchingEpochContentionKeepsTheOwnerRecoverable(RoomRoute.NEARBY)
    }

    @Test fun receiverRetry_matchingEpochContentionInternetKeepsTheOwnerRecoverable() = runTest {
        matchingEpochContentionKeepsTheOwnerRecoverable(RoomRoute.INTERNET)
    }

    @Test fun receiverRetry_matchingEpochContentionMixedKeepsTheOwnerRecoverable() = runTest {
        matchingEpochContentionKeepsTheOwnerRecoverable(RoomRoute.MIXED)
    }

    @Test fun receiverRetry_stableLiveMismatchStillRefusesReadiness() = runTest {
        for (route in RoomRoute.entries) {
            val r = reopenedReplacementForRetry(route)
            var successor: RoomSession? = null
            try {
                val current = r.newSession().also { successor = it }
                current.join(); runCurrent()
                val original = r.source.prepareRekey(listOf(r.owner.credential)).single()
                r.ledger.admit(original); r.source.queued(original)
                current.applyKeeperRekey(original, r.binding.participant, r.binding.device)
                assertTrue(r.source.completePending(r.vault, current))
                assertEquals(2, r.source.snapshot().epoch)
                assertEquals(2, r.vault.get(r.room.roomId)!!.currentEpoch)
                assertEquals(1, r.live.epochKeys().epoch)
                assertEquals(KeeperPhase.ACTIVE, r.source.verifyReceiver(r.vault, current))
                assertTrue(r.live.retryTestEpochMutex().tryLock())
                r.live.retryTestEpochMutex().unlock()
                val source = r.sourceStore.bytes!!.clone(); val receiver = r.receiverStore.bytes!!.clone()
                r.controller!!.retry(); runCurrent()
                assertEquals(NativeKeeperController.State.Failed, r.controller!!.state.value)
                assertTrue(source.contentEquals(r.sourceStore.bytes), "A stable mismatch cannot repair or re-sign the source")
                assertTrue(receiver.contentEquals(r.receiverStore.bytes), "A stable mismatch cannot replace the receiver")
                assertFails { r.live.sendChat("A mismatched live receiver stays held") }
            } finally { successor?.leave(); r.stop() }
        }
    }

    @Test fun receiverRetry_withdrawalDuringContentionCannotRepublishReady() = runTest {
        for (route in RoomRoute.entries) {
            val r = reopenedReplacementForRetry(route)
            val mutex = r.live.retryTestEpochMutex()
            var held = false
            try {
                val source = r.sourceStore.bytes!!.clone(); val receiver = r.receiverStore.bytes!!.clone()
                assertTrue(mutex.tryLock()); held = true
                r.controller!!.retry(); runCurrent()
                r.selected = false
                r.controller!!.close(); runCurrent()
                mutex.unlock(); held = false
                advanceTimeBy(10_000); runCurrent()
                assertFalse(r.controller!!.state.value is NativeKeeperController.State.Ready)
                assertFalse(r.controller!!.hosting.value.canShareInvitation)
                assertTrue(source.contentEquals(r.sourceStore.bytes), "A withdrawn owner cannot mutate its source")
                assertTrue(receiver.contentEquals(r.receiverStore.bytes), "A withdrawn owner cannot mutate its receiver")
                assertFails { r.live.sendChat("A withdrawn owner cannot release traffic") }
            } finally { if (held) mutex.unlock(); r.stop() }
        }
    }

    @Test fun receiverRetry_authenticatedSameEpochReplayKeepsTheOriginalAuthority() = runTest {
        for (route in RoomRoute.entries) {
            val r = reopenedReplacementForRetry(route)
            try {
                val cause = r.source.snapshot().epochCause
                val original = r.ledger.status().entries.single { it.event.id == cause }.event
                val source = r.sourceStore.bytes!!.clone(); val receiver = r.receiverStore.bytes!!.clone()
                r.inject(original, if (route.nearby) RekeyLane.NEARBY else RekeyLane.INTERNET)
                runCurrent()
                r.controller!!.retry(); runCurrent()
                assertEquals(NativeKeeperController.State.Ready(1, KeeperPhase.ACTIVE), r.controller!!.state.value)
                assertEquals(cause, r.source.snapshot().epochCause)
                assertEquals(cause, r.vault.get(r.room.roomId)!!.activationCause)
                assertEquals(KeeperPhase.ACTIVE, r.source.verifyReceiver(r.vault, r.live))
                assertTrue(source.contentEquals(r.sourceStore.bytes), "An adopted original cannot re-sign or advance its source")
                assertTrue(receiver.contentEquals(r.receiverStore.bytes), "An adopted original cannot replace its receiver")
                r.live.sendChat("Authenticated same-epoch replay keeps the approved room usable"); runCurrent()
            } finally { r.stop() }
        }
    }

    @Test fun pending_recovery_does_not_hold_a_second_epoch_after_an_echo_wins_the_receiver_mutex() = runTest {
        for (route in RoomRoute.entries) {
            val r = Rig(this, route)
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var receiverGateEntries = 0
            try {
                r.start()
                r.live.holdKeeperTransition(r.room.roomId, r.binding.authority, r.owner.participant, r.owner.devicePubkey)
                val original = r.source.prepareRekey(listOf(r.owner.credential)).single()
                val writesBefore = r.receiverStore.writes
                r.beforeFollowing = { receiverGateEntries += 1; entered.complete(Unit); release.await() }
                r.inject(original, if (route.nearby) RekeyLane.NEARBY else RekeyLane.INTERNET)
                runCurrent()
                assertTrue(entered.isCompleted)
                assertEquals(0, r.live.epochKeys().epoch)
                assertEquals(RoomEpochState.Updating(1), r.live.epochState.value)
                r.controller!!.retry()
                runCurrent()
                assertIs<NativeKeeperController.State.Pending>(r.controller!!.state.value)
                assertEquals(listOf(original), r.source.snapshot().pending)
                release.complete(Unit)
                runCurrent()
                println("NATIVE_KEEPER_ECHO_STATE route=" + route.stored + " state=" + r.controller!!.state.value +
                    " receiverEpoch=" + r.live.epochKeys().epoch + " diagnostic=" + r.controller!!.failureDiagnostic)
                assertEquals(NativeKeeperController.State.Ready(1, KeeperPhase.ACTIVE), r.controller!!.state.value)
                assertIs<RoomEpochState.Active>(r.live.epochState.value)
                assertEquals(1, r.live.epochKeys().epoch)
                assertEquals(original.id, r.vault.get(r.room.roomId)!!.activationCause)
                assertEquals(original.id, r.source.snapshot().epochCause)
                assertTrue(r.source.snapshot().pending.isEmpty())
                assertEquals(1, receiverGateEntries)
                assertEquals(2, r.receiverStore.writes - writesBefore, "The receiver retains pending then commits the exact original")
                val retained = r.ledger.status()
                assertEquals(original.id, retained.entries.single().event.id)
                val bytes = original.toJson().toString().toByteArray(Charsets.UTF_8).size
                assertEquals(bytes * retained.entries.single().nearby.attempts, retained.nearbyBytes)
                assertEquals(bytes * retained.entries.single().internet.attempts, retained.internetBytes)
                assertEquals(0, r.events(if (route.nearby) RekeyLane.NEARBY else RekeyLane.INTERNET)
                    .count { it.kind == KIND_ROOM_REKEY && it.id != original.id })
                r.live.sendChat("Fresh traffic after the exact echoed original")
                runCurrent()
                println("NATIVE_KEEPER_ECHO_MEASUREMENT " + buildJsonObject {
                    put("route", route.stored); put("noticeId", original.id)
                    put("receiverCause", r.vault.get(r.room.roomId)!!.activationCause)
                    put("sourceEpoch", r.source.snapshot().epoch); put("receiverEpoch", r.live.epochKeys().epoch)
                    put("nearbyAttempts", retained.entries.single().nearby.attempts)
                    put("internetAttempts", retained.entries.single().internet.attempts)
                    put("nearbyBytes", retained.nearbyBytes); put("internetBytes", retained.internetBytes)
                    put("receiverGateEntries", receiverGateEntries); put("receiverWrites", r.receiverStore.writes - writesBefore)
                    put("echoGatePaused", true); put("exactOriginal", true); put("freshChat", true)
                    put("processDeath", false); put("participantReceipt", false)
                })
            } finally { release.complete(Unit); r.beforeFollowing = {}; r.stop() }
        }
    }

    @Test fun two_real_replacements_reopen_the_oldest_cache_and_resend_its_notice_without_changing_chat_epoch() = runTest {
        val r = Rig(this, RoomRoute.NEARBY)
        try {
            r.enableReplacement(); r.start()
            val originalRequest = encodeLivePersistentRequest(LivePersistentContext(r.invitation, r.room.roomId), Fixtures.key(31), currentTime / 1000)
            val originalAnswer = assertNotNull(r.source.answer(originalRequest, RekeyLane.NEARBY))
            r.controller!!.retry(); runCurrent()
            val originalEpoch = r.source.epoch()
            val stale = r.controller!!.hosting.value
            repeat(2) {
                r.controller!!.replaceObservedInvitation(r.controller!!.hosting.value); runCurrent()
                assertEquals(it + 1, r.source.snapshot().invitationGeneration)
                assertNull(r.source.snapshot().replacement)
                assertEquals(NativeKeeperController.State.Ready(0, KeeperPhase.ACTIVE), r.controller!!.state.value)
                r.index.get(r.binding.room)!!.verifyNativeAuthority(r.source)
            }
            assertFalse(r.source.canHandoff(originalAnswer))
            assertFalse(r.source.canHandoff(originalAnswer.copy(invitationGeneration = null)))
            val before = r.sourceStore.bytes!!.clone()
            assertNull(r.source.answer(originalRequest, RekeyLane.NEARBY, 0))
            assertFailsWith<IllegalArgumentException> { r.controller!!.replaceObservedInvitation(stale) }
            assertContentEquals(before, r.sourceStore.bytes)
            r.live.sendChat("Same approved traffic after two invitation generations"); runCurrent()
            val current = r.source.epoch()
            try { assertEquals(originalEpoch.epoch, current.epoch); assertContentEquals(originalEpoch.secret, current.secret) }
            finally { current.secret.fill(0); originalEpoch.secret.fill(0) }
            r.controller!!.stop(); r.controller = null; r.live.leave()
            r.source = NativeKeeperJournal.open(r.sourceStore, r.binding) { currentTime / 1000 }
            r.ledger = RoomRekeyLedger(r.queueStore, r.queueBinding, { currentTime }, false)
            r.index.get(r.binding.room)!!.verifyNativeAuthority(r.source)
            assertTrue(r.source.canReadStoredInvitation())
            val restored = Json.parseToJsonElement(r.sourceStore.bytes!!.toString(Charsets.UTF_8)).jsonObject
            assertEquals(6, restored.getValue("v").jsonPrimitive.int)
            assertEquals(listOf(0, 1), restored.getValue("invitationHistory").jsonArray.map {
                it.jsonObject.getValue("invitation").jsonObject.getValue("generation").jsonPrimitive.int })
            val cached = restored.getValue("answers").jsonArray.single().jsonObject
            assertEquals(originalAnswer.event.id, cached.getValue("answer").jsonObject.getValue("id").jsonPrimitive.content)
            assertEquals(0, cached.getValue("generation").jsonPrimitive.int)
            r.live = r.newSession(); r.start()
            val newest = r.source.welcome().id
            val oldNotice = r.source.snapshot().retirementOriginals.first()
            val debt = r.source.snapshot().nearbyBytes
            r.controller!!.retryObservedRetirement(r.controller!!.hosting.value, oldNotice); runCurrent()
            assertEquals(newest, r.source.welcome().id)
            assertEquals(2, r.source.snapshot().invitationGeneration)
            assertEquals(KeeperPhase.ACTIVE, r.source.snapshot().phase)
            assertTrue(r.source.snapshot().nearbyBytes > debt)
            assertTrue(r.sockets.opened.isEmpty())
            println("NATIVE_REPLACEMENT_MEASUREMENT case=two-generations-cold-oldest-cache generation=2 history=2 oldestCacheRetained=true trafficEpoch=0 historicalNoticeResent=true internetRequests=0 participantReceipt=false")
        } finally { r.stop() }
    }

    @Test fun unavailable_lane_keeps_one_original_and_chat_epoch_then_recovers_with_current_index_metadata() = runTest {
        val r = Rig(this, RoomRoute.NEARBY)
        try {
            r.enableReplacement(); r.start(); r.link.up = false
            r.controller!!.replaceObservedInvitation(r.controller!!.hosting.value); runCurrent()
            val pending = assertNotNull(r.source.snapshot().replacement)
            assertEquals(0, r.source.snapshot().invitationGeneration)
            assertIs<NativeKeeperController.State.Pending>(r.controller!!.state.value)
            assertFalse(r.controller!!.canShareObservedInvitation(r.controller!!.hosting.value))
            assertFalse(r.source.canReadStoredInvitation())
            assertTrue(r.link.events().none { it.kind == KIND_GROUP_INVITATION || it.id == pending.retirement })
            r.index.update(r.binding.room) { SavedRoom.decode(JsonObject(it.json + mapOf(
                "name" to JsonPrimitive("Concurrent local name"), "pinned" to JsonPrimitive(true), "project" to JsonPrimitive("Current workspace")))) }
            r.link.up = true
            r.controller!!.retryObservedPending(r.controller!!.hosting.value); runCurrent()
            assertEquals(1, r.source.snapshot().invitationGeneration)
            assertEquals(pending.welcome, r.source.welcome().id)
            assertEquals(listOf(pending.retirement), r.source.snapshot().retirementOriginals)
            val actual = assertNotNull(r.index.get(r.binding.room))
            assertEquals("Concurrent local name", actual.name); assertTrue(actual.pinned); assertEquals("Current workspace", actual.project)
            actual.verifyNativeAuthority(r.source)
            assertEquals(0, r.source.snapshot().epoch)
            assertTrue(r.sockets.opened.isEmpty())
            println("NATIVE_REPLACEMENT_MEASUREMENT case=unavailable-original-recovery generation=1 originalWelcomeRetained=true currentMetadataPreserved=true trafficEpoch=0 internetRequests=0 participantReceipt=false")
        } finally { r.stop() }
    }

    @Test fun pending_write_failure_withdraws_the_owner_and_reopen_keeps_the_same_retained_originals() = runTest {
        val r = Rig(this, RoomRoute.NEARBY)
        try {
            r.enableReplacement(); r.start()
            var wrote = false
            r.sourceStore.onWrite = {
                if (wrote) error("Lost next commit return")
                wrote = true
            }
            assertFails { r.controller!!.replaceObservedInvitation(r.controller!!.hosting.value) }
            runCurrent()
            assertEquals(NativeKeeperController.State.Failed, r.controller!!.state.value)
            r.controller!!.stop(); r.controller = null
            r.sourceStore.onWrite = {}
            r.source = NativeKeeperJournal.open(r.sourceStore, r.binding) { currentTime / 1000 }
            val retained = assertNotNull(r.source.snapshot().replacement)
            assertEquals(0, r.source.snapshot().invitationGeneration)
            assertEquals(1, retained.proposedGeneration)
            assertFalse(r.source.canReadStoredInvitation())
            r.index.get(r.binding.room)!!.verifyNativeAuthority(r.source)
            println("NATIVE_REPLACEMENT_MEASUREMENT case=failed-next-write-reopen generation=0 proposedGeneration=1 originalRetained=true ownerWithdrawn=true participantReceipt=false")
        } finally { r.sourceStore.onWrite = {}; r.stop() }
    }

    @Test fun archive_nearby_active_public() = runTest { archiveBoundaryCases(RoomRoute.NEARBY, KeeperPhase.ACTIVE, false) }
    @Test fun archive_internet_active_public() = runTest { archiveBoundaryCases(RoomRoute.INTERNET, KeeperPhase.ACTIVE, false) }
    @Test fun archive_mixed_active_public() = runTest { archiveBoundaryCases(RoomRoute.MIXED, KeeperPhase.ACTIVE, false) }
    @Test fun archive_nearby_retired_public() = runTest { archiveBoundaryCases(RoomRoute.NEARBY, KeeperPhase.RETIRED, false) }
    @Test fun archive_internet_retired_public() = runTest { archiveBoundaryCases(RoomRoute.INTERNET, KeeperPhase.RETIRED, false) }
    @Test fun archive_mixed_retired_public() = runTest { archiveBoundaryCases(RoomRoute.MIXED, KeeperPhase.RETIRED, false) }
    @Test fun archive_nearby_active_factories() = runTest { archiveBoundaryCases(RoomRoute.NEARBY, KeeperPhase.ACTIVE, true) }
    @Test fun archive_internet_active_factories() = runTest { archiveBoundaryCases(RoomRoute.INTERNET, KeeperPhase.ACTIVE, true) }
    @Test fun archive_mixed_active_factories() = runTest { archiveBoundaryCases(RoomRoute.MIXED, KeeperPhase.ACTIVE, true) }
    @Test fun archive_nearby_retired_factories() = runTest { archiveBoundaryCases(RoomRoute.NEARBY, KeeperPhase.RETIRED, true) }
    @Test fun archive_internet_retired_factories() = runTest { archiveBoundaryCases(RoomRoute.INTERNET, KeeperPhase.RETIRED, true) }
    @Test fun archive_mixed_retired_factories() = runTest { archiveBoundaryCases(RoomRoute.MIXED, KeeperPhase.RETIRED, true) }

    private suspend fun TestScope.archiveOperation(r: Rig, action: suspend () -> Unit) {
        val work = async { action() }
        runCurrent()
        repeat(4) { r.acknowledge(); runCurrent() }
        assertTrue(work.isCompleted, "Actual selected lanes did not acknowledge archive operation")
        work.await()
    }

    private fun archiveRecord(r: Rig) = Json.parseToJsonElement(r.sourceStore.bytes!!.decodeToString()).jsonObject
    private fun archiveEvents(record: JsonObject) = record.getValue("retirements").jsonArray
    private fun archiveFingerprint(bytes: ByteArray) = dev.forgesworn.kithmoot.crypto.Digests.sha256(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    private fun archiveCounters(record: JsonObject) = buildJsonObject {
        val spends = record.getValue("spends").jsonArray
        put("encodedSpends", spends.size); put("freshSpends", spends.count { it.jsonObject.getValue("fresh").jsonPrimitive.boolean })
        put("sourceBytes", record.toString().toByteArray(Charsets.UTF_8).size)
        put("history", record.getValue("invitationHistory").jsonArray.size); put("archives", archiveEvents(record).size)
        put("epoch", record.getValue("epoch")); put("phase", record.getValue("phase"))
        put("generation", record.getValue("activeInvitation").jsonObject.getValue("generation"))
        for (lane in RekeyLane.entries) put(lane.name.lowercase() + "Bytes", spends.filter {
            it.jsonObject["lane"] == JsonPrimitive(lane.name)
        }.sumOf { it.jsonObject.getValue("bytes").jsonPrimitive.int })
        put("originals", buildJsonArray { archiveEvents(record).forEach { value ->
            val kept = value.jsonObject; val event = NostrEvent.fromJson(kept.getValue("event"))
            assertTrue(Events.verify(event)); assertTrue(event.toJson().toString().toByteArray(Charsets.UTF_8).size <= NativeKeeperJournal.MAX_EVENT_BYTES)
            add(buildJsonObject { put("id", event.id); put("createdAt", event.createdAt)
                put("bytes", event.toJson().toString().toByteArray(Charsets.UTF_8).size)
                put("attempts", kept.getValue("attempts")); put("offered", kept.getValue("offered")) })
        } })
    }

    private class ArchiveFactories { var bearer = 0; var welcome = 0; var retirement = 0 }
    private fun archivePrepareCounted(r: Rig, counts: ArchiveFactories, buffers: MutableList<ByteArray>) {
        val proposal = r.source.preflightReplacement(r.index)
        val saved = assertNotNull(r.index.get(r.binding.room)); saved.verifyNativeAuthority(r.source)
        val method = NativeKeeperJournal::class.java.declaredMethods.single { it.name == "prepareReplacementChecked" && it.parameterCount == 5 }
        assertTrue(java.lang.reflect.Modifier.isPrivate(method.modifiers)); method.isAccessible = true
        val signer = archiveRecord(r).getValue("signer").jsonPrimitive.content.chunked(2).map { it.toInt(16).toByte() }.toByteArray().also(buffers::add)
        val invitation = r.source.invitation(); buffers += invitation.bearer
        val bearer: () -> ByteArray = { counts.bearer++; dev.forgesworn.kithmoot.crypto.Entropy.bytes(32).also(buffers::add) }
        val welcome: (RoomInvitation, RoomAdmission, Long) -> NostrEvent = { next, policy, at ->
            counts.welcome++; encodePersistentInvitation(RoomInvitationHost(next, signer), r.secret, at,
                ends = policy.endsAt, relays = policy.relays, destruct = policy.destruct)
        }
        val retirement: (Long) -> NostrEvent = { at ->
            counts.retirement++; Events.sign(signer, KIND_INVITATION_RETIREMENT, at,
                listOf(listOf("d", deriveInvitationId(invitation))), "{\"v\":1}")
        }
        try { method.invoke(r.source, proposal, saved, bearer, welcome, retirement) }
        catch (error: java.lang.reflect.InvocationTargetException) { throw error.targetException }
        finally { signer.fill(0); invitation.bearer.fill(0) }
    }

    private suspend fun TestScope.archiveColdOpen(r: Rig, buffers: MutableList<ByteArray>, restart: Boolean) {
        r.controller?.stop(); r.controller = null; r.live.leave()
        val stores = listOf(r.sourceStore, r.indexStore, r.receiverStore, r.queueStore)
        val frozen = stores.map { it.bytes!!.clone().also(buffers::add) }
        r.source = NativeKeeperJournal.open(r.sourceStore, r.binding) { currentTime / 1000 }
        r.ledger = RoomRekeyLedger(r.queueStore, r.queueBinding, { currentTime }, false)
        r.index.get(r.binding.room)!!.verifyNativeAuthority(r.source)
        val receiver = assertNotNull(EpochVault(r.receiverStore).get(r.binding.room))
        buffers += receiver.currentSecret
        receiver.pending?.secret?.let(buffers::add)
        assertEquals(r.binding.room, receiver.stableRoom); assertEquals(r.binding.authority, receiver.authority)
        assertNull(receiver.pending); assertContentEquals(r.secret, receiver.currentSecret)
        val closed = r.source.snapshot().phase == KeeperPhase.CLOSED
        assertEquals(if (closed) EpochPhase.CLOSED else EpochPhase.ACTIVE, receiver.phase)
        assertEquals(0, receiver.currentEpoch)
        assertEquals(r.source.snapshot().epochCause, if (closed) receiver.terminalCause else receiver.activationCause)
        stores.zip(frozen).forEach { (store, exact) -> assertContentEquals(exact, store.bytes, "Strict readers must preserve every store byte") }
        if (restart) { r.live = r.newSession(); r.start(); repeat(4) { r.acknowledge(); runCurrent() } }
    }

    private suspend fun TestScope.archiveBoundaryCases(route: RoomRoute, phase: KeeperPhase, factories: Boolean) {
        val generations = if (phase == KeeperPhase.ACTIVE) listOf(13, 14, 15) else listOf(13, 14)
        for (generation in generations) {
            val r = Rig(this, route, currentTime / 1000)
            val buffers = mutableListOf<ByteArray>()
            val sourceWrites = mutableListOf<ByteArray>()
            val stores = listOf(r.sourceStore, r.indexStore, r.receiverStore, r.queueStore)
            val counts = ArchiveFactories()
            var result: JsonObject? = null
            try {
                stores.forEach { store ->
                    store.bytes?.let(buffers::add)
                    store.onWrite = { store.bytes?.let { buffers += it; if (store === r.sourceStore) sourceWrites += it } }
                }
                r.enableReplacement(); r.start(); repeat(4) { r.acknowledge(); runCurrent() }
                repeat(generation) { i ->
                    advanceTimeBy(61_000); runCurrent()
                    archiveOperation(r) { r.controller!!.replaceObservedInvitation(r.controller!!.hosting.value) }
                    assertEquals(i + 1, r.source.snapshot().invitationGeneration)
                    assertNull(r.source.snapshot().replacement); r.index.get(r.binding.room)!!.verifyNativeAuthority(r.source)
                }
                if (phase == KeeperPhase.RETIRED) archiveOperation(r) { r.controller!!.retireObservedInvitation(r.controller!!.hosting.value) }
                assertEquals(phase, r.source.snapshot().phase)
                archiveColdOpen(r, buffers, true)
                assertEquals(phase, r.source.snapshot().phase)
                assertEquals(NativeKeeperController.State.Ready(0, phase), r.controller!!.state.value)
                val before = archiveRecord(r)
                val beforeBytes = stores.map { it.bytes!!.clone().also(buffers::add) }
                val beforeWrites = stores.map { it.writes }
                val offered = RekeyLane.entries.associateWith { r.events(it).size }
                val sourceCursor = sourceWrites.size
                val traffic = r.source.epoch().secret.also(buffers::add)
                val eligible = generation < 15
                val cost = if (phase == KeeperPhase.RETIRED) 1 else 2
                assertEquals(generation, before.getValue("invitationHistory").jsonArray.size)
                assertEquals(generation + if (phase == KeeperPhase.RETIRED) 1 else 0, archiveEvents(before).size)
                assertTrue(before.getValue("spends").jsonArray.size < 256)
                assertTrue(beforeBytes[0].size < NativeKeeperJournal.MAX_FILE_BYTES)
                var factoryEntriesMeasured = false
                var preparedSpends: Int? = null
                var retirementRefused = false
                if (eligible) {
                    if (factories) {
                        archivePrepareCounted(r, counts, buffers); factoryEntriesMeasured = true
                        assertEquals(1, counts.bearer); assertEquals(1, counts.welcome)
                        assertEquals(if (phase == KeeperPhase.ACTIVE) 1 else 0, counts.retirement)
                        assertEquals(beforeWrites[0] + 1, r.sourceStore.writes)
                        assertContentEquals(beforeBytes[1], r.indexStore.bytes)
                        assertContentEquals(beforeBytes[2], r.receiverStore.bytes)
                        assertContentEquals(beforeBytes[3], r.queueStore.bytes)
                        assertTrue(RekeyLane.entries.all { r.events(it).size == offered.getValue(it) })
                        val prepared = archiveRecord(r)
                        assertEquals(before.getValue("spends").jsonArray.size + cost, prepared.getValue("spends").jsonArray.size)
                        preparedSpends = prepared.getValue("spends").jsonArray.size
                        archiveOperation(r) { r.controller!!.retry() }
                    } else archiveOperation(r) { r.controller!!.replaceObservedInvitation(r.controller!!.hosting.value) }
                    val pending = (sourceWrites.drop(sourceCursor) + listOf(r.sourceStore.bytes!!)).map {
                        Json.parseToJsonElement(it.decodeToString()).jsonObject
                    }.first { it.getValue("replacement") != JsonNull }
                    val proposed = pending.getValue("replacement").jsonObject
                    val notice = NostrEvent.fromJson(proposed.getValue("retirement"))
                    val welcome = NostrEvent.fromJson(proposed.getValue("proposed").jsonObject.getValue("welcome"))
                    assertTrue(Events.verify(notice)); assertTrue(Events.verify(welcome))
                    assertEquals(before.getValue("spends").jsonArray.size + cost, pending.getValue("spends").jsonArray.size)
                    preparedSpends = pending.getValue("spends").jsonArray.size
                    assertEquals(generation + 1, r.source.snapshot().invitationGeneration)
                    assertEquals(KeeperPhase.ACTIVE, r.source.snapshot().phase); assertNull(r.source.snapshot().replacement)
                    assertEquals(0, r.source.snapshot().epoch); assertEquals(0, r.live.epochKeys().epoch)
                    assertContentEquals(traffic, r.source.epoch().secret.also(buffers::add))
                    assertContentEquals(beforeBytes[2], r.receiverStore.bytes)
                    val after = archiveRecord(r)
                    assertEquals(archiveEvents(before), JsonArray(archiveEvents(after).take(archiveEvents(before).size)))
                    assertEquals(generation + 1, archiveEvents(after).size)
                    if (phase == KeeperPhase.RETIRED) {
                        assertEquals(archiveEvents(before), archiveEvents(after))
                        assertEquals(NostrEvent.fromJson(archiveEvents(before).last().jsonObject.getValue("event")).id, notice.id)
                        assertTrue(RekeyLane.entries.all { lane ->
                            r.events(lane).drop(offered.getValue(lane)).none { it.id == notice.id }
                        }, "Retired archive must not be automatically re-offered")
                    } else assertEquals(notice.id, NostrEvent.fromJson(archiveEvents(after).last().jsonObject.getValue("event")).id)
                    r.index.get(r.binding.room)!!.verifyNativeAuthority(r.source)
                    assertEquals(1, r.indexStore.writes - beforeWrites[1])
                } else {
                    assertFailsWith<IllegalArgumentException> { r.source.preflightReplacement(r.index) }
                    archiveOperation(r) { assertFailsWith<IllegalArgumentException> { r.controller!!.replaceObservedInvitation(r.controller!!.hosting.value) } }
                    assertFailsWith<IllegalArgumentException> { r.source.preflightRetirement() }; retirementRefused = true
                    stores.zip(beforeBytes).forEach { (store, exact) -> assertContentEquals(exact, store.bytes) }
                    assertEquals(beforeWrites, stores.map { it.writes })
                    assertTrue(RekeyLane.entries.all { r.events(it).size == offered.getValue(it) })
                    archiveOperation(r) { r.controller!!.rekeyMembers(closed = true) }
                    assertIs<NativeKeeperController.State.Closed>(r.controller!!.state.value)
                    assertEquals(KeeperPhase.CLOSED, r.source.snapshot().phase)
                    assertEquals(16, archiveEvents(archiveRecord(r)).size)
                    assertEquals(archiveEvents(before), JsonArray(archiveEvents(archiveRecord(r)).take(15)))
                    assertFalse(r.source.canReadStoredInvitation())
                }
                val after = archiveRecord(r)
                val deltas = stores.zip(beforeWrites).map { (store, writes) -> store.writes - writes }
                val offeredDeltas = RekeyLane.entries.associateWith { r.events(it).size - offered.getValue(it) }
                val afterBytes = stores.map { it.bytes!!.clone().also(buffers::add) }
                archiveColdOpen(r, buffers, false)
                assertEquals(if (eligible) KeeperPhase.ACTIVE else KeeperPhase.CLOSED, r.source.snapshot().phase)
                assertEquals(if (eligible) generation + 1 else generation, r.source.snapshot().invitationGeneration)
                assertEquals(archiveEvents(after), archiveEvents(archiveRecord(r)))
                assertEquals(eligible, r.source.canReadStoredInvitation())
                result = buildJsonObject {
                    put("route", route.stored); put("phase", phase.name); put("generation", generation)
                    put("path", if (factories) "private-factories" else "public-controller")
                    put("eligible", eligible); put("before", archiveCounters(before)); put("after", archiveCounters(after))
                    put("sourceWrites", deltas[0]); put("indexWrites", deltas[1]); put("receiverWrites", deltas[2]); put("courierWrites", deltas[3])
                    put("storeBytesBefore", JsonArray(beforeBytes.map { JsonPrimitive(it.size) }))
                    put("storeBytesAfter", JsonArray(afterBytes.map { JsonPrimitive(it.size) }))
                    put("storeSha256Before", JsonArray(beforeBytes.map { JsonPrimitive(archiveFingerprint(it)) }))
                    put("storeSha256After", JsonArray(afterBytes.map { JsonPrimitive(archiveFingerprint(it)) }))
                    put("nearbyOffers", offeredDeltas.getValue(RekeyLane.NEARBY)); put("internetOffers", offeredDeltas.getValue(RekeyLane.INTERNET))
                    put("factoryEntriesMeasured", factoryEntriesMeasured)
                    if (factoryEntriesMeasured) { put("bearerFactoryEntries", counts.bearer); put("welcomeFactoryEntries", counts.welcome); put("retirementFactoryEntries", counts.retirement) }
                    preparedSpends?.let { put("preparedSpends", it); put("preparationSigningCost", cost) }
                    put("unchangedHistoricalMaps", true); put("coldReaderVerified", true); put("coldReceiverVerified", true); put("finalReaderVerified", true)
                    put("terminalSlotUsed", !eligible); put("nonterminalRetirementRefused", retirementRefused)
                    put("retiredGeneration15Reachable", false); put("totalAuxiliaryEntropyMeasured", false)
                    put("participantReceipt", false); put("processDeath", false)
                }
            } finally {
                r.stop(); r.creation.close(); r.room.roomKey.fill(0)
                stores.forEach { it.onWrite = {}; it.bytes?.let(buffers::add) }
                buffers.forEach { it.fill(0) }; r.link.offered.forEach { it.fill(0) }
            }
            assertTrue(buffers.all { bytes -> bytes.all { it == 0.toByte() } })
            assertTrue(stores.all { it.bytes?.all { byte -> byte == 0.toByte() } != false })
            assertTrue(r.secret.all { it == 0.toByte() }); assertTrue(r.invitation.bearer.all { it == 0.toByte() })
            assertFalse(NativeKeeperJournal.hasActiveOwners())
            println("NATIVE_REPLACEMENT_ARCHIVE " + JsonObject(assertNotNull(result) + ("cleanupVerified" to JsonPrimitive(true))))
        }
    }

    @Test fun fifteen_generations_keep_all_notices_refuse_sixteenth_and_preserve_the_terminal_archive_slot() = runTest {
        val r = Rig(this, RoomRoute.NEARBY)
        try {
            r.enableReplacement(); r.start()
            repeat(15) { generation ->
                advanceTimeBy(61_000); runCurrent()
                r.controller!!.replaceObservedInvitation(r.controller!!.hosting.value); runCurrent()
                assertEquals(generation + 1, r.source.snapshot().invitationGeneration)
                assertEquals(generation + 1, r.source.snapshot().retirementOriginals.size)
                assertEquals(0, r.source.snapshot().epoch)
            }
            val retained = r.sourceStore.bytes!!.clone()
            val old = r.source.snapshot().retirementOriginals.toList()
            assertFails { r.controller!!.replaceObservedInvitation(r.controller!!.hosting.value) }
            assertContentEquals(retained, r.sourceStore.bytes)
            r.controller!!.rekeyMembers(closed = true); runCurrent()
            assertIs<NativeKeeperController.State.Closed>(r.controller!!.state.value)
            assertEquals(16, r.source.snapshot().retirementOriginals.size)
            assertEquals(old, r.source.snapshot().retirementOriginals.take(15))
            assertEquals(15, r.source.snapshot().invitationGeneration)
            r.controller!!.stop(); r.controller = null
            r.source = NativeKeeperJournal.open(r.sourceStore, r.binding) { currentTime / 1000 }
            assertEquals(KeeperPhase.CLOSED, r.source.snapshot().phase)
            assertEquals(16, r.source.snapshot().retirementOriginals.size)
            assertFalse(r.source.canReadStoredInvitation())
            println("NATIVE_REPLACEMENT_MEASUREMENT case=full-history-terminal-reservation generations=15 retainedNotices=16 sixteenthReplacementRefused=true terminalColdReopen=true participantReceipt=false")
        } finally { r.stop() }
    }

    @Test fun retired_generation_reuses_the_exact_notice_without_automatic_resend_or_traffic_key_change() = runTest {
        val r = Rig(this, RoomRoute.NEARBY)
        try {
            r.enableReplacement(); r.start()
            r.controller!!.retireObservedInvitation(r.controller!!.hosting.value); runCurrent()
            val notice = r.source.snapshot().retirementOriginals.single()
            val archived = Json.parseToJsonElement(r.sourceStore.bytes!!.toString(Charsets.UTF_8)).jsonObject.getValue("retirements")
            val offered = r.events(RekeyLane.NEARBY).count { it.id == notice }
            val secret = r.source.epoch()
            r.controller!!.replaceObservedInvitation(r.controller!!.hosting.value); runCurrent()
            assertEquals(1, r.source.snapshot().invitationGeneration)
            assertEquals(KeeperPhase.ACTIVE, r.source.snapshot().phase)
            assertEquals(listOf(notice), r.source.snapshot().retirementOriginals)
            assertEquals(archived, Json.parseToJsonElement(r.sourceStore.bytes!!.toString(Charsets.UTF_8)).jsonObject.getValue("retirements"))
            assertEquals(offered, r.events(RekeyLane.NEARBY).count { it.id == notice })
            val after = r.source.epoch()
            try { assertContentEquals(secret.secret, after.secret) } finally { secret.secret.fill(0); after.secret.fill(0) }
            r.index.get(r.binding.room)!!.verifyNativeAuthority(r.source)
            println("NATIVE_REPLACEMENT_MEASUREMENT case=already-retired-original-reuse generation=1 exactArchiveAndAttemptsRetained=true automaticNoticeResends=0 trafficEpoch=0 participantReceipt=false")
        } finally { r.stop() }
    }

    @Test fun every_mode_installs_real_next_invitation_filters_and_grants_base_welcome_at_the_unchanged_current_epoch() = runTest {
        for (route in RoomRoute.entries) {
            val r = Rig(this, route)
            try {
                r.enableReplacement(); r.start(); r.acknowledge(); runCurrent()
                r.controller!!.rekeyMembers(); runCurrent(); r.acknowledge(); runCurrent()
                assertEquals(1, r.source.snapshot().epoch)
                val epoch = r.source.epoch()
                val sourceBefore = Json.parseToJsonElement(r.sourceStore.bytes!!.toString(Charsets.UTF_8)).jsonObject
                val oldRequest = encodeLivePersistentRequest(LivePersistentContext(r.invitation, r.room.roomId), Fixtures.key(31), currentTime / 1000)
                val replacement = async { r.controller!!.replaceObservedInvitation(r.controller!!.hosting.value) }
                runCurrent()
                repeat(4) { r.acknowledge(); runCurrent() }
                assertTrue(replacement.isCompleted, "Actual selected lanes did not acknowledge the exact originals")
                replacement.await()
                assertEquals(1, r.source.snapshot().invitationGeneration)
                assertEquals(1, r.source.snapshot().epoch)
                assertNull(r.source.snapshot().replacement)
                r.index.get(r.binding.room)!!.verifyNativeAuthority(r.source)
                val sourceAfter = Json.parseToJsonElement(r.sourceStore.bytes!!.toString(Charsets.UTF_8)).jsonObject
                for (key in listOf("base", "signer", "epoch", "secret", "epochCause", "devices", "members", "removed"))
                    assertEquals(sourceBefore.getValue(key), sourceAfter.getValue(key), "Replacement changed $key")
                val current = r.source.epoch()
                try { assertContentEquals(epoch.secret, current.secret) } finally { epoch.secret.fill(0); current.secret.fill(0) }
                val next = r.source.invitation()
                try {
                    val requestKey = Fixtures.key(32)
                    val context = LivePersistentContext(next, r.room.roomId)
                    val request = encodeLivePersistentRequest(context, requestKey, currentTime / 1000)
                    val lane = if (route.nearby) RekeyLane.NEARBY else RekeyLane.INTERNET
                    r.inject(request, lane); runCurrent(); r.acknowledge(); runCurrent()
                    val grant = r.events(lane).last { it.kind == KIND_INVITATION_GRANT }
                    val admission = assertNotNull(decodeLivePersistentAnswer(grant, context, request, requestKey, currentTime / 1000))
                    try {
                        assertContentEquals(r.secret, admission.admission.secret)
                        assertEquals(0, admission.admission.epoch); assertEquals(1L, admission.epochHint)
                    } finally { admission.admission.secret.fill(0); requestKey.fill(0) }
                    val before = r.sourceStore.bytes!!.clone()
                    r.inject(oldRequest, lane); runCurrent()
                    assertContentEquals(before, r.sourceStore.bytes)
                    if (!route.internet) assertTrue(r.sockets.opened.isEmpty())
                    if (!route.nearby) assertTrue(r.link.offered.isEmpty())
                    println("NATIVE_REPLACEMENT_MEASUREMENT case=selected-mode-current-epoch route=${route.stored} generation=1 trafficEpoch=1 actualNewFilterAnswered=true baseWelcomeAndCurrentEpochHint=true oldInvitationRequestRefused=true participantReceipt=false")
                } finally { next.bearer.fill(0) }
            } finally { r.stop() }
        }
    }

    @Test fun eachSelectedModeAdoptsTheOriginalLocallyWithoutEchoAndOnlyOffersOnItsOwnLanes() = runTest {
        for (route in RoomRoute.entries) {
            val r = Rig(this, route)
            try {
                r.start(); val controller = assertNotNull(r.controller)
                assertEquals(NativeKeeperController.State.Ready(0, KeeperPhase.ACTIVE), controller.state.value)
                controller.rekey(listOf(r.owner.credential)); runCurrent()
                assertEquals(NativeKeeperController.State.Ready(1, KeeperPhase.ACTIVE), controller.state.value)
                assertEquals(1, r.vault.get(r.room.roomId)!!.currentEpoch)
                val original = r.ledger.status().entries.single().event
                assertEquals(original.id, r.source.snapshot().epochCause)
                assertEquals(original.id, r.vault.get(r.room.roomId)!!.activationCause)
                assertEquals(if (route.nearby) 1 else 0, r.events(RekeyLane.NEARBY).count { it.id == original.id })
                assertEquals(if (route.internet) 1 else 0, r.events(RekeyLane.INTERNET).count { it.id == original.id })
                r.acknowledge(); runCurrent()
                println("NATIVE_KEEPER_CONTROLLER_MEASUREMENT " + buildJsonObject {
                    put("case", "selected-mode-original-local-adoption"); put("route", route.stored); put("sourceEpoch", 1)
                    put("receiverCause", original.id); put("relayEchoes", 0); put("participantReceipt", false)
                })
            } finally { r.stop() }
        }
    }

    @Test fun observedRetirementAndSharingRefuseStaleForeignOrUnavailableOwnersWithoutWritesOrHolds() {
        for (route in RoomRoute.entries) runTest {
            val r = Rig(this, route)
            try {
                r.source.recordCourierCreated(r.ledger)
                r.start(); r.acknowledge(); runCurrent()
                val controller = assertNotNull(r.controller)
                val expected = controller.hosting.value
                assertTrue(expected.canRetireInvitation)
                assertTrue(controller.canShareObservedInvitation(expected))
                var holds = 0; r.whenHeld = { holds++ }
                suspend fun refuse(observation: NativeHostingState) {
                    val source = r.sourceStore.bytes?.clone(); val receiver = r.receiverStore.bytes?.clone()
                    val courier = r.queueStore.bytes?.clone()
                    val nearby = r.events(RekeyLane.NEARBY).toList(); val internet = r.events(RekeyLane.INTERNET).toList()
                    assertFalse(controller.canShareObservedInvitation(observation))
                    assertFails { controller.retireObservedInvitation(observation) }; runCurrent()
                    assertContentEquals(source, r.sourceStore.bytes); assertContentEquals(receiver, r.receiverStore.bytes)
                    assertContentEquals(courier, r.queueStore.bytes)
                    assertEquals(nearby, r.events(RekeyLane.NEARBY)); assertEquals(internet, r.events(RekeyLane.INTERNET))
                    assertEquals(0, holds)
                    assertEquals(KeeperPhase.ACTIVE, r.source.snapshot().phase)
                }
                for (observation in listOf(
                    expected.copy(binding = expected.binding.copy(pin = "0".repeat(64))),
                    expected.copy(ownerGeneration = null), expected.copy(ownerGeneration = expected.ownerGeneration!! + 1),
                    expected.copy(revision = expected.revision!! + 1), expected.copy(epoch = expected.epoch!! + 1),
                    expected.copy(lifecycle = NativeHostingLifecycle.RETIRED), expected.copy(revision = null),
                    expected.copy(pendingOriginals = listOf("0".repeat(64))),
                ) + NativeHostingStatus.entries.filter { it != NativeHostingStatus.READY }.map { expected.copy(status = it) })
                    refuse(observation)
                val lane = if (route.nearby) RekeyLane.NEARBY else RekeyLane.INTERNET
                r.inject(encodeEpochRequest(r.room.roomId, r.binding.authority, r.room.roomKey,
                    r.member.deviceSecretKey, r.member.credential, currentTime / 1000), lane)
                runCurrent(); r.acknowledge(); runCurrent()
                assertNotEquals(expected.revision, controller.hosting.value.revision)
                refuse(expected)
                val fresh = controller.hosting.value
                val retiring = backgroundScope.async { controller.retireObservedInvitation(fresh) }
                runCurrent()
                assertEquals(KeeperPhase.RETIRED, r.source.snapshot().phase)
                assertFalse(controller.canShareObservedInvitation(fresh))
                assertEquals(0, holds)
                r.live.sendChat("Retirement preserves existing verified traffic")
                r.acknowledge(); runCurrent(); retiring.await()
                assertTrue(controller.hosting.value.canResendRetirement)
                assertFalse(controller.hosting.value.canRetireInvitation)
                run {
                    val source = r.sourceStore.bytes?.clone()
                    assertFails { controller.retireObservedInvitation(fresh) }
                    assertContentEquals(source, r.sourceStore.bytes)
                }
                r.selected = false
                assertFalse(controller.canShareObservedInvitation(controller.hosting.value))
            } finally { r.stop() }
        }
    }

    @Test fun observedMemberCommandsRejectForeignStaleUnavailableAndInvalidConfirmationsWithoutHoldingOrWriting() {
        for (route in RoomRoute.entries) runTest {
            val r = Rig(this, route)
            try {
                r.start(); r.acknowledge(); runCurrent(); val controller = assertNotNull(r.controller)
                val expected = controller.hosting.value
                assertEquals(r.source.snapshot().revision, expected.revision)
                assertTrue(expected.canChangeMembers)
                var holds = 0; r.whenHeld = { holds++ }
                suspend fun refused(observation: NativeHostingState, removed: List<String> = emptyList()) {
                    val source = r.sourceStore.bytes?.clone(); val receiver = r.receiverStore.bytes?.clone()
                    val courier = r.queueStore.bytes?.clone()
                    val nearby = r.events(RekeyLane.NEARBY).toList()
                    val internet = r.events(RekeyLane.INTERNET).toList()
                    assertFails { controller.rekeyObservedMembers(observation, removed) }; runCurrent()
                    assertContentEquals(source, r.sourceStore.bytes)
                    assertContentEquals(receiver, r.receiverStore.bytes)
                    assertContentEquals(courier, r.queueStore.bytes)
                    assertEquals(nearby, r.events(RekeyLane.NEARBY)); assertEquals(internet, r.events(RekeyLane.INTERNET))
                    assertEquals(0, holds)
                    assertEquals(NativeKeeperController.State.Ready(0, KeeperPhase.ACTIVE), controller.state.value)
                }
                for (observation in listOf(
                    expected.copy(binding = expected.binding.copy(pin = "0".repeat(64))),
                    expected.copy(binding = expected.binding.copy(device = "0".repeat(64))),
                    expected.copy(epoch = 1), expected.copy(revision = expected.revision!! + 1),
                    expected.copy(revision = null), expected.copy(lifecycle = NativeHostingLifecycle.CLOSED),
                    expected.copy(ownerGeneration = null), expected.copy(ownerGeneration = expected.ownerGeneration!! + 1),
                    expected.copy(pendingOriginals = listOf("0".repeat(64))),
                ) + NativeHostingStatus.entries.filter { it != NativeHostingStatus.READY }.map { expected.copy(status = it) })
                    refused(observation)
                refused(expected, listOf(r.owner.participant))
                refused(expected, listOf(r.member.participant))
                val lane = if (route.nearby) RekeyLane.NEARBY else RekeyLane.INTERNET
                r.inject(encodeEpochRequest(r.room.roomId, r.binding.authority, r.room.roomKey,
                    r.member.deviceSecretKey, r.member.credential, currentTime / 1000), lane)
                runCurrent(); r.acknowledge(); runCurrent()
                assertNotEquals(expected.revision, controller.hosting.value.revision)
                refused(expected)
                r.live.sendChat("a refused confirmation leaves verified traffic working")
            } finally { r.stop() }
        }
    }

    @Test fun anObservedConfirmationCannotBeReplayedAfterItsSuccessorCommits() = runTest {
        val r = Rig(this, RoomRoute.NEARBY)
        try {
            r.start(); val controller = assertNotNull(r.controller)
            val expected = controller.hosting.value
            controller.rekeyObservedMembers(expected); runCurrent()
            assertEquals(1, controller.hosting.value.epoch)
            val source = r.sourceStore.bytes!!.clone(); val courier = r.queueStore.bytes!!.clone()
            val originals = r.events(RekeyLane.NEARBY).filter { it.kind == KIND_ROOM_REKEY }
            assertEquals(1, originals.size)
            assertFails { controller.rekeyObservedMembers(expected) }; runCurrent()
            assertContentEquals(source, r.sourceStore.bytes); assertContentEquals(courier, r.queueStore.bytes)
            assertEquals(originals, r.events(RekeyLane.NEARBY).filter { it.kind == KIND_ROOM_REKEY })
            assertEquals(1, r.vault.get(r.room.roomId)!!.currentEpoch)
            r.live.sendChat("confirmed successor remains usable")
        } finally { r.stop() }
    }

    @Test fun reopeningTheActualUnchangedSourceRequiresANewOwnerObservationBeforeACommand() = runTest {
        val r = Rig(this, RoomRoute.NEARBY)
        try {
            r.start(); val old = r.controller!!.hosting.value
            r.controller!!.stop(); r.live.leave()
            r.source = NativeKeeperJournal.open(r.sourceStore, r.binding) { currentTime / 1000 }
            r.ledger = RoomRekeyLedger(r.queueStore, r.queueBinding, { currentTime })
            r.live = r.newSession(); r.start()
            val fresh = r.controller!!.hosting.value
            assertEquals(old.binding, fresh.binding); assertEquals(old.epoch, fresh.epoch)
            assertEquals(old.revision, fresh.revision)
            assertNotEquals(old.ownerGeneration, fresh.ownerGeneration)
            val source = r.sourceStore.bytes!!.clone(); val queue = r.queueStore.bytes!!.clone()
            assertFails { r.controller!!.rekeyObservedMembers(old) }; runCurrent()
            assertContentEquals(source, r.sourceStore.bytes); assertContentEquals(queue, r.queueStore.bytes)
            assertEquals(0, r.vault.get(r.room.roomId)!!.currentEpoch)
            r.controller!!.rekeyObservedMembers(fresh); runCurrent()
            assertEquals(1, r.vault.get(r.room.roomId)!!.currentEpoch)
            assertEquals(1, r.ledger.status().entries.size)
        } finally { r.stop() }
    }

    @Test fun hostingObservationUsesActualSourceMembershipEvenWhenTheMemberIsOffline() {
        for (route in RoomRoute.entries) runTest {
            val r = Rig(this, route)
            try {
                r.start(); val controller = assertNotNull(r.controller)
                val first = controller.hosting.value
                assertEquals(r.binding.pin, first.binding.pin)
                assertEquals(route, first.binding.route)
                assertEquals(NativeHostingStatus.READY, first.status)
                assertEquals(0, first.epoch)
                assertEquals(r.source.snapshot().revision, first.revision)
                assertEquals(listOf(r.owner.participant), first.approved)
                val lane = if (route.nearby) RekeyLane.NEARBY else RekeyLane.INTERNET
                r.inject(encodeEpochRequest(r.room.roomId, r.binding.authority, r.room.roomKey,
                    r.member.deviceSecretKey, r.member.credential, currentTime / 1000), lane)
                runCurrent()
                assertEquals(listOf(r.owner.participant), controller.hosting.value.approved)
                controller.approve(r.member.participant); runCurrent()
                assertTrue(controller.hosting.value.approved.contains(r.member.participant))
                assertFalse(r.live.hasParticipant(r.member.participant))
                assertFailsWith<UnsupportedOperationException> {
                    (controller.hosting.value.approved as MutableList<String>).clear()
                }
                controller.rekeyMembers(removed = listOf(r.member.participant)); runCurrent()
                val next = controller.hosting.value
                assertEquals(NativeHostingStatus.READY, next.status)
                assertEquals(NativeHostingLifecycle.ACTIVE, next.lifecycle)
                assertEquals(1, next.epoch)
                assertEquals(listOf(r.owner.participant), next.approved)
                assertEquals(listOf(r.member.participant), next.removed)
                assertTrue(next.pendingOriginals.isEmpty()); assertFalse(next.canRetry)
                assertEquals(listOf(r.owner.participant), first.approved)
            } finally { r.stop() }
        }
    }

    @Test fun withdrawingDuringASourceWriteSynchronouslyPausesAndCannotRepublishReady() = runTest {
        val r = Rig(this, RoomRoute.NEARBY)
        try {
            r.start(); val controller = assertNotNull(r.controller)
            r.inject(encodeEpochRequest(r.room.roomId, r.binding.authority, r.room.roomKey,
                r.member.deviceSecretKey, r.member.credential, currentTime / 1000), RekeyLane.NEARBY)
            runCurrent()
            var observed = false
            r.sourceStore.onWrite = {
                controller.close()
                assertEquals(NativeHostingStatus.SUSPENDED, controller.hosting.value.status)
                assertFalse(controller.hosting.value.canRetry)
                observed = true
            }
            assertFails { controller.approve(r.member.participant) }
            runCurrent()
            assertTrue(observed)
            assertEquals(NativeHostingStatus.SUSPENDED, controller.hosting.value.status)
            assertFalse(controller.hosting.value.canRetry)
        } finally { r.sourceStore.onWrite = {}; r.stop() }
    }

    @Test fun failedReceiverAdoptionKeepsOriginalRecoveryMetadataWithoutClaimingReady() = runTest {
        val r = Rig(this, RoomRoute.NEARBY)
        try {
            r.start(); val controller = assertNotNull(r.controller)
            r.receiverStore.fail = true
            assertFails { controller.rekeyMembers() }; runCurrent()
            val observed = controller.hosting.value
            assertEquals(NativeHostingStatus.FAILED, observed.status)
            assertEquals(0, observed.epoch)
            val persisted = Json.parseToJsonElement(assertNotNull(r.queueStore.bytes).decodeToString()).jsonObject
            val original = NostrEvent.fromJson(persisted.getValue("entries").jsonArray.single().jsonObject.getValue("event"))
            assertEquals(listOf(original.id), observed.pendingOriginals)
            assertFalse(observed.canRetry)
            controller.close()
            assertEquals(NativeHostingStatus.FAILED, controller.hosting.value.status)
        } finally { r.receiverStore.fail = false; r.stop() }
    }

    @Test fun sourceDerivedAudienceRetainsBothOfflineMemberDevicesAfterCacheExpiryOnEveryRoute() {
        for (route in RoomRoute.entries) runTest {
            val r = Rig(this, route)
            val offlineKey = Fixtures.key(7)
            val credential = r.member.enrol(dev.forgesworn.kithmoot.crypto.Schnorr.publicKeyHex(offlineKey),
                r.room.roomId, Fixtures.CREDENTIAL_EXPIRY, 0)
            val lane = if (route.nearby) RekeyLane.NEARBY else RekeyLane.INTERNET
            try {
                r.start(); r.acknowledge(); runCurrent()
                val originals = mutableListOf<String>()
                for ((key, proof) in listOf(r.member.deviceSecretKey to r.member.credential, offlineKey to credential)) {
                    val ask = encodeEpochRequest(r.room.roomId, r.binding.authority, r.room.roomKey, key, proof, currentTime / 1000)
                    originals += ask.id; r.inject(ask, lane); runCurrent(); r.acknowledge(); runCurrent()
                    if (proof == r.member.credential) r.controller!!.approve(r.member.participant)
                }
                advanceTimeBy((EPOCH_MAX_AGE_SECONDS + 1) * 1000); runCurrent()
                r.inject(encodeEpochRequest(r.room.roomId, r.binding.authority, r.room.roomKey,
                    r.owner.deviceSecretKey, r.owner.credential, currentTime / 1000), lane); runCurrent()
                // Complete actual relay acceptance before capturing a public
                // confirmation; its pending offered write changes revision.
                r.acknowledge(); runCurrent()
                val persisted = Json.parseToJsonElement(r.sourceStore.bytes!!.decodeToString()).jsonObject
                assertEquals(3, persisted.getValue("devices").jsonArray.size)
                assertTrue(persisted.getValue("answers").jsonArray.none {
                    it.jsonObject.getValue("request").jsonObject.getValue("id").jsonPrimitive.content in originals
                })
                val confirmation = r.controller!!.hosting.value
                assertEquals(r.source.snapshot().revision, confirmation.revision)
                r.controller!!.rekeyObservedMembers(confirmation); runCurrent()
                assertEquals(NativeKeeperController.State.Ready(1, KeeperPhase.ACTIVE), r.controller!!.state.value)
                val original = r.ledger.status().entries.single().event
                assertTrue(Events.verify(original))
                assertEquals(original.id, r.source.snapshot().epochCause)
                assertEquals(original.id, r.vault.get(r.room.roomId)!!.activationCause)
                val previous = deriveEpoch(RoomEpoch(0, r.secret))
                try {
                    val body = Json.parseToJsonElement(dev.forgesworn.kithmoot.crypto.Nip44.decrypt(original.content, previous.key)).jsonObject
                    assertEquals(setOf(r.owner.devicePubkey, r.member.devicePubkey,
                        dev.forgesworn.kithmoot.crypto.Schnorr.publicKeyHex(offlineKey)), body.getValue("keys").jsonObject.keys)
                    for (key in listOf(r.owner.deviceSecretKey, r.member.deviceSecretKey, offlineKey)) {
                        val notice = assertNotNull(decodeRekeyEvent(original, r.room.roomId, r.binding.authority, previous, key))
                        try { assertTrue(assertNotNull(notice.secret).contentEquals(r.vault.get(r.room.roomId)!!.currentSecret)) }
                        finally { notice.secret?.fill(0) }
                    }
                } finally { previous.key.fill(0) }
                println("NATIVE_MEMBER_COMMAND_MEASUREMENT route=${route.stored} cached_member_requests=0 qualified_devices=3 successor_seals=3")
            } finally { offlineKey.fill(0); r.stop() }
        }
    }

    @Test fun memberRemovalDropsAllOfItsQualifiedDeviceSealsAndRetainsTheirTombstones() = runTest {
        val r = Rig(this, RoomRoute.NEARBY)
        val offlineKey = Fixtures.key(7)
        try {
            r.start()
            val offline = r.member.enrol(dev.forgesworn.kithmoot.crypto.Schnorr.publicKeyHex(offlineKey),
                r.room.roomId, Fixtures.CREDENTIAL_EXPIRY, 0)
            for ((key, proof) in listOf(r.member.deviceSecretKey to r.member.credential, offlineKey to offline)) {
                r.inject(encodeEpochRequest(r.room.roomId, r.binding.authority, r.room.roomKey, key, proof, 0), RekeyLane.NEARBY)
                runCurrent(); if (proof == r.member.credential) r.controller!!.approve(r.member.participant)
            }
            r.controller!!.rekeyObservedMembers(r.controller!!.hosting.value, removed = listOf(r.member.participant)); runCurrent()
            assertEquals(listOf(r.owner.participant), r.source.snapshot().members)
            assertEquals(listOf(r.member.participant), r.source.snapshot().removed)
            val devices = Json.parseToJsonElement(r.sourceStore.bytes!!.decodeToString()).jsonObject.getValue("devices").jsonArray
            assertEquals(2, devices.count { it.jsonObject.getValue("removed").jsonPrimitive.boolean })
            val original = r.ledger.status().entries.single().event
            val previous = deriveEpoch(RoomEpoch(0, r.secret))
            try {
                val body = Json.parseToJsonElement(dev.forgesworn.kithmoot.crypto.Nip44.decrypt(original.content, previous.key)).jsonObject
                assertEquals(setOf(r.owner.devicePubkey), body.getValue("keys").jsonObject.keys)
                for (key in listOf(r.member.deviceSecretKey, offlineKey)) {
                    val notice = assertNotNull(decodeRekeyEvent(original, r.room.roomId, r.binding.authority, previous, key))
                    assertNull(notice.secret); assertEquals(listOf(r.member.participant), notice.removed)
                }
            } finally { previous.key.fill(0) }
            assertEquals(NativeKeeperController.State.Ready(1, KeeperPhase.ACTIVE), r.controller!!.state.value)
            r.live.sendChat("Remaining owner still uses the actual successor"); runCurrent()
            assertEquals(1, r.live.chat.value.size)
        } finally { offlineKey.fill(0); r.stop() }
    }

    @Test fun invalidRekeyCommandsLeaveActualPairedChatActiveWithoutSourceOrCourierWrites() = runTest {
        val r = Rig(this, RoomRoute.NEARBY)
        val peerLink = Link(RoomNearbyDiscovery.scope(r.room.roomId))
        val peerMesh = RoomMeshTransport(RoomNearbyDiscovery.scope(r.room.roomId), peerLink) { currentTime / 1000 }
        val peer = session(r.room, r.member, FakeRelay(), authority = r.binding.authority, transport = peerMesh)
        r.link.onOffer = { bytes -> backgroundScope.launch { peerLink.receive?.invoke(bytes, "owner") } }
        peerLink.onOffer = { bytes -> backgroundScope.launch { r.link.receive?.invoke(bytes, "peer") } }
        try {
            r.start(); peer.join(); runCurrent()
            val ask = encodeEpochRequest(r.room.roomId, r.binding.authority, r.room.roomKey,
                r.member.deviceSecretKey, r.member.credential, currentTime / 1000)
            r.inject(ask, RekeyLane.NEARBY); runCurrent(); r.controller!!.approve(r.member.participant)
            val source = r.sourceStore.bytes!!.clone(); val queue = r.queueStore.bytes!!.clone()
            var holds = 0; r.whenHeld = { holds++ }
            assertFails { r.controller!!.rekey(listOf(r.owner.credential)) }
            assertFails { r.controller!!.rekey(listOf(r.owner.credential, r.member.credential, r.member.credential)) }
            assertFails { r.controller!!.rekey(listOf(r.owner.credential, r.member.credential), destruct = true) }
            assertFails { r.controller!!.rekey(listOf(r.owner.credential), removed = listOf(r.member.participant), scheduled = true) }
            assertFails { r.controller!!.rekeyMembers(removed = listOf(r.owner.participant)) }
            assertFails { r.controller!!.rekeyMembers(removed = listOf("ab".repeat(32))) }
            assertFails { r.controller!!.rekeyMembers(destruct = true) }
            assertFails { r.controller!!.rekeyMembers(removed = listOf(r.member.participant), scheduled = true) }
            runCurrent()
            assertEquals(0, holds); assertTrue(source.contentEquals(r.sourceStore.bytes)); assertTrue(queue.contentEquals(r.queueStore.bytes))
            assertEquals(NativeKeeperController.State.Ready(0, KeeperPhase.ACTIVE), r.controller!!.state.value)
            r.live.sendChat("Owner after rejected command"); peer.sendChat("Peer after rejected command"); runCurrent()
            assertEquals(2, r.live.chat.value.size); assertEquals(2, peer.chat.value.size)
            assertEquals(r.live.chat.value.map { it.body }.toSet(), peer.chat.value.map { it.body }.toSet())
        } finally { peer.leave(); peerMesh.close(); r.stop() }
    }

    @Test fun credentialExpiryDuringTheActualHoldResumesOnlyTheUnchangedReceiverAndSource() = runTest { expiryDuringHold(false) }
    @Test fun memberCommandExpiryDuringTheActualHoldRestoresActualPairedChat() = runTest { expiryDuringHold(true) }

    private suspend fun TestScope.expiryDuringHold(sourceAudience: Boolean) {
        val r = Rig(this, RoomRoute.NEARBY)
        val short = PrimaryIdentity.create(r.room.roomId, 1, 0, Fixtures.key(1), Fixtures.key(2))
        val peerLink = Link(RoomNearbyDiscovery.scope(r.room.roomId))
        val peerMesh = RoomMeshTransport(RoomNearbyDiscovery.scope(r.room.roomId), peerLink) { currentTime / 1000 }
        val peer = session(r.room, r.member, FakeRelay(), authority = r.binding.authority, transport = peerMesh)
        r.link.onOffer = { bytes -> backgroundScope.launch { peerLink.receive?.invoke(bytes, "owner") } }
        peerLink.onOffer = { bytes -> backgroundScope.launch { r.link.receive?.invoke(bytes, "peer") } }
        try {
            r.start(); peer.join(); runCurrent()
            val ask = encodeEpochRequest(r.room.roomId, r.binding.authority, r.room.roomKey,
                short.deviceSecretKey, short.credential, 0)
            r.inject(ask, RekeyLane.NEARBY); runCurrent(); r.controller!!.approve(short.participant)
            val before = r.sourceStore.bytes!!.clone()
            r.whenHeld = { advanceTimeBy(2_000) }
            assertFailsWith<NativeRekeyRefusedException> {
                if (sourceAudience) r.controller!!.rekeyMembers()
                else r.controller!!.rekey(listOf(r.owner.credential, short.credential))
            }
            runCurrent()
            assertTrue(before.contentEquals(r.sourceStore.bytes)); assertTrue(r.source.snapshot().pending.isEmpty())
            assertEquals(NativeKeeperController.State.Ready(0, KeeperPhase.ACTIVE), r.controller!!.state.value)
            assertIs<RoomEpochState.Active>(r.live.epochState.value)
            assertEquals(0, r.vault.get(r.room.roomId)!!.currentEpoch)
            r.live.sendChat("Actual unchanged receiver resumed after expiry"); runCurrent()
            peer.sendChat("Live peer still chats after refused rekey"); runCurrent()
            assertEquals(2, r.live.chat.value.size); assertEquals(2, peer.chat.value.size)
            assertEquals(r.live.chat.value.map { it.body }.toSet(), peer.chat.value.map { it.body }.toSet())
            println("NATIVE_REKEY_PREFLIGHT_MEASUREMENT expired_during_hold=true unchanged_source=true epoch=0 fresh_rows_each=2")
        } finally { peer.leave(); peerMesh.close(); r.stop() }
    }

    @Test fun aCompleteOversizedAudienceNeverHoldsActualPairedChatOrSignsAPendingNotice() = runTest {
        val r = Rig(this, RoomRoute.MIXED)
        val peerLink = Link(RoomNearbyDiscovery.scope(r.room.roomId))
        val peerMesh = RoomMeshTransport(RoomNearbyDiscovery.scope(r.room.roomId), peerLink) { currentTime / 1000 }
        val peer = session(r.room, r.member, FakeRelay(), authority = r.binding.authority, transport = peerMesh)
        r.link.onOffer = { bytes -> backgroundScope.launch { peerLink.receive?.invoke(bytes, "owner") } }
        peerLink.onOffer = { bytes -> backgroundScope.launch { r.link.receive?.invoke(bytes, "peer") } }
        fun key(seed: Int) = ByteArray(32).apply { this[30] = (seed ushr 8).toByte(); this[31] = seed.toByte() }
        try {
            r.start(); peer.join(); runCurrent()
            val presented = mutableListOf(r.member)
            for (seed in 10..135) presented += PrimaryIdentity.create(r.room.roomId, 10_000, 0, key(seed), key(seed + 256))
            for (who in presented) {
                advanceTimeBy(11_000)
                r.inject(encodeEpochRequest(r.room.roomId, r.binding.authority, r.room.roomKey,
                    who.deviceSecretKey, who.credential, currentTime / 1000), RekeyLane.INTERNET)
                runCurrent(); r.controller!!.approve(who.participant); r.acknowledge(); runCurrent()
            }
            val gone = presented.drop(1).take(96).map { it.participant }
            val eligible = listOf(r.owner.credential) + presented.filter { it.participant !in gone }.map { it.credential }
            assertEquals(128, r.source.snapshot().members.size); assertEquals(32, eligible.size)
            val source = r.sourceStore.bytes!!.clone(); val queue = r.queueStore.bytes!!.clone()
            var held = 0; r.whenHeld = { held++ }
            assertFails { r.controller!!.rekey(eligible, removed = gone) }; runCurrent()
            assertFails { r.controller!!.rekeyMembers(removed = gone) }; runCurrent()
            assertEquals(0, held); assertTrue(source.contentEquals(r.sourceStore.bytes)); assertTrue(queue.contentEquals(r.queueStore.bytes))
            assertEquals(0, r.events(RekeyLane.INTERNET).count { it.kind == KIND_ROOM_REKEY })
            assertEquals(0, r.events(RekeyLane.NEARBY).count { it.kind == KIND_ROOM_REKEY })
            assertEquals(NativeKeeperController.State.Ready(0, KeeperPhase.ACTIVE), r.controller!!.state.value)
            r.live.sendChat("Owner after oversized complete audience"); peer.sendChat("Peer after oversized complete audience"); runCurrent()
            assertEquals(2, r.live.chat.value.size); assertEquals(2, peer.chat.value.size)
            assertEquals(r.live.chat.value.map { it.body }.toSet(), peer.chat.value.map { it.body }.toSet())
            println("NATIVE_REKEY_PREFLIGHT_MEASUREMENT oversized_complete_audience=true retained_devices=128 seals=32 removals=96 held=0 fresh_rows_each=2")
        } finally { peer.leave(); peerMesh.close(); r.stop() }
    }

    @Test fun foregroundWithdrawalDuringTheHoldCannotResumeAnUncommittedProposal() = runTest {
        val r = Rig(this, RoomRoute.NEARBY)
        try {
            r.start(); val source = r.sourceStore.bytes!!.clone(); val queue = r.queueStore.bytes!!.clone()
            r.whenHeld = { r.selected = false }
            assertFails { r.controller!!.rekey(listOf(r.owner.credential)) }; runCurrent()
            assertEquals(NativeKeeperController.State.Failed, r.controller!!.state.value)
            assertTrue(source.contentEquals(r.sourceStore.bytes)); assertTrue(queue.contentEquals(r.queueStore.bytes))
            assertFails { r.live.sendChat("The withdrawn owner remains held") }
            assertEquals(0, r.events(RekeyLane.NEARBY).count { it.kind == KIND_ROOM_REKEY })
        } finally { r.stop() }
    }

    @Test fun aCorruptActualReceiverDuringTheHoldCannotBeResumedByATypedRefusal() = runTest {
        val r = Rig(this, RoomRoute.NEARBY)
        val short = PrimaryIdentity.create(r.room.roomId, 1, 0, Fixtures.key(1), Fixtures.key(2))
        try {
            r.start()
            val ask = encodeEpochRequest(r.room.roomId, r.binding.authority, r.room.roomKey,
                short.deviceSecretKey, short.credential, 0)
            r.inject(ask, RekeyLane.NEARBY); runCurrent(); r.controller!!.approve(short.participant)
            val source = r.sourceStore.bytes!!.clone(); val queue = r.queueStore.bytes!!.clone()
            r.whenHeld = { advanceTimeBy(2_000); r.receiverStore.bytes = byteArrayOf(0) }
            assertFails { r.controller!!.rekey(listOf(r.owner.credential, short.credential)) }; runCurrent()
            assertEquals(NativeKeeperController.State.Failed, r.controller!!.state.value)
            assertTrue(source.contentEquals(r.sourceStore.bytes)); assertTrue(queue.contentEquals(r.queueStore.bytes))
            assertEquals(JsonNull, Json.parseToJsonElement(r.sourceStore.bytes!!.decodeToString()).jsonObject["pending"])
            assertTrue(r.receiverStore.bytes!!.contentEquals(byteArrayOf(0)))
            assertFails { r.live.sendChat("A corrupt actual receiver remains held") }
        } finally { r.stop() }
    }

    @Test fun refusalAfterAScheduledEpochPreservesTheExactLiveActiveState() = runTest {
        val r = Rig(this, RoomRoute.NEARBY)
        val short = PrimaryIdentity.create(r.room.roomId, 1, 0, Fixtures.key(1), Fixtures.key(2))
        try {
            r.start(); r.controller!!.rekey(listOf(r.owner.credential), scheduled = true); runCurrent()
            val previous = assertIs<RoomEpochState.Active>(r.live.epochState.value)
            assertTrue(previous.scheduled)
            val ask = encodeEpochRequest(r.room.roomId, r.binding.authority, r.room.roomKey,
                short.deviceSecretKey, short.credential, 0)
            r.inject(ask, RekeyLane.NEARBY); runCurrent(); r.controller!!.approve(short.participant)
            val before = r.sourceStore.bytes!!.clone()
            r.whenHeld = { advanceTimeBy(2_000) }
            assertFailsWith<NativeRekeyRefusedException> { r.controller!!.rekey(listOf(r.owner.credential, short.credential)) }
            runCurrent()
            assertEquals(previous, r.live.epochState.value)
            assertEquals(NativeKeeperController.State.Ready(1, KeeperPhase.ACTIVE), r.controller!!.state.value)
            assertTrue(before.contentEquals(r.sourceStore.bytes))
            r.live.sendChat("Scheduled epoch metadata survives the refused command"); runCurrent()
            assertEquals(1, r.live.chat.value.size)
        } finally { r.stop() }
    }

    @Test fun nearbyRequestsUseActualSubscriptionsCachedOriginalAnswersAndPersistedApproval() = runTest {
        val r = Rig(this, RoomRoute.NEARBY)
        try {
            r.start(); val controller = assertNotNull(r.controller)
            val context = LivePersistentContext(r.invitation, r.room.roomId)
            val requester = Fixtures.key(31)
            val challenge = encodeLivePersistentRequest(context, requester, currentTime / 1000)
            r.inject(challenge, RekeyLane.NEARBY); runCurrent()
            val first = r.events(RekeyLane.NEARBY).single { it.kind == KIND_INVITATION_GRANT }
            assertNotNull(decodeLivePersistentAnswer(first, context, challenge, requester, currentTime / 1000))
            advanceTimeBy(1_000); r.inject(challenge, RekeyLane.NEARBY); runCurrent()
            val answers = r.events(RekeyLane.NEARBY).filter { it.kind == KIND_INVITATION_GRANT }
            assertEquals(listOf(first, first), answers)
            val request = encodeEpochRequest(r.room.roomId, r.binding.authority, r.room.roomKey,
                r.member.deviceSecretKey, r.member.credential, currentTime / 1000)
            r.inject(request, RekeyLane.NEARBY); runCurrent()
            assertEquals("unknown", (assertNotNull(decodeEpochGrant(r.events(RekeyLane.NEARBY).last { it.kind == KIND_EPOCH_GRANT },
                r.room.roomId, r.binding.authority, r.member.deviceSecretKey, request.id, currentTime / 1000,
                sealSks = r.member.sealKeys, pqSealKeys = r.member.pqSealKeys)) as EpochGrant.Refused).reason)
            controller.approve(r.member.participant)
            advanceTimeBy(1_000)
            val fresh = encodeEpochRequest(r.room.roomId, r.binding.authority, r.room.roomKey,
                r.member.deviceSecretKey, r.member.credential, currentTime / 1000)
            r.inject(fresh, RekeyLane.NEARBY); runCurrent()
            assertEquals(0, (assertNotNull(decodeEpochGrant(r.events(RekeyLane.NEARBY).last { it.kind == KIND_EPOCH_GRANT },
                r.room.roomId, r.binding.authority, r.member.deviceSecretKey, fresh.id, currentTime / 1000,
                sealSks = r.member.sealKeys, pqSealKeys = r.member.pqSealKeys)) as EpochGrant.Current).epoch)
            val before = r.source.snapshot()
            r.selected = false
            advanceTimeBy(1_000); r.inject(challenge, RekeyLane.NEARBY); runCurrent()
            assertEquals(before.copy(suspended = true), r.source.snapshot())
            controller.stop()
            assertEquals(NativeKeeperController.State.Suspended, controller.state.value)
            assertFails { controller.approve(r.member.participant) }
        } finally { r.stop() }
    }

    @Test fun actualInternetRequestSubscriptionAllowsOnlyThreeSpacedOriginalRetriesAndStillDeduplicatesChat() = runTest {
        val r = Rig(this, RoomRoute.INTERNET)
        try {
            r.start()
            val request = encodeLivePersistentRequest(LivePersistentContext(r.invitation, r.room.roomId), Fixtures.key(31), 0)
            for (index in 0..3) {
                if (index > 0) advanceTimeBy(1_000)
                r.inject(request, RekeyLane.INTERNET); r.inject(request, RekeyLane.INTERNET); runCurrent()
                val answers = r.events(RekeyLane.INTERNET).filter { it.kind == KIND_INVITATION_GRANT }
                assertEquals(minOf(index + 1, 3), answers.size)
                assertEquals(1, answers.map { it.id }.distinct().size)
                r.acknowledge(); runCurrent()
            }
            val pool = requireNotNull(r.internet)
            assertFails { pool.subscribeKeeperRequests(listOf(Filter(kinds = listOf(KIND_CHAT)))) }
            val received = mutableListOf<NostrEvent>()
            val normal = backgroundScope.launch { pool.subscribe(listOf(Filter(kinds = listOf(KIND_CHAT)))).collect { received += it } }
            runCurrent()
            val chat = Events.sign(Fixtures.key(2), KIND_CHAT, currentTime / 1000, emptyList(), "opaque")
            val socket = r.sockets.opened.last(); val subscription = socket.requestedSubscriptions().last()
            repeat(2) { socket.deliverEvent(subscription, chat); runCurrent(); advanceTimeBy(1_000) }
            assertEquals(listOf(chat), received); normal.cancelAndJoin()
        } finally { r.stop() }
    }

    @Test fun receiverWriteFailureSuspendsTheOwnerAndReopenResumesOneOriginalWithoutAnotherSignature() = runTest {
        val r = Rig(this, RoomRoute.NEARBY)
        try {
            r.start(); r.receiverStore.fail = true
            assertFails { r.controller!!.rekey(listOf(r.owner.credential)) }
            runCurrent(); r.controller!!.stop()
            val saved = Json.parseToJsonElement(r.sourceStore.bytes!!.decodeToString()).jsonObject
            val original = saved.getValue("pending").jsonObject.getValue("events").jsonArray.single().let(NostrEvent::fromJson)
            assertEquals(0, r.vault.get(r.room.roomId)!!.currentEpoch)
            assertFails { r.live.sendChat("A failed source adoption keeps chat held") }
            r.receiverStore.fail = false
            r.source = NativeKeeperJournal.open(r.sourceStore, r.binding) { currentTime / 1000 }
            r.ledger = RoomRekeyLedger(r.queueStore, r.queueBinding, { currentTime })
            r.controller = NativeKeeperController.start(r.source, r.vault, r.live, r.ledger,
                NativeKeeperEndpoints(r.queueBinding, r.mesh, null), backgroundScope, { r.selected }, StandardTestDispatcher(testScheduler))
            runCurrent()
            assertEquals(NativeKeeperController.State.Ready(1, KeeperPhase.ACTIVE), r.controller!!.state.value)
            assertEquals(original.id, r.source.snapshot().epochCause)
            assertTrue(r.source.snapshot().pending.isEmpty())
            assertEquals(original, r.ledger.status().entries.single().event)
            assertTrue(r.events(RekeyLane.NEARBY).filter { it.kind == KIND_ROOM_REKEY }.all { it == original })
            println("NATIVE_KEEPER_CONTROLLER_MEASUREMENT " + buildJsonObject {
                put("case", "receiver-write-failure-controller-reopen"); put("original", original.id); put("sourceEpoch", 1)
                put("freshSignatureAfterReopen", false); put("processDeath", false)
            })
        } finally { r.stop() }
    }

    @Test fun observedPendingRecoveryRefusesStaleMetadataAndRetainsTheOriginalAcrossUnavailableLaneAndReopen() = runTest {
        val r = Rig(this, RoomRoute.NEARBY)
        try {
            r.start(); val first = assertNotNull(r.controller)
            r.link.up = false
            first.retire(); runCurrent()
            val expected = first.hosting.value
            assertTrue(expected.canRetry); assertFalse(expected.canShareInvitation)
            val original = r.source.snapshot().pending.single()
            val before = r.sourceStore.bytes!!.clone()
            for (bad in listOf(
                expected.copy(binding = expected.binding.copy(pin = "0".repeat(64))),
                expected.copy(ownerGeneration = expected.ownerGeneration!! + 1),
                expected.copy(revision = expected.revision!! + 1), expected.copy(epoch = expected.epoch!! + 1),
                expected.copy(lifecycle = NativeHostingLifecycle.ACTIVE),
                expected.copy(pendingOriginals = listOf("0".repeat(64))),
                expected.copy(status = NativeHostingStatus.READY), expected.copy(ownerGeneration = null),
            )) {
                assertFails { first.retryObservedPending(bad) }; runCurrent()
                assertContentEquals(before, r.sourceStore.bytes)
                assertTrue(r.events(RekeyLane.NEARBY).none { it.kind == KIND_INVITATION_RETIREMENT })
            }
            val unavailable = first.retryObservedPending(expected)
            assertEquals(expected, unavailable)
            assertContentEquals(before, r.sourceStore.bytes)
            first.stop()
            r.live.leave()
            r.live = r.newSession()
            r.live.holdKeeperStartup()
            r.live.join()
            r.source = NativeKeeperJournal.open(r.sourceStore, r.binding) { currentTime / 1000 }
            r.ledger = RoomRekeyLedger(r.queueStore, r.queueBinding, { currentTime })
            r.controller = NativeKeeperController.start(r.source, r.vault, r.live, r.ledger,
                NativeKeeperEndpoints(r.queueBinding, r.mesh, null), backgroundScope, { r.selected }, StandardTestDispatcher(testScheduler))
            runCurrent(); val next = r.controller!!
            assertNotEquals(expected.ownerGeneration, next.hosting.value.ownerGeneration)
            assertEquals(original, r.source.snapshot().pending.single())
            assertEquals(RoomEpochState.Active(0, r.room.roomId), r.live.epochState.value)
            r.live.claim(Roles.MONITOR)
            r.live.sendChat("Current approved epoch opens while its retirement notice remains pending")
            assertEquals(listOf(original.id), next.hosting.value.pendingOriginals)
            assertFalse(next.hosting.value.canShareInvitation)
            assertFails { next.retryObservedPending(expected) }
            assertContentEquals(before, r.sourceStore.bytes)
            val current = next.hosting.value
            r.link.up = true
            val recovered = next.retryObservedPending(current); runCurrent()
            assertEquals(NativeHostingStatus.READY, recovered.status)
            assertEquals(KeeperPhase.RETIRED, r.source.snapshot().phase)
            assertTrue(r.source.snapshot().pending.isEmpty())
            val archive = Json.parseToJsonElement(r.sourceStore.bytes!!.decodeToString()).jsonObject
                .getValue("retirements").jsonArray.single().jsonObject
            assertEquals(original, NostrEvent.fromJson(archive.getValue("event")))
            assertEquals(1, archive.getValue("attempts").jsonObject.values.sumOf { it.jsonPrimitive.int })
            assertEquals(listOf(original), r.events(RekeyLane.NEARBY).filter { it.kind == KIND_INVITATION_RETIREMENT })
            r.live.sendChat("Approved chat survives explicit pending recovery")
            val after = r.sourceStore.bytes!!.clone()
            assertFails { next.retryObservedPending(current) }
            assertContentEquals(after, r.sourceStore.bytes)
        } finally { r.stop() }
    }

    @Test fun observedPendingRecoveryWaitsForTheActualRelayOfferBeforeReturningItsOutcome() = runTest {
        val r = Rig(this, RoomRoute.INTERNET)
        try {
            r.start(); r.acknowledge(); runCurrent()
            val socket = r.sockets.opened.last()
            val controller = assertNotNull(r.controller)
            val retiring = backgroundScope.async { controller.retire() }
            runCurrent()
            val firstOriginal = r.source.snapshot().pending.single()
            socket.deliverOk(firstOriginal.id, false); runCurrent(); retiring.await()
            val expected = controller.hosting.value
            assertTrue(expected.canRetry)
            val original = r.source.snapshot().pending.single()
            assertEquals(r.source.snapshot().revision, expected.revision)
            val unconfirmed = backgroundScope.async { controller.retryObservedPending(expected) }
            runCurrent(); assertFalse(unconfirmed.isCompleted)
            socket.deliverOk(original.id, false); runCurrent()
            val latest = unconfirmed.await()
            assertEquals(NativeHostingStatus.RECOVERING, latest.status)
            assertEquals(r.source.snapshot().revision, latest.revision)
            assertNotEquals(expected.revision, latest.revision)
            assertEquals(original, r.source.snapshot().pending.single())
            val beforeStale = r.sourceStore.bytes!!.clone()
            assertFails { controller.retryObservedPending(expected) }
            assertContentEquals(beforeStale, r.sourceStore.bytes)
            val recovering = backgroundScope.async { controller.retryObservedPending(latest) }
            runCurrent()
            assertFalse(recovering.isCompleted, "Queue admission is not completed recovery")
            assertEquals(listOf(original.id), controller.hosting.value.pendingOriginals)
            r.acknowledge(); runCurrent()
            assertEquals(NativeHostingStatus.READY, recovering.await().status)
            val archive = Json.parseToJsonElement(r.sourceStore.bytes!!.decodeToString()).jsonObject
                .getValue("retirements").jsonArray.single().jsonObject
            assertEquals(original, NostrEvent.fromJson(archive.getValue("event")))
            assertEquals(3, archive.getValue("attempts").jsonObject.values.sumOf { it.jsonPrimitive.int })
        } finally { r.stop() }
    }

    @Test fun pendingRetirementWithdrawsUnknownApprovalBeforeTheTransportAcceptsItsNotice() = runTest {
        val r = Rig(this, RoomRoute.INTERNET)
        try {
            r.start(); r.acknowledge(); runCurrent()
            val controller = assertNotNull(r.controller)
            val request = encodeEpochRequest(r.room.roomId, r.binding.authority, r.room.roomKey,
                r.member.deviceSecretKey, r.member.credential, currentTime / 1000)
            r.inject(request, RekeyLane.INTERNET); runCurrent(); r.acknowledge(); runCurrent()
            assertEquals(listOf(r.member.participant), controller.unknownParticipants.value)
            val retiring = backgroundScope.async { controller.retire() }
            runCurrent()
            assertEquals(KeeperPhase.RETIRED, r.source.snapshot().phase)
            assertTrue(controller.state.value is NativeKeeperController.State.Pending)
            assertFalse(retiring.isCompleted, "The transport has not yet accepted the retirement notice")
            assertTrue(controller.unknownParticipants.value.isEmpty(), "Committed retirement must withdraw cards before local offer acceptance")
            assertEquals(RoomEpochState.Active(0, r.room.roomId), r.live.epochState.value)
            r.live.sendChat("Existing members can chat while retirement delivery is pending")
            r.acknowledge(); runCurrent(); retiring.await()
            assertEquals(NativeKeeperController.State.Ready(0, KeeperPhase.RETIRED), controller.state.value)
            assertEquals(1, controller.hosting.value.retirementOriginals.size)
        } finally { r.stop() }
    }

    @Test fun closureRetirementLeavesViaTheGuardedControlPathAndNoNewAuthorityOperationCanRun() = runTest {
        val r = Rig(this, RoomRoute.NEARBY)
        try {
            r.start()
            val controller = requireNotNull(r.controller)
            val expected = controller.hosting.value
            assertFails { controller.rekeyObservedMembers(expected.copy(invitationGeneration = 1), closed = true) }
            assertIs<NativeKeeperController.State.Ready>(controller.state.value)
            controller.rekeyObservedMembers(expected, closed = true)
            runCurrent()
            assertEquals(NativeKeeperController.State.Closed(1), controller.state.value)
            assertEquals(RoomEpochState.Closed(1), r.live.epochState.value)
            assertEquals(1, r.events(RekeyLane.NEARBY).count { it.kind == KIND_INVITATION_RETIREMENT })
            assertEquals(1, r.events(RekeyLane.NEARBY).count { it.kind == KIND_ROOM_REKEY })
            assertFails { r.controller!!.approve(r.member.participant) }
            assertFails { r.controller!!.retire() }
            assertFails { r.live.sendChat("Closed") }
            assertTrue(r.source.snapshot().pending.isEmpty())
            assertEquals(NativeKeeperController.State.Closed(1), r.controller!!.state.value)
        } finally { r.stop() }
    }

    @Test fun sourceDerivedDestructiveClosureKeepsTheActualTerminalStateAndOriginalRetirement() = runTest {
        val r = Rig(this, RoomRoute.NEARBY)
        try {
            r.start(); r.controller!!.rekeyMembers(closed = true, destruct = true); runCurrent()
            assertEquals(NativeKeeperController.State.Closed(1), r.controller!!.state.value)
            assertEquals(RoomEpochState.Closed(1), r.live.epochState.value)
            assertTrue(Json.parseToJsonElement(r.sourceStore.bytes!!.decodeToString()).jsonObject.getValue("destruct").jsonPrimitive.boolean)
            assertEquals(1, r.events(RekeyLane.NEARBY).count { it.kind == KIND_INVITATION_RETIREMENT })
            assertEquals(1, r.events(RekeyLane.NEARBY).count { it.kind == KIND_ROOM_REKEY })
            assertEquals(2, r.events(RekeyLane.NEARBY).filter { it.kind in listOf(KIND_INVITATION_RETIREMENT, KIND_ROOM_REKEY) }.distinctBy { it.id }.size)
            assertTrue(r.source.snapshot().pending.isEmpty())
            assertFails { r.controller!!.rekeyMembers() }
            assertFails { r.live.sendChat("Closed native member command") }
        } finally { r.stop() }
    }

    @Test fun coldSourceAndActualSessionReplacementRecoversTheOfflineOriginalToTheSamePeerWithFreshChatBothWays() = runTest {
        val r = Rig(this, RoomRoute.NEARBY)
        val peerLink = Link(RoomNearbyDiscovery.scope(r.room.roomId))
        val peerMesh = RoomMeshTransport(RoomNearbyDiscovery.scope(r.room.roomId), peerLink) { currentTime / 1000 }
        val peerVault = EpochVault(Store()).also { it.initialise(r.room.roomId, r.binding.authority, r.secret, 0) }
        val peer = session(r.room, r.member, FakeRelay(), authority = r.binding.authority, transport = peerMesh,
            epochGate = { event, notice -> assertNotNull(peerVault.follow(r.room.roomId, notice, event.id, currentTime / 1000)); EpochGateResult.COMMITTED })
        r.link.onOffer = { bytes -> backgroundScope.launch { peerLink.receive?.invoke(bytes, "fixture-owner") } }
        peerLink.onOffer = { bytes -> backgroundScope.launch { r.link.receive?.invoke(bytes, "fixture-peer") } }
        try {
            r.start(); peer.join(); runCurrent()
            val ask = encodeEpochRequest(r.room.roomId, r.binding.authority, r.room.roomKey,
                r.member.deviceSecretKey, r.member.credential, currentTime / 1000)
            r.inject(ask, RekeyLane.NEARBY); runCurrent()
            assertEquals(listOf(r.member.participant), r.source.unknownParticipants())
            r.controller!!.approve(r.member.participant)
            r.link.up = false
            r.controller!!.rekey(listOf(r.owner.credential, r.member.credential)); runCurrent()
            val original = r.ledger.status().entries.single().event
            assertEquals(0, peer.epochKeys().epoch)
            assertEquals(0, r.ledger.status().entries.single().nearby.attempts)
            r.controller!!.stop(); r.live.leave()
            r.source = NativeKeeperJournal.open(r.sourceStore, r.binding) { currentTime / 1000 }
            r.ledger = RoomRekeyLedger(r.queueStore, r.queueBinding, { currentTime })
            r.live = r.newSession(); r.live.join(); runCurrent()
            r.controller = NativeKeeperController.start(r.source, r.vault, r.live, r.ledger,
                NativeKeeperEndpoints(r.queueBinding, r.mesh, null), backgroundScope, { r.selected }, StandardTestDispatcher(testScheduler))
            runCurrent(); assertEquals(0, peer.epochKeys().epoch)
            r.link.up = true; advanceTimeBy(5_000); runCurrent()
            assertEquals(1, peer.epochKeys().epoch)
            assertEquals(original, r.ledger.status().entries.single().event)
            r.live.sendChat("Owner after cold recovery"); peer.sendChat("Same peer after missed notice"); runCurrent()
            assertEquals(2, peer.chat.value.size); assertEquals(2, r.live.chat.value.size)
            assertEquals(peer.chat.value.map { it.body }.toSet(), r.live.chat.value.map { it.body }.toSet())
            println("NATIVE_KEEPER_CONTROLLER_MEASUREMENT " + buildJsonObject {
                put("case", "offline-original-actual-controller-session-reopen-same-peer"); put("original", original.id)
                put("memberRejoined", false); put("sourceEpoch", 1); put("peerEpoch", 1); put("freshRowsEach", 2)
                put("attemptsBeforeReopen", 0); put("attemptsAfterRecovery", r.ledger.status().entries.single().nearby.attempts)
                put("participantReceipt", false); put("processDeath", false)
            })
        } finally { peer.leave(); peerMesh.close(); r.stop() }
    }

    @Test fun parentCancellationReleasesBothJournalsAndCachedAnswerRetryKeepsTheOriginalAndDebt() = runTest {
        val r = Rig(this, RoomRoute.INTERNET)
        val parent = CoroutineScope(backgroundScope.coroutineContext + SupervisorJob(backgroundScope.coroutineContext[Job]))
        try {
            r.start(parent)
            val request = encodeLivePersistentRequest(LivePersistentContext(r.invitation, r.room.roomId), Fixtures.key(31), 0)
            r.inject(request, RekeyLane.INTERNET); runCurrent()
            val original = r.events(RekeyLane.INTERNET).single { it.kind == KIND_INVITATION_GRANT }
            val charged = r.source.snapshot().internetBytes
            assertTrue(charged > 0)
            // No relay OK: the handoff is still ambiguous when the foreground owner dies.
            parent.cancel(); r.controller!!.stop(); runCurrent()
            assertEquals(NativeKeeperController.State.Suspended, r.controller!!.state.value)
            assertTrue(r.internet!!.reachable(), "The controller borrows and does not tear down the caller's route")
            r.inject(request, RekeyLane.INTERNET); runCurrent()
            assertEquals(1, r.events(RekeyLane.INTERNET).count { it.kind == KIND_INVITATION_GRANT })
            r.source = NativeKeeperJournal.open(r.sourceStore, r.binding) { currentTime / 1000 }
            r.ledger = RoomRekeyLedger(r.queueStore, r.queueBinding, { currentTime })
            assertTrue(r.source.snapshot().suspended)
            assertEquals(charged, r.source.snapshot().internetBytes)
            r.start()
            r.inject(request, RekeyLane.INTERNET); runCurrent()
            assertEquals(listOf(original, original), r.events(RekeyLane.INTERNET).filter { it.kind == KIND_INVITATION_GRANT })
            assertEquals(charged * 2, r.source.snapshot().internetBytes)
            r.acknowledge(); runCurrent()
            println("NATIVE_KEEPER_CONTROLLER_MEASUREMENT " + buildJsonObject {
                put("case", "parent-cancellation-original-answer-reopen"); put("answer", original.id)
                put("offers", 2); put("internetDebtBefore", charged); put("internetDebtAfter", charged * 2)
                put("lateExportsWhileStopped", 0); put("routesBorrowed", true); put("processDeath", false)
            })
        } finally { parent.cancel(); r.stop() }
    }

    @Test fun duplicateControllerStartupCannotCloseTheOriginalOwnersJournals() = runTest {
        val r = Rig(this, RoomRoute.NEARBY)
        try {
            r.start()
            assertFails {
                NativeKeeperController.start(r.source, r.vault, r.live, r.ledger,
                    NativeKeeperEndpoints(r.queueBinding, r.mesh, null), backgroundScope, { true }, StandardTestDispatcher(testScheduler))
            }
            assertEquals(NativeKeeperController.State.Ready(0, KeeperPhase.ACTIVE), r.controller!!.state.value)
            assertFalse(r.source.snapshot().suspended)
            assertFalse(r.ledger.status().suspended)
            r.controller!!.rekey(listOf(r.owner.credential)); runCurrent()
            assertEquals(NativeKeeperController.State.Ready(1, KeeperPhase.ACTIVE), r.controller!!.state.value)
            assertEquals(1, r.vault.get(r.room.roomId)!!.currentEpoch)
        } finally { r.stop() }
    }
    @Test fun spend_records_mixed_retired_age_zero() = runTest { spendRecordCases(0) }
    @Test fun spend_records_mixed_retired_age_sixty() = runTest { spendRecordCases(60) }
    @Test fun spend_records_mixed_retired_age_sixty_one() = runTest { spendRecordCases(61) }

    private fun spendRecordRows(record: JsonObject) = record.getValue("spends").jsonArray
    private fun spendRecordAttempts(record: JsonObject) = spendRecordRows(record).count {
        it.jsonObject["lane"] == JsonNull && !it.jsonObject.getValue("fresh").jsonPrimitive.boolean
    }

    private fun spendRecordPublish(r: Rig, handoff: NativeKeeperJournal.Handoff) {
        assertTrue(r.source.canHandoff(handoff))
        assertTrue(Events.verify(handoff.event))
        if (handoff.lane == RekeyLane.NEARBY) assertNotNull(r.mesh).publish(handoff.event)
        else assertNotNull(r.internet).publish(handoff.event)
        assertTrue(r.events(handoff.lane).any { it.id == handoff.event.id })
        r.source.offered(handoff)
    }

    private suspend fun TestScope.spendRecordRetireNearby(r: Rig) {
        val notice = r.source.prepareRetirement()
        spendRecordPublish(r, assertNotNull(r.source.reservePending(notice.id, RekeyLane.NEARBY)))
        assertTrue(r.source.completePending(r.vault, r.live))
        r.controller!!.retry(); runCurrent(); r.acknowledge(); runCurrent()
        assertEquals(KeeperPhase.RETIRED, r.source.snapshot().phase)
        assertNull(r.source.snapshot().replacement)
        assertTrue(r.source.snapshot().pending.isEmpty())
        // The relays are owed the notice, so recovery spends one Internet attempt on it.
        assertEquals(1, r.events(RekeyLane.INTERNET).count { it.id == notice.id })
        assertTrue(r.source.noticesOwedToRelays().isEmpty())
    }

    private suspend fun TestScope.spendRecordCases(age: Long) {
        for (target in listOf(254, 255, 256)) {
            val r = Rig(this, RoomRoute.MIXED, currentTime / 1000)
            val stores = listOf(r.sourceStore, r.indexStore, r.receiverStore, r.queueStore)
            val buffers = mutableListOf<ByteArray>()
            val requests = mutableListOf<NostrEvent>()
            var measured: JsonObject? = null
            try {
                stores.forEach { store ->
                    store.bytes?.let(buffers::add)
                    store.onWrite = { store.bytes?.let(buffers::add) }
                }
                r.enableReplacement(); r.start(); repeat(4) { r.acknowledge(); runCurrent() }
                repeat(14) { generation ->
                    advanceTimeBy(61_000); runCurrent()
                    spendRecordRetireNearby(r)
                    archiveOperation(r) { r.controller!!.replaceObservedInvitation(r.controller!!.hosting.value) }
                    assertEquals(generation + 1, r.source.snapshot().invitationGeneration)
                    assertNull(r.source.snapshot().replacement)
                }
                spendRecordRetireNearby(r)
                assertEquals(14, r.source.snapshot().invitationGeneration)
                advanceTimeBy(61_000); runCurrent()
                val at = currentTime / 1000
                val archives = archiveEvents(archiveRecord(r)).map { NostrEvent.fromJson(it.jsonObject.getValue("event")) }
                assertEquals(15, archives.size)
                assertTrue(archives.all(Events::verify))
                assertTrue(archives.all { notice -> r.events(RekeyLane.INTERNET).count { it.id == notice.id } == 1 })
                repeat(15) { index ->
                    val deviceKey = Fixtures.key(40 + index).also(buffers::add)
                    val device = dev.forgesworn.kithmoot.crypto.Schnorr.publicKeyHex(deviceKey)
                    val credential = r.owner.enrol(device, r.room.roomId, at + 3600, at)
                    val request = encodeEpochRequest(r.room.roomId, r.binding.authority, r.room.roomKey,
                        deviceKey, credential, at)
                    assertTrue(Events.verify(request)); requests += request
                    spendRecordPublish(r, assertNotNull(r.source.answerEpoch(request, RekeyLane.INTERNET)))
                }
                // Eighteen genuine cached-grant reservations leave the first request exhausted.
                repeat(3) { index ->
                    spendRecordPublish(r, assertNotNull(r.source.answerEpoch(requests[index / 2], RekeyLane.INTERNET)))
                }
                while (spendRecordAttempts(archiveRecord(r)) < 64) {
                    val before = spendRecordAttempts(archiveRecord(r))
                    assertNull(r.source.answerEpoch(requests.first(), RekeyLane.INTERNET))
                    assertEquals(before + 1, spendRecordAttempts(archiveRecord(r)))
                }
                val rateBound = r.sourceStore.bytes!!.clone().also(buffers::add)
                val rateWrites = r.sourceStore.writes
                assertNull(r.source.answerEpoch(requests.first(), RekeyLane.INTERNET))
                assertTrue(rateBound.contentEquals(r.sourceStore.bytes))
                assertEquals(rateWrites, r.sourceStore.writes)
                // Each of the fifteen notices has seven Internet attempts left.
                var remainingInternet = target - 151
                for (notice in archives) repeat(7) {
                    if (remainingInternet > 0) {
                        spendRecordPublish(r, assertNotNull(r.source.reserveRetirement(notice.id, RekeyLane.INTERNET)))
                        remainingInternet--
                    }
                }
                assertEquals(0, remainingInternet)
                var nearby = spendRecordRows(archiveRecord(r)).count { it.jsonObject["lane"] == JsonPrimitive("NEARBY") }
                assertEquals(15, nearby)
                for (notice in archives) repeat(7) {
                    if (nearby < 54) {
                        spendRecordPublish(r, assertNotNull(r.source.reserveRetirement(notice.id, RekeyLane.NEARBY)))
                        nearby++
                    }
                }
                assertEquals(54, nearby)
                val constructed = archiveRecord(r)
                assertEquals(target, spendRecordRows(constructed).size)
                assertEquals(64, spendRecordAttempts(constructed))
                assertEquals(15, spendRecordRows(constructed).count { it.jsonObject.getValue("fresh").jsonPrimitive.boolean })
                assertEquals(15, constructed.getValue("answers").jsonArray.size)
                assertTrue(constructed.getValue("answers").jsonArray.all {
                    Events.verify(NostrEvent.fromJson(it.jsonObject.getValue("request"))) &&
                        Events.verify(NostrEvent.fromJson(it.jsonObject.getValue("answer")))
                })
                advanceTimeBy(age * 1000); runCurrent()
                // The courier constructor normally persists its monotonic clock.
                // Freeze a normal current status before asserting exact cold bytes.
                val authorityBytes = stores.take(3).map { it.bytes!!.clone().also(buffers::add) }
                val authorityWrites = stores.take(3).map { it.writes }
                val queueBefore = Json.parseToJsonElement(r.queueStore.bytes!!.toString(Charsets.UTF_8)).jsonObject
                val queueWrites = r.queueStore.writes
                r.ledger.status()
                val queueAfter = Json.parseToJsonElement(r.queueStore.bytes!!.toString(Charsets.UTF_8)).jsonObject
                assertEquals(queueBefore.keys, queueAfter.keys)
                queueBefore.filterKeys { it != "high" }.forEach { (key, value) -> assertEquals(value, queueAfter.getValue(key)) }
                assertEquals(currentTime, queueAfter.getValue("high").jsonPrimitive.long)
                assertEquals(queueWrites + 1, r.queueStore.writes)
                assertEquals(authorityWrites, stores.take(3).map { it.writes })
                stores.take(3).zip(authorityBytes).forEach { (store, exact) -> assertTrue(exact.contentEquals(store.bytes)) }
                archiveColdOpen(r, buffers, true)
                assertEquals(NativeKeeperController.State.Ready(0, KeeperPhase.RETIRED), r.controller!!.state.value)
                assertEquals(KeeperPhase.RETIRED, r.source.verifyReceiver(r.vault, r.live))
                r.index.get(r.binding.room)!!.verifyNativeAuthority(r.source)
                assertEquals(14, r.source.snapshot().invitationGeneration)
                assertTrue(r.source.courierReady())
                assertTrue(r.source.snapshot().pending.isEmpty()); assertNull(r.source.snapshot().replacement)
                val before = archiveRecord(r)
                val bytes = stores.map { it.bytes!!.clone().also(buffers::add) }
                val writes = stores.map { it.writes }
                val offers = RekeyLane.entries.associateWith { r.events(it).size }
                val now = currentTime / 1000
                val retained = spendRecordRows(before).filter {
                    val row = it.jsonObject
                    now - row.getValue("at").jsonPrimitive.long <= if (row["lane"] == JsonPrimitive("NEARBY")) 3720 else 60
                }
                val fresh = retained.count { it.jsonObject.getValue("fresh").jsonPrimitive.boolean }
                val eligible = retained.size + 1 <= 256
                assertEquals(target, spendRecordRows(before).size)
                assertEquals(if (age <= 60) target else 54, retained.size)
                assertEquals(if (age <= 60) 15 else 0, fresh)
                assertTrue(fresh + 1 <= 16, "Signing must independently permit this spend measurement")
                for (lane in RekeyLane.entries) {
                    val debt = retained.filter { it.jsonObject["lane"] == JsonPrimitive(lane.name) }
                        .sumOf { it.jsonObject.getValue("bytes").jsonPrimitive.int }
                    assertTrue(debt <= if (lane == RekeyLane.NEARBY) NativeKeeperJournal.NEARBY_BUDGET_BYTES else NativeKeeperJournal.INTERNET_BUDGET_BYTES)
                }
                assertTrue(bytes.first().size < NativeKeeperJournal.MAX_FILE_BYTES)
                val counts = ArchiveFactories()
                if (eligible) {
                    val proposal = r.source.preflightReplacement(r.index)
                    assertNotNull(proposal)
                    assertEquals(writes, stores.map { it.writes })
                    stores.zip(bytes).forEach { (store, exact) -> assertTrue(exact.contentEquals(store.bytes)) }
                    archivePrepareCounted(r, counts, buffers)
                    assertEquals(1, counts.bearer); assertEquals(1, counts.welcome); assertEquals(0, counts.retirement)
                    val after = archiveRecord(r)
                    val pending = after.getValue("replacement").jsonObject
                    val notice = NostrEvent.fromJson(pending.getValue("retirement"))
                    val welcome = NostrEvent.fromJson(pending.getValue("proposed").jsonObject.getValue("welcome"))
                    assertTrue(Events.verify(notice)); assertTrue(Events.verify(welcome))
                    assertTrue(notice.toJson() == archiveEvents(before).last().jsonObject.getValue("event"))
                    assertTrue(welcome.toJson().toString().toByteArray().size <= NativeKeeperJournal.MAX_EVENT_BYTES)
                    assertEquals(retained, spendRecordRows(after).dropLast(1))
                    assertEquals(retained.size + 1, spendRecordRows(after).size)
                    for (key in listOf("answers", "retirements", "invitationHistory")) assertEquals(before.getValue(key), after.getValue(key))
                    assertEquals(listOf(1, 0, 0, 0), stores.zip(writes).map { (store, count) -> store.writes - count })
                } else {
                    val error = assertFailsWith<IllegalArgumentException> { r.source.preflightReplacement(r.index) }
                    assertEquals("Replacement exceeds source signing/spending budget", error.message)
                    assertEquals(0, counts.bearer); assertEquals(0, counts.welcome); assertEquals(0, counts.retirement)
                    assertEquals(writes, stores.map { it.writes })
                    stores.zip(bytes).forEach { (store, exact) -> assertTrue(exact.contentEquals(store.bytes)) }
                }
                assertTrue(RekeyLane.entries.all { r.events(it).size == offers.getValue(it) })
                val after = archiveRecord(r)
                measured = buildJsonObject {
                    put("route", "mixed"); put("phase", "RETIRED"); put("generation", 14)
                    put("ageSeconds", age); put("encodedSpends", target); put("unexpiredSpends", retained.size)
                    put("freshAtGate", fresh); put("replacementCost", 1); put("spendLimit", 256)
                    put("eligible", eligible); put("resultSpends", spendRecordRows(after).size)
                    put("bearerFactoryEntries", counts.bearer); put("welcomeFactoryEntries", counts.welcome)
                    put("retirementFactoryEntries", counts.retirement); put("sourceWrites", r.sourceStore.writes - writes[0])
                    put("indexWrites", 0); put("receiverWrites", 0); put("courierWrites", 0); put("newOffers", 0)
                    put("sourceBytesBefore", bytes.first().size); put("sourceBytesAfter", r.sourceStore.bytes!!.size)
                    put("cachedAnswers", 15); put("archives", 15); put("history", 14)
                    put("nearbyBytes", retained.filter { it.jsonObject["lane"] == JsonPrimitive("NEARBY") }.sumOf { it.jsonObject.getValue("bytes").jsonPrimitive.int })
                    put("internetBytes", retained.filter { it.jsonObject["lane"] == JsonPrimitive("INTERNET") }.sumOf { it.jsonObject.getValue("bytes").jsonPrimitive.int })
                    put("normalGuardedConstruction", true); put("sourceJsonEdited", false)
                    put("participantReceipt", false); put("processDeath", false); put("physicalTransport", false)
                    put("fullCapacityQualified", false); put("totalAuxiliaryEntropyMeasured", false)
                }
                val resultBytes = stores.map { it.bytes!!.clone().also(buffers::add) }
                archiveColdOpen(r, buffers, false)
                stores.zip(resultBytes).forEach { (store, exact) -> assertTrue(exact.contentEquals(store.bytes)) }
                assertEquals(eligible, r.source.snapshot().replacement != null)
                assertEquals(14, r.source.snapshot().invitationGeneration)
                measured = JsonObject(assertNotNull(measured) + ("coldReaderVerified" to JsonPrimitive(true)))
            } finally {
                r.stop(); r.creation.close(); r.room.roomKey.fill(0)
                stores.forEach { it.onWrite = {}; it.bytes?.fill(0) }
                buffers.forEach { it.fill(0) }
            }
            assertTrue(buffers.all { bytes -> bytes.all { it == 0.toByte() } })
            assertTrue(stores.all { it.bytes?.all { value -> value == 0.toByte() } != false })
            assertFalse(NativeKeeperJournal.hasActiveOwners())
            println("NATIVE_SPEND_RECORDS " + JsonObject(assertNotNull(measured) + ("cleanupVerified" to JsonPrimitive(true))))
        }
    }



    @Test fun active_spend_records_mixed_age_zero() = runTest { activeSpendRecordCases(0) }
    @Test fun active_spend_records_mixed_age_sixty() = runTest { activeSpendRecordCases(60) }
    @Test fun active_spend_records_mixed_age_sixty_one() = runTest { activeSpendRecordCases(61) }

    private suspend fun TestScope.activeSpendColdOpen(r: Rig, buffers: MutableList<ByteArray>, stores: List<Store>) {
                // The courier constructor normally persists its monotonic clock.
                // Freeze a normal current status before asserting exact cold bytes.
                val authorityBytes = stores.take(3).map { it.bytes!!.clone().also(buffers::add) }
                val authorityWrites = stores.take(3).map { it.writes }
                val queueBefore = Json.parseToJsonElement(r.queueStore.bytes!!.toString(Charsets.UTF_8)).jsonObject
                val queueWrites = r.queueStore.writes
                r.ledger.status()
                val queueAfter = Json.parseToJsonElement(r.queueStore.bytes!!.toString(Charsets.UTF_8)).jsonObject
                assertEquals(queueBefore.keys, queueAfter.keys)
                queueBefore.filterKeys { it != "high" }.forEach { (key, value) -> assertEquals(value, queueAfter.getValue(key)) }
                assertEquals(currentTime, queueAfter.getValue("high").jsonPrimitive.long)
                assertEquals(queueWrites + 1, r.queueStore.writes)
                assertEquals(authorityWrites, stores.take(3).map { it.writes })
                stores.take(3).zip(authorityBytes).forEach { (store, exact) -> assertTrue(exact.contentEquals(store.bytes)) }
                archiveColdOpen(r, buffers, true)
    }

    private suspend fun TestScope.activeSpendRecordCases(age: Long) {
        for (target in listOf(253, 254, 255)) {
            val r = Rig(this, RoomRoute.MIXED, currentTime / 1000)
            val stores = listOf(r.sourceStore, r.indexStore, r.receiverStore, r.queueStore)
            val buffers = mutableListOf<ByteArray>()
            val requests = mutableListOf<NostrEvent>()
            var measured: JsonObject? = null
            try {
                stores.forEach { store ->
                    store.bytes?.let(buffers::add)
                    store.onWrite = { store.bytes?.let(buffers::add) }
                }
                r.enableReplacement(); r.start(); repeat(4) { r.acknowledge(); runCurrent() }
                repeat(14) { generation ->
                    spendRecordRetireNearby(r)
                    archiveOperation(r) { r.controller!!.replaceObservedInvitation(r.controller!!.hosting.value) }
                    assertEquals(generation + 1, r.source.snapshot().invitationGeneration)
                    assertNull(r.source.snapshot().replacement)
                }
                assertEquals(KeeperPhase.ACTIVE, r.source.snapshot().phase)
                assertEquals(14, r.source.snapshot().invitationGeneration)
                advanceTimeBy(61_000); runCurrent()
                val at = currentTime / 1000
                val archives = archiveEvents(archiveRecord(r)).map { NostrEvent.fromJson(it.jsonObject.getValue("event")) }
                assertEquals(14, archives.size)
                assertTrue(archives.all(Events::verify))
                assertTrue(archives.all { notice -> r.events(RekeyLane.INTERNET).count { it.id == notice.id } == 1 })
                repeat(14) { index ->
                    val participantKey = Fixtures.key(40 + index).also(buffers::add)
                    val deviceKey = Fixtures.key(80 + index).also(buffers::add)
                    val device = dev.forgesworn.kithmoot.crypto.Schnorr.publicKeyHex(deviceKey)
                    val credential = createDeviceCredential(participantKey, device, r.room.roomId, at + 3600, at)
                    assertIs<CredentialCheck.Valid>(verifyDeviceCredential(credential, r.room.roomId, at))
                    assertTrue(credential.pubkey !in archiveRecord(r).getValue("members").jsonArray.map { it.jsonPrimitive.content })
                    val request = encodeEpochRequest(r.room.roomId, r.binding.authority, r.room.roomKey,
                        deviceKey, credential, at)
                    assertTrue(Events.verify(request)); requests += request
                    val answer = assertNotNull(r.source.answerEpoch(request, RekeyLane.INTERNET))
                    assertEquals(EpochGrant.Refused("unknown"), decodeEpochGrant(answer.event,
                        r.room.roomId, r.binding.authority, deviceKey, request.id, at))
                    spendRecordPublish(r, answer)
                }
                // Genuine smaller refusals leave the first request exhausted after three offers.
                repeat(target - 243) { index ->
                    spendRecordPublish(r, assertNotNull(r.source.answerEpoch(requests[index / 2], RekeyLane.INTERNET)))
                }
                while (spendRecordAttempts(archiveRecord(r)) < 64) {
                    val before = spendRecordAttempts(archiveRecord(r))
                    assertNull(r.source.answerEpoch(requests.first(), RekeyLane.INTERNET))
                    assertEquals(before + 1, spendRecordAttempts(archiveRecord(r)))
                }
                val rateBound = r.sourceStore.bytes!!.clone().also(buffers::add)
                val rateWrites = r.sourceStore.writes
                assertNull(r.source.answerEpoch(requests.first(), RekeyLane.INTERNET))
                assertTrue(rateBound.contentEquals(r.sourceStore.bytes))
                assertEquals(rateWrites, r.sourceStore.writes)
                var nearby = spendRecordRows(archiveRecord(r)).count { it.jsonObject["lane"] == JsonPrimitive("NEARBY") }
                assertEquals(14, nearby)
                for (notice in archives) repeat(7) {
                    if (nearby < 53) {
                        spendRecordPublish(r, assertNotNull(r.source.reserveRetirement(notice.id, RekeyLane.NEARBY)))
                        nearby++
                    }
                }
                assertEquals(53, nearby)
                // Each of the fourteen notices has seven Internet attempts left.
                var remainingInternet = 98
                for (notice in archives) repeat(7) {
                    if (remainingInternet > 0) {
                        spendRecordPublish(r, assertNotNull(r.source.reserveRetirement(notice.id, RekeyLane.INTERNET)))
                        remainingInternet--
                    }
                }
                assertEquals(0, remainingInternet)
                val constructed = archiveRecord(r)
                assertEquals(target, spendRecordRows(constructed).size)
                assertEquals(64, spendRecordAttempts(constructed))
                assertEquals(14, spendRecordRows(constructed).count { it.jsonObject.getValue("fresh").jsonPrimitive.boolean })
                assertEquals(14, constructed.getValue("answers").jsonArray.size)
                assertTrue(constructed.getValue("answers").jsonArray.all {
                    Events.verify(NostrEvent.fromJson(it.jsonObject.getValue("request"))) &&
                        Events.verify(NostrEvent.fromJson(it.jsonObject.getValue("answer")))
                })
                advanceTimeBy(age * 1000); runCurrent()
                activeSpendColdOpen(r, buffers, stores)
                assertEquals(NativeKeeperController.State.Ready(0, KeeperPhase.ACTIVE), r.controller!!.state.value)
                assertEquals(KeeperPhase.ACTIVE, r.source.verifyReceiver(r.vault, r.live))
                r.index.get(r.binding.room)!!.verifyNativeAuthority(r.source)
                assertEquals(14, r.source.snapshot().invitationGeneration)
                assertTrue(r.source.courierReady())
                assertTrue(r.source.snapshot().pending.isEmpty()); assertNull(r.source.snapshot().replacement)
                val before = archiveRecord(r)
                val bytes = stores.map { it.bytes!!.clone().also(buffers::add) }
                val writes = stores.map { it.writes }
                val offers = RekeyLane.entries.associateWith { r.events(it).size }
                val now = currentTime / 1000
                val retained = spendRecordRows(before).filter {
                    val row = it.jsonObject
                    now - row.getValue("at").jsonPrimitive.long <= if (row["lane"] == JsonPrimitive("NEARBY")) 3720 else 60
                }
                val fresh = retained.count { it.jsonObject.getValue("fresh").jsonPrimitive.boolean }
                val eligible = retained.size + 2 <= 256
                assertEquals(target, spendRecordRows(before).size)
                assertEquals(if (age <= 60) target else 53, retained.size)
                assertEquals(if (age <= 60) 14 else 0, fresh)
                assertTrue(fresh + 2 <= 16, "Signing must independently permit this spend measurement")
                for (lane in RekeyLane.entries) {
                    val debt = retained.filter { it.jsonObject["lane"] == JsonPrimitive(lane.name) }
                        .sumOf { it.jsonObject.getValue("bytes").jsonPrimitive.int }
                    assertTrue(debt <= if (lane == RekeyLane.NEARBY) NativeKeeperJournal.NEARBY_BUDGET_BYTES else NativeKeeperJournal.INTERNET_BUDGET_BYTES)
                }
                assertTrue(bytes.first().size < NativeKeeperJournal.MAX_FILE_BYTES)
                val currentInvitation = r.source.invitation()
                buffers += currentInvitation.bearer
                val currentInvitationId = deriveInvitationId(currentInvitation)
                val counts = ArchiveFactories()
                if (eligible) {
                    val proposal = r.source.preflightReplacement(r.index)
                    assertNotNull(proposal)
                    assertEquals(writes, stores.map { it.writes })
                    stores.zip(bytes).forEach { (store, exact) -> assertTrue(exact.contentEquals(store.bytes)) }
                    archivePrepareCounted(r, counts, buffers)
                    assertEquals(1, counts.bearer); assertEquals(1, counts.welcome); assertEquals(1, counts.retirement)
                    val after = archiveRecord(r)
                    val pending = after.getValue("replacement").jsonObject
                    val notice = NostrEvent.fromJson(pending.getValue("retirement"))
                    val welcome = NostrEvent.fromJson(pending.getValue("proposed").jsonObject.getValue("welcome"))
                    assertTrue(Events.verify(notice)); assertTrue(Events.verify(welcome))
                    assertEquals(currentInvitationId, notice.tagValue("d"))
                    assertTrue(archiveEvents(before).none { it.jsonObject.getValue("event") == notice.toJson() })
                    assertTrue(notice.toJson().toString().toByteArray().size <= NativeKeeperJournal.MAX_EVENT_BYTES)
                    assertTrue(welcome.toJson().toString().toByteArray().size <= NativeKeeperJournal.MAX_EVENT_BYTES)
                    assertEquals(retained, spendRecordRows(after).dropLast(2))
                    assertEquals(retained.size + 2, spendRecordRows(after).size)
                    for (key in listOf("answers", "retirements", "invitationHistory")) assertEquals(before.getValue(key), after.getValue(key))
                    assertEquals(listOf(1, 0, 0, 0), stores.zip(writes).map { (store, count) -> store.writes - count })
                } else {
                    val error = assertFailsWith<IllegalArgumentException> { r.source.preflightReplacement(r.index) }
                    assertEquals("Replacement exceeds source signing/spending budget", error.message)
                    assertEquals(0, counts.bearer); assertEquals(0, counts.welcome); assertEquals(0, counts.retirement)
                    assertEquals(writes, stores.map { it.writes })
                    stores.zip(bytes).forEach { (store, exact) -> assertTrue(exact.contentEquals(store.bytes)) }
                }
                assertTrue(RekeyLane.entries.all { r.events(it).size == offers.getValue(it) })
                val after = archiveRecord(r)
                measured = buildJsonObject {
                    put("route", "mixed"); put("phase", "ACTIVE"); put("generation", 14)
                    put("ageSeconds", age); put("encodedSpends", target); put("unexpiredSpends", retained.size)
                    put("freshAtGate", fresh); put("replacementCost", 2); put("spendLimit", 256)
                    put("eligible", eligible); put("resultSpends", spendRecordRows(after).size)
                    put("bearerFactoryEntries", counts.bearer); put("welcomeFactoryEntries", counts.welcome)
                    put("retirementFactoryEntries", counts.retirement); put("sourceWrites", r.sourceStore.writes - writes[0])
                    put("indexWrites", 0); put("receiverWrites", 0); put("courierWrites", 0); put("newOffers", 0)
                    put("sourceBytesBefore", bytes.first().size); put("sourceBytesAfter", r.sourceStore.bytes!!.size)
                    put("cachedAnswers", 14); put("refusedAnswers", 14); put("archives", 14); put("history", 14)
                    put("nearbyBytes", retained.filter { it.jsonObject["lane"] == JsonPrimitive("NEARBY") }.sumOf { it.jsonObject.getValue("bytes").jsonPrimitive.int })
                    put("internetBytes", retained.filter { it.jsonObject["lane"] == JsonPrimitive("INTERNET") }.sumOf { it.jsonObject.getValue("bytes").jsonPrimitive.int })
                    put("normalGuardedConstruction", true); put("sourceJsonEdited", false)
                    put("participantReceipt", false); put("processDeath", false); put("physicalTransport", false)
                    put("fullCapacityQualified", false); put("totalAuxiliaryEntropyMeasured", false)
                }
                val resultBytes = stores.map { it.bytes!!.clone().also(buffers::add) }
                archiveColdOpen(r, buffers, false)
                stores.zip(resultBytes).forEach { (store, exact) -> assertTrue(exact.contentEquals(store.bytes)) }
                assertEquals(eligible, r.source.snapshot().replacement != null)
                assertEquals(14, r.source.snapshot().invitationGeneration)
                measured = JsonObject(assertNotNull(measured) + ("coldReaderVerified" to JsonPrimitive(true)))
            } finally {
                r.stop(); r.creation.close(); r.room.roomKey.fill(0)
                stores.forEach { it.onWrite = {}; it.bytes?.fill(0) }
                buffers.forEach { it.fill(0) }
            }
            assertTrue(buffers.all { bytes -> bytes.all { it == 0.toByte() } })
            assertTrue(stores.all { it.bytes?.all { value -> value == 0.toByte() } != false })
            assertFalse(NativeKeeperJournal.hasActiveOwners())
            println("NATIVE_ACTIVE_SPEND_RECORDS " + JsonObject(assertNotNull(measured) + ("cleanupVerified" to JsonPrimitive(true))))
        }
    }

    @Test fun active_spend_minimum_source_event_kinds_and_current_operation_upper_bounds() = runTest {
        val sizes = linkedMapOf<String, Int>()
        for (kind in listOf("retirement", "rekey", "welcome", "invitation-answer", "epoch-refusal", "epoch-current")) {
            assertEquals(0, currentTime)
            val r = Rig(this, RoomRoute.MIXED, 0)
            val stores = listOf(r.sourceStore, r.indexStore, r.receiverStore, r.queueStore)
            val buffers = mutableListOf<ByteArray>()
            try {
                stores.forEach { store -> store.bytes?.let(buffers::add); store.onWrite = { store.bytes?.let(buffers::add) } }
                r.enableReplacement(); r.start(); repeat(4) { r.acknowledge(); runCurrent() }
                val event = when (kind) {
                    "retirement" -> r.source.prepareRetirement()
                    "rekey" -> r.source.prepareRekey(listOf(r.owner.credential)).single()
                    "welcome" -> NostrEvent.fromJson(archiveRecord(r).getValue("welcome"))
                    "invitation-answer" -> {
                        val device = Fixtures.key(31).also(buffers::add)
                        val request = encodeLivePersistentRequest(LivePersistentContext(r.invitation, r.room.roomId), device, 0)
                        assertNotNull(r.source.answer(request, RekeyLane.INTERNET)).event
                    }
                    else -> {
                        val device = Fixtures.key(80).also(buffers::add)
                        val pubkey = dev.forgesworn.kithmoot.crypto.Schnorr.publicKeyHex(device)
                        val credential = if (kind == "epoch-refusal") {
                            val participant = Fixtures.key(40).also(buffers::add)
                            createDeviceCredential(participant, pubkey, r.room.roomId, 3600, 0)
                        } else r.owner.enrol(pubkey, r.room.roomId, 3600, 0)
                        val request = encodeEpochRequest(r.room.roomId, r.binding.authority, r.room.roomKey, device, credential, 0)
                        val answer = assertNotNull(r.source.answerEpoch(request, RekeyLane.INTERNET)).event
                        val decoded = decodeEpochGrant(answer, r.room.roomId, r.binding.authority, device, request.id, 0)
                        if (kind == "epoch-refusal") assertEquals(EpochGrant.Refused("unknown"), decoded)
                        else { val current = assertIs<EpochGrant.Current>(decoded); assertEquals(0, current.epoch); assertNull(current.secret) }
                        answer
                    }
                }
                assertTrue(Events.verify(event))
                val bytes = event.toJson().toString().toByteArray(Charsets.UTF_8).size
                assertTrue(bytes <= NativeKeeperJournal.MAX_EVENT_BYTES)
                if (kind == "rekey") assertEquals(rekeyEventBytes(r.room.roomId, r.binding.authority, 1,
                    listOf(r.owner.devicePubkey), emptyList(), 0, commit = true, members = listOf(r.owner.participant)), bytes)
                sizes[kind] = bytes
            } finally {
                r.stop(); r.creation.close(); r.room.roomKey.fill(0)
                stores.forEach { it.onWrite = {}; it.bytes?.fill(0) }; buffers.forEach { it.fill(0) }
            }
            assertTrue(buffers.all { bytes -> bytes.all { it == 0.toByte() } })
            assertTrue(stores.all { it.bytes?.all { value -> value == 0.toByte() } != false })
            assertFalse(NativeKeeperJournal.hasActiveOwners())
        }
        assertEquals(417, sizes.getValue("retirement"))
        val minimumOther = sizes.filterKeys { it != "retirement" }.values.min()
        assertTrue(sizes.values.all { it >= 417 })
        val nearbyRecords = NativeKeeperJournal.NEARBY_BUDGET_BYTES / 417
        val internetRecords = NativeKeeperJournal.INTERNET_BUDGET_BYTES / 417
        assertEquals(117, nearbyRecords); assertEquals(157, internetRecords)
        assertTrue(64 + 16 + nearbyRecords < 256 && 64 + 16 + internetRecords < 256)
        println("NATIVE_ACTIVE_SPEND_MINIMUM_KINDS " + buildJsonObject {
            put("eventBytes", buildJsonObject { sizes.forEach { (kind, bytes) -> put(kind, bytes) } })
            put("minimumRetirementBytes", sizes.getValue("retirement")); put("minimumOtherBytes", minimumOther)
            put("minimumLaneEventBytes", 417); put("nearbyRecordsUpperBound", nearbyRecords)
            put("internetRecordsUpperBound", internetRecords)
            put("activeNearbyRecordsUpperBound", 64 + 14 + nearbyRecords); put("activeInternetOnlyRecordsUpperBound", 64 + 14 + internetRecords)
            put("retiredNearbyRecordsUpperBound", 64 + 15 + nearbyRecords); put("retiredInternetOnlyRecordsUpperBound", 64 + 15 + internetRecords)
            put("anyPhaseNearbyEncodedRecordsUpperBound", 64 + 16 + nearbyRecords)
            put("anyPhaseInternetEncodedRecordsUpperBound", 64 + 16 + internetRecords)
            put("currentCanonicalOperationScope", true); put("legacyHistoricalProvenanceQualified", false)
            put("activeMixedAboveLimitReachabilityProved", false)
            put("fullCapacityQualified", false); put("cleanupVerified", true); put("physicalTransport", false)
        })
    }

    /** A relay that keeps what it accepts, so a stranger with an old link can ask it. */
    private class KeepingRelay(val r: Rig) {
        val held = LinkedHashMap<String, NostrEvent>()
        var refuses: (NostrEvent) -> Boolean = { false }
        fun answer() = answer(r.sockets.opened.last())
        fun answer(socket: FakeSocket) {
            socket.publishedFrames().map { NostrEvent.fromJson(Json.parseToJsonElement(it).jsonArray[1]) }.forEach { event ->
                val taken = !refuses(event); if (taken) held[event.id] = event
                socket.deliverOk(event.id, taken)
            }
        }
        fun notices() = held.values.count { it.kind == KIND_INVITATION_RETIREMENT }
        fun offeredNotices() = r.events(RekeyLane.INTERNET).count { it.kind == KIND_INVITATION_RETIREMENT }
        suspend fun letsIn(link: RoomInvitation): Boolean = try {
            requestPersistentAdmission(link) { asked -> held.values.filter { event -> asked.any { FakeRelay.matches(it, event) } } }
                .secret.contentEquals(r.secret)
        } catch (_: Exception) { false }
    }
    private fun TestScope.settle(relay: KeepingRelay) { repeat(4) { runCurrent(); relay.answer() }; runCurrent() }
    private suspend fun TestScope.whileAnswering(relay: KeepingRelay, action: suspend () -> Unit) {
        val work = async { action() }
        settle(relay); assertTrue(work.isCompleted, "The command must finish"); work.await()
    }
    private fun TestScope.pass(relay: KeepingRelay, seconds: Int) = repeat(seconds / 5) { advanceTimeBy(5_000); settle(relay) }
    private suspend fun TestScope.openMixed(): Pair<Rig, KeepingRelay> {
        val r = Rig(this, RoomRoute.MIXED, currentTime / 1000); val relay = KeepingRelay(r)
        r.enableReplacement(); r.start(); settle(relay)
        assertEquals(NativeKeeperController.State.Ready(0, KeeperPhase.ACTIVE), r.controller!!.state.value)
        assertTrue(relay.letsIn(r.invitation), "The relay must hold the invitation first")
        return r to relay
    }
    private suspend fun TestScope.reopenMixed(r: Rig, relay: KeepingRelay) {
        r.controller!!.stop(); r.controller = null; r.live.leave()
        r.source = NativeKeeperJournal.open(r.sourceStore, r.binding) { currentTime / 1000 }
        r.ledger = RoomRekeyLedger(r.queueStore, r.queueBinding, { currentTime }, false)
        r.live = r.newSession(); r.start(); settle(relay)
    }
    private suspend fun TestScope.assertTold(r: Rig, relay: KeepingRelay, link: RoomInvitation) {
        assertEquals(1, relay.notices(), "The relay must hold the notice")
        assertFalse(relay.letsIn(link), "The relay must not let anybody in with the old link")
        assertTrue(r.controller!!.hosting.value.oldLinksStopped); assertEquals(0, r.controller!!.hosting.value.noticesOwedToRelays)
        val offers = relay.offeredNotices(); pass(relay, 600)
        assertEquals(offers, relay.offeredNotices(), "A notice a relay has taken is never sent again by itself")
    }

    private suspend fun TestScope.noticeReachesEveryLane(somebodyNearby: Boolean, command: suspend (NativeKeeperController) -> Unit) {
        val (r, relay) = openMixed()
        try {
            r.link.up = somebodyNearby
            whileAnswering(relay) { command(r.controller!!) }
            assertEquals(if (somebodyNearby) 1 else 0, r.events(RekeyLane.NEARBY).count { it.kind == KIND_INVITATION_RETIREMENT })
            assertTold(r, relay, r.invitation)
        } finally { r.stop() }
    }
    @Test fun lanes_retired_with_nobody_nearby() = runTest { noticeReachesEveryLane(false) { it.retireObservedInvitation(it.hosting.value) } }
    @Test fun lanes_retired_with_somebody_nearby() = runTest { noticeReachesEveryLane(true) { it.retireObservedInvitation(it.hosting.value) } }
    @Test fun lanes_replaced_with_nobody_nearby() = runTest { noticeReachesEveryLane(false) { it.replaceObservedInvitation(it.hosting.value) } }
    @Test fun lanes_replaced_with_somebody_nearby() = runTest { noticeReachesEveryLane(true) { it.replaceObservedInvitation(it.hosting.value) } }
    @Test fun lanes_ended_with_nobody_nearby() = runTest { noticeReachesEveryLane(false) { it.rekeyObservedMembers(it.hosting.value, closed = true) } }
    @Test fun lanes_ended_with_somebody_nearby() = runTest { noticeReachesEveryLane(true) { it.rekeyObservedMembers(it.hosting.value, closed = true) } }

    /** The counters of a notice only the nearby link has taken. */
    private fun nearbyOnlyRetirement(r: Rig) {
        val notice = r.source.prepareRetirement()
        r.source.offered(assertNotNull(r.source.reservePending(notice.id, RekeyLane.NEARBY)))
        assertTrue(r.source.completePending(r.vault, r.live))
    }
    @Test fun lanes_reopening_after_a_nearby_only_retirement_tells_the_relays_once() = runTest {
        val (r, relay) = openMixed()
        try {
            nearbyOnlyRetirement(r); assertTrue(relay.letsIn(r.invitation))
            reopenMixed(r, relay)
            assertEquals(NativeKeeperController.State.Ready(0, KeeperPhase.RETIRED), r.controller!!.state.value)
            assertTold(r, relay, r.invitation)
        } finally { r.stop() }
    }
    @Test fun lanes_replacing_after_a_nearby_only_retirement_tells_the_relays_once() = runTest {
        val (r, relay) = openMixed()
        try {
            nearbyOnlyRetirement(r)
            whileAnswering(relay) { r.controller!!.retry() }
            whileAnswering(relay) { r.controller!!.replaceObservedInvitation(r.controller!!.hosting.value) }
            pass(relay, 10)
            assertEquals(1, r.source.snapshot().invitationGeneration)
            assertTold(r, relay, r.invitation)
        } finally { r.stop() }
    }
    private suspend fun TestScope.reopenDuringNearbyOnlyReplacement(indexed: Boolean) {
        val (r, relay) = openMixed()
        try {
            val plan = r.source.prepareReplacement(r.source.preflightReplacement(r.index), r.index)
            r.source.offered(assertNotNull(r.source.reserveReplacement(plan.retirement, RekeyLane.NEARBY)))
            assertTrue(r.source.archiveReplacementNotice())
            if (indexed) {
                r.source.offered(assertNotNull(r.source.reserveReplacement(plan.welcome, RekeyLane.INTERNET)))
                r.source.reconcileReplacementIndex(r.index, r.vault, r.ledger)
            }
            assertEquals(if (indexed) NativeKeeperJournal.ReplacementStage.INDEX_VERIFIED else NativeKeeperJournal.ReplacementStage.NOTICE_ARCHIVED,
                r.source.snapshot().replacement!!.stage)
            reopenMixed(r, relay); pass(relay, 10)
            assertEquals(NativeKeeperController.State.Ready(0, KeeperPhase.ACTIVE), r.controller!!.state.value)
            assertEquals(1, r.source.snapshot().invitationGeneration)
            assertTold(r, relay, r.invitation)
        } finally { r.stop() }
    }
    @Test fun lanes_reopening_during_a_nearby_only_replacement_tells_the_relays_once() = runTest { reopenDuringNearbyOnlyReplacement(false) }
    @Test fun lanes_reopening_after_a_nearby_only_replacement_was_indexed_tells_the_relays_once() = runTest { reopenDuringNearbyOnlyReplacement(true) }

    private fun TestScope.restoreInternet(r: Rig, outageMs: Long) {
        advanceTimeBy(outageMs); runCurrent()
        // After three 30 s handshake timeouts the fourth retry can start as
        // late as 124 s with jitter. Only a live dial can receive onOpen.
        if (r.sockets.opened.last().closedByPool) {
            advanceTimeBy(5_000); runCurrent()
        }
        assertTrue(r.sockets.opened.size > 1, "The pool must redial the dropped relay")
        val socket = r.sockets.opened.last()
        assertFalse(socket.closedByPool, "The next relay socket must still be connecting")
        socket.open(); runCurrent()
    }

    @Test fun lanes_without_internet_the_room_keeps_working_and_the_relays_are_told_on_return() = runTest {
        val (r, relay) = openMixed()
        try {
            r.sockets.opened.last().drop(); runCurrent()
            val controller = r.controller!!
            controller.retireObservedInvitation(controller.hosting.value)
            assertEquals(NativeKeeperController.State.Ready(0, KeeperPhase.RETIRED), controller.state.value)
            assertEquals(1, controller.hosting.value.noticesOwedToRelays); assertFalse(controller.hosting.value.oldLinksStopped)
            val request = encodeEpochRequest(r.room.roomId, r.binding.authority, r.room.roomKey,
                r.member.deviceSecretKey, r.member.credential, currentTime / 1000)
            r.inject(request, RekeyLane.NEARBY); runCurrent()
            assertEquals(1, r.events(RekeyLane.NEARBY).count { it.kind == KIND_EPOCH_GRANT })
            controller.rekeyObservedMembers(controller.hosting.value); runCurrent()
            assertEquals(NativeKeeperController.State.Ready(1, KeeperPhase.RETIRED), controller.state.value)
            assertEquals(0, relay.notices()); assertTrue(relay.letsIn(r.invitation))
            restoreInternet(r, 120_000); pass(relay, 10)
            assertTold(r, relay, r.invitation)
        } finally { r.stop() }
    }
    @Test fun lanes_resending_reaches_the_relays_and_people_nearby_together() = runTest {
        val (r, relay) = openMixed()
        try {
            r.sockets.opened.last().drop(); runCurrent()
            val controller = r.controller!!
            controller.retireObservedInvitation(controller.hosting.value)
            restoreInternet(r, 121_000)
            assertEquals(0, relay.offeredNotices(), "Nothing is sent by itself before the next pass")
            whileAnswering(relay) { controller.retryObservedRetirement(controller.hosting.value, controller.hosting.value.retirementOriginals.single()) }
            assertEquals(2, r.events(RekeyLane.NEARBY).count { it.kind == KIND_INVITATION_RETIREMENT })
            assertTold(r, relay, r.invitation)
        } finally { r.stop() }
    }
    /** The app does not reopen an ended room, so this covers it while it is still on screen. */
    @Test fun lanes_an_ended_room_tells_the_relays_on_return() = runTest {
        val (r, relay) = openMixed()
        try {
            r.sockets.opened.last().drop(); runCurrent()
            r.controller!!.rekeyObservedMembers(r.controller!!.hosting.value, closed = true); runCurrent()
            assertEquals(NativeKeeperController.State.Closed(1), r.controller!!.state.value)
            assertEquals(1, r.controller!!.hosting.value.noticesOwedToRelays)
            restoreInternet(r, 120_000); pass(relay, 10)
            assertTold(r, relay, r.invitation)
        } finally { r.stop() }
    }
    @Test fun lanes_a_refusing_relay_never_holds_up_the_room_and_is_asked_less_and_less_often() = runTest {
        val (r, relay) = openMixed()
        try {
            relay.refuses = { it.kind == KIND_INVITATION_RETIREMENT }
            whileAnswering(relay) { r.controller!!.retireObservedInvitation(r.controller!!.hosting.value) }
            repeat(12) {
                pass(relay, 300)
                assertEquals(NativeKeeperController.State.Ready(0, KeeperPhase.RETIRED), r.controller!!.state.value)
                assertEquals(1, r.controller!!.hosting.value.noticesOwedToRelays)
            }
            assertTrue(relay.offeredNotices() in 9..24, "One hour of refusals: ${relay.offeredNotices()} offers")
            assertTrue(relay.letsIn(r.invitation))
            relay.refuses = { false }; pass(relay, 330)
            assertTold(r, relay, r.invitation)
        } finally { r.stop() }
    }

    /** What this phone does for a room it no longer has open, with the relay's side of it. */
    private class Sweeping(val test: TestScope, val r: Rig, val relay: KeepingRelay) {
        val store = Store()
        private val now = { test.currentTime / 1000 }
        val box = OwedNotices(store, now, OwedNotices.Schedule())
        var saved = true; var online = true; var reachable = true; var looks = 0; var copies = 0
        val sockets = mutableListOf<FakeSocketFactory>()
        val sweep = OwedNoticeSweep(box, { if (saved) listOf(r.room.roomId) else emptyList() }, { copy() }, { relays, events ->
            looks += 1
            if (!online) null else {
                val opened = FakeSocketFactory().also { sockets += it }
                val pool = RelayPool(relays, opened, test.backgroundScope, now = { test.currentTime }, gate = RelayGate())
                try { OwedNoticeSweep.offer(pool, relays, events) } finally { pool.stop() }
            }
        }, now)
        fun copy() = OwedNoticeSweep.keepOwed(box, r.binding.relays.also { copies += 1 },
            NativeKeeperJournal.open(r.sourceStore, r.binding, now).use { it.owedToRelays() }) {
            RoomRekeyLedger(r.queueStore, r.queueBinding, { test.currentTime }).use { it.notTakenByRelays() }
        }
        /** One look by the app, with the relay answering whatever it is sent. */
        suspend fun look(open: Boolean = false) {
            val work = test.async { sweep.run { open } }
            repeat(400) {
                test.runCurrent()
                if (reachable) sockets.lastOrNull()?.opened?.forEach { if (!work.isCompleted) { it.open(); test.runCurrent(); relay.answer(it) } }
                if (work.isCompleted) return work.await()
                test.advanceTimeBy(50)
            }
            fail("The sweep must finish")
        }
        suspend fun pass(seconds: Int) = repeat(seconds / 5) { test.advanceTimeBy(5_000); look() }
        fun offers() = sockets.flatMap { it.opened }.flatMap { it.publishedFrames() }.size
        /** Nothing kept here may open the room or speak for its keeper. */
        fun holdsNoSecret() {
            val kept = store.bytes!!.decodeToString()
            for (secret in listOf(r.secret, r.invitation.bearer)) {
                assertFalse(secret.toHex() in kept); assertFalse(java.util.Base64.getEncoder().encodeToString(secret).trimEnd('=') in kept)
            }
            assertEquals(setOf("id", "since", "event", "relays", "taken", "tries", "after"),
                Json.parseToJsonElement(kept).jsonArray.flatMap { it.jsonObject.keys }.toSet() + setOf("event", "relays", "taken", "tries", "after"))
        }
    }
    private suspend fun leaveForGood(r: Rig) { r.controller!!.stop(); r.live.leave(); r.internet!!.stop() }
    private suspend fun TestScope.endedAndLeft(internet: Boolean, nearby: Boolean, destruct: Boolean = false,
        before: suspend (Rig, KeepingRelay) -> Unit = { _, _ -> }): Triple<Rig, KeepingRelay, Sweeping> {
        val (r, relay) = openMixed()
        before(r, relay)
        if (!internet) { r.sockets.opened.last().drop(); runCurrent() }
        r.link.up = nearby
        if (destruct) r.controller!!.rekeyMembers(closed = true, destruct = true)
        else r.controller!!.rekeyObservedMembers(r.controller!!.hosting.value, closed = true)
        runCurrent()
        leaveForGood(r)
        assertTrue(relay.letsIn(r.invitation), "Leaving must leave the old link working, or this proves nothing")
        return Triple(r, relay, Sweeping(this, r, relay))
    }
    private suspend fun assertToldAfterLeaving(r: Rig, relay: KeepingRelay, sweeping: Sweeping) {
        assertEquals(1, relay.notices(), "The relay must hold the notice")
        assertEquals(1, relay.held.values.count { it.kind == KIND_ROOM_REKEY }, "Members must be able to learn that the room ended")
        assertFalse(relay.letsIn(r.invitation), "The old link must not let anybody in")
        val offers = sweeping.offers()
        sweeping.sweep.roomClosed(); sweeping.pass(600)
        assertEquals(offers, sweeping.offers(), "A notice a relay has taken is never sent again")
    }

    @Test fun owed_a_room_ended_with_nobody_in_reach_is_told_to_the_relays_after_it_is_left() = runTest {
        val (r, relay, sweeping) = endedAndLeft(internet = false, nearby = false)
        try {
            val journal = r.sourceStore.bytes!!.clone()
            sweeping.look()
            assertContentEquals(journal, r.sourceStore.bytes, "The sweep must not write to the keeper's journal")
            assertToldAfterLeaving(r, relay, sweeping)
            assertContentEquals(journal, r.sourceStore.bytes)
        } finally { r.stop() }
    }
    @Test fun owed_a_room_ended_with_only_somebody_nearby_is_told_to_the_relays_after_it_is_left() = runTest {
        val (r, relay, sweeping) = endedAndLeft(internet = false, nearby = true)
        try { sweeping.look(); assertToldAfterLeaving(r, relay, sweeping) } finally { r.stop() }
    }
    @Test fun owed_a_room_removed_from_the_phone_before_a_relay_was_reached_still_tells_them() = runTest {
        val (r, relay, sweeping) = endedAndLeft(internet = false, nearby = false)
        try {
            sweeping.copy(); sweeping.saved = false; r.sourceStore.bytes = null; r.queueStore.bytes = null
            sweeping.holdsNoSecret()
            sweeping.look(); assertToldAfterLeaving(r, relay, sweeping); sweeping.holdsNoSecret()
        } finally { r.stop() }
    }
    @Test fun owed_a_link_is_still_retired_when_the_key_changes_cannot_be_read() = runTest {
        for (removed in listOf(false, true)) {
            val (r, relay, sweeping) = endedAndLeft(internet = false, nearby = false)
            try {
                r.queueStore.bytes = if (removed) null else byteArrayOf(1, 2, 3)
                if (removed) { assertFails { sweeping.copy() }; sweeping.saved = false; r.sourceStore.bytes = null }
                sweeping.look()
                assertEquals(1, relay.notices()); assertFalse(relay.letsIn(r.invitation))
            } finally { r.stop() }
        }
    }
    @Test fun owed_a_room_kept_in_the_first_format_still_read_is_told_to_the_relays() = runTest {
        val (r, relay, sweeping) = endedAndLeft(internet = false, nearby = false)
        try {
            val root = Json.parseToJsonElement(r.sourceStore.bytes!!.decodeToString()).jsonObject
            assertEquals("5", root.getValue("v").toString())
            val old = JsonObject(root - "retirements" - "legacyRetirementSlots" + ("v" to JsonPrimitive(4))).toString().toByteArray()
            r.sourceStore.bytes = old.clone()
            sweeping.look(); assertToldAfterLeaving(r, relay, sweeping)
            assertContentEquals(old, r.sourceStore.bytes, "The sweep must not rewrite an old journal")
        } finally { r.stop() }
    }
    @Test fun owed_a_room_still_closing_when_it_says_so_is_looked_at_again() = runTest {
        val (r, relay, sweeping) = endedAndLeft(internet = false, nearby = false)
        try {
            sweeping.sweep.roomClosed(); sweeping.look(open = true); assertEquals(0, sweeping.copies)
            sweeping.pass(310); assertToldAfterLeaving(r, relay, sweeping)
        } finally { r.stop() }
    }
    @Test fun owed_a_self_destructed_room_still_tells_the_relays() = runTest {
        val (r, relay, sweeping) = endedAndLeft(internet = false, nearby = true, destruct = true)
        try {
            sweeping.copy(); sweeping.saved = false; r.sourceStore.bytes = null
            sweeping.look(); assertToldAfterLeaving(r, relay, sweeping)
            assertEquals("{\"v\":1,\"ended\":true,\"destruct\":true}", relay.held.values.single { it.kind == KIND_INVITATION_RETIREMENT }.content)
        } finally { r.stop() }
    }
    @Test fun owed_a_link_replaced_nearby_and_then_an_ending_offline_are_both_told() = runTest {
        var newer: RoomInvitation? = null
        val (r, relay, sweeping) = endedAndLeft(internet = false, nearby = false) { r, relay ->
            val plan = r.source.prepareReplacement(r.source.preflightReplacement(r.index), r.index)
            r.source.offered(assertNotNull(r.source.reserveReplacement(plan.retirement, RekeyLane.NEARBY)))
            assertTrue(r.source.archiveReplacementNotice())
            r.source.offered(assertNotNull(r.source.reserveReplacement(plan.welcome, RekeyLane.INTERNET)))
            r.source.reconcileReplacementIndex(r.index, r.vault, r.ledger)
            relay.refuses = { it.kind == KIND_INVITATION_RETIREMENT }
            pass(relay, 10); newer = r.source.invitation()
            assertEquals(1, r.controller!!.hosting.value.noticesOwedToRelays)
        }
        try {
            relay.refuses = { false }
            sweeping.look()
            assertEquals(2, relay.notices()); assertFalse(relay.letsIn(r.invitation)); assertFalse(relay.letsIn(newer!!))
        } finally { r.stop() }
    }
    @Test fun owed_a_link_retired_offline_is_told_without_opening_the_room_again() = runTest {
        val (r, relay) = openMixed(); val sweeping = Sweeping(this, r, relay)
        try {
            r.sockets.opened.last().drop(); r.link.up = false; runCurrent()
            r.controller!!.retireObservedInvitation(r.controller!!.hosting.value); runCurrent()
            leaveForGood(r); assertTrue(relay.letsIn(r.invitation))
            sweeping.look()
            assertFalse(relay.letsIn(r.invitation)); assertEquals(1, relay.notices())
        } finally { r.stop() }
    }
    @Test fun owed_nothing_is_sent_for_a_room_that_is_open_or_a_replacement_still_being_made() = runTest {
        val (r, relay) = openMixed(); val sweeping = Sweeping(this, r, relay)
        try {
            sweeping.look(open = true); assertEquals(0, sweeping.copies, "An open room sends its own")
            r.controller!!.stop()
            r.source = NativeKeeperJournal.open(r.sourceStore, r.binding) { currentTime / 1000 }
            r.source.bind { true }; r.source.prepareReplacement(r.source.preflightReplacement(r.index), r.index)
            sweeping.sweep.roomClosed(); r.source.close(); sweeping.look()
            assertEquals(1, sweeping.copies); assertNull(sweeping.store.bytes)
            // Taken nearby and set aside for the relays, but the new link has yet to work.
            r.source = NativeKeeperJournal.open(r.sourceStore, r.binding) { currentTime / 1000 }; r.source.bind { true }
            r.source.offered(assertNotNull(r.source.reserveReplacement(r.source.snapshot().replacement!!.retirement, RekeyLane.NEARBY)))
            assertTrue(r.source.archiveReplacementNotice()); r.source.close()
            sweeping.sweep.roomClosed(); sweeping.look()
            assertEquals(2, sweeping.copies); assertNull(sweeping.store.bytes); assertTrue(relay.letsIn(r.invitation))
        } finally { r.stop() }
    }
    @Test fun owed_offline_and_refusing_relays_are_asked_again_until_one_takes_it() = runTest {
        val (r, relay, sweeping) = endedAndLeft(internet = false, nearby = false)
        try {
            sweeping.online = false; sweeping.look(); sweeping.pass(1_200)
            assertTrue(sweeping.looks >= 15, "Being offline must not lengthen the pause: ${sweeping.looks} looks")
            assertTrue(sweeping.sockets.isEmpty(), "Nothing is connected to while the phone has no network")
            sweeping.online = true; sweeping.reachable = false; sweeping.pass(1_800)
            val silent = sweeping.sockets.size; assertTrue(silent in 4..7, "$silent tries in half an hour of silence")
            sweeping.reachable = true; relay.refuses = { it.kind == KIND_INVITATION_RETIREMENT }
            sweeping.pass(3_600)
            val refused = sweeping.sockets.size - silent; assertTrue(refused in 1..3, "$refused more tries in an hour of refusals")
            assertTrue(relay.letsIn(r.invitation))
            relay.refuses = { false }; sweeping.pass(7_200)
            assertToldAfterLeaving(r, relay, sweeping)
        } finally { r.stop() }
    }
}
