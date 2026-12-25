package dev.forgesworn.kithmoot.media

import kotlin.test.*

class ForwardedRtpGalleryTest {
    private val gallery = ForwardedRtpGallery()
    private val cameras = (1..9).map { "camera$it" }
    private val audible = (1..33).map { "mid$it" }.toSet()
    @Test fun pageThroughThirtyOneOtherPublishersWithTwoSharesAndAnOptionalPin() {
        val lines = (0..31).flatMap { i ->
            fun slot(role: String) = ForwardedRtpLine("$role$i", "$role$i", "device$i", role, i == 0)
            listOf(slot("mic"), slot("camera")) +
                if (i in 1..2) listOf(slot("screen-audio"), slot("screen")) else emptyList()
        }
        val remote = (1..31).map { "camera$it" }
        for (size in listOf(1, 4, 9)) {
            val count = forwardedCameraPage(lines, 0, size).count
            assertEquals((31 + size - 1) / size, count)
            assertEquals(remote, (0 until count).flatMap { forwardedCameraPage(lines, it, size).ids })
            val pin = remote.last()
            val pages = forwardedCameraPage(lines, 0, size, pin).count
            val visible = (0 until pages).flatMap {
                val page = forwardedCameraPage(lines, it, size, pin)
                assertTrue(page.ids.size <= size)
                assertEquals(pin, page.ids.first())
                gallery.page(page.ids).drop(1)
            }
            assertEquals(if (size == 1) emptyList() else remote.dropLast(1), visible)
            assertFails { forwardedCameraPage(lines, pages, size, pin) }
        }
        for (pin in listOf("mic1", "camera0", "screen1", "screen-audio2", "old")) {
            assertFails { forwardedCameraPage(lines, 0, 4, pin) }
        }
        for (size in listOf(0, 10)) assertFails { forwardedCameraPage(lines, 0, size) }
        assertFails { forwardedCameraPage(lines, -1, 4) }
        assertFails { forwardedCameraPage(lines + lines, 0, 4) }
        assertEquals(emptyList(), forwardedCameraPage(emptyList(), 0, 4).ids)
    }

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
                "concealedSamples" to loss,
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

    @Test fun aTroubledConnectionReducesThenRestoresCamerasIndividually() {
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

    /** How many cameras there are after each of these seconds. */
    private fun shown(vararg lost: Long) = lost.map { tick(it); gallery.page(cameras).size }

    private fun everyFifth(rows: List<Int>) = rows.filterIndexed { i, _ -> i % 5 == 4 }

    @Test fun aPageThatWasWellComesBackInOneStepAndTroubleSoonAfterMeansTooMany() {
        assertEquals(9, shown(*LongArray(12)).last())
        assertEquals(listOf(9, 1), shown(2880, 2880))
        assertEquals(listOf(1, 1, 1, 1, 9), shown(*LongArray(5)))
        // All of them at once were too many for this connection.
        assertEquals(1, shown(0, 0, 0, 2880, 2880).last())
        assertEquals((2..9).toList(), everyFifth(shown(*LongArray(40))))
        // So was the last of them, but only soon after it came.
        assertEquals(1, shown(0, 0, 0, 2880, 2880).last())
        assertEquals((2..9).toList(), everyFifth(shown(*LongArray(40))))
        assertEquals(1, shown(*LongArray(12), 2880, 2880).last())
        assertEquals(9, shown(*LongArray(5)).last())
    }

    @Test fun troubleThatLastsOrComesPartOfTheWayUpIsNoShortHoldUp() {
        shown(*LongArray(12))
        assertEquals(listOf(9, 1, 1, 0), shown(2880, 2880, 2880, 2880))
        assertEquals(listOf(1, 2, 3), everyFifth(shown(*LongArray(15))))
        assertEquals(1, shown(2880, 2880).last())
        assertEquals(listOf(2, 3), everyFifth(shown(*LongArray(10))))
    }

    @Test fun aPageShorterThanTheLimitCountsAsWholeAndALongerOneStartsAfresh() {
        fun shown(people: Int, vararg lost: Long) = lost.map { tick(it); gallery.page(cameras.take(people)).size }
        shown(5, *LongArray(12))
        assertEquals(listOf(5, 1, 1, 1, 1, 1, 5), shown(5, 2880, 2880, *LongArray(5)))
        shown(2, *LongArray(12))
        assertEquals(5, shown(5, 0).last())
        assertEquals(2, shown(5, 2880, 2880, *LongArray(5)).last())
    }

    @Test fun aListenerWhoseOwnConnectionIsWellKeepsTheCamerasWhoeverElseHasABadOne() {
        val senders = (1..5).flatMap { listOf("mic$it" to "device$it", "camera$it" to "device$it") }.toMap()
        fun listen(heard: Set<String>, late: Boolean = false, lost: (String) -> Int): List<Int> {
            val page = ForwardedRtpGallery()
            return (1..8).mapNotNull { n ->
                val rows = senders.keys.map { mid ->
                    val missing = if (late) 0 else lost(mid)
                    CallRouteStat("in-$mid", "inbound-rtp", mapOf("mid" to mid, "kind" to if (mid.startsWith("mic")) "audio" else "video",
                        "packetsReceived" to n * (50 - missing), "packetsLost" to n * missing,
                        "totalSamplesReceived" to n * 48_000, "concealedSamples" to n * lost(mid) * 960))
                }
                if (page.sample(n * 1000L, heard, rows, senders)) page.page(cameras).size else null
            }
        }
        val theirs = { mid: String -> if (mid.endsWith("1")) 8 else 0 }
        // Heard among others, beside one other, and alone with everybody else muted.
        for (heard in listOf(setOf("mic1", "mic2", "mic3", "mic4"), setOf("mic1", "mic2"), setOf("mic1"))) {
            assertEquals(emptyList(), listen(heard, lost = theirs))
            // The same loss everywhere is ours.
            assertEquals(listOf(1, 0), listen(heard) { 8 })
        }
        // Lateness says whose it is only beside somebody else who is heard.
        assertEquals(emptyList(), listen(setOf("mic1", "mic2"), late = true, lost = theirs))
        assertEquals(listOf(1, 0), listen(setOf("mic1"), late = true, lost = theirs))
    }

    @Test fun aPageGrowsAgainBesideSomebodyWhoseUploadStaysBad() {
        val mids = setOf("a", "b", "c")
        var n = 0
        val total = mutableMapOf<String, Int>()
        fun step(vararg lost: Int): Boolean {
            n++
            return gallery.sample(n * 1000L, mids, mids.mapIndexed { i, mid ->
                CallRouteStat("in-$mid", "inbound-rtp", mapOf("mid" to mid, "kind" to "audio", "totalSamplesReceived" to n * 48_000,
                    "concealedSamples" to total.merge(mid, lost[i] * 960, Int::plus)))
            })
        }
        step(0, 0, 0)
        assertFalse(step(20, 5, 5))
        assertTrue(step(20, 5, 5))
        assertEquals(1, gallery.page(cameras).size)
        repeat(40) { step(20, 0, 0) }
        assertEquals(cameras, gallery.page(cameras))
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
