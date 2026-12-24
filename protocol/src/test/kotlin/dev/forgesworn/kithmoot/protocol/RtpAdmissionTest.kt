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

    @Test fun signedRequestsDeclareOnlyTheLocalJoinAndProposedTracksToTheKeeper() {
        val secret = ByteArray(32) { 85 }
        val device = dev.forgesworn.kithmoot.crypto.Schnorr.publicKeyHex(secret)
        val tracks = plan.members.first().tracks
        val state = presence(plan).copy(devices = mapOf(device to presence(plan).devices.getValue(local)))
        fun request(values: Map<String, String> = tracks, current: RtpPresence = state, serial: Long = plan.serial) =
            requestRtpSlots(node, current, plan.operator, serial, plan.nonce, values, secret, now)
        val event = request()
        assertFalse(event.content.contains(device))
        assertNull(unwrapSignal(event, authority, node.room, now))
        fun read(key: ByteArray, at: Long = now) =
            readSignalPayload(event, key, node.room, at, SIGNAL_MAX_AGE_SECONDS) { inner, body -> inner.pubkey to body }
        assertNull(read(secret))
        assertNull(read(authority, now + SIGNAL_MAX_AGE_SECONDS + 1))
        val (signer, body) = read(authority)!!
        assertEquals(device, signer)
        assertEquals(9, body.size)
        assertEquals("fleetwing-ready-v1", body.string("type"))
        assertEquals(node.event.id, body.string("nodeId"))
        assertEquals(plan.nonce, body.string("nonce"))
        assertEquals(plan.serial, body.number("serial"))
        assertEquals(plan.call, body.string("call"))
        val endpoint = body.getValue("endpoint").jsonObject
        assertEquals(device, endpoint.string("device"))
        assertEquals("signed-rtp-v1", endpoint.string("profile"))
        assertEquals(state.devices.getValue(device).join, endpoint.string("join"))
        assertEquals(tracks, endpoint.getValue("tracks").jsonObject.mapValues { it.value.jsonPrimitive.content })
        assertThrows(IllegalArgumentException::class.java) { request(current = state.copy(devices = emptyMap())) }
        assertThrows(IllegalArgumentException::class.java) { request(current = state.copy(epoch = -1)) }
        assertThrows(IllegalArgumentException::class.java) { request(serial = 0) }
        assertThrows(IllegalArgumentException::class.java) { request(mapOf("screen-audio" to plan.nonce)) }
        assertThrows(IllegalArgumentException::class.java) { request(mapOf("camera" to plan.nonce, "mic" to plan.nonce)) }
    }

    private val browser = javaClass.getResourceAsStream("/forwarded-rtp-keeper.json")!!
        .bufferedReader().use { Json.parseToJsonElement(it.readText()).jsonObject }

    @Test fun theNodeIsToldTheSameRoutesInTheSameOrderAsByABrowserKeeper() {
        val routes = projectRtpRoutes(node, plan, permit, now)
        val expected = browser.getValue("routes").jsonObject
        assertEquals(expected.string("digest"), routes.digest)
        assertEquals(expected.getValue("lease").jsonObject.number("expires"), routes.expires)
        assertEquals(browser.getValue("devices").jsonArray.map { it.jsonPrimitive.content }, routes.devices)
        assertEquals(expected.getValue("sources").toString(), routes.sources.toString())
        assertThrows(IllegalArgumentException::class.java) { projectRtpRoutes(node, plan.copy(serial = 9), permit, now) }
    }

    @Test fun theKeeperReadsABrowsersRequestAndRefusesOneThatIsOutOfShape() {
        val row = browser.getValue("request").jsonObject
        val event = NostrEvent.fromJson(row.getValue("event").jsonObject)
        val request = readRtpRequest(node, event, authority, now)!!
        val expected = row.getValue("endpoint").jsonObject
        assertEquals(listOf(plan.call, plan.epoch, plan.operator, plan.serial, plan.nonce),
            listOf(request.call, request.epoch, request.operator, request.serial, request.nonce))
        assertEquals(expected.string("device"), request.endpoint.device)
        assertEquals(expected.getValue("tracks").jsonObject.mapValues { it.value.jsonPrimitive.content }, request.endpoint.tracks)
        assertNull(readRtpRequest(node, event, ByteArray(32) { 2 }, now))
        assertNull(readRtpRequest(node, event, authority, now + SIGNAL_MAX_AGE_SECONDS + 1))
        val secret = ByteArray(32) { 85 }
        val body = readSignalPayload(event, authority, node.room, now, SIGNAL_MAX_AGE_SECONDS) { _, value -> value }!!
        fun sent(key: ByteArray = secret, change: (JsonObject) -> JsonObject = { it }) = readRtpRequest(node,
            wrapSignalPayload(node.room, change(body), key, node.authority, ByteArray(32) { 7 }, now, ByteArray(32), ByteArray(32), ByteArray(32), node.endsAt).wrap, authority, now)
        fun endpoint(field: String, value: JsonElement) = { it: JsonObject ->
            JsonObject(it + ("endpoint" to JsonObject(it.getValue("endpoint").jsonObject + (field to value)))) }
        assertNotNull(sent())
        // Somebody else's device, another room's node, a surplus field, one name for two sources, sound of no screen.
        assertNull(sent(ByteArray(32) { 86 }))
        assertNull(sent { JsonObject(it + ("nodeId" to JsonPrimitive("0".repeat(64)))) })
        assertNull(sent { JsonObject(it + ("more" to JsonPrimitive(1))) })
        assertNull(sent(change = endpoint("tracks", buildJsonObject { put("mic", plan.nonce); put("camera", plan.nonce) })))
        assertNull(sent(change = endpoint("tracks", buildJsonObject { put("screen-audio", plan.nonce) })))
        assertNull(sent(change = endpoint("profile", JsonPrimitive("mesh"))))
    }

    @Test fun theOwnersDevicesTellEachOtherWhoKeepsTheCall() {
        val row = browser.getValue("keeping").jsonObject
        val expected = RtpKeeping(row.string("device"), row.number("since"))
        assertEquals(expected, readRtpKeeping(node, plan.call, NostrEvent.fromJson(row.getValue("event").jsonObject), authority, now))
        val own = sealRtpKeeping(node, plan.call, expected.copy(done = true), authority, now)
        assertEquals(expected.copy(done = true), readRtpKeeping(node, plan.call, own, authority, now))
        assertNull(readRtpKeeping(node, plan.nonce, own, authority, now))
        assertNull(readRtpKeeping(node, plan.call, own, authority, now + SIGNAL_MAX_AGE_SECONDS + 1))
        // Anybody can write to the room's key, but not in its name.
        val body = readSignalPayload(own, authority, node.room, now, SIGNAL_MAX_AGE_SECONDS) { _, value -> value }!!
        val forged = wrapSignalPayload(node.room, body, ByteArray(32) { 86 }, node.authority, ByteArray(32) { 7 }, now, ByteArray(32), ByteArray(32), ByteArray(32), node.endsAt).wrap
        assertNull(readRtpKeeping(node, plan.call, forged, authority, now))
    }

    @Test fun anotherMemberCanSayThatThisDevicesKeysAreMissing() {
        val asking = ByteArray(32) { 85 }; val asked = ByteArray(32) { 86 }
        val device = dev.forgesworn.kithmoot.crypto.Schnorr.publicKeyHex(asking)
        val other = dev.forgesworn.kithmoot.crypto.Schnorr.publicKeyHex(asked)
        val mine = presence(plan).devices.getValue(local)
        val tracks = plan.members.first().tracks
        val event = requestRtpSlots(node, presence(plan).copy(devices = mapOf(device to mine)), plan.operator, plan.serial,
            plan.nonce, tracks, asking, now, recipient = other)
        val repeat = readRtpRepeat(node, event, asked, now)!!
        assertEquals(listOf(device, mine.join, plan.serial, plan.nonce, tracks),
            listOf(repeat.device, repeat.join, repeat.serial, repeat.nonce, repeat.tracks))
        assertNull(readRtpRepeat(node, event, authority, now))
        assertNull(readRtpRepeat(node, event, asked, now + SIGNAL_MAX_AGE_SECONDS + 1))
        assertNull(rtpGrantSender(event, asked, node.room, now))
    }

    @Test fun invitationRequiresTheKeeperCurrentJoinPinnedOperatorAndLocalRoleChoice() {
        val secret = ByteArray(32) { 85 }
        val device = dev.forgesworn.kithmoot.crypto.Schnorr.publicKeyHex(secret)
        val mine = presence(plan).devices.getValue(local)
        val state = presence(plan).copy(devices = mapOf(device to mine))
        fun make(signer: ByteArray = authority, join: String = mine.join): NostrEvent {
            val body = buildJsonObject {
                put("type", "fleetwing-challenge-v1")
                put("roomId", node.room)
                put("nodeId", node.event.id)
                put("call", plan.call)
                put("epoch", plan.epoch)
                put("operator", plan.operator)
                put("serial", plan.serial)
                put("nonce", plan.nonce)
                put("participant", mine.participant)
                put("sid", mine.sid)
                put("join", join)
                put("roles", buildJsonArray { add("mic"); add("camera") })
            }
            fun bytes(n: Int) = ByteArray(32) { n.toByte() }
            return wrapSignalPayload(node.room, body, signer, device, bytes(5), now,
                bytes(6), bytes(7), bytes(8), node.endsAt).wrap
        }
        val wrap = make()
        fun read(event: NostrEvent = wrap, pinned: String = plan.operator, previous: Long = 0,
                 role: String = "mic", at: Long = now) =
            readRtpChallenge(node, state, pinned, previous, setOf(role), event, secret, at)
        assertEquals(RtpChallenge(plan.serial, plan.nonce, setOf("mic", "camera"), now), read())
        // Without a choice made in advance, the invitation says what it allows.
        assertEquals(setOf("mic", "camera"), readRtpChallenge(node, state, plan.operator, 0, null, wrap, secret, now)?.roles)
        assertNull(unwrapSignal(wrap, secret, node.room, now))
        assertNull(read(make(signer = secret)))
        assertNull(read(make(join = "0".repeat(32))))
        assertNull(read(previous = plan.serial))
        assertNull(read(pinned = device))
        assertNull(read(role = "screen"))
        assertNull(read(at = now + SIGNAL_MAX_AGE_SECONDS + 1))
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
        // One of the two is not shown on the join that the keeper approved.
        room = presence(plan).let { it.copy(devices = it.devices - next.members.last().device) }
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

    @Test fun somebodyNewInTheRoomEndsNothingAndIsGivenNothing() {
        val two = plan.copy(serial = 9, members = plan.members.filter { it.device == local } + plan.members.first { it.device != local })
        var room = presence(two)
        val call = SignedRtpCall(node, local, { room }, { now * 1000 })
        val active = call.open(two, issue(two), plan.operator)
        room = presence(plan)
        assertTrue(active.current())
        assertTrue(active.admits(local, room))
        assertEquals(two.members.map { it.device }.toSet(), active.tracks.keys)
        // Leaving, or coming back on another join, still ends it.
        val other = two.members.last().device
        for (change in listOf<(RtpPresence) -> RtpPresence>({ it.copy(devices = it.devices - other) },
            { it.copy(devices = it.devices + (other to it.devices.getValue(other).copy(join = "15".repeat(16)))) },
            { it.copy(epoch = it.epoch + 1) }, { it.copy(call = "11".repeat(16)) })) {
            val later = two.copy(serial = two.serial + 1)
            val fresh = SignedRtpCall(node, local, { room }, { now * 1000 })
            room = presence(plan)
            val open = fresh.open(later, issue(later), plan.operator)
            assertTrue(open.current())
            room = change(room)
            assertFalse(open.current())
            fresh.close()
        }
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

    @Test fun opensOneListenerAfterThirtyOneEarlyGrantsAndTwoPresenters() {
        val keys = List(32) { i -> ByteArray(32) { (50 + i).toByte() } }
        fun id(n: Int) = n.toString(16).padStart(32, '0')
        val roles = listOf("mic", "camera", "screen", "screen-audio")
        val members = keys.mapIndexed { i, key ->
            val device = dev.forgesworn.kithmoot.crypto.Schnorr.publicKeyHex(key)
            RtpEndpoint(device, device, id(i + 1).takeLast(8), id(i + 1), "signed-rtp-v1",
                roles.take(if (i in 1..2) 4 else 2).mapIndexed { j, role -> role to id(100 + i * 4 + j) }.toMap())
        }
        val all = plan.copy(members = members)
        val listener = members.first().device
        var live: RtpPresence? = presence(all)
        val call = SignedRtpCall(node, listener, { live }, { now * 1000 })
        val permit = issue(all)
        val generation = RtpAdmission.verify(node, all, permit, now).take(32)
        val rows = members.map { ForwardedAudience.Member(it.device, it.join) }
        val tracks = members.associate { it.device to it.tracks }
        var installed = 0
        var retired = 0
        // The test double checks installation counts, never media or playout.
        val installer = ForwardedRtpGroup.Installer { _, send, _, _, record, _ ->
            if (send) record.fill(42, 80, 112)
            installed++
            AutoCloseable { retired++ }
        }
        val pending = PendingRtpGrants(listener) { live }
        val changed = PendingRtpGrants(listener) { live }
        var envelopes = 0
        for (i in keys.indices.reversed()) {
            if (i == 0) continue
            val sender = ForwardedAudience(all.room, all.call, all.epoch, generation, rows,
                members[i].device, ForwardedAudience.Profile.RTP)
            val grants = ForwardedRtpGroup(sender, tracks, installer).use { it.publish(keys[i], now) }
            envelopes += grants.size
            val event = grants.getValue(listener)
            assertFalse(pending.stage(event, keys[i], now))
            assertFalse(pending.stage(event, keys[0], now + 21))
            assertTrue(pending.stage(event, keys[0], now))
            assertFalse(pending.stage(event, keys[0], now))
            if (i == 1) assertTrue(changed.stage(event, keys[0], now))
        }
        assertEquals(31, pending.size)
        assertEquals(66, installed)
        assertEquals(installed, retired)
        val active = call.open(all, permit, all.operator)
        ForwardedRtpGroup(active.audience, active.tracks, installer).use { target ->
            envelopes += target.publish(keys[0], now).size
            assertEquals(992, envelopes)
            val received = mutableSetOf<String>()
            pending.drain(active) { event ->
                assertTrue(received.add(requireNotNull(target.receiveFrom(event, keys[0], now))))
            }
            assertEquals(members.drop(1).map { it.device }.toSet(), received)
            assertTrue(target.ready())
            assertEquals(68, installed - retired)
            assertEquals(0, pending.size)
            assertThrows(IllegalStateException::class.java) { pending.drain(active) { fail() } }
            live = null
            assertThrows(IllegalStateException::class.java) { changed.drain(active) { fail() } }
            assertEquals(0, changed.size)
        }
        call.close()
        assertEquals(installed, retired)
    }

    private inner class Removal {
        val secret = ByteArray(32) { 85 }
        val device = dev.forgesworn.kithmoot.crypto.Schnorr.publicKeyHex(secret)
        val mine = plan.members.first().copy(device = device)
        val prior = plan.copy(members = listOf(mine) + plan.members.drop(1))
        var room = presence(prior)
        var ns = 0L
        var wall = now * 1000
        val call = SignedRtpCall(node, device, { room }, { wall }, { ns })
        val old = call.open(prior, issue(prior), plan.operator)
        var removed = setOf(prior.members.last().participant)
        var roles = setOf("mic")
        val nonce = "ae".repeat(16)
        val survivor = prior.members[1].copy(tracks = mapOf("mic" to "ac".repeat(16)))
        val next = prior.copy(epoch = prior.epoch + 1, serial = prior.serial + 1, nonce = nonce,
            members = listOf(mine, survivor))

        fun drain() {
            room = presence(next)
            assertFalse(old.current())
        }
        fun arm() = old.afterRemoval({ removed }, { roles })
        fun challenge(serial: Long = next.serial): NostrEvent {
            val body = buildJsonObject {
                put("type", "fleetwing-challenge-v1")
                put("roomId", node.room); put("nodeId", node.event.id); put("call", next.call)
                put("epoch", next.epoch); put("operator", next.operator); put("serial", serial)
                put("nonce", next.nonce); put("participant", mine.participant)
                put("sid", mine.sid); put("join", mine.join)
                put("roles", buildJsonArray { add("mic"); add("camera") })
            }
            fun bytes(n: Int) = ByteArray(32) { n.toByte() }
            return wrapSignalPayload(node.room, body, authority, device, bytes(5), now,
                bytes(6), bytes(7), bytes(8), node.endsAt).wrap
        }
        fun requested(recovery: RtpRemoval): RtpPlan {
            val event = recovery.request(challenge(), secret)
            val tracks = readSignalPayload(event, authority, node.room, now, SIGNAL_MAX_AGE_SECONDS) { _, body ->
                body.getValue("endpoint").jsonObject.getValue("tracks").jsonObject.mapValues { it.value.jsonPrimitive.content }
            }!!
            assertEquals(setOf("mic"), tracks.keys)
            assertFalse(tracks.getValue("mic") in prior.members.flatMap { it.tracks.values })
            return next.copy(members = listOf(mine.copy(tracks = tracks), survivor))
        }
        fun decision(replacement: RtpPlan, lifetime: Long = 240): RtpDecision {
            val p = RtpAdmission.sign(node, replacement, authority, now, now + lifetime)
            return RtpDecision(replacement, p, RtpAdmission.verify(node, replacement, p, now))
        }
    }

    @Test fun removalRequiresDrainAndFreshLocalChoiceOnTheOriginalJoin() {
        val f = Removal()
        assertThrows(IllegalStateException::class.java) { f.arm() }
        f.drain()
        val recovery = f.arm()
        val proposal = f.requested(recovery)
        assertThrows(IllegalStateException::class.java) { f.arm() }
        val next = recovery.accept(f.decision(proposal))
        assertTrue(next.current())
        assertNotEquals(f.old.binding, next.binding)
        assertEquals(proposal.members.first().tracks, next.tracks[f.device])
        assertThrows(IllegalStateException::class.java) { recovery.accept(f.decision(proposal)) }
        assertTrue(next.current())
        f.call.close()
    }

    @Test fun refusesUnrelatedRekeysChangedRolesAndInvalidInvitations() {
        for (change in listOf("scheduled", "role", "join", "epoch", "closed", "timeout", "wrong serial")) {
            val f = Removal()
            f.drain()
            when (change) {
                "scheduled" -> f.removed = emptySet()
                "role" -> f.roles = setOf("screen")
                "join" -> f.room = f.room.copy(devices = f.room.devices + (f.device to
                    f.room.devices.getValue(f.device).copy(join = "bc".repeat(16))))
                "epoch" -> f.room = f.room.copy(epoch = f.room.epoch + 1)
                "closed" -> f.call.close()
            }
            assertThrows(change, RuntimeException::class.java) {
                val attempt = f.arm()
                if (change == "timeout") f.ns += 20_000_000_000L
                attempt.request(f.challenge(f.next.serial + if (change == "wrong serial") 1 else 0), f.secret)
            }
            f.call.close()
        }
    }

    @Test fun evenSignedReplacementsCannotWidenThePreviousAudienceOrOverrideNewConsent() {
        for (change in listOf("consent", "expired", "role", "reuse", "order", "join", "nonce", "longer", "roster")) {
            val f = Removal()
            f.drain()
            val attempt = f.arm()
            val requested = f.requested(attempt)
            val mine = requested.members.first()
            val other = requested.members.last()
            val changed = when (change) {
                "role" -> requested.copy(members = listOf(mine.copy(tracks = mine.tracks + ("camera" to "be".repeat(16))), other))
                "reuse" -> requested.copy(members = listOf(mine, other.copy(tracks = f.prior.members.last().tracks)))
                "order" -> requested.copy(members = requested.members.reversed())
                "join" -> requested.copy(members = listOf(mine, other.copy(join = "bd".repeat(16))))
                "nonce" -> requested.copy(nonce = "ad".repeat(16))
                else -> requested
            }
            val decision = f.decision(changed, if (change == "longer") 241 else 240)
            if (change == "consent") f.roles = emptySet()
            if (change == "roster") f.removed = f.removed + other.participant
            if (change == "expired") f.wall += 240_000L
            assertThrows(change, RuntimeException::class.java) { attempt.accept(decision) }
            assertThrows(IllegalStateException::class.java) { attempt.accept(decision) }
            f.call.close()
        }
    }
}
