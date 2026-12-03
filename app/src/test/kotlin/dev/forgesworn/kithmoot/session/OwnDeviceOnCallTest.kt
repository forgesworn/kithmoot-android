package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.protocol.CallMembership
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.protocol.RosterEntry
import dev.forgesworn.kithmoot.protocol.TrackRef
import dev.forgesworn.kithmoot.support.FakeRelay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A person with a laptop on a call who picks it up on their phone as well.
 * The complaint: the phone took the microphone and the sound off the laptop,
 * and every other device of theirs kept ringing. The phone now joins quietly,
 * and none of their devices rings for a call one of them is on.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OwnDeviceOnCallTest {

    private val credential = NostrEvent(20460, 0, emptyList(), "", "00".repeat(32), "00".repeat(32), "00".repeat(64))
    private val CALL = "c0ffeec0ffeec0ffeec0ffeec0ffeec0"
    private val OTHER = "1234567890abcdef1234567890abcdef"

    private fun entry(participant: String, device: String, updatedAt: Long, call: CallMembership? = null) =
        RosterEntry(participant, device, credential, updatedAt = updatedAt, call = call)

    private fun people(vararg entries: RosterEntry) = groupByParticipant(entries.toList())

    @Test
    fun `joining a call your laptop is already on is joining beside it`() {
        val room = people(entry("alice", "laptop", 10, CallMembership(CALL, 100)), entry("alice", "phone", 20))
        assertTrue(ownDeviceElsewhereOnCall(room, "alice", "phone", CALL))
    }

    @Test
    fun `it stays beside once the phone has said it is on the call too`() {
        val room = people(
            entry("alice", "laptop", 10, CallMembership(CALL, 100)),
            entry("alice", "phone", 20, CallMembership(CALL, 200)),
        )
        assertTrue(ownDeviceElsewhereOnCall(room, "alice", "phone", CALL))
        // And from the laptop's side, so its ring logic agrees.
        assertTrue(ownDeviceElsewhereOnCall(room, "alice", "laptop", CALL))
    }

    @Test
    fun `somebody else on the call is not one of your devices`() {
        val room = people(entry("bob", "bobs-laptop", 10, CallMembership(CALL, 100)), entry("alice", "phone", 20))
        assertFalse(ownDeviceElsewhereOnCall(room, "alice", "phone", CALL))
    }

    @Test
    fun `your laptop on a different call does not make this one quiet`() {
        val room = people(entry("alice", "laptop", 10, CallMembership(OTHER, 100)), entry("alice", "phone", 20))
        assertFalse(ownDeviceElsewhereOnCall(room, "alice", "phone", CALL))
    }

    @Test
    fun `alone on a call, or on none, is not beside anything`() {
        val alone = people(entry("alice", "phone", 20, CallMembership(CALL, 200)), entry("alice", "laptop", 10))
        assertFalse(ownDeviceElsewhereOnCall(alone, "alice", "phone", CALL))
        assertFalse(ownDeviceElsewhereOnCall(alone, "alice", "laptop", null))
    }

    @Test
    fun `a weak speaker claim never takes the sound from your device that holds it`() = runTest {
        val room = Fixtures.room()
        val relay = FakeRelay()
        val aliceLaptop = Fixtures.primary(room, 1, 2)
        val laptop = session(room, aliceLaptop, relay)
        val phone = session(room, Fixtures.secondary(room, aliceLaptop, 9), relay, seed = 13)
        laptop.join(); phone.join()
        advanceTimeBy(2_000); runCurrent()
        laptop.claim(Roles.MONITOR)
        advanceTimeBy(1_000); runCurrent()

        // Later than the laptop's claim, and still loses to it.
        phone.claimWeakly(Roles.MONITOR)
        advanceTimeBy(500); runCurrent()
        assertEquals(laptop.identity.devicePubkey, phone.localRoles.value.monitorDevice)
        assertTrue(laptop.localRoles.value.holdsMonitor)

        // Only once the laptop lets go does the sound come to the phone.
        laptop.release(Roles.MONITOR)
        advanceTimeBy(500); runCurrent()
        assertTrue(phone.localRoles.value.holdsMonitor)
    }

    @Test
    fun `a weak claim does not undo a real one this device already holds`() = runTest {
        val room = Fixtures.room()
        val relay = FakeRelay()
        val aliceLaptop = Fixtures.primary(room, 1, 2)
        val laptop = session(room, aliceLaptop, relay)
        val phone = session(room, Fixtures.secondary(room, aliceLaptop, 9), relay, seed = 13)
        laptop.join(); phone.join()
        advanceTimeBy(2_000); runCurrent()
        laptop.claim(Roles.MONITOR)
        advanceTimeBy(1_000); runCurrent()
        // Listen here, then a join path asking only weakly.
        phone.claim(Roles.MONITOR)
        phone.claimWeakly(Roles.MONITOR)
        advanceTimeBy(500); runCurrent()

        assertTrue(phone.localRoles.value.holdsMonitor)
        assertEquals(phone.identity.devicePubkey, laptop.localRoles.value.monitorDevice)
    }

    @Test
    fun `using mic and sound on the phone takes both off the laptop in one go`() = runTest {
        val room = Fixtures.room()
        val relay = FakeRelay()
        val aliceLaptop = Fixtures.primary(room, 1, 2)
        val laptop = session(room, aliceLaptop, relay)
        val phone = session(room, Fixtures.secondary(room, aliceLaptop, 9), relay, seed = 13)
        laptop.join(); phone.join()
        advanceTimeBy(2_000); runCurrent()
        laptop.claimTogether(setOf(Roles.MIC, Roles.MONITOR))
        laptop.setTracks(listOf(TrackRef("laptop-mic", Roles.MIC)))
        advanceTimeBy(1_000); runCurrent()
        // The phone joined quietly beside it, and sees the laptop's live microphone.
        phone.claimWeakly(Roles.MONITOR)
        advanceTimeBy(500); runCurrent()
        assertEquals(false, micElsewhere(phone.participants.value, phone.identity.participant, phone.identity.devicePubkey))

        phone.claimTogether(dev.forgesworn.kithmoot.ui.room.callRoleHandover(
            dev.forgesworn.kithmoot.ui.room.CallRoleChoice.MIC_AND_SOUND, micOnHere = false, micLiveElsewhere = true, micMutedElsewhere = false).claims)
        advanceTimeBy(500); runCurrent()

        // Both sides agree: the phone has the microphone and the sound, the laptop neither.
        assertTrue(phone.localRoles.value.holdsMic)
        assertTrue(phone.localRoles.value.holdsMonitor)
        assertFalse(laptop.localRoles.value.holdsMic)
        assertFalse(laptop.localRoles.value.holdsMonitor)
        assertEquals(phone.identity.devicePubkey, laptop.localRoles.value.micDevice)
        assertEquals(phone.identity.devicePubkey, laptop.localRoles.value.monitorDevice)
    }

    @Test
    fun `sound only leaves the microphone where it is`() = runTest {
        val room = Fixtures.room()
        val relay = FakeRelay()
        val aliceLaptop = Fixtures.primary(room, 1, 2)
        val laptop = session(room, aliceLaptop, relay)
        val phone = session(room, Fixtures.secondary(room, aliceLaptop, 9), relay, seed = 13)
        laptop.join(); phone.join()
        advanceTimeBy(2_000); runCurrent()
        laptop.claimTogether(setOf(Roles.MIC, Roles.MONITOR))
        advanceTimeBy(1_000); runCurrent()

        phone.claimTogether(dev.forgesworn.kithmoot.ui.room.callRoleHandover(
            dev.forgesworn.kithmoot.ui.room.CallRoleChoice.SOUND_ONLY, micOnHere = false, micLiveElsewhere = true, micMutedElsewhere = false).claims)
        advanceTimeBy(500); runCurrent()

        assertTrue(phone.localRoles.value.holdsMonitor)
        assertFalse(phone.localRoles.value.holdsMic)
        assertTrue(laptop.localRoles.value.holdsMic)
        assertFalse(laptop.localRoles.value.holdsMonitor)
    }

    @Test
    fun `a joint claim is one timestamp per role, as single claims are`() = runTest {
        val room = Fixtures.room()
        val relay = FakeRelay()
        val aliceLaptop = Fixtures.primary(room, 1, 2)
        val laptop = session(room, aliceLaptop, relay)
        val phone = session(room, Fixtures.secondary(room, aliceLaptop, 9), relay, seed = 13)
        laptop.join(); phone.join()
        advanceTimeBy(2_000); runCurrent()
        // An older client on the laptop claims one role at a time, later than the phone's joint claim.
        phone.claimTogether(setOf(Roles.MIC, Roles.MONITOR))
        advanceTimeBy(2_000); runCurrent()
        laptop.claim(Roles.MIC)
        advanceTimeBy(500); runCurrent()
        // The most recent claim wins each role on its own, exactly as before.
        assertTrue(laptop.localRoles.value.holdsMic)
        assertTrue(phone.localRoles.value.holdsMonitor)
        assertFalse(phone.localRoles.value.holdsMic)
    }

    @Test
    fun `the live microphone on another of your devices is seen, with its mute`() {
        val laptop = RosterEntry("alice", "laptop", credential, updatedAt = 10, claims = mapOf(Roles.MIC to 5L),
            tracks = listOf(TrackRef("m", Roles.MIC, muted = true)))
        val room = people(laptop, entry("alice", "phone", 20))
        assertEquals(true, micElsewhere(room, "alice", "phone"))
        // From the laptop's own side there is nothing elsewhere.
        assertEquals(null, micElsewhere(room, "alice", "laptop"))
        // A claim with no live track is no microphone to move.
        val quiet = people(laptop.copy(tracks = emptyList()), entry("alice", "phone", 20))
        assertEquals(null, micElsewhere(quiet, "alice", "phone"))
    }
}
