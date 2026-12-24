package dev.forgesworn.kithmoot.node

import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.media.ForwardedRtpSlots
import dev.forgesworn.kithmoot.media.NodeCallLease
import dev.forgesworn.kithmoot.protocol.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*

/** No native camera or PeerConnection needed for the admission boundary. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ForwardedRtpSlotsTest {
    private val at = 1_900_000_000L
    private var wall = at
    private val secret = ByteArray(32) { 1 }
    private fun key(i: Int) = Schnorr.publicKeyHex(ByteArray(32) { i.toByte() })
    private val node = NodeRooms.read(NodeRooms.sign(secret, "ee".repeat(32), "https://node.example", key(2), at).toJson(), at)!!
    private val me = key(4)
    private val members = listOf(4, 5).map { i ->
        RtpEndpoint(key(i), key(i + 10), "12345678", "aa".repeat(16), "signed-rtp-v1",
            mapOf("mic" to i.toString().repeat(32)))
    }
    private val plan = RtpPlan(node.room, "bc".repeat(16), 0, key(3), 1, "12".repeat(16), members)
    private var presence: RtpPresence? = RtpPresence(plan.room, plan.epoch, plan.call,
        members.associate { it.device to RtpPresence.Join(it.participant, it.sid, it.join) })
    private val call = SignedRtpCall(node, me, { presence }, { wall * 1000 }, { (wall - at) * 1_000_000_000 })
    private val lease = NodeCallLease(node, me, { true }, { wall }, { (wall - at) * 1_000_000_000 })
    private val decision = call.open(plan, RtpAdmission.sign(node, plan, secret, at, at + 60), plan.operator)
    private var delay = 0L
    private var tick: (() -> Unit)? = null
    private fun slots() = ForwardedRtpSlots(decision, node, lease) { after, run ->
        delay = after
        tick = run
        AutoCloseable { tick = null }
    }
    private fun login() = lease.install(NodeTurnLogin(node.event.id, me, node.turnUrls,
        "${at + 120}:${"ab".repeat(12)}", "a".repeat(27) + "=", at + 120, at + 3600))

    @Test fun roomChangeStopsTheGroupWithoutAnExplicitMediaOrStatsUpdate() = runTest {
        login()
        val signals = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val owner = slots().watch(backgroundScope, signals)
        runCurrent()
        signals.emit(Unit)
        runCurrent()
        assertTrue(owner.isActive)
        presence = presence!!.copy(devices = presence!!.devices - key(5))
        signals.emit(Unit)
        runCurrent()
        assertTrue(owner.isCompleted)
        assertNull(tick)
        assertFalse(decision.current())
    }

    @Test fun aSilentPresenceExpiryDoesNotWaitForThePermitDeadline() = runTest {
        login()
        val owner = slots().watch(backgroundScope, MutableSharedFlow())
        runCurrent()
        presence = null
        advanceTimeBy(1000)
        runCurrent()
        assertTrue(owner.isCompleted)
        assertNull(tick)
        assertFalse(decision.current())
    }

    @Test fun cancellingRoomObservationAlsoRetiresTheGroup() = runTest {
        login()
        val owner = slots().watch(backgroundScope, MutableSharedFlow())
        owner.cancel()
        runCurrent()
        assertNull(tick)
        assertFalse(decision.current())
    }

    @Test fun accessExpiryClosesTheGroupEvenAfterTheKeeperRenews() {
        login()
        val slots = slots()
        assertEquals(60_000L, delay)
        wall = at + 45
        assertTrue(decision.renew(RtpAdmission.sign(node, plan, secret, wall, at + 200)))
        wall = at + 60
        tick!!.invoke()
        assertEquals(60_000L, delay)
        wall = at + 120
        tick!!.invoke()
        assertFalse(decision.current())
        slots.close()
    }

    @Test fun aRosterWithdrawalRetiresBeforeAnyMediaCanStart() {
        login()
        val slots = slots()
        presence = null
        assertFailsWith<IllegalStateException> { slots.recheck() }
        assertNull(tick)
        assertFalse(decision.current())
        slots.close()
    }

    @Test fun missingLoginRefusesInitialisationAndRetiresTheDecision() {
        assertFailsWith<IllegalStateException> { slots() }
        assertFalse(decision.current())
        assertNull(tick)
    }

    private fun refresh() {
        wall = at + 30
        lease.install(NodeTurnLogin(node.event.id, me, node.turnUrls,
            "${at + 240}:${"cd".repeat(12)}", "b".repeat(27) + "=", at + 240, at + 3600))
    }

    @Test fun installingAnotherLoginCannotExtendAnUnprovenAllocation() {
        login()
        val before = lease.allocation()
        refresh()
        assertEquals(90_000L, before.remainingMillis())
        assertEquals(210_000L, lease.allocation().remainingMillis())
        wall = at + 121
        assertEquals(0L, before.remainingMillis())
        assertTrue(lease.permitted())
    }

    @Test fun unexpectedLoginChangeWithdrawsBeforeGrantUse() {
        login()
        val slots = slots()
        refresh()
        assertFailsWith<IllegalArgumentException> { slots.recheck() }
        assertFalse(decision.current())
        assertNull(tick)
    }

    @Test fun roleClaimsCannotPlayOrPublishBeforePeerVerification() {
        login()
        val slots = slots()
        assertFailsWith<IllegalStateException> {
            slots.syncMedia(emptyList(), microphoneOwner = true, monitorOwner = true)
        }
        assertFalse(decision.current())
        assertNull(tick)
    }

    @Test fun leaseAloneCannotAuthoriseCapture() = kotlinx.coroutines.test.runTest {
        login()
        val slots = slots()
        assertFailsWith<IllegalStateException> { slots.verifyRoute() }
        assertFalse(decision.current())
        assertNull(tick)
    }

    @Test fun cannotRotateAnUnverifiedPeer() = kotlinx.coroutines.test.runTest {
        login()
        val slots = slots()
        refresh()
        assertFailsWith<IllegalStateException> { slots.rotateLogin { fail("Unexpected operator request") } }
        assertFalse(decision.current())
        assertNull(tick)
    }
}
