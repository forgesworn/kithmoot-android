package dev.forgesworn.kithmoot.media

import kotlin.test.*

class ForwardedRtpGalleryTest {
    private val gallery = ForwardedRtpGallery()
    private val cameras = (1..9).map { "camera$it" }
    private val audible = (1..33).map { "mid$it" }.toSet()
    @Test fun diagnosticsCanRefreshWithoutAdvancingTheCameraController() {
        val line = ForwardedRtpLine("speaker", "a", "peer", "mic", false)
        val mids = setOf(line.mid)
        fun read(t: Long): Boolean {
            val stats = listOf(CallRouteStat("rx", "inbound-rtp", mapOf(
                "mid" to line.mid, "kind" to "audio", "totalSamplesReceived" to t * 48,
                "concealedSamples" to t * 6, "totalAudioEnergy" to t.toDouble(),
            )))
            val changed = gallery.sample(t, mids, stats)
            assertEquals(t.toDouble(), gallery.countersFor(listOf(line), mids).getValue(line.id).energy)
            return changed
        }
        for (t in 1000L..2700L step 100L) assertFalse(read(t))
        assertTrue(read(2800))
        assertEquals(1, gallery.page(listOf("x", "y")).size)
    }

    private var time = 0L
    private var loss = 0L
    private fun tick(
        lost: Long = 0, missing: String? = null, elapsed: Long = 1000,
        mutate: (CallRouteStat) -> CallRouteStat = { it },
    ): Boolean {
        time += elapsed
        loss += lost
        val rows = audible.filter { it != missing }.map { mid ->
            val stat = CallRouteStat("stream-$mid", "inbound-rtp", mapOf(
                "mid" to mid, "kind" to "audio", "totalSamplesReceived" to time * 48,
                "concealedSamples" to if (mid == "mid31") loss else 0L,
            ))
            if (mid == "mid1") mutate(stat) else stat
        }
        return gallery.sample(time, audible, rows)
    }
    private fun reduce() {
        assertFalse(tick())
        assertFalse(tick(2880))
        assertTrue(tick(2880))
        assertEquals(listOf("camera1"), gallery.page(cameras))
    }

    @Test fun repeatedTransportLossReducesThePageEvenWithNoConcealedSamples() {
        var good = 0L
        var dropped = 0L
        fun report(received: Int, missing: Int): Boolean {
            good += received
            dropped += missing
            return tick { it.copy(members = it.members + mapOf(
                "packetsReceived" to good, "packetsLost" to dropped,
            )) }
        }
        assertFalse(report(50, 0))
        repeat(3) { assertFalse(report(28, 2)) }
        assertFalse(report(40, 10))
        assertFalse(report(52, -2))
        assertFalse(report(40, 10))
        assertTrue(report(40, 10))
        assertEquals(1, gallery.page(cameras).size)
        assertFalse(report(40, 10))
        assertTrue(report(40, 10))
        assertTrue(gallery.page(cameras).isEmpty())
        repeat(4) { assertFalse(report(50, 0)) }
        assertTrue(report(50, 0))
        assertEquals(1, gallery.page(cameras).size)
    }

    @Test fun packetCountersAloneCannotProveProgressOrCountConcealmentTwice() {
        repeat(5) {
            assertFalse(tick { it.copy(members = it.members + mapOf(
                "packetsReceived" to time * 47 / 1000, "packetsLost" to time * 2 / 1000,
                "concealedSamples" to time * 1920 / 1000,
            )) })
        }
        repeat(4) {
            assertFalse(tick { it.copy(members = it.members - "totalSamplesReceived" + mapOf(
                "packetsReceived" to time * 40 / 1000, "packetsLost" to time * 10 / 1000,
            )) })
        }
        assertEquals(cameras, gallery.page(cameras))
    }

    @Test fun oneTroubledOffPageSpeakerReducesThenRestoresCamerasIndividually() {
        assertEquals(cameras, gallery.page(cameras))
        reduce()
        assertFalse(tick(2880))
        assertTrue(tick(2880))
        assertTrue(gallery.page(cameras).isEmpty())
        for (count in 1..9) {
            repeat(4) { assertFalse(tick()) }
            assertTrue(tick())
            assertEquals(cameras.take(count), gallery.page(cameras))
        }
        repeat(5) { assertFalse(tick()) }
    }

    @Test fun missingSourcesDoNotMaskAnAudibleProblemOrRestorePictures() {
        assertFalse(tick())
        assertFalse(tick(3000, missing = "mid1"))
        assertTrue(tick(3000, missing = "mid1"))
        repeat(7) { assertFalse(tick(missing = "mid1")) }
        assertEquals(1, gallery.page(cameras).size)
        assertFalse(tick())
        repeat(4) { assertFalse(tick()) }
        assertTrue(tick())
        assertEquals(2, gallery.page(cameras).size)
    }

    @Test fun aggregateRecoveryAllowsOccasionalLossButRepeatedOrRestartedCountersCannotRestore() {
        reduce()
        repeat(4) { assertFalse(tick()) }
        assertFalse(tick(elapsed = 0))
        assertFalse(tick { it.copy(id = "other") })
        repeat(5) { assertFalse(tick()) }
        assertFalse(tick(elapsed = 7000))
        repeat(4) { assertFalse(tick(960)) }
        assertTrue(tick(960))
        assertEquals(2, gallery.page(cameras).size)
    }

    @Test fun idleNegativeAndFractionalCountersAreNotHealthEvidence() {
        reduce()
        for (count in listOf(0.0, -1.0, 0.5, Double.POSITIVE_INFINITY, Double.NaN)) {
            repeat(6) {
                assertFalse(tick { it.copy(members = it.members + ("totalSamplesReceived" to count)) })
            }
        }
        assertEquals(1, gallery.page(cameras).size)
    }

    @Test fun subscriptionsUseOnlyTheCurrentPageAndIncreaseOncePerChange() {
        val selected = gallery.selection("current-label", gallery.page(cameras))!!
        assertEquals("current-label", selected.label)
        assertEquals(1L, selected.sequence)
        assertNull(gallery.selection("current-label", cameras))
        reduce()
        val pinned = listOf("pinned", "next")
        val change = gallery.selection("current-label", gallery.page(pinned))!!
        assertEquals(2L, change.sequence)
        assertEquals(listOf("pinned"), change.ids)
        assertFails { gallery.page(cameras + "ten") }
        assertFails { gallery.page(listOf("alias", "alias")) }
        assertFails { gallery.selection("current-label", cameras) }
    }

    @Test fun feedbackOnlyIncludesMonitoredInboundSoundAndRequiresOneMatchingReport() {
        val lines = listOf(
            ForwardedRtpLine("speaker", "a", "peer", "mic", false),
            ForwardedRtpLine("share", "b", "peer", "screen-audio", false),
            ForwardedRtpLine("out", "c", "self", "mic", true),
            ForwardedRtpLine("camera", "d", "peer", "camera", false),
        )
        val mids = lines.map { it.mid }.toSet()
        val stats = mids.map { mid -> CallRouteStat("rx-$mid", "inbound-rtp", mapOf(
            "mid" to mid, "kind" to "audio", "totalSamplesReceived" to 48000L,
            "concealedSamples" to 960L, "totalAudioEnergy" to if (mid == "a") 0.1 else Double.NaN,
        )) }
        gallery.sample(1000, mids, stats)
        val counts = gallery.countersFor(lines, mids)
        assertEquals(setOf("speaker", "share"), counts.keys)
        assertEquals(0.1, counts.getValue("speaker").energy)
        assertNull(counts.getValue("share").energy)
        assertTrue(gallery.countersFor(lines, emptySet()).isEmpty())
        gallery.sample(2000, mids, stats + stats.first())
        assertEquals(setOf("share"), gallery.countersFor(lines, mids).keys)
        assertFalse(gallery.sample(2050, mids, stats))
        assertEquals(counts.keys, gallery.countersFor(lines, mids).keys)
        assertFalse(gallery.sample(2100, mids, emptyList()))
        assertTrue(gallery.countersFor(lines, mids).isEmpty())
        assertFalse(gallery.sample(2150, mids, stats + stats.first()))
        assertEquals(setOf("share"), gallery.countersFor(lines, mids).keys)
    }
}
