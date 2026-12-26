package dev.forgesworn.kithmoot.media

import kotlin.test.*

class SpeechPriorityTest {
    private val policy = SpeechPriority()
    private val a = Any()
    private val b = Any()
    private val peers = mapOf("A" to a, "B" to b)
    private fun audio(i: Int, sent: Long = 100L * i, lost: Long = 0, at: Long = 2_000L * i,
                      video: Long? = null, target: Double = 40_000.0, ptime: Int? = 20) =
        SpeechReport("mic", 2_000L * i, sent, ptime, SpeechReport.Loss("rtcp", at, lost),
            video?.let { SpeechReport.Camera("cam", i * 2_000L, it, target) })

    private fun poll(i: Int, first: SpeechReport = audio(i), second: SpeechReport = audio(i)) =
        policy.sample(i * 2_000L, peers, mapOf("A" to first, "B" to second), true)

    @Test fun protectsOnlyTheLossyPeerAndRemembersUntilItLeaves() {
        poll(0)
        assertTrue(poll(1, audio(1, lost = 5)).isEmpty())
        assertTrue(poll(2, audio(2, lost = 10, at = 2_000)).isEmpty())
        val pause = mapOf("A" to SpeechPause.CONNECTION)
        assertEquals(pause, poll(3, audio(3, lost = 15)))
        assertTrue(policy.sample(8_000, peers, emptyMap(), false).isEmpty())
        assertEquals(pause, policy.sample(10_000, mapOf("A" to Any()), emptyMap(), true))
        policy.sample(12_000, emptyMap(), emptyMap(), true)
        assertTrue(poll(7).isEmpty())
    }

    @Test fun recoversOnlyTheAffectedCameraAfterFreshHealthySpeech() {
        poll(0)
        poll(1, audio(1, lost = 6))
        assertEquals(SpeechLimit.LOW, policy.limit("A"))
        assertNull(policy.limit("B"))
        for (i in 2..6) assertEquals(mapOf("A" to SpeechPause.CONNECTION), poll(i, audio(i, lost = 12)))
        assertTrue(poll(7, audio(7, lost = 12)).isEmpty())
        assertEquals(SpeechLimit.LOW, policy.limit("A"))
        for (i in 8..12) poll(i, audio(i, lost = 12))
        assertEquals(SpeechLimit.MEDIUM, policy.limit("A"))
        for (i in 13..17) poll(i, audio(i, lost = 12))
        assertNull(policy.limit("A"))
        assertNull(policy.limit("B"))
    }

    @Test fun failedTrialStopsImmediatelyAndDoublesTheCleanWindow() {
        poll(0)
        poll(1, audio(1, lost = 6))
        for (i in 2..7) poll(i, audio(i, lost = 12))
        assertEquals(SpeechLimit.LOW, policy.limit("A"))
        for (i in 8..17) assertEquals(SpeechPause.CONNECTION, poll(i, audio(i, lost = 18))["A"])
        assertTrue(poll(18, audio(18, lost = 18)).isEmpty())
        assertEquals(SpeechLimit.LOW, policy.limit("A"))
    }

    @Test fun relapseAsTheNormalBudgetReturnsStillCountsAsAFailedTrial() {
        poll(0)
        poll(1, audio(1, lost = 6))
        for (i in 2..17) poll(i, audio(i, lost = 12))
        assertNull(policy.limit("A"))
        assertEquals(SpeechPause.CONNECTION, poll(18, audio(18, lost = 18))["A"])
    }

    @Test fun neitherShortIntervalsNorALinkReplacementCanRestoreTheCameraEarly() {
        poll(0)
        poll(1, audio(1, lost = 6))
        poll(2, audio(2, lost = 12))
        for (i in 3..10) {
            val timestamp = 4_000L + (i - 2) * 500L
            assertEquals(SpeechPause.CONNECTION, poll(i, audio(i, lost = 12, at = timestamp))["A"])
        }
        val newOwners = mapOf("A" to Any())
        for (i in 11..15) {
            assertEquals(SpeechPause.CONNECTION, policy.sample(i * 2_000L, newOwners, mapOf("A" to audio(i)), true)["A"])
        }
        assertTrue(policy.sample(32_000L, newOwners, mapOf("A" to audio(16)), true).isEmpty())
        assertEquals(SpeechLimit.LOW, policy.limit("A"))
    }

    @Test fun staleRepeatedMissingAndResetReportsCannotRestoreVideo() {
        poll(0)
        poll(1, audio(1, lost = 6))
        for (i in 2..6) poll(i, audio(i, lost = 12))
        for (i in 7..11) assertEquals(SpeechPause.CONNECTION, poll(i, audio(i, lost = 12, at = 12_000))["A"])
        for (i in 12..16) assertEquals(SpeechPause.CONNECTION, poll(i, audio(i, lost = 12))["A"])
        poll(17, audio(17).copy(loss = null))
        for (i in 18..22) assertEquals(SpeechPause.CONNECTION, poll(i, audio(i, lost = 12))["A"])
        for (i in 23..27) assertEquals(SpeechPause.CONNECTION, poll(i, audio(i, lost = 1))["A"])
        assertTrue(poll(28, audio(28, lost = 1)).isEmpty())
    }

    /** Calls with one other person: [lost] more packets in each report. */
    private inner class Two(private val room: Double?, private val policy: SpeechPriority = SpeechPriority()) {
        private var lost = 0L
        fun poll(i: Int, more: Long, estimate: Double? = room): Map<String, SpeechPause> {
            lost += more
            return policy.sample(i * 2_000L, mapOf("A" to a), mapOf("A" to audio(i, lost = lost).copy(room = estimate)), true)
        }
        val limit get() = policy.limit("A")
        init { poll(0, 0) }
    }

    @Test fun givesTwoPeopleTheFullPictureBackWhenACutLeavesTheLossAsItWas() = with(Two(4_000_000.0)) {
        poll(1, 6)
        poll(2, 6)
        assertEquals(SpeechLimit.LOW, limit)
        for (i in 3..150) {
            // The link loses the same few packets for the rest of the call.
            assertTrue(poll(i, 5L + i % 3).isEmpty())
            if (i >= 4) assertNull(limit)
        }
    }

    @Test fun doesNotCutASettledPictureForOneGap() = with(Two(4_000_000.0)) {
        for (i in 1..100) {
            assertTrue(poll(i, if (i % 15 == 1) 15 else 0).isEmpty())
            assertNull(limit)
        }
    }

    @Test fun keepsACutThatClearsTheSoundStepsBackUpAndCutsAgainAtOnce() = with(Two(860_000.0)) {
        poll(1, 8); poll(2, 8)
        for (i in 3..7) poll(i, 0)
        assertEquals(SpeechLimit.MEDIUM, limit)
        for (i in 8..12) poll(i, 0)
        assertNull(limit)
        // The whole picture fills the link again: this is not a gap, and not left alone.
        poll(13, 8)
        assertEquals(SpeechLimit.LOW, limit)
    }

    @Test fun stepsBackUpWithTheLossThatACutWhichHelpedLeftBehind() = with(Two(4_000_000.0)) {
        poll(1, 10); poll(2, 10)
        for (i in 3..8) poll(i, 3)
        assertEquals(SpeechLimit.MEDIUM, limit)
        for (i in 9..13) poll(i, 3)
        assertNull(limit)
    }

    @Test fun pausesForTwoPeopleOnlyWhereAReducedCameraCanStillBeInTheWay() {
        // At once where the estimate says the link is small, after a verdict where there is none.
        for ((bad, room) in listOf(2 to 140_000.0, 4 to null)) with(Two(room)) {
            for (i in 1..7) poll(i, 0)
            for (i in 1 until bad) assertTrue(poll(7 + i, 16).isEmpty())
            assertEquals(SpeechPause.CONNECTION, poll(7 + bad, 16)["A"])
            for (i in 1..4) assertEquals(SpeechPause.CONNECTION, poll(7 + bad + i, 0)["A"])
            assertTrue(poll(12 + bad, 0).isEmpty())
            assertEquals(SpeechLimit.LOW, limit)
        }
    }

    @Test fun goesByTheEstimateFromBeforeTheCutWhichACutCameraPullsDown() = with(Two(null)) {
        poll(1, 6, 4_000_000.0); poll(2, 6, 4_000_000.0)
        assertEquals(SpeechLimit.LOW, limit)
        for (i in 3..8) assertTrue(poll(i, 6, 200_000.0).isEmpty())
        assertNull(limit)
    }

    @Test fun doesNotWaitForASecondBadReportOnATightLink() = with(Two(720_000.0)) {
        for (i in 1..7) poll(i, 0)
        poll(8, 8)
        assertEquals(SpeechLimit.LOW, limit)
    }

    @Test fun doesNotTrustTheEstimateAsACallBeginsWhenItIsLowOnEveryLink() = with(Two(null)) {
        poll(1, 6, 380_000.0)
        assertNull(limit)
        poll(2, 6, 1_900_000.0)
        assertEquals(SpeechLimit.LOW, limit)
        for (i in 3..12) assertTrue(poll(i, 6, 700_000.0).isEmpty())
        assertNull(limit)
    }

    @Test fun leavesTheCameraAloneForAnHourOfSteadyLossAfterItsOneTrial() = with(Two(4_000_000.0)) {
        for (i in 1..1800) {
            assertTrue(poll(i, listOf(5L, 3, 8, 6, 2, 7, 4)[i % 7]).isEmpty())
            if (i > 6) assertNull(limit)
        }
    }

    @Test fun sendsTheCameraAgainWhenEvenAPauseDoesNotHelp() = with(Two(null)) {
        for (i in 1..3) poll(i, 6)
        assertEquals(SpeechPause.CONNECTION, poll(4, 6)["A"])
        poll(5, 6)
        assertTrue(poll(6, 6).isEmpty())
        assertNull(limit)
    }

    @Test fun judgesACutWithoutTheFirstReportWhichReachesBackToBeforeIt() = with(Two(4_000_000.0)) {
        for (i in 1..3) poll(i, 16)
        poll(4, 0)
        assertEquals(SpeechLimit.LOW, limit)
    }

    @Test fun triesAgainOnceTheLossHasDoubledForTwoReports() = with(Two(4_000_000.0)) {
        for (i in 1..10) poll(i, 6)
        poll(11, 13); poll(12, 6)
        assertNull(limit)
        poll(13, 13); poll(14, 13)
        assertEquals(SpeechLimit.LOW, limit)
    }

    @Test fun doesNotLetABadStartExcuseALinkThatFillsUpLater() = with(Two(4_000_000.0)) {
        for (i in 1..8) poll(i, 8)
        assertNull(limit)
        for (i in 9..20) poll(i, 0)
        // Ten is not twice eight, but eight is long gone.
        poll(21, 10); poll(22, 10)
        assertEquals(SpeechLimit.LOW, limit)
    }

    @Test fun keepsTheCutForAForwarderWhichCarriesAWholeGroup() = with(Two(4_000_000.0, SpeechPriority(judgeCuts = false))) {
        poll(1, 6)
        assertEquals(SpeechPause.CONNECTION, poll(2, 6)["A"])
        assertEquals(SpeechPause.CONNECTION, poll(3, 6)["A"])
    }

    @Test fun sharedUplinkRestartsOneCameraAtATime() {
        for (i in 0..2) {
            val hot = audio(i, video = i * 30_000L)
            poll(i, hot, hot)
        }
        for (i in 3..6) assertEquals(2, poll(i).size)
        for (i in 7..11) assertEquals(mapOf("B" to SpeechPause.UPLINK), poll(i))
        assertEquals(SpeechLimit.LOW, policy.limit("A"))
        assertTrue(poll(12).isEmpty())
        assertEquals(SpeechLimit.LOW, policy.limit("B"))
    }

    @Test fun staleInvalidAndReplacedCountersCannotCombine() {
        poll(0)
        poll(1, audio(1, lost = 5))
        assertTrue(poll(7, audio(7, lost = 55)).isEmpty())
        assertTrue(poll(8, audio(8, lost = 65)).isEmpty())
        assertTrue(poll(9, audio(9, lost = 500)).isEmpty())
        assertTrue(poll(10, audio(10, lost = 505)).isEmpty())
        assertTrue(policy.sample(22_000, mapOf("A" to Any()), mapOf("A" to audio(11, lost = 510)), true).isEmpty())
    }

    @Test fun requiresMajorityOfSlowMicrophonesAndFiveGoodPolls() {
        poll(0)
        for (i in 1..2) assertTrue(poll(i, audio(i, i * 50L)).isEmpty())
        for (i in 3..4) poll(i, audio(i, i * 50L), audio(i, i * 50L + 100))
        val both = peers.mapValues { SpeechPause.DEVICE }
        for (i in 5..8) assertEquals(both, poll(i, audio(i, i * 100L - 200), audio(i, i * 100L - 100)))
        assertTrue(poll(9).isEmpty())
        for (i in 10..11) poll(i, audio(i, 900), audio(i, 900))
        for (i in 12..25) assertEquals(both, poll(i))
        assertTrue(poll(26).isEmpty())
    }

    @Test fun expiringStatsReleaseTheCameraAndDtxSilenceCannotPauseIt() {
        for (i in 0..2) poll(i, audio(i, 0), audio(i, 0))
        assertEquals(2, policy.sample(10_000, peers, emptyMap(), true).size)
        assertTrue(policy.sample(16_000, peers, emptyMap(), true).isEmpty())
        for (i in 9..15) assertTrue(poll(i, audio(i, 0, ptime = null), audio(i, 0, ptime = null)).isEmpty())
    }

    @Test fun requiresTwoCompleteRoundsOfAggregateOvershootAtTheFloor() {
        fun hot(i: Int) = audio(i, video = i * 30_000L)
        fun cool(i: Int) = audio(i, video = i * 10_000L)
        for (i in 0..2) assertTrue(poll(i, hot(i), cool(i).copy(camera = cool(i).camera!!.copy(target = 40_001.0))).isEmpty())
        assertTrue(poll(3, hot(3), cool(3)).isEmpty())
        assertTrue(poll(4, hot(4), audio(4)).isEmpty())
        for (i in 5..6) assertTrue(poll(i, hot(i), cool(i)).isEmpty())
        assertEquals(peers.mapValues { SpeechPause.UPLINK }, poll(7, hot(7), cool(7)))
        assertEquals(SpeechPause.UPLINK, policy.sample(16_000, mapOf("C" to Any()), emptyMap(), true)["C"])
    }

    @Test fun followsOnlyThePublishedMicrophoneAndCamera() {
        fun stat(id: String, type: String, vararg pairs: Pair<String, Any>) = SpeechStat(id, type, 1234, mapOf(*pairs))
        val stats = listOf(
            stat("screen", "media-source", "kind" to "video", "trackIdentifier" to "display"),
            stat("share", "outbound-rtp", "kind" to "video", "mediaSourceId" to "screen", "bytesSent" to 9999),
            stat("s", "media-source", "kind" to "audio", "trackIdentifier" to "input"),
            stat("a", "outbound-rtp", "mediaType" to "audio", "mediaSourceId" to "s", "packetsSent" to 100, "codecId" to "c"),
            stat("bad", "remote-inbound-rtp", "kind" to "audio", "localId" to "other", "packetsLost" to 98),
            stat("r", "remote-inbound-rtp", "kind" to "audio", "localId" to "a", "packetsLost" to 7),
            stat("v", "media-source", "kind" to "video", "trackIdentifier" to "front"),
            stat("cam", "outbound-rtp", "kind" to "video", "mediaSourceId" to "v", "bytesSent" to 912L, "targetBitrate" to 40000),
        )
        val tracks = SpeechTracks("input", "front")
        val report = assertNotNull(speechReport(stats + stat("c", "codec", "sdpFmtpLine" to "minptime=10;ptime=40"), tracks))
        assertEquals(40, report.packetMs)
        assertEquals(7L, report.loss?.lost)
        assertEquals(912L, report.camera?.bytes)
        assertNull(speechReport(stats, tracks.copy(mic = "off")))
        assertNull(speechReport(stats, tracks.copy(camera = "missing"))?.camera)
        assertNull(speechReport(stats + stat("c", "codec", "sdpFmtpLine" to "usedtx=1"), tracks)?.packetMs)
    }
}
