package dev.forgesworn.kithmoot.media

import dev.forgesworn.kithmoot.ui.diagnosticsSummary
import dev.forgesworn.kithmoot.ui.incomingAudioFinding
import org.junit.Assert.*
import org.junit.Test

class IncomingAudioHealthTest {
    private fun reading(
        tick: Int, concealed: Int = 0, silent: Int = 0, events: Int = 0, id: String = "microphone",
    ) = CallRouteStat(id, "inbound-rtp", mapOf(
        "kind" to "audio", "packetsReceived" to tick * 100, "packetsLost" to tick * 40,
        "totalSamplesReceived" to tick * 100_000, "concealedSamples" to concealed,
        "silentConcealedSamples" to silent, "concealmentEvents" to events,
        "jitterBufferDelay" to tick * 4.0, "jitterBufferEmittedCount" to tick * 100,
    ))

    @Test fun audibleConcealmentFlagsOnlyTheAffectedSource() {
        val audio = IncomingAudioHealth()
        for (i in 0..5) audio.update(i * 2_000L, sequenceOf(
            reading(i, concealed = i * 5_000, silent = i * 1_000, events = i, id = "shared sound"),
            reading(i),
        ))
        val window = requireNotNull(audio.window(10_000))
        assertTrue(window.patchy)
        assertEquals(0.04, window.filled, 0.0001)
        assertEquals(5, window.events)
        assertEquals(40.0, window.jitterBufferMs!!, 0.0001)
        val finding = requireNotNull(incomingAudioFinding(listOf(
            "Private Name" to window, "Other Person" to window.copy(filled = 0.0),
        )))
        assertTrue(finding.happened.contains("Private Name"))
        assertFalse(finding.happened.contains("Other Person"))
        val summary = diagnosticsSummary(listOf(finding))
        assertTrue(summary.contains("4.0% filled in"))
        assertFalse(summary.contains("Private Name"))
    }

    @Test fun highLossSilenceAndOneFadeDoNotClaimPatchiness() {
        val audio = IncomingAudioHealth()
        for (i in 0..5) audio.update(i * 2_000L, sequenceOf(
            reading(i, concealed = i * 45_000, silent = i * 42_000, events = if (i == 0) 0 else 1),
        ))
        val window = requireNotNull(audio.window(10_000))
        assertTrue(window.loss!! > 0.25)
        assertFalse(window.patchy)
    }

    @Test fun missingOrResetReadingsDoNotCarryEvidenceForward() {
        val audio = IncomingAudioHealth()
        for (i in 0..3) audio.update(i * 2_000L, sequenceOf(reading(i, concealed = i * 4_000, events = i)))
        assertNotNull(audio.window(6_000))
        audio.update(8_000, sequenceOf(reading(0)))
        assertNull(audio.window(8_000))
        for (i in 1..3) audio.update(8_000L + i * 2_000, sequenceOf(reading(i)))
        assertNotNull(audio.window(14_000))
        audio.update(16_000, sequenceOf(reading(4).let { it.copy(members = it.members - "concealmentEvents") }))
        assertNull(audio.window(16_000))
    }

    @Test fun aReadingExpiresWhenTheConnectionStopsReporting() {
        val audio = IncomingAudioHealth()
        for (i in 0..4) audio.update(i * 2_000L, sequenceOf(reading(i)))
        assertNotNull(audio.window(8_000))
        assertNull(audio.window(13_001))
    }

    @Test fun aStoppedStreamNeedsSixSecondsOfPacketsInsideTheWindow() {
        val audio = IncomingAudioHealth()
        for (i in 0..5) audio.update(i * 2_000L, sequenceOf(reading(minOf(i, 3))))
        assertNotNull(audio.window(10_000))
        assertNull(audio.window(11_000))
        // A gap in getStats cannot be treated as time that delivered audio.
        audio.update(27_000, sequenceOf(reading(20)))
        assertNull(audio.window(27_000))
    }
}
