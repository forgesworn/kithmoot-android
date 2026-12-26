package dev.forgesworn.kithmoot.media

import dev.forgesworn.kithmoot.media.ForwardedCallState.Phase
import dev.forgesworn.kithmoot.media.ForwardedCallState.Trouble
import dev.forgesworn.kithmoot.node.NodeRequestException
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.protocol.RtpPlan
import dev.forgesworn.kithmoot.protocol.SignedRtpCall
import dev.forgesworn.kithmoot.session.Roles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*

/** A whole call for one person beside two plain members and a real keeper.
 * The connection to the forwarder is a stand-in. */
@OptIn(ExperimentalCoroutinesApi::class)
class ForwardedRtpCallTest {
    private val fixture = ForwardedFixture()

    private inner class Phone(val person: ForwardedFixture.Person, val scope: CoroutineScope) : ForwardedCallTransport {
        var routes = ArrayDeque<String?>()
        var searches = 0
        val used = mutableListOf<String>()
        val media = mutableListOf<Media>()
        var fails: Exception? = null
        var refuses: Exception? = null
        var missing: ForwardedMissing? = null
        /** How long the node's answer to a choice of cameras takes, in ms. */
        var answers = 0L
        var page = listOf("camera")
        val states = mutableListOf<ForwardedCallState>()
        val shown = mutableListOf<Pair<Set<String>, Boolean>>()
        val state get() = states.last()

        override suspend fun findRoute(): String {
            searches++
            delay(50)
            return routes.removeFirstOrNull() ?: if (routes.isEmpty()) "udp" else throw IllegalStateException("No relay")
        }
        override fun open(approval: SignedRtpCall.Active, plan: RtpPlan, ended: () -> Unit, lost: () -> Unit) =
            Media(approval, plan, ended, lost).also { media += it }

        inner class Media(private val approval: SignedRtpCall.Active, plan: RtpPlan, private val ended: () -> Unit, val lost: () -> Unit) : ForwardedAudienceMedia {
            var mends = 0
            override fun mend() { mends++ }
            // As with the real media, the approval's end is the media's end.
            private val keys = person.Keys(approval, plan) { close() }
            var closed = false
            var packets = 0L
            var silent = false
            var sent = 0
            val pages = mutableListOf<Pair<Long, List<String>>>()
            /** The choices that somebody still waited for when they were answered. */
            val answered = mutableListOf<Long>()
            private var sequence = 0L
            private var last: List<String>? = null
            override var connected = false
            val heardAll get() = keys.complete
            override fun receive(event: NostrEvent) = keys.receive(event)
            override fun heard() = keys.heard()
            override fun sealedFor(device: String) = keys.sealedFor(device)
            override fun sealedAgain(device: String) = keys.sealedAgain(device)
            override suspend fun connect(route: String) {
                used += route
                delay(300)
                fails?.let { throw it }
                connected = true
            }
            override fun sync(): ForwardedCameraSelection? {
                check(!closed && connected)
                sent++
                if (last == page) return null
                last = page
                return ForwardedCameraSelection("label", ++sequence, page)
            }
            override suspend fun select(sequence: Long, ids: List<String>, withinMs: Long) {
                refuses?.let { throw it }
                pages += sequence to ids
                delay(answers)
                answered += sequence
            }
            override suspend fun look() = false
            override suspend fun received() = packets.also { if (!silent) packets += 50 }
            override fun sending() = if (connected && !closed) setOf(Roles.MIC, Roles.CAMERA) else emptySet()
            override fun close() {
                if (closed) return
                closed = true
                connected = false
                approval.close()
                ended()
            }
        }

        val call = ForwardedRtpCall(person, person.approvals(), fixture.operator, scope, this, { person.wants },
            { _, _ -> missing }, { sending, holding -> shown += sending to holding }, { states += it },
            person.trial::now, { person.trial.test.testScheduler.currentTime }, { 1.0 })
        fun begin() = apply { person.call = call; call.start() }
    }

    private fun trial(run: TestScope.(ForwardedFixture.Trial, Phone) -> Unit) = runTest {
        val trial = fixture.Trial(this)
        repeat(3) { trial.person(it + 1) }
        trial.people.drop(1).forEach { it.start(backgroundScope) }
        val phone = Phone(trial.people.first(), backgroundScope)
        try { run(trial, phone) } finally { phone.call.close(); trial.people.forEach { it.member?.close() } }
    }
    private fun TestScope.pass(ms: Long) { advanceTimeBy(ms); runCurrent() }

    @Test fun `it finds a way through first and then takes its place`() = trial { trial, phone ->
        phone.begin(); runCurrent()
        assertEquals(Phase.FINDING_ROUTE, phone.state.phase)
        // Invited before it can take part.
        trial.invite(); runCurrent()
        assertEquals(2, trial.toKeeper.size)
        pass(100)
        assertEquals(3, trial.toKeeper.size)
        trial.approve(trial.plan()); runCurrent()
        assertEquals(Phase.CONNECTING, phone.state.phase)
        assertEquals(emptySet(), phone.state.unheard)
        // Another of this person's devices keeps the microphone until now.
        assertTrue(phone.shown.none { it.second })
        pass(400)
        assertEquals(Phase.CONNECTED, phone.state.phase)
        assertEquals(setOf(Roles.MIC, Roles.CAMERA) to true, phone.shown.last())
        assertEquals(listOf(1L to listOf("camera")), phone.media.single().pages)
        phone.page = listOf("camera", "other")
        phone.call.update(); runCurrent()
        assertEquals(2L to listOf("camera", "other"), phone.media.single().pages.last())
        phone.call.update(); runCurrent()
        assertEquals(2, phone.media.single().pages.size)
        pass(60_000)
        assertEquals(1, phone.media.size)
        assertEquals(1, phone.searches)
    }

    @Test fun `a newer choice does not wait long for the answer to an older one`() = trial { trial, phone ->
        phone.begin(); pass(100); trial.round(); pass(400)
        val media = phone.media.single()
        fun choose(vararg page: String) { phone.page = page.toList(); phone.call.update(); runCurrent() }
        assertEquals(listOf(1L), media.answered)
        phone.answers = 5_000
        choose("a", "b", "c")
        pass(400)
        choose("a", "b")
        choose("a")
        pass(500)
        // The answer may be on its way.
        assertEquals(listOf(1L, 2L), media.pages.map { it.first })
        pass(150)
        // Only the latest, and it drops the older request.
        assertEquals(4L to listOf("a"), media.pages.last())
        assertEquals(3, media.pages.size)
        phone.answers = 0
        pass(5_000)
        assertEquals(listOf(1L, 4L), media.answered)
        // Answered: the next goes at once, and nothing is sent twice.
        choose("a", "b")
        assertEquals(listOf(1L, 4L, 5L), media.answered)
        pass(20_000)
        assertEquals(4, media.pages.size)
        assertEquals(Phase.CONNECTED, phone.state.phase)
    }

    @Test fun `without a relay it asks for nothing and keeps looking`() = trial { trial, phone ->
        phone.routes.addAll(listOf(null, null, "tls"))
        phone.begin(); pass(100)
        trial.invite(); runCurrent()
        assertEquals(2, trial.toKeeper.size)
        assertEquals(Trouble.ROUTE, phone.state.trouble)
        pass(10_000)
        assertEquals(3, phone.searches)
        assertNull(phone.state.trouble)
        assertEquals(3, trial.toKeeper.mapNotNull { dev.forgesworn.kithmoot.protocol.readRtpRepeat(fixture.node, it, fixture.authority, trial.now()) }.map { it.device }.distinct().size)
        trial.approve(trial.plan()); pass(400)
        assertEquals(listOf("tls"), phone.used)
        assertEquals(Phase.CONNECTED, phone.state.phase)
    }

    @Test fun `a new audience replaces the last and nobody is told that it paused`() = trial { trial, phone ->
        phone.begin(); pass(100); trial.round(); pass(400)
        val first = phone.media.single()
        val before = phone.shown.size
        trial.person(4).start(backgroundScope)
        trial.people.forEach { it.changed() }; runCurrent()
        assertFalse(first.closed)
        trial.round(); pass(400)
        assertTrue(first.closed)
        assertEquals(2, phone.media.size)
        assertEquals(Phase.CONNECTED, phone.state.phase)
        assertTrue(phone.shown.drop(before).all { it == setOf(Roles.MIC, Roles.CAMERA) to true })
        assertEquals(4, phone.state.members.size)
    }

    @Test fun `a failed connection looks for another way and asks for a new place`() = trial { trial, phone ->
        phone.begin(); pass(100)
        phone.fails = IllegalStateException("No connection")
        trial.round(); trial.toKeeper.clear()
        pass(310)
        assertEquals(Trouble.CONNECTION, phone.state.trouble)
        assertEquals(Phase.WAITING, phone.state.phase)
        pass(1_000)
        assertEquals(2, phone.searches)
        // It asks in the round it last heard of, for new publications.
        assertTrue(trial.toKeeper.isNotEmpty())
        phone.fails = null
        trial.toKeeper.clear()
        trial.round(); pass(400)
        assertEquals(Phase.CONNECTED, phone.state.phase)
        assertNull(phone.state.trouble)
    }

    @Test fun `out of the audience for long it lets go of the microphone`() = trial { trial, phone ->
        phone.begin(); pass(100); trial.round(); pass(400)
        val leaver = trial.people.last()
        trial.shown -= leaver
        pass(1_000)
        assertEquals(Phase.WAITING, phone.state.phase)
        pass(8_000)
        assertEquals(setOf(Roles.MIC, Roles.CAMERA) to true, phone.shown.last())
        pass(2_100)
        assertEquals(emptySet<String>() to false, phone.shown.last())
        // And asks less and less often.
        trial.toKeeper.clear()
        pass(300_000)
        assertTrue(trial.toKeeper.size in 1..40, "${trial.toKeeper.size}")
    }

    @Test fun `silence ends a connection only when somebody should be heard`() = trial { trial, phone ->
        phone.begin(); pass(100); trial.round(); pass(400)
        val media = phone.media.single()
        media.silent = true
        pass(30_000)
        assertFalse(media.closed)
        phone.missing = ForwardedMissing.PICTURE
        pass(30_000)
        assertFalse(media.closed)
        // It had the node look, each time with the page it already has.
        assertTrue(media.pages.size in 6..9 && media.pages.all { it == 1L to listOf("camera") })
        phone.missing = ForwardedMissing.SOUND
        pass(13_000)
        assertTrue(media.closed)
        assertEquals(Trouble.CONNECTION, phone.state.trouble)
    }

    @Test fun `a page the node cannot take now is tried again and a lost place is given up`() = trial { trial, phone ->
        phone.refuses = NodeRequestException(503)
        phone.begin(); pass(100); trial.round(); pass(5_000)
        val media = phone.media.single()
        assertTrue(media.pages.isEmpty() && !media.closed)
        phone.refuses = null
        pass(2_100)
        assertEquals(1, media.pages.size)
        phone.refuses = NodeRequestException(409, "call-not-open")
        phone.page = emptyList()
        phone.call.update(); runCurrent()
        assertTrue(media.closed)
        assertEquals(Trouble.FORWARDER, phone.state.trouble)
    }

    @Test fun `another network ends only a connection that does not survive it`() = trial { trial, phone ->
        phone.begin(); pass(100); trial.round(); pass(400)
        phone.call.networkChanged(); pass(3_000)
        val media = phone.media.single()
        assertFalse(media.closed)
        assertEquals(0, media.mends)
        // It may still say that it is connected, over a network that is gone.
        media.silent = true
        phone.call.networkChanged(); pass(2_600)
        assertEquals(1, media.mends)
        media.connected = false
        phone.missing = ForwardedMissing.SOUND
        phone.call.networkChanged(); pass(20_000)
        assertEquals(2, media.mends)
        // Silence is no reason to end it while it is being mended.
        assertFalse(media.closed)
        assertEquals(Phase.CONNECTING, phone.state.phase)
        assertEquals(1, phone.media.size)
        media.connected = true; media.silent = false; pass(1_100)
        assertEquals(Phase.CONNECTED, phone.state.phase)
        media.lost()
        assertTrue(media.closed)
        pass(1_000)
        assertEquals(2, phone.searches)
    }

    @Test fun `leaving ends everything at once`() = trial { trial, phone ->
        phone.begin(); pass(100); trial.round(); pass(400)
        phone.person.gone = true
        phone.person.changed()
        assertTrue(phone.media.single().closed)
        assertEquals(Phase.ENDED, phone.state.phase)
        trial.toKeeper.clear()
        pass(60_000)
        assertTrue(trial.toKeeper.isEmpty())
    }
}
