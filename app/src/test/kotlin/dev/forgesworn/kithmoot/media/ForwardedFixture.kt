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
import kotlinx.coroutines.test.runCurrent

/** Real signed and encrypted messages between several members and a keeper,
 * over a room that can lose them. Only the media transforms are stand-ins. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class ForwardedFixture {
    private val start = 1_900_000_000L
    val authority = ByteArray(32) { 1 }
    val operator = Schnorr.publicKeyHex(ByteArray(32) { 9 })
    val roomId = "ee".repeat(32)
    private val call = "cd".repeat(16)
    val node = requireNotNull(NodeRooms.read(NodeRooms.sign(authority, roomId, "https://node.example",
        Schnorr.publicKeyHex(ByteArray(32) { 8 }), start, endsAt = start + 7200).toJson(), start))
    private fun hex(n: Int, size: Int) = n.toString(16).padStart(size, '0')

    inner class Trial(val test: TestScope) {
        val people = mutableListOf<Person>()
        var epoch = 0L
        /** People the room shows on the call, whether or not they are members. */
        val shown = mutableListOf<Person>()
        var lose: (NostrEvent, String) -> Boolean = { _, _ -> false }
        val toKeeper = mutableListOf<NostrEvent>()
        /** A keeper of the test's own reads them instead. */
        var keep: ((NostrEvent) -> Unit)? = null
        var serial = 0L
        fun now() = start + test.currentTime / 1000
        fun roster() = RtpPresence(roomId, epoch, call, shown.associate { it.device to it.join })
        fun deliver(event: NostrEvent) {
            val to = event.tags.single { it.first() == "p" }[1]
            if (lose(event, to)) return
            if (to == node.authority) keep?.invoke(event) ?: toKeeper.add(event) else people.single { it.device == to }.receive(event)
        }
        fun person(n: Int, wants: Set<String> = setOf(Roles.MIC, Roles.CAMERA)) = Person(this, n, wants).also { people += it; shown += it }

        val nonces = mutableMapOf<Long, String>()
        fun invite(who: List<Person> = shown.toList(), at: Long = epoch): Long {
            serial++
            nonces[serial] = Entropy.bytes(16).toHex()
            sealRtpChallenges(node, roster().copy(epoch = at), operator, serial, nonces.getValue(serial),
                who.associate { it.device to setOf(Roles.MIC, Roles.CAMERA) }, authority, now()).values.forEach(::deliver)
            return serial
        }
        fun plan(who: List<Person> = shown.toList(), change: (Map<String, String>) -> Map<String, String> = { it }): RtpPlan {
            val asked = toKeeper.mapNotNull { readRtpRepeat(node, it, authority, now()) }.filter { it.serial == serial }.associateBy { it.device }
            toKeeper.clear()
            return RtpPlan(roomId, call, epoch, operator, serial, nonces.getValue(serial), who.map {
                RtpEndpoint(it.device, it.join.participant, it.join.sid, it.join.join, "signed-rtp-v1", change(asked.getValue(it.device).tracks))
            })
        }
        fun approve(plan: RtpPlan, seconds: Long = 210) {
            val permit = RtpAdmission.sign(node, plan, authority, now(), now() + seconds)
            sealRtpDecisions(node, plan, permit, authority, now()).values.forEach(::deliver)
        }
        /** Invite, collect and approve, as an ordinary keeper does. */
        fun round() { invite(); test.runCurrent(); approve(plan()); test.runCurrent() }
    }

    inner class Person(val trial: Trial, n: Int, var wants: Set<String>) : ForwardedRoom {
        override val node = this@ForwardedFixture.node
        override val key = ByteArray(32) { (40 + n).toByte() }
        override val device = Schnorr.publicKeyHex(key)
        val join = RtpPresence.Join(hex(n, 64), hex(n, 8), hex(n, 32))
        var between = false
        var gone = false
        /** Somebody whom the room does not show this person yet. */
        var unseen: Person? = null
        override fun presence() = trial.roster().takeIf { !between && device in it.devices }?.let { it.copy(devices = it.devices - setOfNotNull(unseen?.device)) }
        override fun over() = gone
        override suspend fun send(event: NostrEvent, current: () -> Boolean): Boolean { if (current()) trial.deliver(event); return true }
        val audiences = mutableListOf<Keys>()
        var member: ForwardedRtpMember? = null
        /** Set instead of [member] for a person with a whole call. */
        var call: ForwardedRtpCall? = null
        private val seen = mutableSetOf<String>()
        /** As the relay client does: the same event again is not delivered twice. */
        fun receive(event: NostrEvent) { if (seen.add(event.id)) { member?.receive(event); call?.receive(event) } }
        fun changed() { member?.changed(); call?.changed() }
        fun approvals() = SignedRtpCall(node, device, ::presence, { start * 1000 + trial.test.currentTime }, { trial.test.currentTime * 1_000_000 })
        fun start(scope: CoroutineScope) = apply {
            member = ForwardedRtpMember(this, approvals(), operator, scope, { wants }, { approval, plan -> Keys(approval, plan).also { audiences += it } },
                trial::now, { trial.test.currentTime })
        }
        val live get() = audiences.lastOrNull()?.takeIf { member!!.approved }

        inner class Keys(val approval: SignedRtpCall.Active, val plan: RtpPlan, retired: () -> Unit = {}) : ForwardedKeys {
            private val group = ForwardedRtpGroup(approval.audience, approval.tracks) { _, send, _, _, record, _ ->
                if (send) record.fill(42, 80, 112)
                AutoCloseable {}
            }
            private val own = group.publish(key, trial.now(), approval.expiresAt)
            private val from = mutableSetOf<String>()
            init { approval.onRetire { group.close(); retired() } }
            override fun receive(event: NostrEvent) = group.receiveFrom(event, key, trial.now())?.also { from += it }
            override fun heard() = from.toSet()
            override fun sealedFor(device: String) = own[device]
            override fun sealedAgain(device: String) = if (device in own) group.publishAgain(key, device, trial.now(), approval.expiresAt) else null
            val complete get() = group.ready()
        }
    }
}
