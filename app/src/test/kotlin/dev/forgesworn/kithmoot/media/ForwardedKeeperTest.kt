package dev.forgesworn.kithmoot.media

import dev.forgesworn.kithmoot.node.ForwardedCallNode
import dev.forgesworn.kithmoot.node.NodeRequestException
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.protocol.RtpChallenge
import dev.forgesworn.kithmoot.protocol.RtpPresence
import dev.forgesworn.kithmoot.protocol.RtpRoutes
import dev.forgesworn.kithmoot.protocol.readRtpChallenge
import dev.forgesworn.kithmoot.protocol.readRtpDecision
import dev.forgesworn.kithmoot.protocol.requestRtpSlots
import dev.forgesworn.kithmoot.session.Roles
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*

/** The phone's own keeper and real members, over a room that can lose
 * messages and a node that only remembers what it was told. */
@OptIn(ExperimentalCoroutinesApi::class)
class ForwardedKeeperTest {
    private val fixture = ForwardedFixture()

    private inner class Meeting(val test: TestScope, count: Int, joined: Int = count) {
        val trial = fixture.Trial(test)
        val people = (1..count).map { trial.person(it).start(test.backgroundScope) }
        val states = mutableListOf<ForwardedKeeperState>()
        val opened = mutableListOf<RtpRoutes>()
        val renewed = mutableListOf<Pair<String, Long>>()
        val withdrawn = mutableListOf<String>()
        val refusals = ArrayDeque<NodeRequestException>()
        val access = people.associate { it.device to trial.now() + 7000 }.toMutableMap()
        val refused = mutableSetOf<String>()
        val presenting = mutableSetOf<String>()
        var frames = 0
        var lines = 0
        var taken = 0L
        private val room = object : ForwardedKeeperRoom {
            override val node = fixture.node
            override val device get() = people.first().device
            override fun roster() = trial.roster()
            override fun presenting() = presenting.toSet()
            override fun permits(device: String, participant: String, role: String) = device + role !in refused
            override fun access(device: String) = access[device]
        }
        private val calls = object : ForwardedCallNode {
            override suspend fun members() = access.toMap()
            override suspend fun open(routes: RtpRoutes) { refusals.removeFirstOrNull()?.let { throw it }; opened += routes }
            override suspend fun renew(digest: String, expires: Long) { refusals.removeFirstOrNull()?.let { throw it }; renewed += digest to expires }
            override suspend fun withdraw(digest: String) { withdrawn += digest }
        }
        private fun line(): ForwardedLine = object : ForwardedLine {
            init { lines++ }
            override suspend fun send(event: NostrEvent, current: () -> Boolean): Boolean { if (!current()) return false; frames++; trial.deliver(event); return true }
            override fun close() { lines-- }
        }
        val keeper = ForwardedKeeper(room, fixture.operator, fixture.authority, calls, ForwardedWriter(line(), ::line, test.backgroundScope) { test.currentTime },
            test.backgroundScope, { people.first().receive(it) }, { taken }, { states += it }, trial::now) { test.currentTime }

        init {
            trial.shown.clear(); trial.shown += people.take(joined)
            trial.keep = { keeper.receive(it) }
        }
        fun start() = apply { keeper.start(); test.runCurrent() }
        fun show(vararg who: ForwardedFixture.Person) { trial.shown.clear(); trial.shown += who; changed() }
        fun changed() { people.forEach { it.changed() }; keeper.changed(); test.runCurrent() }
        fun pass(ms: Long) { test.advanceTimeBy(ms); test.runCurrent() }
        /** Everybody given is in the audience that the node opened last, with keys from all the others. */
        fun together(vararg who: ForwardedFixture.Person): String {
            val digest = assertNotNull(keeper.digest)
            assertEquals(opened.last().digest, digest)
            assertEquals(who.map { it.device }.sorted(), opened.last().devices)
            for (person in who) assertTrue(assertNotNull(person.live, "no place").let { it.approval.binding == digest && it.complete })
            return digest
        }
    }
    private fun refusal(code: String?) = NodeRequestException(if (code == null) 0 else 409, code)

    @Test fun `it brings people into the call as they come, go and come back`() = runTest {
        val m = Meeting(this, 3, 2).start(); val (a, b, c) = m.people
        val first = m.together(a, b)
        assertEquals(m.trial.now() + 210, m.opened.last().expires)
        m.show(a, b, c); m.pass(3000)
        val second = m.together(a, b, c)
        m.show(a, b); m.pass(100)
        val third = m.together(a, b)
        assertEquals(3, setOf(first, second, third).size)
        // Nobody is left to talk to.
        m.show(a); m.pass(100)
        assertEquals(listOf(third), m.withdrawn)
        assertNull(m.keeper.digest)
        assertEquals(ForwardedKeeperState(), m.states.last())
    }

    @Test fun `it takes a round above any that this device had a place in`() = runTest {
        val m = Meeting(this, 2); val (a, b) = m.people
        // Whoever kept the call until now has a clock that is ten minutes fast.
        m.taken = m.trial.now() + 600
        m.start(); m.together(a, b)
        assertEquals(m.taken + 1, a.member!!.serial)
    }

    @Test fun `somebody new who does not answer leaves the running call alone`() = runTest {
        val m = Meeting(this, 3, 2).start(); val (a, b, c) = m.people
        val first = m.together(a, b)
        c.gone = true
        m.show(a, b, c); m.pass(6000)
        assertEquals(mapOf(c.device to ForwardedOutside.NO_ANSWER), m.states.last().outside)
        assertEquals(first, m.together(a, b))
        assertEquals(1, m.opened.size)
    }

    @Test fun `a present member who has stopped answering is asked twice before the others go on`() = runTest {
        val m = Meeting(this, 4, 3).start(); val (a, b, c, d) = m.people
        m.together(a, b, c)
        c.gone = true
        m.show(a, b, c, d); m.pass(5000)
        assertEquals(1, m.opened.size)
        m.pass(9000)
        m.together(a, b, d)
        assertEquals(2, m.opened.size)
    }

    @Test fun `nobody is invited whose access is missing or ending, and no approval outlasts it`() = runTest {
        val m = Meeting(this, 4); val (a, b, c, d) = m.people
        m.access -= c.device; m.access[d.device] = m.trial.now() + 30; m.access[b.device] = m.trial.now() + 100
        m.start()
        m.together(a, b)
        assertEquals(m.trial.now() + 100, m.opened.last().expires)
        assertEquals(mapOf(c.device to ForwardedOutside.NO_ACCESS, d.device to ForwardedOutside.NO_ACCESS), m.states.last().outside)
        // A member's access is about to end. The others go on without them.
        m.access[c.device] = m.trial.now() + 7000; m.access[b.device] = m.trial.now() + 20
        m.keeper.refresh(); m.pass(100)
        m.together(a, c)
    }

    @Test fun `a refusal before the change changes nothing, and an uncertain one ends both`() = runTest {
        val m = Meeting(this, 4, 2).start(); val (a, b, c, d) = m.people
        val first = m.together(a, b)
        m.refusals += refusal("call-access-changed")
        m.show(a, b, c); m.pass(3000)
        assertEquals(ForwardedOutside.NO_ANSWER, m.states.last().outside[c.device])
        assertEquals("call-access-changed", m.states.last().trouble)
        assertEquals(first, m.keeper.digest)
        m.access -= c.device
        m.refusals += refusal(null)
        m.show(a, b, c, d); m.pass(8000)
        assertTrue(m.refusals.isEmpty())
        assertNotEquals(first, m.together(a, b, d))
        assertNull(m.states.last().trouble)
    }

    @Test fun `a presenter gets a place for a screen, and only two at once`() = runTest {
        val m = Meeting(this, 4).start(); val (a, b, c, d) = m.people
        m.together(a, b, c, d)
        fun screens() = m.people.first().live!!.plan.members.filter { Roles.SCREEN in it.tracks }.map { it.device }.toSet()
        assertEquals(emptySet(), screens())
        for (p in listOf(b, c)) { p.wants = p.wants + setOf(Roles.SCREEN, Roles.SCREEN_AUDIO); m.presenting += p.device }
        m.changed(); m.pass(6000)
        assertEquals(setOf(b.device, c.device), screens())
        d.wants = d.wants + Roles.SCREEN; m.presenting += d.device
        val opened = m.opened.size
        m.changed(); m.pass(6000)
        assertEquals(opened, m.opened.size)
        m.presenting -= b.device; b.wants = setOf(Roles.MIC, Roles.CAMERA)
        m.changed(); m.pass(6000)
        assertEquals(setOf(c.device, d.device), screens())
    }

    @Test fun `an approval is renewed in time, tried again, and started afresh once the node has lost the call`() = runTest {
        val m = Meeting(this, 2).start(); val (a, b) = m.people
        val first = m.together(a, b)
        m.refusals += refusal(null)
        m.pass(99_000)
        assertTrue(m.renewed.isEmpty())
        m.pass(3000)
        assertEquals("node", m.states.last().trouble)
        m.pass(5000)
        assertEquals(first, m.renewed.single().first)
        assertTrue(m.renewed.single().second > m.trial.now() + 260)
        assertNull(m.states.last().trouble)
        assertTrue(a.live!!.approval.remainingMillis() > 250_000 && b.live!!.approval.remainingMillis() > 250_000)
        m.refusals += refusal("call-not-open")
        m.pass(170_000)
        assertNotEquals(first, m.together(a, b))
        assertEquals(2, m.opened.size)
    }

    @Test fun `it never lets an approval run out while the call lasts`() = runTest {
        val m = Meeting(this, 3).start(); val (a, b, c) = m.people
        val first = m.together(a, b, c)
        repeat(60) { m.pass(20_000); assertEquals(first, m.together(a, b, c)) }
        assertEquals(1, m.opened.size)
        // No connection may carry more than the relay takes in a minute.
        assertEquals(1, m.lines)
    }

    @Test fun `a source that is no longer permitted is withdrawn, and a removed person is left out`() = runTest {
        val m = Meeting(this, 3).start(); val (a, b, c) = m.people
        m.together(a, b, c)
        m.refused += b.device + Roles.CAMERA
        m.changed(); m.pass(100)
        m.together(a, b, c)
        assertEquals(setOf(Roles.MIC), a.live!!.plan.members.single { it.device == b.device }.tracks.keys)
        val thirds = c.live!!
        // The room moves to a key that the third person does not have.
        m.trial.epoch = 1; c.between = true
        m.show(a, b); m.pass(100)
        m.together(a, b)
        assertFalse(thirds.approval.current())
    }

    @Test fun `a member whose connection was lost gets a new place, but not for asking the same thing twice`() = runTest {
        val m = Meeting(this, 2).start(); val (a, b) = m.people
        val first = m.together(a, b)
        assertTrue(b.member!!.again()); assertTrue(b.member!!.again())
        m.pass(3000)
        assertNotEquals(first, m.together(a, b))
        assertEquals(2, m.opened.size)
    }

    @Test fun `one bad connection does not interrupt everybody over and over`() = runTest {
        val m = Meeting(this, 4).start(); val d = m.people.last()
        m.together(*m.people.toTypedArray())
        var last: String? = null
        // A place never lasts for this person, and they always ask for another.
        repeat(280) {
            d.live?.takeIf { it.approval.binding != last }?.let { last = it.approval.binding; it.approval.close(); d.member!!.again() }
            m.pass(50)
        }
        assertEquals(2, m.opened.size)
    }

    @Test fun `an approval that was lost is sent again to whoever asks`() = runTest {
        val m = Meeting(this, 3); val (a, b, c) = m.people
        var lost = 0
        m.trial.lose = { event, to -> to == b.device && readRtpDecision(fixture.node, event, b.key, m.trial.now()) != null && lost++ == 0 }
        m.start()
        assertEquals(1, lost)
        assertNull(b.live)
        m.pass(3000)
        m.together(a, b, c)
        assertEquals(1, m.opened.size)
    }

    @Test fun `an answer counts only for the invited join and for no more than it was offered`() = runTest {
        val m = Meeting(this, 2, 0); val (a, b) = m.people
        m.refused += b.device + Roles.CAMERA
        // The test answers in the second person's place.
        b.gone = true
        var asked: RtpChallenge? = null
        m.trial.lose = { event, to -> if (to == b.device) readRtpChallenge(fixture.node, m.trial.roster(), fixture.operator, 0, null, event, b.key, m.trial.now())?.let { asked = it }; false }
        m.trial.shown += listOf(a, b)
        m.start()
        val invited = assertNotNull(asked)
        assertEquals(setOf(Roles.MIC), invited.roles)
        fun answer(join: RtpPresence.Join = b.join, nonce: String = invited.nonce, tracks: Map<String, String> = mapOf(Roles.MIC to "11".repeat(16))) {
            m.keeper.receive(requestRtpSlots(fixture.node, m.trial.roster().let { it.copy(devices = it.devices + (b.device to join)) }, fixture.operator,
                invited.serial, nonce, tracks, b.key, m.trial.now()))
            runCurrent()
        }
        answer(tracks = mapOf(Roles.MIC to "11".repeat(16), Roles.CAMERA to "22".repeat(16)))
        answer(join = b.join.copy(join = "33".repeat(16)))
        answer(nonce = "44".repeat(16))
        assertTrue(m.opened.isEmpty())
        answer()
        assertEquals(listOf(a.device, b.device).sorted(), m.opened.single().devices)
    }
}
