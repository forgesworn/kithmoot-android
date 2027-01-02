package dev.forgesworn.kithmoot.media

import dev.forgesworn.kithmoot.session.Roles
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The per-pair rebuild ladder, walked in milliseconds.
 *
 * Every threshold in section 3.4 is expressed in seconds of a bad network, so
 * none of these cases can be produced on purpose with two handsets. They are
 * produced here by handing the machine counters that do not move.
 */
class PairHealthTest {

    private val slots = mapOf(
        "0" to Roles.MIC,
        "1" to Roles.CAMERA,
        "2" to Roles.SCREEN,
        "3" to Roles.SCREEN_AUDIO,
    )

    /** No jitter, so a rest can be asserted to the millisecond. */
    private val noJitter: () -> Double = { 0.5 }

    private fun health(timing: HealthTiming = HealthTiming()) = PairHealth(timing, noJitter)

    private fun inbound(vararg counters: kotlin.Pair<String, Long>) =
        counters.map { RtpProgress(it.first, RtpFlow.INBOUND, it.second) }

    private fun outbound(vararg counters: kotlin.Pair<String, Long>) =
        counters.map { RtpProgress(it.first, RtpFlow.REMOTE_INBOUND, it.second) }

    /** Feed one pair samples every two seconds up to [until], and collect what
     *  it decided. */
    private fun run(
        pair: PairHealth,
        from: Long,
        until: Long,
        live: Set<String>,
        progress: (Long) -> List<RtpProgress>,
    ): List<kotlin.Pair<Long, HealthAction>> {
        val log = mutableListOf<kotlin.Pair<Long, HealthAction>>()
        var now = from
        while (now <= until) {
            for (action in pair.sample(now, slots, live, progress(now))) log += now to action
            now += 2_000
        }
        return log
    }

    @Test
    fun `off page cameras do not trigger repairs and have time to resume`() {
        val pair = health()
        val live = setOf(Roles.CAMERA)
        val still = inbound("1" to 5L) + outbound("1" to 5L)
        for (now in 0L..120_000L step 2_000L) {
            assertTrue(pair.sample(now, slots, live, still, receivingCamera = false, sendingCamera = false).isEmpty())
        }
        assertTrue(pair.sample(122_000, slots, live, still).isEmpty())
        assertTrue(pair.sample(150_000, slots, live, still).isNotEmpty())
    }

    @Test
    fun `nothing is judged inside the grace`() {
        // Before it, silence is only silence: nothing was ever going to arrive
        // in the first moments of a connection.
        val pair = health()
        pair.reset(0)

        val log = run(pair, 0, HealthTiming().graceMs - 1, setOf(Roles.CAMERA)) { emptyList() }

        assertTrue(log.isEmpty())
        assertEquals(LadderStep.HEALTHY, pair.step)
    }

    @Test
    fun `a pair never reset still waits out the grace on a wall clock`() {
        // The engine makes one per link and samples it on System.currentTimeMillis().
        // Measured from the epoch, a brand-new link counted as dead on its first
        // sample and restarted ICE before its opening answer could arrive.
        val timing = HealthTiming()
        val pair = health(timing)
        val start = 1_763_100_000_000L

        val early = run(pair, start, start + timing.graceMs - 1, setOf(Roles.CAMERA)) { emptyList() }
        assertTrue(early.isEmpty(), "a new link is judged only once its grace is out: $early")

        val later = run(pair, start + timing.graceMs, start + 20_000, setOf(Roles.CAMERA)) { emptyList() }
        assertEquals(start + timing.graceMs to HealthAction.RestartIce, later.first())
    }

    @Test
    fun `an opening node connection can receive its delayed answer before the rebuild rung`() {
        val pair = health()
        val live = setOf(Roles.CAMERA)
        // A five-device call produced a 10.6 s answer. The node maps RestartIce
        // to a fresh generation, which would strand that answer on the old one.
        for (now in 0L..10_000L step 2_000L) {
            assertTrue(pair.sample(now, slots, live, emptyList(), openingNodeConnection = true).isEmpty())
        }
        pair.onConnectionState("connected", 10_600)
        for (now in 12_000L..20_000L step 2_000L) {
            assertTrue(pair.sample(now, slots, live, inbound("1" to now)).isEmpty())
        }
        pair.onConnectionState("disconnected", 22_000)
        assertEquals(listOf(HealthAction.RestartIce), pair.sample(28_000, slots, live, emptyList()))
    }

    @Test
    fun `an unanswered node offer still rebuilds at the existing second rung`() {
        val pair = health()
        val actions = (0L..16_000L step 2_000L).flatMap { now ->
            pair.sample(now, slots, setOf(Roles.CAMERA), emptyList(), openingNodeConnection = true).map { now to it }
        }
        assertEquals(listOf(14_000L to HealthAction.Rebuild), actions)
    }

    @Test
    fun `a failed transport still restarts while waiting for its first node answer`() {
        val pair = health()
        val live = setOf(Roles.CAMERA)
        for (now in 0L..6_000L step 2_000L) {
            assertTrue(pair.sample(now, slots, live, emptyList(), openingNodeConnection = true).isEmpty())
        }
        pair.onConnectionState("failed", 6_000)
        assertEquals(listOf(HealthAction.RestartIce),
            pair.sample(12_000, slots, live, emptyList(), openingNodeConnection = true))
    }

    @Test
    fun `one dead slot on a healthy transport is reported and nothing else`() {
        // Rebuilding a working connection because one camera stopped would cost
        // every other slot on it. The far end puts the track back instead.
        val pair = health()
        pair.reset(0)
        var frames = 0L

        val log = run(pair, 0, 20_000, setOf(Roles.MIC, Roles.CAMERA)) {
            // The microphone is moving; the camera is not.
            inbound("0" to ++frames)
        }

        assertEquals(
            listOf(HealthAction.ReportDead(setOf(Roles.CAMERA))),
            log.map { it.second },
            "told once, not every two seconds, and no rung is climbed",
        )
        assertEquals(LadderStep.HEALTHY, pair.step)
    }

    @Test
    fun `a slot that comes back can be reported again if it dies twice`() {
        val pair = health()
        pair.reset(0)
        var mic = 0L
        var camera = 0L

        // Camera dead.
        run(pair, 0, 8_000, setOf(Roles.MIC, Roles.CAMERA)) { inbound("0" to ++mic) }
        assertEquals(setOf(Roles.CAMERA), pair.deadSlots)

        // Camera back.
        val alive = run(pair, 10_000, 14_000, setOf(Roles.MIC, Roles.CAMERA)) {
            inbound("0" to ++mic, "1" to ++camera)
        }
        assertTrue(alive.isEmpty())
        assertEquals(emptySet(), pair.deadSlots)

        // Camera dead again.
        val again = run(pair, 16_000, 24_000, setOf(Roles.MIC, Roles.CAMERA)) { inbound("0" to ++mic) }
        assertEquals(listOf(HealthAction.ReportDead(setOf(Roles.CAMERA))), again.map { it.second })
    }

    @Test
    fun `a slot nobody is sending on cannot be dead`() {
        val pair = health()
        pair.reset(0)
        var mic = 0L

        val log = run(pair, 0, 30_000, setOf(Roles.MIC)) { inbound("0" to ++mic) }

        assertTrue(log.isEmpty(), "three silent slots and one live one is a healthy pair")
    }

    @Test
    fun `every live slot dead walks restart, then rebuild`() {
        val timing = HealthTiming()
        val pair = health(timing)
        pair.reset(0)

        val log = run(pair, 0, 40_000, setOf(Roles.MIC, Roles.CAMERA)) { emptyList() }

        val first = log.first()
        assertEquals(HealthAction.RestartIce, first.second)
        assertEquals(timing.graceMs, first.first, "the first rung is taken the moment the grace is out")

        val rebuild = log.drop(1).first()
        assertEquals(HealthAction.Rebuild, rebuild.second)
        assertEquals(
            timing.rebuildAfterMs,
            rebuild.first - first.first,
            "and a restart gets eight seconds to bring media back before the connection goes",
        )
        assertEquals(LadderStep.REBUILT, pair.step)
    }

    @Test
    fun `a restart that works takes the pair back off the ladder`() {
        val pair = health()
        pair.reset(0)
        var frames = 0L

        val restart = run(pair, 0, 6_000, setOf(Roles.CAMERA)) { emptyList() }
        assertEquals(listOf(HealthAction.RestartIce), restart.map { it.second })

        pair.onConnectionState("connected", 7_000)
        val after = run(pair, 8_000, 40_000, setOf(Roles.CAMERA)) { inbound("1" to ++frames) }

        assertTrue(after.isEmpty())
        assertEquals(LadderStep.HEALTHY, pair.step)
    }

    @Test
    fun `a transport that says disconnected starts the ladder without waiting for the counters`() {
        val pair = health()
        pair.reset(0)
        var frames = 0L
        // Media was flowing right up to the moment the transport gave up, so
        // the dead-slot threshold would not have fired for another six seconds.
        pair.sample(0, slots, setOf(Roles.CAMERA), inbound("1" to ++frames))
        pair.onConnectionState("disconnected", 2_000)

        // Frames keep arriving throughout, so no slot is dead and the transport's
        // own verdict is the only thing the ladder has to go on.
        val log = run(pair, 4_000, 10_000, setOf(Roles.CAMERA)) { inbound("1" to ++frames) }

        assertEquals(HealthAction.RestartIce, log.first().second)
        assertEquals(8_000, log.first().first, "six seconds after it said so")
    }

    @Test
    fun `the RTCP backstop fires at fourteen seconds when the far end says nothing`() {
        // The side missing media acts first; the sending side acts only if the
        // far end plainly did not, which is the backstop for a far end that
        // cannot self-heal at all.
        val timing = HealthTiming()
        val pair = health(timing)
        pair.reset(0)
        var frames = 0L

        val log = run(pair, 0, 30_000, setOf(Roles.CAMERA)) {
            // Our inbound is fine. Our outbound is not reaching them.
            inbound("1" to ++frames) + outbound("1" to 7)
        }

        assertEquals(HealthAction.RestartIce, log.first().second)
        assertEquals(timing.rtcpBackstopMs, log.first().first)
    }

    @Test
    fun `a moving RTCP counter is never a reason to do anything`() {
        val pair = health()
        pair.reset(0)
        var frames = 0L
        var rtt = 0L

        val log = run(pair, 0, 60_000, setOf(Roles.CAMERA)) {
            inbound("1" to ++frames) + outbound("1" to ++rtt)
        }

        assertTrue(log.isEmpty())
    }

    @Test
    fun `an absent RTCP report is silence about the far end, not evidence against it`() {
        val pair = health()
        pair.reset(0)
        var frames = 0L

        val log = run(pair, 0, 60_000, setOf(Roles.CAMERA)) { inbound("1" to ++frames) }

        assertTrue(log.isEmpty(), "nothing is inferred from a report that does not carry the numbers")
    }

    @Test
    fun `replacing an unanswered node link cannot reset the pair's one minute budget`() {
        var pair = health()
        val attempts = mutableListOf<Long>()
        for (now in 0L..120_000L step 2_000L) {
            val actions = pair.sample(now, mapOf("1" to Roles.CAMERA), setOf(Roles.CAMERA),
                emptyList(), openingNodeConnection = true)
            if (HealthAction.Rebuild in actions) {
                attempts += now
                pair = pair.replacement()
            }
        }
        assertTrue(attempts.size >= 4)
        assertTrue(attempts.windowed(4).all { it.last() - it.first() >= 60_000 }, attempts.toString())
    }

    @Test
    fun `a delayed connection during rest cancels the pending retry`() {
        val pair = health(HealthTiming(maxRebuilds = 1))
        run(pair, 0, 30_000, setOf(Roles.CAMERA)) { emptyList() }
        assertEquals(LadderStep.RESTING, pair.step)
        pair.onConnectionState("connected", 31_000)
        assertTrue(run(pair, 32_000, 100_000, setOf(Roles.CAMERA)) { inbound("1" to it) }.isEmpty())
    }

    @Test
    fun `media resuming during rest without another state event re-enables track repair`() {
        val pair = health(HealthTiming(maxRebuilds = 1))
        run(pair, 0, 30_000, setOf(Roles.CAMERA)) { emptyList() }
        assertEquals(LadderStep.RESTING, pair.step)
        assertTrue(run(pair, 32_000, 100_000, setOf(Roles.CAMERA)) { inbound("1" to it) }.isEmpty())
        assertEquals(LadderStep.HEALTHY, pair.step)
        assertEquals(listOf(HealthAction.RefreshSlot(Roles.CAMERA)), pair.onHealth(mapOf(Roles.CAMERA to "dead"), 102_000))
    }

    @Test
    fun `three rebuilds in a minute and the pair rests, with jitter, and then tries again`() {
        // Rebuild storms on a bad network are the risk section 9 names.
        val timing = HealthTiming()
        val pair = health(timing)
        pair.reset(0)

        val log = run(pair, 0, 300_000, setOf(Roles.CAMERA)) { emptyList() }
        val rebuilds = log.filter { it.second == HealthAction.Rebuild }

        assertTrue(rebuilds.size >= 4, "a pair in the roster never reaches a terminal state")
        assertTrue(
            log.any { it.second == HealthAction.RestartIce },
            "and the ladder starts at the top, with the cheap repair",
        )
        // The gap that is longer than any rung is the rest.
        val gaps = rebuilds.zipWithNext { a, b -> b.first - a.first }
        assertTrue(
            gaps.any { it >= timing.restMs.first() },
            "the fourth rebuild in a minute waits instead: $gaps",
        )
    }

    @Test
    fun `adopting a generation cancels every rung and every rest`() {
        // An incoming higher generation always wins, which is what stops two
        // sides chasing each other down the ladder.
        val pair = health()
        pair.reset(0)
        run(pair, 0, 20_000, setOf(Roles.CAMERA)) { emptyList() }
        assertTrue(pair.step != LadderStep.HEALTHY)

        pair.adopt(21_000)

        assertEquals(LadderStep.HEALTHY, pair.step)
        assertTrue(
            run(pair, 22_000, 25_000, setOf(Roles.CAMERA)) { emptyList() }.isEmpty(),
            "and the grace starts again from the adoption",
        )
    }

    @Test
    fun `a health signal refreshes the slot it names, at most once every ten seconds`() {
        val timing = HealthTiming()
        val pair = health(timing)
        pair.reset(0)

        assertEquals(
            listOf(HealthAction.RefreshSlot(Roles.CAMERA)),
            pair.onHealth(mapOf(Roles.CAMERA to "dead"), 1_000),
        )
        assertTrue(
            pair.onHealth(mapOf(Roles.CAMERA to "dead"), 5_000).isEmpty(),
            "a far end that is wrong about it will keep saying so",
        )
        assertEquals(
            listOf(HealthAction.RefreshSlot(Roles.CAMERA)),
            pair.onHealth(mapOf(Roles.CAMERA to "dead"), 1_000 + timing.refreshIntervalMs),
        )
    }

    @Test
    fun `a health signal saying a slot is fine, or naming a slot that does not exist, does nothing`() {
        val pair = health()
        pair.reset(0)

        assertTrue(pair.onHealth(mapOf(Roles.CAMERA to "ok"), 1_000).isEmpty())
        assertTrue(pair.onHealth(mapOf("hologram" to "dead"), 1_000).isEmpty())
    }

    @Test
    fun `a health signal is ignored while our own transport is already in trouble`() {
        // The ladder is dealing with something bigger, and putting a track back
        // into a slot on a connection that is about to be thrown away helps
        // nobody.
        val pair = health()
        pair.reset(0)
        run(pair, 0, 8_000, setOf(Roles.CAMERA)) { emptyList() }
        assertEquals(LadderStep.RESTARTED, pair.step)

        assertTrue(pair.onHealth(mapOf(Roles.CAMERA to "dead"), 9_000).isEmpty())
    }

    @Test
    fun `a relay login arriving during rest ends the rest without lengthening the next backoff`() {
        val timing = HealthTiming(maxRebuilds = 1, restJitter = 0.0)
        var pair = health(timing)
        pair.reset(0)
        assertFalse(pair.endRest(0))

        run(pair, 0, 26_000, setOf(Roles.CAMERA)) { emptyList() }
        assertEquals(LadderStep.RESTING, pair.step)
        assertTrue(pair.resting)
        assertTrue(pair.endRest(26_000))
        assertFalse(pair.resting)
        assertEquals(LadderStep.REBUILT, pair.step)
        pair = pair.replacement()

        // If the immediate rebuild stays dead, it returns to RESTING without bursting extra rebuilds.
        val after = run(pair, 28_000, 46_000, setOf(Roles.CAMERA)) { emptyList() }
        assertEquals(listOf(HealthAction.RestartIce), after.map { it.second })
        assertEquals(LadderStep.RESTING, pair.step)
    }

    @Test
    fun `an early wake from rest preserves the backoff ladder and does not burst rebuilds`() {
        val timing = HealthTiming(
            deadSlotMs = 2_000,
            graceMs = 2_000,
            restartAfterMs = 2_000,
            rebuildAfterMs = 2_000,
            nextStepAfterMs = 2_000,
            maxRebuilds = 3,
            rebuildWindowMs = 15_000L,
            restMs = listOf(10_000L, 20_000L, 40_000L),
            restCapMs = 60_000L,
            restJitter = 0.0,
        )
        var pair = health(timing)
        pair.reset(0)

        // First cycle: 3 rebuilds (4s, 6s, 8s) -> enters 10s rest at 10s until 20s.
        val first = run(pair, 0, 10_000, setOf(Roles.CAMERA)) { emptyList() }
        assertEquals(3, first.count { it.second == HealthAction.Rebuild })
        assertEquals(LadderStep.RESTING, pair.step)

        // Wakes at 20s, rebuilds three times (20s, 22s, 24s) -> enters 20s rest at 26s until 46s.
        val second = run(pair, 20_000, 26_000, setOf(Roles.CAMERA)) { emptyList() }
        assertEquals(3, second.count { it.second == HealthAction.Rebuild })
        assertEquals(LadderStep.RESTING, pair.step)

        // Early wake at 28s (Engine immediately rebuilds and swaps to replacement()).
        assertTrue(pair.endRest(28_000))
        pair = pair.replacement()

        // The early attempt fails: must NOT burst rebuilds, and must return to the 20s rest step (from 32s until 52s).
        val afterEarlyWake = run(pair, 28_000, 50_000, setOf(Roles.CAMERA)) { emptyList() }
        assertEquals(0, afterEarlyWake.count { it.second == HealthAction.Rebuild }, afterEarlyWake.toString())
        assertEquals(LadderStep.RESTING, pair.step)
        assertTrue(
            run(pair, 50_000, 50_000, setOf(Roles.CAMERA)) { emptyList() }.isEmpty(),
            "20s rest from 32s must still be resting at 50s (not reset to 10s)",
        )
        val woke = run(pair, 52_000, 52_000, setOf(Roles.CAMERA)) { emptyList() }
        assertEquals(listOf(HealthAction.Rebuild), woke.map { it.second })
    }

    @Test
    fun `a full-window rest does not wipe restAttempt while offline, but healthy time does`() {
        val timing = HealthTiming(
            deadSlotMs = 2_000,
            graceMs = 2_000,
            restartAfterMs = 2_000,
            rebuildAfterMs = 2_000,
            nextStepAfterMs = 2_000,
            maxRebuilds = 1,
            rebuildWindowMs = 60_000L,
            restMs = listOf(10_000L, 70_000L),
            restCapMs = 70_000L,
            restJitter = 0.0,
        )
        val pair = health(timing)
        pair.reset(0)

        // Rebuilds at 4s, rests at 6s until windowFloor 64s (restAttempt becomes 1).
        run(pair, 0, 6_000, setOf(Roles.CAMERA)) { emptyList() }
        assertEquals(LadderStep.RESTING, pair.step)

        // Wakes at 64s: rebuiltAt aged out, but still offline -> must NOT reset restAttempt to 0.
        assertEquals(listOf(64_000L to HealthAction.Rebuild), run(pair, 64_000, 64_000, setOf(Roles.CAMERA)) { emptyList() })
        run(pair, 66_000, 66_000, setOf(Roles.CAMERA)) { emptyList() }
        assertEquals(LadderStep.RESTING, pair.step)
        // Next rest is restMs[1] = 70_000 (until 136_000), not windowFloor 60_000 (124_000).
        assertTrue(run(pair, 134_000, 134_000, setOf(Roles.CAMERA)) { emptyList() }.isEmpty())
        assertEquals(listOf(136_000L to HealthAction.Rebuild), run(pair, 136_000, 136_000, setOf(Roles.CAMERA)) { emptyList() })

        // Connecting and staying healthy past rebuildWindowMs resets restAttempt back to 0.
        pair.onConnectionState("connected", 138_000)
        assertTrue(pair.sample(198_000, slots, setOf(Roles.CAMERA), inbound("1" to 10L)).isEmpty())
        val afterHealthy = run(pair, 200_000, 204_000, setOf(Roles.CAMERA)) { emptyList() }
        assertEquals(listOf(200_000L to HealthAction.RestartIce, 202_000L to HealthAction.Rebuild), afterHealthy)
        assertEquals(LadderStep.RESTING, pair.step)
        // Back at restMs[0] (windowFloor 262_000), not restMs[1] (204_000 + 70_000 = 274_000).
        assertEquals(listOf(262_000L to HealthAction.Rebuild), run(pair, 262_000, 262_000, setOf(Roles.CAMERA)) { emptyList() })
    }

    @Test
    fun `connecting after an early wake clears earlyWakePending`() {
        val timing = HealthTiming(
            deadSlotMs = 2_000,
            graceMs = 2_000,
            restartAfterMs = 2_000,
            rebuildAfterMs = 2_000,
            nextStepAfterMs = 2_000,
            maxRebuilds = 2,
            rebuildWindowMs = 20_000L,
            restMs = listOf(10_000L, 20_000L),
            restJitter = 0.0,
        )
        var pair = health(timing)
        pair.reset(0)
        run(pair, 0, 8_000, setOf(Roles.CAMERA)) { emptyList() }
        assertEquals(LadderStep.RESTING, pair.step)

        assertTrue(pair.endRest(10_000))
        pair = pair.replacement()
        pair.onConnectionState("connected", 11_000)
        assertTrue(pair.sample(22_000, slots, setOf(Roles.CAMERA), inbound("1" to 10L)).isEmpty())

        // Later failure climbs RestartIce -> Rebuild normally while 10_000 is still in rebuiltAt.
        val later = run(pair, 24_000, 26_000, setOf(Roles.CAMERA)) { emptyList() }
        assertEquals(listOf(HealthAction.RestartIce, HealthAction.Rebuild), later.map { it.second })
    }

    @Test
    fun `connecting after an early wake clears earlyWakePending even with no live inbound tracks`() {
        val timing = HealthTiming(
            deadSlotMs = 2_000,
            graceMs = 2_000,
            restartAfterMs = 2_000,
            rebuildAfterMs = 2_000,
            nextStepAfterMs = 2_000,
            maxRebuilds = 2,
            rebuildWindowMs = 20_000L,
            restMs = listOf(10_000L, 20_000L),
            restJitter = 0.0,
        )
        var pair = health(timing)
        pair.reset(0)
        run(pair, 0, 8_000, setOf(Roles.CAMERA)) { emptyList() }
        assertEquals(LadderStep.RESTING, pair.step)

        assertTrue(pair.endRest(10_000))
        pair = pair.replacement()
        pair.onConnectionState("connected", 11_000)
        assertTrue(pair.sample(22_000, slots, emptySet(), emptyList()).isEmpty())

        // Subsequent transport drop climbs RestartIce -> Rebuild normally instead of immediately resting.
        pair.onConnectionState("disconnected", 23_000)
        val later = run(pair, 24_000, 28_000, emptySet()) { emptyList() }
        assertEquals(listOf(HealthAction.RestartIce, HealthAction.Rebuild), later.map { it.second })
    }

    @Test
    fun `active call recovery caps rest at CALL_RECOVERY_REST_MS across replacements and extendTurnAttempt refreshes deadlines`() {
        val timing = HealthTiming(
            deadSlotMs = 2_000,
            graceMs = 2_000,
            restartAfterMs = 2_000,
            rebuildAfterMs = 2_000,
            nextStepAfterMs = 2_000,
            maxRebuilds = 1,
            rebuildWindowMs = 15_000L,
            restMs = listOf(40_000L, 60_000L),
            restCapMs = 60_000L,
            recoveryRestCapMs = CALL_RECOVERY_REST_MS,
            restJitter = 0.0,
        )
        var pair = health(timing)
        pair.reset(0)
        pair.onConnectionState("connected", 500)
        pair = pair.replacement()

        // 1s: primed; 3s: RestartIce; 5s: Rebuild; 7s: RESTING (20s cap -> 27s vs 40s -> 47s).
        run(pair, 1_000, 7_000, setOf(Roles.CAMERA)) { emptyList() }
        assertEquals(LadderStep.RESTING, pair.step)
        assertTrue(run(pair, 26_000, 26_000, setOf(Roles.CAMERA)) { emptyList() }.isEmpty())
        assertEquals(listOf(HealthAction.Rebuild), run(pair, 27_000, 27_000, setOf(Roles.CAMERA)) { emptyList() }.map { it.second })

        // extendTurnAttempt refreshes a disconnected pair's deadline so a late relay isn't cut short.
        val cold = health(timing)
        cold.reset(0)
        cold.onConnectionState("disconnected", 1_000)
        cold.extendTurnAttempt(3_000)
        assertTrue(cold.sample(4_000, slots, emptySet(), emptyList()).isEmpty())
        assertEquals(listOf(HealthAction.RestartIce), cold.sample(5_000, slots, emptySet(), emptyList()))
    }
}
