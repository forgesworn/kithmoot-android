package dev.forgesworn.kithmoot.protocol

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class RtpAdmissionTest {
    private val vector = javaClass.getResourceAsStream("/forwarded-rtp-admission.json")!!
        .bufferedReader().use { Json.parseToJsonElement(it.readText()).jsonObject }
    private fun JsonObject.string(name: String) = getValue(name).jsonPrimitive.content
    private fun JsonObject.number(name: String) = getValue(name).jsonPrimitive.long
    private fun permit(name: String) = vector.getValue(name).jsonObject.let {
        RtpPermit(it.number("issued"), it.number("expires"), it.string("signature"))
    }
    private val permit = permit("permit")
    private val now = permit.issued
    private val node = NodeRooms.read(vector.getValue("event"), now)!!
    private val plan = vector.getValue("plan").jsonObject.let { obj ->
        RtpPlan(obj.string("room"), obj.string("call"), obj.number("epoch"), obj.string("operator"),
            obj.number("serial"), obj.string("nonce"), obj.getValue("members").jsonArray.map { row ->
                val m = row.jsonObject
                RtpEndpoint(m.string("device"), m.string("participant"), m.string("sid"), m.string("join"),
                    m.string("profile"), m.getValue("tracks").jsonObject.mapValues { it.value.jsonPrimitive.content })
            })
    }
    private val local = plan.members.first().device
    private val authority = ByteArray(32) { 1 }
    private fun issue(value: RtpPlan) = RtpAdmission.sign(node, value, authority, now, now + 240)
    private fun presence(value: RtpPlan) = RtpPresence(value.room, value.epoch, value.call,
        value.members.associate { it.device to RtpPresence.Join(it.participant, it.sid, it.join) })

    @Test fun verifiesTheBrowserKeeperDecisionAndTheSameGenerationOnRenewal() {
        val digest = vector.string("digest")
        assertEquals(digest, RtpAdmission.verify(node, plan.copy(members = plan.members.reversed()), permit, now))
        assertEquals(digest, RtpAdmission.verify(node, plan, permit("renewal"), now + 61))
        assertEquals(digest, RtpAdmission.verify(node, plan, issue(plan), now))
        assertEquals(vector.string("generation"), digest.take(32))
        assertThrows(IllegalArgumentException::class.java) { RtpAdmission.verify(node, plan, permit, permit.expires) }
        assertThrows(IllegalArgumentException::class.java) { RtpAdmission.verify(node, plan, permit("renewal"), now) }
        assertThrows(IllegalArgumentException::class.java) { RtpAdmission.verify(node, plan, permit.copy(expires = now + 121), now) }
        assertThrows(IllegalArgumentException::class.java) { RtpAdmission.sign(node, plan, authority, now, now + 301) }
        assertThrows(IllegalArgumentException::class.java) { RtpAdmission.sign(node, plan, ByteArray(32) { 2 }, now, now + 60) }
        assertThrows(IllegalArgumentException::class.java) {
            RtpAdmission.verify(node.copy(authority = plan.operator), plan, permit, now)
        }
    }

    @Test fun browserApprovalIsPrivateFreshAndNeverAnOrdinarySignal() {
        val fixture = javaClass.getResourceAsStream("/forwarded-rtp-decision.json")!!
            .bufferedReader().use { Json.parseToJsonElement(it.readText()).jsonObject }
        val wrap = NostrEvent.fromJson(fixture.getValue("wrap"))
        val secret = ByteArray(32) { 85 }
        val decision = readRtpDecision(node, wrap, secret, now)!!
        assertEquals(fixture.string("digest"), decision.digest)
        assertEquals(plan.members.drop(1), decision.plan.members.drop(1))
        assertEquals(plan.serial, decision.plan.serial)
        assertEquals(plan.call, decision.plan.call)
        assertNull(unwrapSignal(wrap, secret, node.room, now))
        assertNull(readRtpDecision(node, wrap, ByteArray(32) { 86 }, now))
        assertNull(readRtpDecision(node, wrap, secret, now + 21))
        assertNull(readRtpDecision(node.copy(authority = plan.operator), wrap, secret, now))
        assertNull(readRtpDecision(node, wrap.copy(content = wrap.content.dropLast(1)), secret, now))
    }

    @Test fun siblingDevicesFollowTheSignedParticipantAcrossDifferentJoins() {
        val sibling = plan.members[1].copy(participant = plan.members.first().participant)
        val audience = plan.copy(members = listOf(plan.members.first(), sibling) + plan.members.drop(2))
        val call = SignedRtpCall(node, local, { presence(audience) }, { now * 1000 })
        val active = call.open(audience, issue(audience), audience.operator)
        assertEquals(setOf(local, sibling.device), active.ownDevices)
        call.close()
    }

    @Test fun browserOperatorProofAuthenticatesOnlyThisOfferAnswerAndEndpoint() {
        val exchange = vector.getValue("exchange").jsonObject
        val offer = exchange.string("offer")
        val answer = exchange.string("answer")
        val proof = exchange.string("proof")
        val call = SignedRtpCall(node, local, { presence(plan) }, { now * 1000 })
        val group = call.open(plan, permit, plan.operator)
        assertEquals(exchange.string("label"), group.label)
        assertNotEquals(local, group.label)
        assertTrue(group.authenticate(offer, answer, proof))
        assertFalse(RtpAdmission.verifyAnswer(plan.operator, group.binding, group.label, offer, answer.trim(), proof))
        assertFalse(RtpAdmission.verifyAnswer(plan.operator, group.binding, plan.members[1].device, offer, answer, proof))
        assertFalse(RtpAdmission.verifyAnswer(node.authority, group.binding, group.label, offer, answer, proof))
        assertFalse(group.authenticate(offer.trim(), answer, proof))
        assertFalse(group.current())
        call.close()
    }

    @Test fun rejectsUnapprovedRoutesJoinsRolesAndPresenters() {
        val first = plan.members.first()
        fun change(member: RtpEndpoint) = plan.copy(members = listOf(member) + plan.members.drop(1))
        for (p in listOf(plan.copy(operator = "ae".repeat(32)), plan.copy(epoch = 8), plan.copy(nonce = "44".repeat(16)),
            plan.copy(serial = 10), plan.copy(call = "22".repeat(16)), change(first.copy(sid = "11223344")),
            change(first.copy(join = "22".repeat(16))), change(first.copy(participant = plan.members[1].participant)),
            change(first.copy(tracks = mapOf("mic" to "22".repeat(16)))))) {
            assertThrows(IllegalArgumentException::class.java) { RtpAdmission.verify(node, p, permit, now) }
        }
        for (p in listOf(plan.copy(members = plan.members + first), change(first.copy(profile = "other")),
            change(first.copy(tracks = mapOf("screen-audio" to "12".repeat(16)))),
            change(first.copy(tracks = first.tracks + ("screen" to "22".repeat(16)))),
            change(first.copy(tracks = plan.members[1].tracks)), change(first.copy(tracks = emptyMap())))) {
            assertThrows(IllegalArgumentException::class.java) { issue(p) }
        }
    }

    @Test fun renewsInPlaceAndRetiresBeforeTryingANewerApprovalEvenIfItCannotOpen() {
        var wall = now * 1000
        var ns = 0L
        var room: RtpPresence? = presence(plan)
        val call = SignedRtpCall(node, local, { room }, { wall }, { ns })
        val group = call.open(plan, permit, plan.operator)
        var stopped = 0
        group.onRetire { stopped++ }
        assertTrue(group.current())
        wall += 61_000
        ns += 61_000_000_000L
        assertTrue(group.renew(permit("renewal")))
        assertFalse(group.renew(permit("renewal")))
        assertEquals(199000L, group.remainingMillis())
        assertThrows(IllegalArgumentException::class.java) { call.open(plan, permit, plan.operator) }
        assertThrows(IllegalArgumentException::class.java) { call.open(plan.copy(serial = 9), permit, plan.operator) }
        assertTrue(group.current())
        assertEquals(0, stopped)
        val otherEpoch = plan.copy(epoch = plan.epoch + 1, serial = 10)
        assertThrows(IllegalArgumentException::class.java) { call.open(otherEpoch, issue(otherEpoch), plan.operator) }
        assertTrue(group.current())
        val next = plan.copy(serial = 9, members = plan.members.take(2))
        assertThrows(IllegalStateException::class.java) { call.open(next, issue(next), plan.operator) }
        assertEquals(1, stopped)
        assertFalse(group.current())
        room = presence(next)
        assertThrows(IllegalArgumentException::class.java) { call.open(next, issue(next), plan.operator) }
        val fresh = next.copy(serial = 10)
        val active = call.open(fresh, issue(fresh), plan.operator)
        assertTrue(active.current())
        room = null
        assertFalse(active.current())
        room = presence(fresh)
        assertFalse(active.current())
        val last = fresh.copy(serial = 11)
        val expiring = call.open(last, issue(last), plan.operator)
        wall -= 15_000
        ns += 180_000_000_000L
        assertFalse(expiring.current())
        call.close()
    }

    @Test fun originalRosterAndOperatorAreRequiredAndUnrelatedEventsCannotWithdraw() {
        var room = presence(plan)
        val call = SignedRtpCall(node, local, { room }, { now * 1000 })
        assertThrows(IllegalStateException::class.java) { call.open(plan, permit, "21".repeat(32)) }
        val fresh = plan.copy(serial = 9)
        val active = call.open(fresh, issue(fresh), plan.operator)
        val unrelated = fresh.copy(serial = 10, call = "11".repeat(16))
        assertThrows(IllegalArgumentException::class.java) { call.open(unrelated, issue(unrelated), plan.operator) }
        assertTrue(active.current())
        val join = room.devices.getValue(local)
        room = room.copy(devices = room.devices + (local to join.copy(join = "15".repeat(16))))
        assertFalse(active.current())
        call.close()
    }
}
