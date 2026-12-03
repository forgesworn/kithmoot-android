package dev.forgesworn.kithmoot.ui.room

import dev.forgesworn.kithmoot.session.Roles
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The microphone and the sound move between a person's devices together
 * (3 December 2026): one device's microphone beside another's loudspeaker is
 * an echo for everybody else on the call.
 */
class CallRoleHandoverTest {

    @Test
    fun `the primary choice moves the microphone and the sound together, and says so`() {
        val plan = callRoleHandover(CallRoleChoice.MIC_AND_SOUND, micOnHere = false, micLiveElsewhere = true, micMutedElsewhere = false)
        assertEquals(setOf(Roles.MIC, Roles.MONITOR), plan.claims)
        assertTrue(plan.startMic)
        assertFalse(plan.startMuted)
        assertEquals("Use mic and sound here", CallRoleChoice.MIC_AND_SOUND.label)
    }

    @Test
    fun `a muted microphone moves muted`() {
        val plan = callRoleHandover(CallRoleChoice.MIC_AND_SOUND, micOnHere = false, micLiveElsewhere = true, micMutedElsewhere = true)
        assertTrue(plan.startMic)
        assertTrue(plan.startMuted)
    }

    @Test
    fun `a microphone that was off stays off, with its role here for later`() {
        val plan = callRoleHandover(CallRoleChoice.MIC_AND_SOUND, micOnHere = false, micLiveElsewhere = false, micMutedElsewhere = false)
        assertEquals(setOf(Roles.MIC, Roles.MONITOR), plan.claims)
        assertFalse(plan.startMic)
        assertFalse(callRoleNeedsMicrophone(CallRoleChoice.MIC_AND_SOUND, micOnHere = false, micLiveElsewhere = false))
    }

    @Test
    fun `a microphone already running here is not started again`() {
        val plan = callRoleHandover(CallRoleChoice.MIC_AND_SOUND, micOnHere = true, micLiveElsewhere = false, micMutedElsewhere = false)
        assertEquals(setOf(Roles.MIC, Roles.MONITOR), plan.claims)
        assertFalse(plan.startMic)
    }

    @Test
    fun `splitting is a deliberate second choice, one role each`() {
        val mic = callRoleHandover(CallRoleChoice.MIC_ONLY, micOnHere = false, micLiveElsewhere = false, micMutedElsewhere = false)
        assertEquals(setOf(Roles.MIC), mic.claims)
        assertTrue(mic.startMic)
        assertTrue(callRoleNeedsMicrophone(CallRoleChoice.MIC_ONLY, micOnHere = false, micLiveElsewhere = false))

        val sound = callRoleHandover(CallRoleChoice.SOUND_ONLY, micOnHere = false, micLiveElsewhere = true, micMutedElsewhere = false)
        assertEquals(setOf(Roles.MONITOR), sound.claims)
        assertFalse(sound.startMic)
        assertFalse(callRoleNeedsMicrophone(CallRoleChoice.SOUND_ONLY, micOnHere = false, micLiveElsewhere = true))
    }

    @Test
    fun `turning the mic on takes the sound too`() {
        assertEquals(setOf(Roles.MIC, Roles.MONITOR), MIC_BUTTON_CLAIMS)
    }

    @Test
    fun `a second device of the same person joins fully quiet`() {
        val beside = joinClaims(besideOwnDevice = true, micOn = true)
        assertTrue(beside.claims.isEmpty())
        assertEquals(setOf(Roles.MONITOR), beside.weak)
        assertEquals(JoinClaims(setOf(Roles.MIC, Roles.MONITOR), emptySet()), joinClaims(besideOwnDevice = false, micOn = true))
        assertEquals(JoinClaims(setOf(Roles.MONITOR), emptySet()), joinClaims(besideOwnDevice = false, micOn = false))
    }

    @Test
    fun `the notice names what is elsewhere`() {
        assertEquals("Your mic and call sound are on another of your devices", callAudioElsewhereLine(listeningHere = false, micElsewhere = true))
        assertEquals("Call audio is on another of your devices", callAudioElsewhereLine(listeningHere = false, micElsewhere = false))
        assertEquals("Your mic is on another of your devices", callAudioElsewhereLine(listeningHere = true, micElsewhere = true))
        assertNull(callAudioElsewhereLine(listeningHere = true, micElsewhere = false))
    }
}
