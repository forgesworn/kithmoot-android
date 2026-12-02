package dev.forgesworn.kithmoot.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DiagnosticSoundOutputTest {
    @Test fun changingTheTestedOutputRequiresARecheckAndKeepsOtherResults() {
        val microphone = DiagnosticFinding(DiagnosticStage.MICROPHONE, DiagnosticOutcome.PASS,
            DiagnosticCode.MIC_DETECTED, "Microphone picked up sound.")
        val heard = DiagnosticFinding(DiagnosticStage.SOUND, DiagnosticOutcome.PASS,
            DiagnosticCode.SOUND_HEARD, "Test sound was audible.")
        val journey = DiagnosticJourney(DiagnosticTarget(), DiagnosticSymptom.DEVICES)
        journey.findings = listOf(microphone, heard)
        journey.step = DiagnosticStage.MICROPHONE
        journey.testedSoundOutput = DiagnosticSoundOutput.MEDIA

        journey.soundOutputChanged(DiagnosticSoundOutput.MEDIA)
        assertEquals(listOf(microphone, heard), journey.findings)

        journey.soundOutputChanged(DiagnosticSoundOutput.CALL_OTHER)
        assertEquals(microphone, journey.findings.first())
        assertEquals(DiagnosticOutcome.READY, journey.findings.last().outcome)
        assertEquals(DiagnosticCode.DEVICE_NOT_CHECKED, journey.findings.last().code)
        assertNull(journey.testedSoundOutput)
        assertEquals(DiagnosticStage.MICROPHONE, journey.step)
    }
}
