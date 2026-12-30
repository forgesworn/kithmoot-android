package dev.forgesworn.kithmoot.node

import dev.forgesworn.kithmoot.account.LocalSigner
import dev.forgesworn.kithmoot.protocol.NodeRooms
import dev.forgesworn.kithmoot.protocol.deriveRoom
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class NodeJoinControllerTest {
    private val now = 1_900_000_000L
    private val root = LocalSigner(ByteArray(32) { 3 })
    private val service = LocalSigner(ByteArray(32) { 5 })
    private fun offer(seed: Int = 6): NodeJoinView {
        val room = deriveRoom(ByteArray(32) { seed.toByte() })
        val node = requireNotNull(NodeRooms.read(NodeRooms.sign(root.secretKeyForStorage(), room.roomId,
            "https://node.example", service.pubkey, now).toJson(), now))
        return NodeJoinView(node, "https://app.example/j/#synthetic-node-$seed")
    }

    @Test fun `admission beside an existing room saves access without entering or replacing that room`(): Unit = runTest {
        val controller = NodeJoinController(backgroundScope, StandardTestDispatcher(testScheduler))
        val offered = offer(); controller.offer(offered)
        var enters = 0; var asks = 0; var saved: String? = null
        assertTrue(controller.request(false, { true }, { enters++; launch { it() } },
            ask = { held, current, waiting ->
                assertEquals(offered.node.room, held.node.room); assertTrue(current()); asks++
                waiting(now + 600); "admitted-room"
            }, admitted = { room, open -> assertFalse(open); saved = room }))
        runCurrent()
        assertEquals(0, enters, "The current room's entry/teardown lifecycle must remain untouched")
        assertEquals(1, asks); assertEquals("admitted-room", saved); assertNull(controller.view.value)
    }

    @Test fun `start screen admission enters through the room gate only after approval`(): Unit = runTest {
        val controller = NodeJoinController(backgroundScope, StandardTestDispatcher(testScheduler)); controller.offer(offer())
        val answer = CompletableDeferred<String>(); var enters = 0; var opened: String? = null
        assertTrue(controller.request(true, { true }, { enters++; launch { it() } },
            ask = { _, _, waiting -> waiting(now + 600); answer.await() },
            admitted = { value, open -> assertTrue(open); opened = value }))
        runCurrent(); assertEquals(1, enters); assertNull(opened)
        assertTrue(controller.view.value!!.busy); assertEquals(now + 600, controller.view.value!!.waitingUntil)
        answer.complete("approved"); runCurrent()
        assertEquals("approved", opened); assertNull(controller.view.value)
    }

    @Test fun `repeated ask taps share one request and a refusal remains visible above the existing room`(): Unit = runTest {
        val controller = NodeJoinController(backgroundScope, StandardTestDispatcher(testScheduler)); controller.offer(offer())
        val answer = CompletableDeferred<Unit>(); var asks = 0; var admits = 0
        fun request() = controller.request(false, { true }, { fail("Must not enter the open room") },
            ask = { _, _, _ -> asks++; answer.await(); error("Synthetic unavailable keeper") },
            admitted = { _: Unit, _ -> admits++ })
        assertTrue(request()); assertFalse(request()); runCurrent()
        assertEquals(1, asks); answer.complete(Unit); runCurrent()
        assertEquals(0, admits); assertFalse(controller.view.value!!.busy)
        assertContains(controller.view.value!!.message!!, "Ask again")
    }

    @Test fun `a refusal made before asking shows its own words`(): Unit = runTest {
        val controller = NodeJoinController(backgroundScope, StandardTestDispatcher(testScheduler)); controller.offer(offer())
        assertTrue(controller.request(false, { true }, { fail("Must not enter the open room") },
            ask = { _, _, _ -> throw NodeJoinRefusal(NodeFollowWords.UNCONFIRMED_LINK) }, admitted = { _: Unit, _ -> fail("Never admitted") }))
        runCurrent()
        assertEquals(NodeFollowWords.UNCONFIRMED_LINK, controller.view.value!!.message)
    }

    @Test fun `an ask the account stopped on this phone is about the account, not the keeper`(): Unit = runTest {
        fun failedWith(error: Exception): String? {
            val controller = NodeJoinController(backgroundScope, StandardTestDispatcher(testScheduler)); controller.offer(offer())
            controller.request(false, { true }, { fail("Must not enter the open room") },
                ask = { _, _, _ -> throw error }, admitted = { _: Unit, _ -> fail("Never admitted") })
            testScheduler.runCurrent()
            return controller.view.value!!.message
        }
        // A bunker that never answered: nothing reached the keeper or the node.
        assertEquals(ACCOUNT_NOT_CONNECTED_FOR_ASK, failedWith(dev.forgesworn.kithmoot.account.SignerTimeoutException("The signer did not answer.")))
        // A signer app the person declined in says so in its own words.
        assertEquals("Signing was cancelled in Amber.", failedWith(dev.forgesworn.kithmoot.account.SignerException("Signing was cancelled in Amber.")))
        // A saved copy joined as another account names that account.
        val other = "This room was joined as npub1other. Sign in as that account to open it."
        assertEquals(other, failedWith(dev.forgesworn.kithmoot.storage.RoomRecoveryException(other)))
        // What the keeper or the node did is still put down to them.
        assertContains(failedWith(NodeRequestException(503))!!, "keeper")
    }

    @Test fun `cancelled or replaced requests cannot accept a late signer or keeper result`(): Unit = runTest {
        val controller = NodeJoinController(backgroundScope, StandardTestDispatcher(testScheduler)); controller.offer(offer())
        val answer = CompletableDeferred<String>(); var admitted = 0
        controller.request(false, { true }, { fail("Must not enter") },
            ask = { _, _, _ -> withContext(NonCancellable) { answer.await() } },
            admitted = { _, _ -> admitted++ })
        runCurrent(); val next = offer(7); controller.offer(next)
        answer.complete("late"); runCurrent()
        assertEquals(0, admitted); assertEquals(next, controller.view.value)
        controller.cancel(); assertNull(controller.view.value)
    }

    @Test fun `account or network change retires a pending request before access is committed`(): Unit = runTest {
        val controller = NodeJoinController(backgroundScope, StandardTestDispatcher(testScheduler)); controller.offer(offer())
        val answer = CompletableDeferred<String>(); var allowed = true; var admitted = false
        controller.request(false, { allowed }, { fail("Must not enter") },
            ask = { _, current, _ -> answer.await().also { assertFalse(current()) } },
            admitted = { _, _ -> admitted = true })
        runCurrent(); allowed = false; answer.complete("stale"); runCurrent()
        assertFalse(admitted); assertNull(controller.view.value)
    }

    @Test fun `an unavailable request can retry once while preserving the reviewed invitation`(): Unit = runTest {
        val controller = NodeJoinController(backgroundScope, StandardTestDispatcher(testScheduler)); val offered = offer(); controller.offer(offered)
        var oldCurrent: () -> Boolean = { true }
        var oldWaiting: (Long) -> Unit = {}
        controller.request(false, { true }, { fail("Must not enter") },
            ask = { _, current, waiting -> oldCurrent = current; oldWaiting = waiting; error("Unavailable") },
            admitted = { _: Unit, _ -> fail("Not admitted") })
        runCurrent(); assertEquals(offered.node.room, controller.view.value!!.node.room)
        assertFalse(oldCurrent(), "A terminal request must retire its signer and transport callbacks")
        val failure = controller.view.value!!.message
        oldWaiting(now + 600)
        assertFalse(controller.view.value!!.busy); assertEquals(failure, controller.view.value!!.message)
        var admitted = false
        assertTrue(controller.request(false, { true }, { fail("Must not enter") },
            ask = { held, _, waiting ->
                assertEquals(offered.node.room, held.node.room); waiting(now + 600)
                assertNull(controller.view.value!!.message, "Waiting on a retry must not resurrect the previous error")
            },
            admitted = { _, _ -> admitted = true }))
        runCurrent(); assertTrue(admitted); assertNull(controller.view.value)
    }

    @Test fun `navigating from a start screen request to another room cancels delayed automatic entry`(): Unit = runTest {
        val controller = NodeJoinController(backgroundScope, StandardTestDispatcher(testScheduler)); controller.offer(offer())
        val answer = CompletableDeferred<String>(); var displayedRoom = "rooms-list"
        controller.request(true, { true }, { launch { it() } },
            ask = { _, _, _ -> withContext(NonCancellable) { answer.await() } },
            admitted = { value, _ -> displayedRoom = value })
        runCurrent()
        controller.cancel() // The production enter() and incoming-link paths retire node admission first.
        displayedRoom = "another-active-room"
        answer.complete("old-node-room"); runCurrent()
        assertEquals("another-active-room", displayedRoom); assertNull(controller.view.value)
    }

    @Test fun `network job cancellation releases waiting state without a hidden retry or room change`(): Unit = runTest {
        val controller = NodeJoinController(backgroundScope, StandardTestDispatcher(testScheduler)); controller.offer(offer())
        var owned: Job? = null; var admitted = false
        controller.request(false, { true }, { fail("Must not enter") }, guard = { owned = it },
            ask = { _, _, waiting -> waiting(now + 600); awaitCancellation() },
            admitted = { _: Unit, _ -> admitted = true })
        runCurrent(); assertTrue(controller.view.value!!.busy)
        requireNotNull(owned).cancel(); runCurrent()
        assertFalse(admitted); assertFalse(controller.view.value!!.busy)
        assertContains(controller.view.value!!.message!!, "cancelled")
    }

    @Test fun `start screen failures propagate to entry cleanup while admission errors remain visible`(): Unit = runTest {
        val controller = NodeJoinController(backgroundScope, StandardTestDispatcher(testScheduler)); controller.offer(offer())
        val failure = IllegalStateException("Synthetic partial entry failure")
        val result = CompletableDeferred<Result<Unit>>()
        controller.request(true, { true }, { launch { result.complete(runCatching { it() }) } },
            ask = { _, _, _ -> Unit }, admitted = { _, _ -> throw failure })
        runCurrent()
        assertSame(failure, result.await().exceptionOrNull(), "The normal entry gate must still clean up partial sessions")
        assertFalse(controller.view.value!!.busy); assertContains(controller.view.value!!.message!!, "Ask again")
    }

    @Test fun `a retired request finishing cannot detach the next request from cancellation`(): Unit = runTest {
        val controller = NodeJoinController(backgroundScope, StandardTestDispatcher(testScheduler)); controller.offer(offer())
        val oldAnswer = CompletableDeferred<Unit>(); var newClosed = false; var admitted = 0
        controller.request(false, { true }, { fail("Must not enter") },
            ask = { _, _, _ -> withContext(NonCancellable) { oldAnswer.await() } }, admitted = { _, _ -> admitted++ })
        runCurrent(); val next = offer(7); controller.offer(next)
        controller.request(false, { true }, { fail("Must not enter") },
            ask = { _, _, _ -> try { awaitCancellation() } finally { newClosed = true } },
            admitted = { _: Unit, _ -> admitted++ })
        runCurrent(); oldAnswer.complete(Unit); runCurrent()
        assertEquals(next.node.room, controller.view.value!!.node.room); assertTrue(controller.view.value!!.busy)
        controller.cancel(); runCurrent()
        assertTrue(newClosed); assertEquals(0, admitted); assertNull(controller.view.value)
    }

    @Test fun `words beside a wait show while it waits and never after it ends`(): Unit = runTest {
        val controller = NodeJoinController(backgroundScope, StandardTestDispatcher(testScheduler)); controller.offer(offer())
        controller.explain("too early"); assertNull(controller.view.value!!.message, "Nothing is waiting yet")
        val answer = CompletableDeferred<String>()
        assertTrue(controller.request(false, { true }, { fail("Must not enter") },
            ask = { _, _, waiting -> waiting(now + 600); controller.explain(ownAskWaitingWords("the node is busy")); answer.await() },
            admitted = { _, _ -> }))
        runCurrent()
        assertTrue(controller.view.value!!.busy)
        assertEquals("This phone could not let itself in: the node is busy. It is asking your other devices instead, so one with this room open needs to be online.",
            controller.view.value!!.message)
        controller.cancel(); controller.explain("late"); assertNull(controller.view.value)
    }

    @Test fun `a node that does not recognise the owner cannot be repaired by asking as a guest`(): Unit = runTest {
        val controller = NodeJoinController(backgroundScope, StandardTestDispatcher(testScheduler))
        controller.offer(offer())
        var asked = false
        controller.request(false, { true }, { fail("Must not enter") }, ask = { _, _, waiting ->
            ownAdmissionFailure(NodeRequestException(403, "room-authority-required"))
            asked = true
            waiting(now + 600)
        }, admitted = { _, _ -> fail("Must not admit") })
        runCurrent()
        val view = requireNotNull(controller.view.value)
        assertFalse(asked)
        assertTrue(view.ownerRecovery)
        assertFalse(view.busy)
        assertNull(view.waitingUntil)
        assertTrue(view.message.orEmpty().contains("created"))
        assertFalse(view.message.orEmpty().contains("room-authority-required"))
        assertEquals("the node had a fault", ownAdmissionFailure(NodeRequestException(500, "room-authority-required")))
    }

    @Test fun `own admission failures read as plain words`() {
        assertEquals("the node did not answer", ownAdmissionFailure(NodeRequestException(0)))
        assertEquals("the node is busy", ownAdmissionFailure(NodeRequestException(429)))
        assertEquals("the node turned this phone's pass away", ownAdmissionFailure(NodeRequestException(403)))
        assertEquals("the node already holds another pass for this phone",
            ownAdmissionFailure(NodeRequestException(409, NodeRequestException.DEVICE_ALREADY_GRANTED)))
        assertEquals("the node had a fault", ownAdmissionFailure(NodeRequestException(503)))
        assertEquals("the node could not be reached", ownAdmissionFailure(java.io.IOException("reset")))
        assertEquals("it could not finish its pass", ownAdmissionFailure(IllegalStateException("x")))
    }
}
