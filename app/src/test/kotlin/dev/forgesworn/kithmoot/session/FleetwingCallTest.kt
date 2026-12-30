package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.media.SLOT_ORDER
import dev.forgesworn.kithmoot.media.validateFleetwingSlots
import dev.forgesworn.kithmoot.protocol.CallMembership
import dev.forgesworn.kithmoot.support.FakeRelay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class FleetwingCallTest {
    private val call = CallMembership("ab".repeat(16), 1)

    @Test fun defaultDeviceMeetsASignedRequirementWithoutLosingOrdinaryPeers() = runTest {
        val room = Fixtures.room()
        val relay = FakeRelay()
        val strict = RoomSession(room, Fixtures.primary(room, 11, 12), relay.transport(),
            backgroundScope, timing = Fixtures.QUIET, now = { currentTime / 1000 }, requireFleetwing = true)
        val capable = session(room, Fixtures.primary(room, 13, 14), relay)
        val other = session(room, Fixtures.primary(room, 15, 16), relay)
        suspend fun settle() { advanceTimeBy(3000); runCurrent() }
        strict.join(); capable.join(); other.join()
        capable.enableFleetwingSupport()
        other.enableFleetwingSupport()
        capable.setCall(call); other.setCall(call)
        settle()
        val device = strict.identity.devicePubkey
        val ordinary = other.identity.devicePubkey
        assertNull(capable.mediaRoster.value.bindings(0).getValue(ordinary))
        strict.setCall(call)
        settle()
        val roster = capable.mediaRoster.value
        val binding = assertNotNull(roster.bindings(0)[device])
        assertEquals(binding, strict.mediaRoster.value.bindings(0)[capable.identity.devicePubkey])
        assertNull(roster.bindings(0).getValue(ordinary))
        assertFalse(roster.mismatch)
        assertFalse(strict.mediaRoster.value.mismatch)
        assertFalse(capable.requireFleetwing)
        assertFalse(device in roster.bindings(null))
        assertNotEquals(binding, roster.bindings(1)[device])
        capable.setCall(null); settle()
        assertFalse(device in capable.mediaRoster.value.bindings(0))
        capable.setCall(call); settle()
        assertNotEquals(binding, assertNotNull(capable.mediaRoster.value.bindings(0)[device]))
        strict.leave(); capable.leave(); other.leave()
    }

    @Test fun bothSidesDeriveTheSameBindingAndRetireOnRejoinOrRekey() = runTest {
        val room = Fixtures.room()
        val relay = FakeRelay()
        fun endpoint(i: Int) = RoomSession(room, Fixtures.primary(room, i, i + 1), relay.transport(),
            backgroundScope, timing = Fixtures.QUIET, now = { currentTime / 1000 }, requireFleetwing = true)
        val me = endpoint(1)
        val other = endpoint(90)
        val old = session(room, Fixtures.primary(room, 51, 52), relay)
        suspend fun settle() { advanceTimeBy(3000); runCurrent() }
        me.join(); other.join(); old.join()
        settle()
        assertTrue(me.mediaRoster.value.bindings(0).isEmpty())
        me.setCall(call); other.setCall(call); old.setCall(call)
        settle()
        val roster = me.mediaRoster.value
        val binding = assertNotNull(roster.bindings(0)[other.identity.devicePubkey])
        assertEquals(binding, other.mediaRoster.value.bindings(0).values.single())
        assertTrue(binding.startsWith("fleetwing-signed-v1/" + call.id + "/0/"))
        assertTrue(roster.bindings(null).isEmpty())
        assertNotEquals(binding, roster.bindings(1).values.single())
        assertTrue(roster.mismatch)
        assertTrue(old.mediaRoster.value.mismatch)
        assertTrue(old.mediaRoster.value.bindings(0).isEmpty())
        other.setCall(null)
        settle()
        assertTrue(me.mediaRoster.value.bindings(0).isEmpty())
        other.setCall(call)
        settle()
        val next = assertNotNull(me.mediaRoster.value.bindings(0).values.single())
        assertNotEquals(binding, next)
        assertEquals(next, other.mediaRoster.value.bindings(0).values.single())
        me.leave()
        assertTrue(me.mediaRoster.value.bindings(0).isEmpty())
        other.leave(); old.leave()
    }

    @Test fun anOrdinaryPairStaysOrdinary() = runTest {
        val room = Fixtures.room()
        val relay = FakeRelay()
        val me = session(room, Fixtures.primary(room, 5, 6), relay)
        val other = session(room, Fixtures.primary(room, 8, 9), relay)
        me.join(); other.join()
        advanceTimeBy(3000); runCurrent()
        assertFalse(me.requireFleetwing)
        assertEquals(setOf(other.identity.devicePubkey), me.mediaRoster.value.bindings(0).keys)
        assertNull(me.mediaRoster.value.bindings(0).values.single())
        me.leave(); other.leave()
    }

    @Test fun refuseChangedSlotsBeforeAttachingAnyMedia() {
        val sdp = listOf("audio", "video", "video", "audio").mapIndexed { i, kind ->
            "m=$kind 9 UDP/TLS/RTP/SAVPF 96\r\na=mid:$i\r\n"
        }.joinToString("")
        val slots = SLOT_ORDER.withIndex().associate { it.index.toString() to it.value }
        validateFleetwingSlots(sdp, slots)
        validateFleetwingSlots(sdp, null)
        assertFails { validateFleetwingSlots(sdp, slots + ("1" to "screen")) }
        assertFails { validateFleetwingSlots(sdp.replace("mid:1", "mid:2"), null) }
        assertFails { validateFleetwingSlots(sdp.replace("m=video", "m=audio"), slots) }
        assertFails { validateFleetwingSlots(sdp + "m=audio 9\r\n", slots) }
    }
}
