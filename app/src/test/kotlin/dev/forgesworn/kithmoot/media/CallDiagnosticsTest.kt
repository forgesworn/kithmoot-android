package dev.forgesworn.kithmoot.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CallDiagnosticsTest {
    @Test
    fun `native network monitoring stays on unless a managed relay call has a registered watcher`() {
        assertTrue(useNodeRouteWatcher(true, true, true))
        assertFalse(useNodeRouteWatcher(true, true, false))
        assertFalse(useNodeRouteWatcher(false, true, true))
        assertFalse(useNodeRouteWatcher(true, false, true))
    }

    @Test
    fun `the preview contains counts and short ids without native strings or addresses`() {
        val entries = listOf(
            StatsEntry("inbound-rtp", mapOf("kind" to "audio", "packetsReceived" to 12L)),
            StatsEntry("inbound-rtp", mapOf("kind" to "audio", "packetsReceived" to 8)),
            StatsEntry("inbound-rtp", mapOf("kind" to "video", "framesDecoded" to 0, "framesReceived" to 5,
                "trackIdentifier" to "private", "address" to "192.0.2.1")),
            StatsEntry("outbound-rtp", mapOf("kind" to "video", "framesSent" to "private", "framesEncoded" to 3)),
        )
        val sample = callSample(1000, entries)
        assertEquals(CallSample(1000, 20L, null, 5L, 0L, null, 3L), sample)
        val signed = callSample(1000, entries, listOf(8L, 5L, 0L, 0L)).describe()
        assertTrue(signed.contains("Fleetwing accepted mic=8 camera=5"))
        val peer = CallPeerSnapshot("ab".repeat(32), "private", 1, 3, 2, 1, 0, false, listOf(sample))
        val report = peer.describe()
        assertTrue(report.contains("Peer abababab state=unknown"))
        assertTrue(report.contains("framesIn=5 decoded=0 framesOut=? encoded=3"))
        assertFalse(report.contains("private"))
        assertFalse(report.contains("192.0.2.1"))
        assertEquals("?", diagnosticId("abcdefgh://private"))
        assertEquals("?", diagnosticId(null))
    }
}
