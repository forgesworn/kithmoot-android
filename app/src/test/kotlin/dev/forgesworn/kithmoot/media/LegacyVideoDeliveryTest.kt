package dev.forgesworn.kithmoot.media

import dev.forgesworn.kithmoot.session.ParticipantTrack
import dev.forgesworn.kithmoot.session.Roles
import dev.forgesworn.kithmoot.support.FakePeerConnection
import kotlinx.coroutines.test.runTest
import java.math.BigInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class LegacyVideoDeliveryTest {

    private class FakeTrack(val id: String, var live: Boolean = true, var enabled: Boolean = true, var shouldReceive: Boolean = true) {
        val eligible: Boolean get() = live && enabled && shouldReceive
    }

    private class FakeSink(val onFrame: () -> Unit)

    private fun testSinks(attached: MutableMap<FakeTrack, MutableList<FakeSink>> = mutableMapOf(), failOn: MutableSet<FakeTrack> = mutableSetOf()) =
        VideoDeliverySinks<FakeTrack, FakeSink>(
            createSink = { onFrame -> FakeSink(onFrame) },
            addSink = { t, s -> if (t in failOn) error("fail"); attached.getOrPut(t) { mutableListOf() } += s },
            removeSink = { t, s -> attached[t]?.remove(s); if (attached[t]?.isEmpty() == true) attached.remove(t) },
        )

    private fun cam(track: FakeTrack, delivered: Long = 0L) = SampledVideoTrack("1", Roles.CAMERA, track, delivered)
    private fun scr(track: FakeTrack, delivered: Long = 0L) = SampledVideoTrack("2", Roles.SCREEN, track, delivered)

    @Test
    fun `inboundVideoFramesDecoded reads video framesDecoded and strictly excludes packets fallback`() {
        val overflow = BigInteger.valueOf(Long.MAX_VALUE).add(BigInteger.ONE)
        val totals = inboundVideoFramesDecoded(
            sequenceOf(
                StatsEntry("inbound-rtp", mapOf("kind" to "audio", "mid" to "0", "packetsReceived" to 500L)),
                StatsEntry("inbound-rtp", mapOf("kind" to "video", "mid" to "1", "framesDecoded" to 42, "packetsReceived" to 90)),
                StatsEntry("inbound-rtp", mapOf("mediaType" to "video", "mid" to "1", "framesDecoded" to BigInteger.valueOf(8L))),
                StatsEntry("inbound-rtp", mapOf("kind" to "video", "mid" to "2", "framesDecoded" to 19.0)),
                StatsEntry("inbound-rtp", mapOf("kind" to "video", "mid" to "3", "packetsReceived" to 120L)),
                StatsEntry("inbound-rtp", mapOf("kind" to "video", "mid" to "4", "framesDecoded" to -1L)),
                StatsEntry("inbound-rtp", mapOf("kind" to "video", "mid" to "5", "framesDecoded" to Double.NaN)),
                StatsEntry("inbound-rtp", mapOf("kind" to "video", "mid" to "5", "framesDecoded" to Double.POSITIVE_INFINITY)),
                StatsEntry("inbound-rtp", mapOf("kind" to "video", "mid" to "5", "framesDecoded" to overflow)),
                StatsEntry("inbound-rtp", mapOf("kind" to "video", "mid" to "6", "framesDecoded" to 30L, "isRemote" to true)),
                StatsEntry("outbound-rtp", mapOf("kind" to "video", "mid" to "7", "framesDecoded" to 30L)),
                StatsEntry("remote-inbound-rtp", mapOf("kind" to "video", "mid" to "8", "framesDecoded" to 30L)),
                StatsEntry("inbound-rtp", mapOf("kind" to "video", "mid" to "", "framesDecoded" to 30L)),
                StatsEntry("inbound-rtp", mapOf("kind" to "video", "framesDecoded" to 30L)),
            ),
        )
        assertEquals(mapOf("1" to 50L, "2" to 19L), totals)
    }

    @Test
    fun `VideoDeliverySinks keys by instance identity, supports disarm and re-arm, and ignores late callbacks`() {
        val attached = mutableMapOf<FakeTrack, MutableList<FakeSink>>()
        val failOn = mutableSetOf<FakeTrack>()
        val sinks = testSinks(attached, failOn)
        val camera1 = FakeTrack("same-id"); val camera2 = FakeTrack("same-id")
        val screen = FakeTrack("scr-1"); val broken = FakeTrack("broken").also { failOn += it }

        sinks.sync(listOf(VideoDeliveryTrack("1", "same-id", camera1)))
        val cameraSink = attached.getValue(camera1).single()
        repeat(5) { cameraSink.onFrame() }

        sinks.sync(listOf(VideoDeliveryTrack("1", "same-id", camera1), VideoDeliveryTrack("2", "scr-1", screen), VideoDeliveryTrack("3", "broken", broken)))
        assertSame(cameraSink, attached.getValue(camera1).single())
        assertFalse(attached.containsKey(broken))
        repeat(3) { attached.getValue(screen).single().onFrame() }
        assertEquals(5L, sinks.snapshot().single { it.mid == "1" }.deliveredFrames)
        assertEquals(3L, sinks.snapshot().single { it.mid == "2" }.deliveredFrames)

        // New track instance with the same ID must detach the old sink so old frames never count.
        sinks.sync(listOf(VideoDeliveryTrack("1", "same-id", camera2), VideoDeliveryTrack("2", "scr-1", screen)))
        assertFalse(attached.containsKey(camera1))
        repeat(10) { cameraSink.onFrame() }
        assertEquals(0L, sinks.snapshot().single { it.mid == "1" }.deliveredFrames)

        sinks.sync(emptyList()); assertFalse(sinks.hasTracks); assertTrue(attached.isEmpty())
        sinks.sync(listOf(VideoDeliveryTrack("1", "same-id", camera2))); assertTrue(sinks.hasTracks); assertEquals(1, attached[camera2]?.size)

        sinks.close(); sinks.close()
        assertFalse(sinks.hasTracks); assertTrue(attached.isEmpty())
        sinks.sync(listOf(VideoDeliveryTrack("1", "same-id", camera2))); assertTrue(attached.isEmpty())
    }

    @Test
    fun `resolveActiveLegacyVideoTracks filters disabled, ended, muted, and unadvertised tracks without role cross-assignment`() {
        val device = "peer-a"; val camTrack = FakeTrack("rx-cam"); val scrTrack = FakeTrack("rx-scr")
        val tracked = listOf(VideoDeliveryTrack("1", "adv-cam", camTrack, 0L), VideoDeliveryTrack("2", "adv-scr-mismatch", scrTrack, 12L))
        val adverts = listOf(
            ParticipantTrack(device, "adv-mic", Roles.MIC),
            ParticipantTrack(device, "adv-cam", Roles.CAMERA, muted = false),
            ParticipantTrack(device, "adv-scr", Roles.SCREEN, muted = false),
            ParticipantTrack("other-peer", "adv-other", Roles.CAMERA, muted = false),
        )
        assertEquals(listOf(cam(camTrack, 0L), scr(scrTrack, 12L)), resolveActiveLegacyVideoTracks(device, tracked, adverts) { it.eligible })

        camTrack.enabled = false; assertEquals(listOf(scr(scrTrack, 12L)), resolveActiveLegacyVideoTracks(device, tracked, adverts) { it.eligible })
        camTrack.enabled = true; camTrack.live = false; assertEquals(listOf(scr(scrTrack, 12L)), resolveActiveLegacyVideoTracks(device, tracked, adverts) { it.eligible })
        camTrack.live = true; camTrack.shouldReceive = false; assertEquals(listOf(scr(scrTrack, 12L)), resolveActiveLegacyVideoTracks(device, tracked, adverts) { it.eligible })
        camTrack.shouldReceive = true

        val mutedCam = listOf(ParticipantTrack(device, "adv-cam", Roles.CAMERA, muted = true), ParticipantTrack(device, "adv-scr", Roles.SCREEN, muted = false))
        assertEquals(listOf(scr(scrTrack, 12L)), resolveActiveLegacyVideoTracks(device, tracked, mutedCam) { it.eligible })
        assertTrue(resolveActiveLegacyVideoTracks(device, tracked, emptyList()) { it.eligible }.isEmpty())
    }

    @Test
    fun `PeerLink rollback hook arms only on Profile 1 local rollback and watch life disarms on expiry or verified recovery`() = runTest {
        val low = "aa".repeat(32); val high = "ff".repeat(32)
        var politeRollbacks = 0
        PeerLink(low, high, FakePeerConnection(), "room", { _ -> }, candidateGatherMs = 0, onLegacyRollback = { politeRollbacks++ }).apply {
            onNegotiationNeeded(); onRemoteSignal(SignalType.OFFER, sdp = "remote-offer")
            assertEquals(1, collisionsResolved); assertEquals(1, politeRollbacks); close()
        }
        var impoliteRollbacks = 0
        PeerLink(high, low, FakePeerConnection(), "room", { _ -> }, candidateGatherMs = 0, onLegacyRollback = { impoliteRollbacks++ }).apply {
            onNegotiationNeeded(); onRemoteSignal(SignalType.OFFER, sdp = "remote-offer")
            assertEquals(0, collisionsResolved); assertEquals(0, impoliteRollbacks); close()
        }
        var cleanRollbacks = 0
        PeerLink(low, high, FakePeerConnection(), "room", { _ -> }, candidateGatherMs = 0, onLegacyRollback = { cleanRollbacks++ }).apply {
            onRemoteSignal(SignalType.OFFER, sdp = "remote-offer")
            assertEquals(0, collisionsResolved); assertEquals(0, cleanRollbacks); close()
        }

        val track = FakeTrack("cam"); val watch = LegacyVideoDeliveryWatch()
        assertFalse(watch.isArmed); watch.onConnectionState("connected", 0L)
        for (t in 0L..10_000L step 2_000L) assertNull(watch.sample(t, true, listOf(cam(track, 0L)), mapOf("1" to 10L + t)))
        assertFalse(watch.isArmed)

        watch.arm(); assertTrue(watch.isArmed)
        assertNull(watch.sample(0L, true, listOf(cam(track, 0L)), mapOf("1" to 10L)))
        assertNull(watch.sample(44_999L, true, listOf(cam(track, 0L)), mapOf("1" to 10L))); assertTrue(watch.isArmed)
        assertNull(watch.sample(45_000L, true, listOf(cam(track, 0L)), mapOf("1" to 10L))); assertFalse(watch.isArmed)

        val budget = LegacyVideoDeliveryBudget().apply { recordRepair(Roles.CAMERA, 0L) }
        val postWatch = LegacyVideoDeliveryWatch(budget)
        assertTrue(postWatch.isArmed); postWatch.onConnectionState("connected", 10_000L)
        assertNull(postWatch.sample(10_000L, true, listOf(cam(track, 0L)), mapOf("1" to 1L)))
        assertNull(postWatch.sample(12_000L, true, listOf(cam(track, 5L)), mapOf("1" to 6L))); assertTrue(postWatch.isArmed)
        assertNull(postWatch.sample(14_000L, true, listOf(cam(track, 15L)), mapOf("1" to 16L))); assertFalse(postWatch.isArmed)
        assertFalse(budget.hasUnverifiedRepair())
    }

    @Test
    fun `detects camera or screen stalls, resets on decoder counter drop, and requires post-grace delivery to clear cap`() {
        val camTrack = FakeTrack("cam"); val scrTrack = FakeTrack("scr")
        val camWatch = LegacyVideoDeliveryWatch().apply { arm(); onConnectionState("connected", 0L) }
        assertNull(camWatch.sample(2_000L, true, listOf(cam(camTrack, 3L)), mapOf("1" to 4L)))
        assertNull(camWatch.sample(4_000L, true, listOf(cam(camTrack, 10L)), mapOf("1" to 12L)))
        assertNull(camWatch.sample(6_000L, true, listOf(cam(camTrack, 10L), scr(scrTrack, 1L)), mapOf("1" to 40L, "2" to 2L)))
        assertNull(camWatch.sample(8_000L, true, listOf(cam(camTrack, 10L), scr(scrTrack, 20L)), mapOf("1" to 70L, "2" to 21L)))
        val camFault = camWatch.sample(10_000L, true, listOf(cam(camTrack, 10L), scr(scrTrack, 40L)), mapOf("1" to 102L, "2" to 41L))
        assertEquals(Roles.CAMERA, assertNotNull(camFault).role); assertEquals(90L, camFault.decodedDelta); assertEquals(4_000L, camFault.stalledMs)

        val scrWatch = LegacyVideoDeliveryWatch().apply { arm(); onConnectionState("connected", 0L) }
        assertNull(scrWatch.sample(4_000L, true, listOf(cam(camTrack, 20L)), mapOf("1" to 21L)))
        assertNull(scrWatch.sample(6_000L, true, listOf(cam(camTrack, 40L), scr(scrTrack, 0L)), mapOf("1" to 41L, "2" to 10L)))
        assertNull(scrWatch.sample(8_000L, true, listOf(cam(camTrack, 60L), scr(scrTrack, 0L)), mapOf("1" to 61L, "2" to 30L)))
        assertNull(scrWatch.sample(10_000L, true, listOf(cam(camTrack, 80L), scr(scrTrack, 0L)), mapOf("1" to 81L, "2" to 50L)))
        assertNull(scrWatch.sample(12_000L, true, listOf(cam(camTrack, 100L), scr(scrTrack, 0L)), mapOf("1" to 101L, "2" to 70L)))
        assertEquals(Roles.SCREEN, assertNotNull(scrWatch.sample(14_000L, true, listOf(cam(camTrack, 120L), scr(scrTrack, 0L)), mapOf("1" to 121L, "2" to 90L))).role)

        val resetWatch = LegacyVideoDeliveryWatch().apply { arm(); onConnectionState("connected", 0L) }
        assertNull(resetWatch.sample(4_000L, true, listOf(cam(camTrack, 5L)), mapOf("1" to 200L)))
        assertNull(resetWatch.sample(6_000L, true, listOf(cam(camTrack, 5L)), mapOf("1" to 210L)))
        assertNull(resetWatch.sample(8_000L, true, listOf(cam(camTrack, 5L)), mapOf("1" to 5L)))
        assertNull(resetWatch.sample(10_000L, true, listOf(cam(camTrack, 5L)), mapOf("1" to 35L)))
        assertNull(resetWatch.sample(12_000L, true, listOf(cam(camTrack, 5L)), mapOf("1" to 65L)))
        assertEquals(90L, assertNotNull(resetWatch.sample(14_000L, true, listOf(cam(camTrack, 5L)), mapOf("1" to 95L))).decodedDelta)

        // Non-vacuous noteHealthyDelivery check: 2 repairs block past windowMs; in-grace delivery stays capped; post-grace clears cap.
        val capBudget = LegacyVideoDeliveryBudget()
        assertEquals(1, capBudget.recordRepair(Roles.CAMERA, 0L)); assertEquals(2, capBudget.recordRepair(Roles.CAMERA, 20_000L))
        assertFalse(capBudget.canRepair(Roles.CAMERA, 350_000L))
        val verifyWatch = LegacyVideoDeliveryWatch(capBudget).apply { onConnectionState("connected", 350_000L) }
        assertNull(verifyWatch.sample(350_000L, true, listOf(cam(camTrack, 0L)), mapOf("1" to 10L)))
        assertNull(verifyWatch.sample(352_000L, true, listOf(cam(camTrack, 5L)), mapOf("1" to 15L)))
        assertFalse(capBudget.canRepair(Roles.CAMERA, 352_000L))
        assertNull(verifyWatch.sample(354_000L, true, listOf(cam(camTrack, 10L)), mapOf("1" to 20L)))
        assertTrue(capBudget.canRepair(Roles.CAMERA, 354_000L))
    }

    @Test
    fun `false positives and threshold boundaries do not trigger prematurely`() {
        val camA = FakeTrack("cam-a"); val camB = FakeTrack("cam-b")
        fun armed() = LegacyVideoDeliveryWatch().apply { arm(); onConnectionState("connected", 0L) }

        val lag = armed()
        assertNull(lag.sample(4_000L, true, listOf(cam(camA, 5L)), mapOf("1" to 10L)))
        assertNull(lag.sample(6_000L, true, listOf(cam(camA, 5L)), mapOf("1" to 30L)))
        assertNull(lag.sample(8_000L, true, listOf(cam(camA, 31L)), mapOf("1" to 50L)))
        assertNull(lag.sample(10_000L, true, listOf(cam(camA, 31L)), mapOf("1" to 60L)))

        val paused = armed()
        assertNull(paused.sample(4_000L, true, listOf(cam(camA, 5L)), mapOf("1" to 10L)))
        assertNull(paused.sample(6_000L, true, listOf(cam(camA, 5L)), mapOf("1" to 30L)))
        assertNull(paused.sample(8_000L, true, listOf(cam(camA, 5L)), mapOf("1" to 30L)))
        assertNull(paused.sample(14_000L, true, listOf(cam(camA, 5L)), mapOf("1" to 45L)))

        // Small decoded delta extended past 4s: stays null at delta=4 (10s) and delta=5 (12s), triggers at delta=6 (14s).
        val smallDelta = armed()
        assertNull(smallDelta.sample(2_000L, true, listOf(cam(camA, 5L)), mapOf("1" to 10L)))
        assertNull(smallDelta.sample(6_000L, true, listOf(cam(camA, 5L)), mapOf("1" to 11L)))
        assertNull(smallDelta.sample(8_000L, true, listOf(cam(camA, 5L)), mapOf("1" to 13L)))
        assertNull(smallDelta.sample(10_000L, true, listOf(cam(camA, 5L)), mapOf("1" to 14L)))
        assertNull(smallDelta.sample(12_000L, true, listOf(cam(camA, 5L)), mapOf("1" to 15L)))
        assertEquals(6L, assertNotNull(smallDelta.sample(14_000L, true, listOf(cam(camA, 5L)), mapOf("1" to 16L))).decodedDelta)

        val missingStats = armed()
        assertNull(missingStats.sample(4_000L, true, listOf(cam(camA, 5L)), emptyMap()))
        assertNull(missingStats.sample(10_000L, true, listOf(cam(camA, 5L)), emptyMap()))

        val resetters = List(3) {
            armed().apply {
                assertNull(sample(4_000L, true, listOf(cam(camA, 5L)), mapOf("1" to 10L)))
                assertNull(sample(6_000L, true, listOf(cam(camA, 5L)), mapOf("1" to 30L)))
            }
        }
        resetters[0].onConnectionState("disconnected", 8_000L)
        assertNull(resetters[0].sample(9_000L, false, emptyList(), emptyMap()))
        resetters[0].onConnectionState("connected", 10_000L)
        assertNull(resetters[0].sample(12_000L, true, listOf(cam(camA, 5L)), mapOf("1" to 90L)))

        assertNull(resetters[1].sample(8_000L, true, emptyList(), mapOf("1" to 50L)))
        assertNull(resetters[1].sample(10_000L, true, listOf(cam(camA, 5L)), mapOf("1" to 70L)))
        assertNull(resetters[1].sample(12_000L, true, listOf(cam(camA, 5L)), mapOf("1" to 90L)))

        assertNull(resetters[2].sample(10_000L, true, listOf(cam(camB, 0L)), mapOf("1" to 70L)))
        assertNull(resetters[2].sample(12_000L, true, listOf(cam(camB, 0L)), mapOf("1" to 90L)))
    }

    @Test
    fun `per-device budget caps repairs across all replacements at 2s sampling while isolating peers`() {
        val budgets = LegacyVideoDeliveryBudgets()
        val camA1 = FakeTrack("cam-a-1"); val camA2 = FakeTrack("cam-a-2"); val camA3 = FakeTrack("cam-a-3")
        val scrA = FakeTrack("scr-a"); val camB = FakeTrack("cam-b")

        // Peer A Link 1: seen 0s -> grace ends 4s -> fault at 8s -> cooldown until 28s.
        val watch1 = LegacyVideoDeliveryWatch(budgets.forDevice("peer-a")).apply { arm(); onConnectionState("connected", 0L) }
        assertNull(watch1.sample(0L, true, listOf(cam(camA1, 2L)), mapOf("1" to 5L)))
        assertNull(watch1.sample(2_000L, true, listOf(cam(camA1, 2L)), mapOf("1" to 10L)))
        assertNull(watch1.sample(4_000L, true, listOf(cam(camA1, 2L)), mapOf("1" to 30L)))
        assertNull(watch1.sample(6_000L, true, listOf(cam(camA1, 2L)), mapOf("1" to 50L)))
        val fault1 = assertNotNull(watch1.sample(8_000L, true, listOf(cam(camA1, 2L)), mapOf("1" to 70L)))
        assertEquals(1, watch1.onRepairTriggered(fault1.role, 8_000L))

        // Peer A Link 2 (rebuilt / node replacement sharing budget): auto-armed, respects 20s cooldown.
        val watch2 = LegacyVideoDeliveryWatch(budgets.forDevice("peer-a")).apply { assertTrue(isArmed); onConnectionState("connected", 10_000L) }
        assertNull(watch2.sample(10_000L, true, listOf(cam(camA2, 0L)), mapOf("1" to 5L)))
        assertNull(watch2.sample(12_000L, true, listOf(cam(camA2, 1L)), mapOf("1" to 25L)))
        var decoded = 25L
        for (t in 14_000L..26_000L step 2_000L) {
            decoded += 20L; assertNull(watch2.sample(t, true, listOf(cam(camA2, 1L)), mapOf("1" to decoded)))
        }
        assertNull(watch2.sample(27_999L, true, listOf(cam(camA2, 1L)), mapOf("1" to decoded + 20L)))
        val fault2 = assertNotNull(watch2.sample(28_000L, true, listOf(cam(camA2, 1L)), mapOf("1" to decoded + 40L)))
        assertEquals(2, watch2.onRepairTriggered(fault2.role, 28_000L))

        // Peer A Link 3 (node replacement sharing budget): stops at 2 repairs and disarms after 45s.
        val watch3 = LegacyVideoDeliveryWatch(budgets.forDevice("peer-a")).apply { assertTrue(isArmed); onConnectionState("connected", 30_000L) }
        for (t in 30_000L..76_000L step 2_000L) {
            val step = (t - 30_000L) / 2_000L + 1L
            assertNull(watch3.sample(t, true, listOf(cam(camA3, 0L), scr(scrA, step * 20L)), mapOf("1" to step * 25L, "2" to step * 20L + 1L)))
        }
        assertFalse(watch3.isArmed)
        watch3.arm(postRepair = true)
        for (t in 350_000L..358_000L step 2_000L) assertNull(watch3.sample(t, true, listOf(cam(camA3, 0L)), mapOf("1" to t)))

        // Peer B has an isolated budget and repairs cleanly at 43s.
        val peerBWatch = LegacyVideoDeliveryWatch(budgets.forDevice("peer-b")).apply { arm(); onConnectionState("connected", 35_000L) }
        assertNull(peerBWatch.sample(35_000L, true, listOf(cam(camB, 0L)), mapOf("1" to 10L)))
        assertNull(peerBWatch.sample(37_000L, true, listOf(cam(camB, 0L)), mapOf("1" to 30L)))
        assertNull(peerBWatch.sample(39_000L, true, listOf(cam(camB, 0L)), mapOf("1" to 50L)))
        assertNull(peerBWatch.sample(41_000L, true, listOf(cam(camB, 0L)), mapOf("1" to 70L)))
        assertNotNull(peerBWatch.sample(43_000L, true, listOf(cam(camB, 0L)), mapOf("1" to 90L)))

        budgets.clear(); assertTrue(budgets.forDevice("peer-a").canRepair(Roles.CAMERA, 0L))
    }

    @Test
    fun `a rejected repair cannot keep a stalled watch alive indefinitely`() {
        val track = FakeTrack("camera")
        val watch = LegacyVideoDeliveryWatch().apply { arm() }
        fun sample(ms: Long) = watch.sample(ms, true, listOf(cam(track, 0)), mapOf("1" to ms / 80))
        for (step in 0..22) sample(step * 2_000L)
        assertNotNull(sample(44_800L))
        assertNull(sample(45_000L))
        assertFalse(watch.isArmed)
    }

    @Test
    fun `a fresh collision on a replacement keeps the full watch even after healthy frames`() {
        val budget = LegacyVideoDeliveryBudget().apply { recordRepair(Roles.CAMERA, 0L) }
        val track = FakeTrack("replacement")
        val watch = LegacyVideoDeliveryWatch(budget)
        watch.arm()
        watch.arm(postRepair = true)
        for (step in 0..3) {
            val frames = step * 20L
            assertNull(watch.sample(10_000L + step * 2_000L, true, listOf(cam(track, frames)), mapOf("1" to frames)))
        }
        assertFalse(budget.hasUnverifiedRepair())
        assertTrue(watch.isArmed)
        assertNull(watch.sample(55_000L, true, listOf(cam(track, 60)), emptyMap()))
        assertFalse(watch.isArmed)
    }

    @Test
    fun `repair gating blocks empty local tracks and node lease bypass while avoiding sticky node recovery`() {
        val camTrack = FakeTrack("cam")
        val fault = LegacyVideoDeliveryFault("1", Roles.CAMERA, decodedDelta = 60L, deliveredFrames = 0L, stalledMs = 4_000L)
        val budget = LegacyVideoDeliveryBudget()
        val watch = LegacyVideoDeliveryWatch(budget).apply { arm(); onConnectionState("connected", 0L) }
        var nodeRequests = 0; var legacyRebuilds = 0; val logged = mutableListOf<String>()

        fun run(now: Long = 8_000L, canOffer: Boolean = true, nodeManaged: Boolean = false, nodeReady: Boolean = true, rebuildOk: Boolean = true) =
            executeLegacyVideoRepair(
                fault, now, watch, eligible = true, canOffer = canOffer, nodeManaged = nodeManaged, nodeReady = nodeReady,
                askNodeRecovery = { nodeRequests++ }, rebuildLegacy = { if (rebuildOk) { legacyRebuilds++; true } else false },
                logRepair = { path, repairs -> logged += "$path:$repairs" },
            )

        assertEquals(LegacyVideoRepairAction.NONE, run(canOffer = false, nodeManaged = false))
        assertEquals(LegacyVideoRepairAction.NONE, run(canOffer = false, nodeManaged = true))
        assertEquals(LegacyVideoRepairAction.NONE, run(nodeManaged = true, nodeReady = false))
        assertEquals(LegacyVideoRepairAction.NONE, run(nodeManaged = false, rebuildOk = false))
        assertEquals(0, nodeRequests); assertEquals(0, legacyRebuilds); assertTrue(logged.isEmpty())
        assertTrue(budget.canRepair(Roles.CAMERA, 8_000L))

        assertEquals(LegacyVideoRepairAction.NODE_RECOVERY, run(now = 8_000L, nodeManaged = true))
        assertEquals(LegacyVideoRepairAction.NODE_RECOVERY, run(now = 28_000L, nodeManaged = true))
        assertEquals(2, nodeRequests); assertEquals(0, legacyRebuilds)
        assertEquals(listOf("node-recovery:1", "node-recovery:2"), logged)
        assertFalse(budget.canRepair(Roles.CAMERA, 48_000L))
        assertNull(watch.sample(48_000L, true, listOf(cam(camTrack, 0L)), mapOf("1" to 100L)))
    }
}
