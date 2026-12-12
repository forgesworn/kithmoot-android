package dev.forgesworn.kithmoot.ui

import dev.forgesworn.kithmoot.media.WebRtcEngine
import dev.forgesworn.kithmoot.session.LocalRoles
import org.junit.Assert.*
import org.junit.Test

class CallJoinAudioTest {
    @Test fun warmedRoomCanJoinAndPendingJoinSurvivesUntilMediaIsReady() {
        val open = RoomState()
        assertTrue(open.mediaRunning)
        assertFalse(open.joinBusy)
        for (warmed in listOf(true, false)) {
            val waiting = open.copy(mediaRunning = warmed, mediaStarting = true, pendingCallAudio = CallJoinAudio.WITHOUT_AUDIO)
            assertTrue(waiting.joinBusy)
            val joined = waiting.withCallMedia().copy(onCall = true)
            assertTrue(joined.mediaRunning)
            assertTrue(joined.joinBusy)
            assertFalse(joined.callJoinPending)
            assertFalse(joined.mediaStarting)
            assertTrue(joined.callSoundOff)
            assertFalse(joined.listeningHere)
            assertTrue(joined.withCallMedia().callSoundOff)
            assertFalse(joined.copy(callSoundOff = false).withCallMedia().callSoundOff)
        }
    }

    @Test fun permissionDeniedAndQuietJoinRemainDistinctThroughConsentAndRejoin() {
        assertEquals(RecordingConsent.JOIN, CallJoinAudio.LISTEN.consent)
        assertEquals(RecordingConsent.JOIN_WITH_MIC, CallJoinAudio.WITH_MIC.consent)
        assertEquals(RecordingConsent.JOIN_WITHOUT_AUDIO, CallJoinAudio.WITHOUT_AUDIO.consent)
        val parked = RoomState(mediaRunning = false, callSoundOff = true)
        assertFalse(parked.withCallMedia().mediaRunning)
        for (mode in listOf(CallJoinAudio.LISTEN, CallJoinAudio.WITH_MIC)) {
            val next = parked.copy(pendingCallAudio = mode).withCallMedia()
            assertFalse(next.callSoundOff)
            assertTrue(next.mediaRunning)
        }
    }

    @Test fun holdAndChangesOfMonitorCannotUndoAQuietJoin() {
        val quiet = WebRtcEngine.Output(false)
        val listen = WebRtcEngine.Output(true)
        val here = LocalRoles(holdsMonitor = true, monitorDevice = "here")
        val elsewhere = LocalRoles(monitorDevice = "elsewhere")
        for (roles in listOf(elsewhere, LocalRoles(), here)) {
            assertFalse(quiet.listeningHere(roles, held = false))
            assertFalse(quiet.listeningHere(roles, held = true))
            assertFalse(listen.listeningHere(roles, held = true))
        }
        assertFalse(listen.listeningHere(elsewhere, held = false))
        assertTrue(listen.listeningHere(here, held = false))
        assertTrue(listen.listeningHere(LocalRoles(), held = false))
    }
}
