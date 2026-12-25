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
        // So was the last of them, but only soon after it came. The rest were well.
        assertEquals(1, shown(0, 0, 0, 2880, 2880).last())
        assertEquals(listOf(8, 8, 8, 9, 9), everyFifth(shown(*LongArray(25))))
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

    /** Five people's sound and pictures, second by second: of whose picture how
     * many packets came and how many are missing. */
    private inner class Call(private val heard: Int = 3, private val kind: String = "camera") {
        private val people = listOf("a", "b", "c", "d", "e")
        private val senders = people.flatMap { listOf("mic $it" to it, "camera $it" to it) }.toMap()
        private val got = IntArray(5)
        private val lost = IntArray(5)
        private var n = 0
        private var concealed = 0
        val page = ForwardedRtpGallery()
        val shown get() = page.page(people).size
        init { page.page(people) }
        fun second(made: Int, pictures: List<Pair<Int, Int>>): Int {
            n++
            concealed += made * 960
            pictures.forEachIndexed { i, (came, missing) -> got[i] += came; lost[i] += missing }
            val sound = people.map { CallRouteStat("sound $it", "inbound-rtp", mapOf("mid" to "mic $it", "kind" to "audio",
                "packetsReceived" to n * 50, "packetsLost" to 0, "totalSamplesReceived" to n * 48_000, "concealedSamples" to concealed)) }
            val picture = people.mapIndexed { i, it -> CallRouteStat("picture $it", "inbound-rtp", mapOf("mid" to "camera $it", "kind" to "video",
                "packetsReceived" to got[i], "packetsLost" to lost[i])) }
            page.sample(n * 1000L, people.take(heard).mapTo(mutableSetOf()) { "mic $it" }, sound + picture, senders,
                if (kind == "camera") people.mapTo(mutableSetOf()) { "camera $it" } else emptySet())
            return shown
        }
        /** With room for so many pictures. Whether that was too few. */
        fun narrow(fits: Int, made: Int): Boolean {
            val cameras = shown
            val came = Math.round(28.0 * minOf(1.0, fits.toDouble() / cameras)).toInt()
            second(if (cameras > fits) made else 0, List(cameras) { came to 28 - came })
            return cameras > fits
        }
    }

    @Test fun lostPicturesLeaveAsManyCamerasAsThereIsRoomForThoughSoundIsSentAgain() {
        val call = Call()
        // Too little is missing from any voice to say so by itself.
        repeat(12) { call.narrow(2, 1) }
        assertEquals(2, call.shown)
        assertTrue((1..60).count { call.narrow(2, 1) } <= 8)
        assertTrue(call.shown >= 2)
    }

    @Test fun aNumberThatWasTooManyIsTriedLessOftenAndAllComeSoonAfterTheConnectionIsWhole() {
        for (made in listOf(1, 5)) for (fits in 1..4) {
            val call = Call()
            assertTrue((1..75).count { call.narrow(fits, made) } <= 14)
            assertTrue((1..300).count { call.narrow(fits, made) } <= 30)
            var took = 0
            while (call.shown < 5 && took < 100) { call.narrow(5, made); took++ }
            assertTrue(took <= 45)
            assertEquals(0, (1..60).count { call.narrow(5, made) })
            assertEquals(5, call.shown)
        }
    }

    @Test fun picturesOfSeveralPeopleAreJudgedTogetherAndANumberThatWasWellStaysAllowed() {
        val call = Call()
        fun second(made: Int, vararg lost: Int) = call.second(made, lost.map { 20 to it })
        repeat(12) { second(0, 0, 0, 0, 0, 0) }
        // Every second another one looks well by itself.
        assertEquals(5, second(0, 9, 0, 7, 8, 6))
        assertEquals(3, second(0, 0, 9, 7, 9, 8))
        repeat(4) { second(0, 0, 0, 0) }
        assertEquals(5, second(0, 0, 0, 0))
        // Soon after there were more, voices suffer and far too little comes.
        second(0, 0, 0, 0, 0, 0)
        second(5, 90, 90, 90, 90, 90)
        assertEquals(1, second(5, 90, 90, 90, 90, 90))
        repeat(4) { second(0, 0) }
        assertEquals(3, second(0, 0))
    }

    @Test fun aCameraThatIsBeingTriedIsTakenBackAfterOneBadSecondAndFewerAreGivenTimeToArrive() {
        fun Call.second(made: Int, came: Int) = second(made, List(came) { 20 to 0 })
        val call = Call()
        // A page that was just opened gets two.
        assertEquals(listOf(5, 5, 1), listOf(call.second(0, 5), call.second(5, 5), call.second(5, 5)))
        // All of them still come for a while, and voices are no better for it.
        assertEquals(listOf(1, 1, 1), listOf(call.second(5, 5), call.second(5, 5), call.second(5, 2)))
        while (call.shown < 2) call.second(0, call.shown)
        call.second(0, 2)
        assertEquals(1, call.second(5, 2))
        // It does not wait for ever, nor when no more come than were chosen.
        repeat(5) { assertEquals(1, call.second(5, 3)) }
        assertEquals(0, call.second(5, 3))
        val other = Call()
        assertEquals(listOf(5, 5, 1, 1, 0), listOf(0, 5, 5, 5, 5).map { other.second(it, minOf(other.shown, 5)) })
    }

    @Test fun whatACameraThatWasTriedLeftBehindIsNotBlamedOnTheNumberBefore() {
        val page = ForwardedRtpGallery()
        val people = listOf("a", "b", "c")
        val senders = people.flatMap { listOf("mic $it" to it, "camera $it" to it) }.toMap()
        val got = IntArray(3)
        val lost = IntArray(3)
        var concealed = 0
        var n = 0
        var now = 2
        page.page(people.take(2))
        fun second(made: Int, missing: Int = 0, open: Int = 3): Int {
            n++
            concealed += made * 960
            for (i in 0 until now) { got[i] += 20; lost[i] += missing }
            val sound = CallRouteStat("sound", "inbound-rtp", mapOf("mid" to "mic a", "kind" to "audio",
                "packetsReceived" to n * 50, "packetsLost" to 0, "totalSamplesReceived" to n * 48_000, "concealedSamples" to concealed))
            val pictures = people.mapIndexed { i, it -> CallRouteStat("picture $it", "inbound-rtp", mapOf("mid" to "camera $it", "kind" to "video",
                "packetsReceived" to got[i], "packetsLost" to lost[i])) }
            page.sample(n * 1000L, setOf("mic a"), pictures + sound, senders, people.mapTo(mutableSetOf()) { "camera $it" })
            return page.page(people.take(open)).size.also { now = it }
        }
        repeat(12) { second(0, open = 2) }
        repeat(2) { second(0) }
        assertEquals(2, second(1, 8))
        assertEquals(listOf(2, 1), listOf(second(5), second(5)))
        assertEquals(2, List(5) { second(0) }.last())
    }

    @Test fun picturesSayNothingOfTheConnectionWhenOneSendsBadlyACameraReturnsOrNobodyIsHeard() {
        val well = List(5) { 28 to 0 }
        val holes = List(5) { 14 to 14 }
        val one = Call()
        repeat(20) { assertEquals(5, one.second(0, holes.take(1) + well.drop(1))) }
        val two = Call()
        repeat(20) { assertEquals(5, two.second(0, holes.take(2) + well.drop(2))) }
        // Two seconds of nothing, then the gap in the numbers is reported as loss.
        val back = Call()
        repeat(6) {
            back.second(0, well)
            back.second(0, List(5) { 0 to 0 })
            assertEquals(5, back.second(0, List(5) { 20 to 60 }))
        }
        val screens = Call(kind = "screen")
        repeat(20) { assertEquals(5, screens.second(0, holes)) }
        val silent = Call(heard = 0)
        repeat(20) { assertEquals(5, silent.second(0, holes)) }
        // Five still come after the change to two.
        val slow = Call()
        repeat(2) { slow.second(0, well) }
        slow.second(0, List(5) { 11 to 17 })
        repeat(3) { assertEquals(2, slow.second(0, List(5) { 11 to 17 })) }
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
