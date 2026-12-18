package dev.forgesworn.kithmoot.update

import dev.forgesworn.kithmoot.callrelay.RelayPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateIdleTest {

    @Test
    fun nothingGoingOnIsIdle() {
        assertEquals(emptySet<Busy>(), Activity().busy())
        assertTrue(IdleGate().isIdle)
    }

    @Test
    fun eachStateAloneIsBusyForItsOwnReason() {
        assertEquals(setOf(Busy.CALL), Activity(call = true).busy())
        assertEquals(setOf(Busy.RINGING), Activity(ringing = true).busy())
        assertEquals(setOf(Busy.COMPOSER), Activity(composer = true).busy())
        assertEquals(setOf(Busy.VOICE_NOTE), Activity(voiceNote = true).busy())
        assertEquals(setOf(Busy.BOARD), Activity(board = true).busy())
        assertEquals(setOf(Busy.RECORDING), Activity(recording = true).busy())
        assertEquals(setOf(Busy.SIGN_IN), Activity(signIn = true).busy())
        assertEquals(setOf(Busy.RELAY), Activity(relay = true).busy())
    }

    @Test
    fun everyReasonIsCoveredByAField() {
        val all = Activity(true, true, true, true, true, true, true, true).busy()
        assertEquals(Busy.entries.toSet(), all)
    }

    @Test
    fun theAppIsBusyWhileAnySourceReportsAnything() {
        val gate = IdleGate()
        val app = Any()
        val composer = Any()
        gate.report(app, setOf(Busy.CALL))
        gate.report(composer, setOf(Busy.COMPOSER))
        assertEquals(setOf(Busy.CALL, Busy.COMPOSER), gate.busy.value)
        assertFalse(gate.isIdle)
        gate.report(app, emptySet())
        assertEquals(setOf(Busy.COMPOSER), gate.busy.value)
        gate.report(composer, emptySet())
        assertTrue(gate.isIdle)
    }

    @Test
    fun twoSourcesWithTheSameReasonStayBusyUntilBothClear() {
        val gate = IdleGate()
        val a = Any()
        val b = Any()
        gate.report(a, setOf(Busy.COMPOSER))
        gate.report(b, setOf(Busy.COMPOSER))
        gate.report(a, emptySet())
        assertEquals(setOf(Busy.COMPOSER), gate.busy.value)
        gate.report(b, emptySet())
        assertTrue(gate.isIdle)
    }

    @Test
    fun aSourceReplacesItsOwnEarlierReport() {
        val gate = IdleGate()
        val a = Any()
        gate.report(a, setOf(Busy.CALL, Busy.RINGING))
        gate.report(a, setOf(Busy.RINGING))
        assertEquals(setOf(Busy.RINGING), gate.busy.value)
    }

    @Test
    fun aRelayThatIsRunningStartingStoppingOrPausedBlocks() {
        for (phase in listOf(RelayPhase.STARTING, RelayPhase.RUNNING, RelayPhase.STOPPING, RelayPhase.PAUSED, RelayPhase.CANNOT_HOST)) {
            assertTrue(phase.name, relayBlocks(phase, wanted = false))
            assertTrue(phase.name, relayBlocks(phase, wanted = true))
        }
    }

    @Test
    fun aRelayThatIsOffOrFailedBlocksOnlyWhileTheRunnerStillWantsItOn() {
        assertFalse(relayBlocks(RelayPhase.OFF, wanted = false))
        assertFalse(relayBlocks(RelayPhase.FAILED, wanted = false))
        assertTrue(relayBlocks(RelayPhase.OFF, wanted = true))
        assertTrue(relayBlocks(RelayPhase.FAILED, wanted = true))
    }

    @Test
    fun aRelayThatHasNeverReportedDoesNotBlock() {
        assertFalse(relayBlocks(null, wanted = false))
    }
}
