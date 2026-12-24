package dev.forgesworn.kithmoot.media

import kotlin.test.*

class ForwardedRtpUploadTest {
    private val upload = ForwardedRtpUpload().also { it.bind("microphone", "camera") }
    private val normal = SpeechCamera()
    private fun report(n: Int, lost: Long, track: String, time: Long? = n * 2000L, packets: Long = n * 100L) = listOf(
        CallRouteStat("source", "media-source", mapOf("kind" to "audio", "trackIdentifier" to track), n * 2000L),
        CallRouteStat("sender", "outbound-rtp", mapOf("kind" to "audio", "mediaSourceId" to "source",
            "packetsSent" to packets), n * 2000L),
        CallRouteStat("feedback", "remote-inbound-rtp", mapOf("kind" to "audio",
            "localId" to "sender", "packetsLost" to lost), time),
    )
    private fun poll(n: Int, lost: Long, track: String = "microphone") =
        upload.sample(upload.source, n * 2000L, report(n, lost, track))

    @Test fun fortyMillisecondMicStaysLiveAt25PacketsPerSecondAndStillProtectsSlowSpeech() {
        val paired = ForwardedRtpUpload(40).also { it.bind("microphone", "camera") }
        fun send(n: Int, packets: Long) {
            val sample = report(n, 0, "microphone", packets = packets)
            for (path in listOf(upload, paired)) path.sample(path.source, n * 2000L, sample)
        }
        for (n in 0..4) send(n, 50L * n)
        assertTrue(upload.camera(normal).paused)
        assertEquals(normal, paired.camera(normal))
        for (n in 5..8) send(n, 200L + 20L * (n - 4))
        assertTrue(paired.camera(normal).paused)
    }

    @Test fun longerPacketDurationDoesNotSuppressLossProtection() {
        val path = ForwardedRtpUpload(60).also { it.bind("microphone", "camera") }
        fun read(n: Int, lost: Long) =
            path.sample(path.source, n * 2000L, report(n, lost, "microphone", packets = n * 33L))
        for (n in 0..4) read(n, 0)
        assertEquals(normal, path.camera(normal))
        for (n in 5..7) read(n, (n - 4) * 6L)
        assertTrue(path.camera(normal).paused)
    }

    @Test fun onlyFreshMicReportsCanReduceOrRestoreVideo() {
        for (n in 0..2) poll(n, n * 10L, "presentation-sound")
        assertNull(upload.reportedLoss)
        assertEquals(normal, upload.camera(normal))
        poll(3, 0)
        poll(4, 6)
        assertEquals(SpeechLimit.LOW, upload.camera(normal).limit)
        assertEquals(ForwardedPresentationBudget(800_000, 4), upload.presentation())
        poll(5, 12)
        assertEquals(12L, upload.reportedLoss)
        assertTrue(upload.camera(normal).paused)
        assertEquals(ForwardedPresentationBudget(400_000, 2), upload.presentation())
        for (n in 6..10) upload.sample(upload.source, n * 2000L, report(n, 12, "microphone", 10_000L))
        assertTrue(upload.camera(normal).paused)
        upload.sample(upload.source, 22_000L, report(11, 12, "microphone", null))
        assertNull(upload.reportedLoss)
        poll(12, 12)
        for (n in 13..17) poll(n, 12)
        assertEquals(SpeechCamera(limit = SpeechLimit.LOW), upload.camera(normal))
        for (n in 18..22) poll(n, 12)
        assertEquals(SpeechLimit.MEDIUM, upload.camera(normal).limit)
        assertEquals(SpeechLimit.LOW, upload.camera(SpeechCamera(limit = SpeechLimit.LOW)).limit)
        assertEquals(ForwardedPresentationBudget(1_600_000, 8), upload.presentation())
        for (n in 23..27) poll(n, 12)
        assertEquals(normal, upload.camera(normal))
        assertTrue(upload.camera(SpeechCamera(paused = true)).paused)
        assertEquals(ForwardedPresentationBudget(2_500_000, 12), upload.presentation())
    }

    @Test fun aMicHandoverDiscardsLateStatsAndPreservesThePauseOnReturn() {
        poll(0, 0)
        poll(1, 7)
        poll(2, 14)
        val old = upload.source
        upload.bind(null, "camera")
        assertEquals(normal, upload.camera(normal))
        assertEquals(12, upload.presentation().fps)
        upload.bind("microphone", "new-camera")
        for (n in 3..9) upload.sample(old, n * 2000L, report(n, 14, "microphone"))
        assertNull(upload.reportedLoss)
        assertTrue(upload.camera(normal).paused)
        for (n in 10..14) poll(n, 14)
        assertTrue(upload.camera(normal).paused)
        poll(15, 14)
        assertFalse(upload.camera(normal).paused)
        assertEquals(SpeechLimit.LOW, upload.camera(normal).limit)
    }

    @Test fun aSecondPollInTheSameWindowCannotDecideForTheNextWindow() {
        poll(0, 0)
        poll(1, 7)
        upload.sample(upload.source, 2100L, report(2, 14, "microphone"))
        assertFalse(upload.camera(normal).paused)
        assertEquals(7L, upload.reportedLoss)
        poll(2, 14)
        assertTrue(upload.camera(normal).paused)
    }

    @Test fun screenMotionIsReducedEvenForAnAudioOnlyPresenter() {
        upload.bind("microphone", null)
        for (n in 0..2) poll(n, n * 8L)
        assertTrue(upload.pressure.paused)
        assertEquals(2, upload.presentation().fps)
        upload.bind("microphone", "new-camera")
        assertTrue(upload.camera(normal).paused)
    }
}
