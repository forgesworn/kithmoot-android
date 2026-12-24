package dev.forgesworn.kithmoot.ui

import dev.forgesworn.kithmoot.account.NostrDirectMessages
import dev.forgesworn.kithmoot.media.CallPeerSnapshot
import dev.forgesworn.kithmoot.media.CallSample
import dev.forgesworn.kithmoot.media.ForwardedCallFacts
import dev.forgesworn.kithmoot.media.ForwardedCallState
import dev.forgesworn.kithmoot.media.ForwardedKeeperState
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class SupportReportTest {
    @Test fun `the sending preview never serialises labels addresses ids or failure text`() {
        val secret = "private name https://example.invalid/?token=secret 192.0.2.1"
        val finding = DiagnosticFinding(DiagnosticStage.SIGNALLING, DiagnosticOutcome.PROBLEM, DiagnosticCode.ROUTE_OFFLINE, secret, secret)
        val first = CallSample(1234567890, 110, 40, 12, 12, 15, 19, listOf(10, 2))
        val peer = CallPeerSnapshot("ab".repeat(32), secret, 3456789, 4, 3, 1, 0, true,
            listOf(first, first.copy(audioIn = 120, videoIn = 15)))
        val preview = SupportReport.create(DiagnosticSymptom.CALL, listOf(finding), false, true, false, listOf(peer))
        assertTrue(preview.text.contains("ROUTE_OFFLINE"))
        assertTrue(preview.text.contains("Audio packets in/out 10/0"))
        assertTrue(preview.text.contains("Peer 1 unknown"))
        for (value in listOf("abababab", "private", "secret", "example.invalid", "192.0.2.1", "1234567890", "3456789"))
            assertFalse(preview.text.substringAfter('\n').contains(value))
        assertFalse(SupportReport.create(DiagnosticSymptom.ROOMS, listOf(finding), true, peers = listOf(peer)).text.contains("Peer 1"))
    }

    @Test fun `a forwarded call is told by its own state, not by connections it never makes`() {
        val facts = ForwardedCallFacts(ForwardedCallState.Phase.CONNECTED, null, 6, 1, ForwardedKeeperState.Phase.OPEN)
        fun text(forwarded: ForwardedCallFacts?, symptom: DiagnosticSymptom = DiagnosticSymptom.CALL) =
            SupportReport.create(symptom, emptyList(), true, micElsewhere = false, listening = true, forwarded = forwarded).text
        assertTrue("Forwarded call CONNECTED people=6 unheard=1 trouble=none keeper=OPEN" in text(facts))
        assertFalse("Forwarded" in text(null))
        assertFalse("Forwarded" in text(facts, DiagnosticSymptom.ROOMS))
        assertEquals("Forwarded call STARTING people=0 unheard=0 trouble=none keeper=no", ForwardedCallFacts(null, null, 0, 0).describe())
    }

    @Test fun `only a gift wrap to support is available for publication`() = runTest {
        val preview = SupportReport.create(DiagnosticSymptom.DEVICES, emptyList())
        val now = 1_800_000_000L
        val event = preview.envelope(now) { true }
        assertTrue(NostrDirectMessages.addressedWrap(event, SUPPORT_RECIPIENT, now))
        assertEquals(listOf(listOf("p", SUPPORT_RECIPIENT)), event.tags)
        assertFalse(event.content.contains(preview.reference))
        assertNotEquals(event.pubkey, preview.envelope(now) { true }.pubkey)
        assertFails { preview.envelope(now) { false } }
    }
}
