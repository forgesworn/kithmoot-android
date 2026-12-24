package dev.forgesworn.kithmoot.media

import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.protocol.*
import dev.forgesworn.kithmoot.session.Roles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*

/** Real signed and encrypted messages. Only the media transforms are stand-ins. */
@OptIn(ExperimentalCoroutinesApi::class)
class ForwardedRtpMemberTest {
    private val fixture = ForwardedFixture()
    private val node get() = fixture.node
    private val roomId get() = fixture.roomId
    private val authority get() = fixture.authority

    private fun trial(people: Int = 3, run: TestScope.(ForwardedFixture.Trial) -> Unit) = runTest {
        val trial = fixture.Trial(this)
        repeat(people) { trial.person(it + 1) }
        trial.people.forEach { it.start(backgroundScope) }
        try { run(trial) } finally { trial.people.forEach { it.member?.close() } }
    }

    @Test fun `an invitation becomes an audience in which everybody has everybody's keys`() = trial { trial ->
        trial.round()
        for (person in trial.people) assertTrue(person.live!!.complete)
        assertEquals(1, trial.people.map { it.live!!.approval.binding }.distinct().size)
        assertEquals(setOf(Roles.MIC, Roles.CAMERA), trial.people.first().live!!.approval.tracks.getValue(trial.people.first().device).keys)
    }

    @Test fun `a renewal keeps the audience and a missing one is asked for`() = trial { trial ->
        trial.round()
        val plan = trial.people.first().live!!.plan
        advanceTimeBy(100_000); runCurrent()
        trial.approve(plan, 270); runCurrent()
        assertTrue(trial.people.all { it.audiences.size == 1 && it.live != null })
        assertTrue(trial.toKeeper.isEmpty())
        // The next one is lost. Each says so before the approval runs out.
        advanceTimeBy(200_000); runCurrent()
        assertEquals(3, trial.toKeeper.mapNotNull { readRtpRepeat(node, it, authority, trial.now()) }.map { it.device }.distinct().size)
        trial.approve(plan, 270); runCurrent()
        advanceTimeBy(100_000); runCurrent()
        assertTrue(trial.people.all { it.audiences.size == 1 && it.live != null })
        advanceTimeBy(200_000); runCurrent()
        assertTrue(trial.people.none { it.member!!.approved })
    }

    @Test fun `somebody new changes nothing until the keeper approves an audience with them`() = trial { trial ->
        trial.round()
        val first = trial.people.map { it.live!!.approval }
        val late = trial.person(4).start(backgroundScope)
        trial.people.forEach { it.member!!.changed() }; runCurrent()
        assertTrue(first.all { it.current() })
        trial.round()
        assertTrue(first.none { it.current() })
        assertTrue(trial.people.all { it.live!!.complete && it.live!!.plan.members.size == 4 })
        assertEquals(1, late.audiences.size)
        // Somebody leaves: the room shows it before any new approval.
        trial.shown -= late
        trial.people.forEach { it.member!!.changed() }
        assertTrue(trial.people.none { it.member!!.approved })
        trial.round()
        assertTrue(trial.people.take(3).all { it.live!!.complete && it.live!!.plan.members.size == 3 })
    }

    @Test fun `a lost key is asked for and sent again and one that never comes starts afresh`() = trial { trial ->
        val (one, two) = trial.people
        var lost = 0
        trial.lose = { event, to -> (to == two.device && lost < 1 && rtpGrantSender(event, two.key, roomId, trial.now())?.first == one.device).also { if (it) lost++ } }
        trial.round()
        assertFalse(two.live!!.complete)
        assertTrue(one.live!!.complete)
        advanceTimeBy(2_600); runCurrent()
        assertTrue(two.live!!.complete)
        assertEquals(1, lost)
        assertTrue(trial.people.all { it.audiences.size == 1 })
        trial.lose = { event, to -> to == two.device && rtpGrantSender(event, two.key, roomId, trial.now())?.first == one.device }
        trial.round()
        assertFalse(two.live!!.complete)
        trial.toKeeper.clear()
        advanceTimeBy(18_000); runCurrent()
        val request = trial.toKeeper.mapNotNull { readRtpRepeat(node, it, authority, trial.now()) }.first()
        assertEquals(two.device, request.device)
        // New publications, so that this cannot be taken for a repeat.
        assertNotEquals(two.live!!.plan.members.single { it.device == two.device }.tracks, request.tracks)
        assertNotNull(two.live)
    }

    @Test fun `a device that is not ready answers the invitation once it is`() = trial { trial ->
        val late = trial.people.last().apply { wants = emptySet() }
        trial.invite(); runCurrent()
        assertEquals(2, trial.toKeeper.size)
        assertFalse(late.member!!.again())
        late.wants = setOf(Roles.MIC, Roles.CAMERA, Roles.SCREEN, Roles.SCREEN_AUDIO)
        assertTrue(late.member!!.again()); runCurrent()
        val plan = trial.plan()
        // The invitation did not allow a screen.
        assertEquals(setOf(Roles.MIC, Roles.CAMERA), plan.members.last().tracks.keys)
        trial.approve(plan); runCurrent()
        assertTrue(trial.people.all { it.live!!.complete })
    }

    @Test fun `an invitation that is ahead of the room's new key is answered when the key is here`() = trial { trial ->
        trial.round()
        val gone = trial.people.last()
        trial.shown -= gone; gone.gone = true
        val (one, two) = trial.people
        // The keeper is already on the next key. One of them is changing over.
        two.between = true
        trial.invite(trial.shown.toList(), at = 1); runCurrent()
        assertTrue(trial.toKeeper.isEmpty())
        trial.epoch = 1
        one.member!!.changed(); runCurrent()
        assertEquals(1, trial.toKeeper.size)
        two.member!!.changed(); runCurrent()
        assertEquals(1, trial.toKeeper.size)
        two.between = false
        two.member!!.changed(); runCurrent()
        assertEquals(2, trial.toKeeper.size)
        trial.approve(trial.plan()); runCurrent()
        assertTrue(listOf(one, two).all { it.live!!.complete && it.live!!.approval.audience.epoch == 1L })
        gone.member!!.changed()
        assertFalse(gone.member!!.approved)
        assertFalse(gone.member!!.again())
    }

    @Test fun `an approval of something else than was asked for opens nothing and ends the last audience`() = trial { trial ->
        trial.round()
        trial.invite(); runCurrent()
        val wrong = trial.plan { tracks -> tracks.mapValues { Entropy.bytes(16).toHex() } }
        trial.approve(wrong); runCurrent()
        assertTrue(trial.people.all { it.audiences.size == 1 && !it.member!!.approved })
        // Nothing older than that can come back.
        assertTrue(trial.people.all { it.member!!.again() }); runCurrent()
        trial.serial++; trial.nonces[trial.serial] = Entropy.bytes(16).toHex()
        trial.toKeeper.clear()
        trial.round()
        assertTrue(trial.people.all { it.live!!.complete })
    }
}
