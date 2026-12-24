package dev.forgesworn.kithmoot.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class ForwardedRtpReceptionTest {
    private fun mic() = ForwardedRtpLine("publication", "5", "other", "mic", false)
    private val line = mic()
    private fun row(n: Number, id: String = "a", source: Long = 100) = CallRouteStat(id, "inbound-rtp",
        mapOf("mid" to "5", "kind" to "audio", "ssrc" to source, "packetsReceived" to n))
    private fun read(vararg rows: CallRouteStat) = ForwardedRtpReception(listOf(line), rows.toList())
    private val first = read(row(42))

    @Test fun missingStatsAndMissingSelectionRemainSeparateAndNeitherConfirmsARelay() {
        val expired = ForwardedRtpReception(listOf(line), null)
        val empty = read()
        assertEquals(ForwardedPairStatus.STATS_TIMEOUT, expired.pairStatus)
        assertEquals(ForwardedPairStatus.EMPTY_REPORT, empty.pairStatus)
        assertEquals(ForwardedPairStatus.NO_SELECTION, first.pairStatus)
        for (unconfirmed in listOf(expired, empty, first)) assertFalse(unconfirmed.relayConfirmed)
        for (missing in listOf(expired, empty)) {
            assertNull(missing.receivedSince(first, line.id))
            assertNull(first.receivedSince(missing, line.id))
        }
    }

    @Test fun bindsCountsToTheSameReceiverAndGeneration() {
        assertEquals(0L, read(row(42)).receivedSince(first, line.id))
        assertEquals(5L, read(row(47L)).receivedSince(first, line.id))
        assertFalse(first.relayConfirmed)
        assertNull(read(row(47)).receivedSince(first, "missing"))
        assertNull(read(row(47, "b")).receivedSince(first, line.id))
        assertNull(read(row(47, source = 101)).receivedSince(first, line.id))
        assertNull(ForwardedRtpReception(listOf(mic()), listOf(row(47))).receivedSince(first, line.id))
    }

    @Test fun missingAmbiguousOrInvalidSamplesRemainUnknown() {
        assertNull(read().receivedSince(first, line.id))
        assertNull(read(row(43), row(44)).receivedSince(first, line.id))
        for (value in listOf(0, -1, 43.5, Double.NaN, Double.POSITIVE_INFINITY, Long.MAX_VALUE))
            assertNull(read(row(value)).receivedSince(first, line.id))
        for (changed in listOf("kind" to "video", "isRemote" to true, "mid" to "0")) {
            val invalid = row(43).copy(members = row(43).members + changed)
            assertNull(read(invalid).receivedSince(first, line.id))
        }
        val local = ForwardedRtpLine("mine", "5", "me", "mic", true)
        val a = ForwardedRtpReception(listOf(local), listOf(row(47)))
        assertNull(a.receivedSince(a, local.id))
    }
}
