package dev.forgesworn.kithmoot.epoch

import dev.forgesworn.kithmoot.protocol.*
import dev.forgesworn.kithmoot.relay.*
import dev.forgesworn.kithmoot.session.*
import dev.forgesworn.kithmoot.storage.*
import dev.forgesworn.kithmoot.support.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import org.junit.Test
import kotlin.test.*

/** A phone joining the room another phone keeps, over a link as slow and as late as real Bluetooth. */
@OptIn(ExperimentalCoroutinesApi::class)
class NearbyJoinSlowLinkTest {
    private class Store : RoomStorage {
        var bytes: ByteArray? = null
        override fun read() = bytes?.clone()
        override fun write(value: ByteArray) { bytes = value.clone() }
        override fun reset() { bytes = null }
    }

    /** The phone that keeps the room: its real source, courier, controller and session. */
    private class Keeper(val test: TestScope, link: RoomMeshLink) {
        private val creation = NativeKeeperCreation.fresh(test.currentTime / 1000)
        private val base = creation.roomSecret()
        val invitation = creation.invitation()
        val room = deriveRoom(base)
        val who = Fixtures.primary(room, 5, 6)
        val scope = RoomNearbyDiscovery.scope(room.roomId)
        private val binding = NativeKeeperBinding(room.roomId, creation.authority, who.participant, who.devicePubkey,
            RoomRoute.NEARBY, emptyList())
        val authority = binding.authority
        val descriptor = encodeLivePersistentDescriptor(LivePersistentContext(invitation, room.roomId))
        private val vault = EpochVault(Store()).also { it.initialise(room.roomId, authority, base, 0) }
        private val mesh = RoomMeshTransport(scope, link) { test.currentTime / 1000 }
        val live = test.session(room, who, FakeRelay(), timing = SessionTiming(), authority = authority, transport = mesh,
            epochGate = { event, notice ->
                if (notice.closed) vault.terminal(room.roomId, notice.epoch - 1, notice, event.id, test.currentTime / 1000)
                else assertNotNull(vault.follow(room.roomId, notice, event.id, test.currentTime / 1000))
                EpochGateResult.COMMITTED
            })
        private val queue = RoomRekeyBinding(room.roomId, authority, who.devicePubkey, binding.meshScope, emptyList(), RoomRoute.NEARBY)
        private val kept = Store()
        /** What the keeper's journal says it has sent nearby, of the allowance it has for an hour. */
        fun spent() = Json.parseToJsonElement(kept.bytes!!.decodeToString()).jsonObject.getValue("spends").jsonArray
            .sumOf { it.jsonObject.getValue("bytes").jsonPrimitive.int }
        private val source = NativeKeeperJournal.create(kept, binding, creation, who.credential) { test.currentTime / 1000 }
        private val ledger = RoomRekeyLedger(Store(), queue, { test.currentTime }, true)
        lateinit var controller: NativeKeeperController

        suspend fun start() {
            live.join(); test.runCurrent()
            controller = NativeKeeperController.start(source, vault, live, ledger, NativeKeeperEndpoints(queue, mesh, null),
                test.backgroundScope, { true }, StandardTestDispatcher(test.testScheduler))
            test.runCurrent()
        }
        suspend fun stop() { controller.stop(); live.leave(); mesh.close(); base.fill(0); invitation.bearer.fill(0) }
    }

    private fun TestScope.joinFrom(keeper: Keeper, pair: SlowMeshPair, who: PrimaryIdentity): Deferred<Result<RoomSession>> {
        val mesh = RoomMeshTransport(keeper.scope, pair.joiner) { currentTime / 1000 }
        return async { runCatching {
            joinLivePersistentRoom(keeper.invitation, keeper.descriptor, who.devicePubkey, mesh,
                { currentTime / 1000 }, { currentTime }) { proof ->
                session(keeper.room, who, FakeRelay(), timing = SessionTiming(), authority = keeper.authority, transport = mesh,
                    expectedEpoch = proof.epochHint.toInt(), requireFreshEpoch = true,
                    epochGate = { _, _ -> EpochGateResult.COMMITTED })
            }
        } }
    }

    private fun kind(event: NostrEvent?) = when (event?.kind) {
        null -> "query"; KIND_INVITATION_REQUEST -> "invitation request"; KIND_INVITATION_GRANT -> "invitation answer"
        KIND_EPOCH_REQUEST -> "epoch request"; KIND_EPOCH_GRANT -> "epoch answer"; KIND_ROSTER -> "presence"; else -> "kind ${event.kind}"
    }

    @Test fun `a phone keeping a quiet room announces itself once a heartbeat`() = runTest {
        val pair = SlowMeshPair(this, connectMs = 0, bytesPerSecond = 100_000)
        val keeper = Keeper(this, pair.keeper)
        try {
            pair.connect(); runCurrent(); keeper.start(); advanceTimeBy(1_000)
            val before = pair.frames.size
            advanceTimeBy(100_000)
            val sent = pair.frames.drop(before).map { kind(it.event) }
            assertEquals(List(5) { "presence" }, sent)
        } finally { keeper.stop() }
    }

    /** One join from the first request to the first chat, over a link that takes [connectMs] to come up. */
    private suspend fun TestScope.letIn(connectMs: Long, tapAfterMs: Long, bytesPerSecond: Int = 1_000,
        atTap: suspend (SlowMeshPair) -> Unit = {}): Long {
        val pair = SlowMeshPair(this, connectMs, bytesPerSecond)
        val keeper = Keeper(this, pair.keeper); val guest = Fixtures.primary(keeper.room, 1, 2)
        try {
            keeper.start(); advanceTimeBy(5_000)
            val joining = joinFrom(keeper, pair, guest); runCurrent(); pair.connect()
            // Every wait has an end, so a join that can't work fails here and not by hanging.
            val card = withTimeoutOrNull(120_000) { keeper.controller.unknownParticipants.first { guest.participant in it } }
            assertNotNull(card, "The keeper never saw the request: ${joining.takeIf { it.isCompleted }?.await()}")
            advanceTimeBy(tapAfterMs); runCurrent()
            assertFalse(joining.isCompleted, "Gave up before anybody decided: ${joining.takeIf { it.isCompleted }?.await()}")
            assertEquals(listOf(guest.participant), keeper.controller.unknownParticipants.value)
            atTap(pair)
            val tapped = currentTime
            keeper.controller.approve(guest.participant); runCurrent()
            val client = assertNotNull(withTimeoutOrNull(120_000) { joining.await() }, "The join never ended").getOrThrow()
            val took = currentTime - tapped
            client.sendChat("from the joiner"); keeper.live.sendChat("from the keeper")
            // Both phones introduce themselves first: 6 KB each way at this speed.
            advanceTimeBy(40_000); runCurrent()
            assertEquals(1, keeper.live.chat.value.count { it.body == "from the joiner" })
            assertEquals(1, client.chat.value.count { it.body == "from the keeper" })
            println("SLOW_LINK connect=${connectMs}ms tap=+${tapAfterMs}ms in after ${took}ms, keeper spent ${keeper.spent()} of 49152 bytes")
            client.leave()
            return took
        } finally {
            keeper.stop()
        }
    }

    @Test fun `a person let in half a minute after asking gets in and can chat`() = runTest { letIn(3_000, 30_000) }

    @Test fun `phones that take twelve seconds to find each other still get there`() = runTest { letIn(12_000, 30_000) }

    @Test fun `a person let in after their first question lapsed gets in`() = runTest { letIn(12_000, 100_000) }

    @Test fun `a link lost as the person is let in only delays them`() = runTest {
        letIn(12_000, 30_000) { it.drop(); it.connect() }
    }

    private suspend fun TestScope.unanswered(during: suspend (Keeper, SlowMeshPair) -> Unit): Pair<Throwable, Long> {
        val pair = SlowMeshPair(this, connectMs = 3_000, bytesPerSecond = 1_000)
        val keeper = Keeper(this, pair.keeper); val guest = Fixtures.primary(keeper.room, 1, 2)
        try {
            keeper.start(); val joining = joinFrom(keeper, pair, guest); runCurrent()
            val started = currentTime
            during(keeper, pair)
            val ended = assertNotNull(withTimeoutOrNull(600_000) { joining.await() }, "The join never ended")
            assertFalse(pair.frames.any { it.from == "joiner" && it.event?.kind == KIND_ROSTER }, "Presence left before anybody was let in")
            println("SLOW_LINK unanswered after ${currentTime - started}ms, keeper spent ${keeper.spent()} of 49152 bytes")
            return assertNotNull(ended.exceptionOrNull()) to currentTime - started
        } finally { keeper.stop() }
    }

    @Test fun `with nobody to let them in the wait ends and says so`() = runTest {
        val (error, _) = unanswered { _, pair -> pair.connect() }
        assertEquals(LiveEntryUnansweredException.Reason.NOT_LET_IN, assertIs<LiveEntryUnansweredException>(error).reason)
    }

    @Test fun `with no phone in reach nothing is signed or sent`() = runTest {
        var frames = emptyList<SlowMeshPair.Frame>()
        val (error, took) = unanswered { _, pair -> frames = pair.frames }
        assertEquals(LiveEntryUnansweredException.Reason.NOT_REACHED, assertIs<LiveEntryUnansweredException>(error).reason)
        assertTrue(took in 90_000..91_000, "took $took")
        assertTrue(frames.none { it.from == "joiner" && it.event != null })
    }

    @Test fun `a link retired while a person waits to be let in ends the wait`() = runTest {
        val (error, _) = unanswered { keeper, pair ->
            pair.connect()
            assertNotNull(withTimeoutOrNull(120_000) { keeper.controller.unknownParticipants.first { it.isNotEmpty() } })
            advanceTimeBy(40_000); keeper.controller.retire()
        }
        assertEquals("This invitation was retired", error.message)
    }

    /** Lets one person in, then does [change] while both are connected. The keeper's radio starts again as it does. */
    private suspend fun TestScope.changed(change: suspend (NativeKeeperController, String) -> Unit, done: (RoomSession, Keeper) -> Boolean) {
        val pair = SlowMeshPair(this, connectMs = 3_000, bytesPerSecond = 1_000)
        val keeper = Keeper(this, pair.keeper); val guest = Fixtures.primary(keeper.room, 1, 2)
        try {
            keeper.start(); val joining = joinFrom(keeper, pair, guest); runCurrent(); pair.connect()
            assertNotNull(withTimeoutOrNull(120_000) { keeper.controller.unknownParticipants.first { guest.participant in it } })
            keeper.controller.approve(guest.participant); runCurrent()
            val client = assertNotNull(withTimeoutOrNull(120_000) { joining.await() }, "The join never ended").getOrThrow()
            advanceTimeBy(40_000); runCurrent()
            val began = currentTime; val before = pair.frames.size
            change(keeper.controller, guest.participant); runCurrent()
            var closedHere = -1L
            while (!done(client, keeper) && currentTime - began < 120_000) {
                advanceTimeBy(500); runCurrent()
                if (closedHere < 0 && keeper.controller.state.value is NativeKeeperController.State.Closed) closedHere = currentTime - began
            }
            println("SLOW_LINK told=${done(client, keeper)} after ${currentTime - began}ms, this phone said closed at $closedHere, state=${client.epochState.value}, hosting=${keeper.controller.state.value}, " +
                pair.frames.drop(before).filter { it.from == "keeper" }.joinToString { "${kind(it.event)}@${it.at - began}${if (it.lost) " lost" else ""}" })
            assertTrue(done(client, keeper), "The other phone was never told")
            client.leave()
        } finally { keeper.stop() }
    }

    @Test fun `the other phone is told when the room is ended`() = runTest {
        changed({ keeper, _ -> keeper.rekeyMembers(closed = true) }) { client, keeper ->
            client.epochState.value is RoomEpochState.Closed && keeper.controller.state.value is NativeKeeperController.State.Closed }
    }

    @Test fun `a person removed is told so`() = runTest {
        changed({ keeper, who -> keeper.rekeyMembers(listOf(who)) }) { client, _ -> client.epochState.value is RoomEpochState.Removed }
    }

    @Test fun `everybody follows a new key`() = runTest {
        changed({ keeper, _ -> keeper.rekeyMembers() }) { client, _ -> (client.epochState.value as? RoomEpochState.Active)?.epoch == 1 }
    }
}
