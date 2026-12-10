package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.crypto.Digests
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.protocol.CALL_STUDIO_CHANNEL
import dev.forgesworn.kithmoot.protocol.CALL_STUDIO_MASTER
import dev.forgesworn.kithmoot.protocol.CallMembership
import dev.forgesworn.kithmoot.protocol.CallStudioControl
import dev.forgesworn.kithmoot.protocol.decodeCallStudioMixChange
import dev.forgesworn.kithmoot.protocol.decodeCallStudioRolePolicy
import dev.forgesworn.kithmoot.protocol.RosterEntry
import dev.forgesworn.kithmoot.protocol.decodeCallStudioStageRequest
import dev.forgesworn.kithmoot.protocol.MEETING_REPOST_SECONDS
import dev.forgesworn.kithmoot.protocol.MeetingPolicy
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.protocol.SignedMeetingPolicy
import dev.forgesworn.kithmoot.protocol.decodeMeetingOp
import dev.forgesworn.kithmoot.protocol.encodeHandOp
import dev.forgesworn.kithmoot.protocol.encodeMeetingOp
import dev.forgesworn.kithmoot.protocol.signAudioMeeting
import dev.forgesworn.kithmoot.protocol.signMeetingPolicy
import dev.forgesworn.kithmoot.protocol.verifyMeetingPolicy
import dev.forgesworn.kithmoot.protocol.verifyCallStudioRolePolicy
import dev.forgesworn.kithmoot.relay.Filter
import dev.forgesworn.kithmoot.relay.RoomTransport
import dev.forgesworn.kithmoot.relay.StoredHistoryUnavailableException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.*

/** The host's side of meeting mode: what `RoomWork` signs and posts on the
 *  control channel when the device that made the room runs it as a meeting. */
@OptIn(ExperimentalCoroutinesApi::class)
class RoomWorkMeetingTest {
    private val room = "a".repeat(64)
    private val key = ByteArray(32) { 9 }
    private val authoritySk = ByteArray(32) { 3 }
    private val authority = Schnorr.publicKeyHex(authoritySk)
    private val host = PrimaryIdentity.create(room, 1000, 100, ByteArray(32) { 1 }, ByteArray(32) { 4 })
    private val guest = PrimaryIdentity.create(room, 1000, 100, ByteArray(32) { 2 }, ByteArray(32) { 5 })

    private class Fixture(val incoming: MutableSharedFlow<NostrEvent>, val sent: MutableList<NostrEvent>, val transport: RoomTransport)
    private fun fixture(
        stored: suspend () -> List<NostrEvent> = { emptyList() },
        available: suspend () -> List<NostrEvent> = stored,
    ): Fixture {
        val incoming = MutableSharedFlow<NostrEvent>(extraBufferCapacity = 32)
        val sent = mutableListOf<NostrEvent>()
        return Fixture(incoming, sent, object : RoomTransport {
            override fun publish(event: NostrEvent) { sent.add(event) }
            override fun subscribe(filters: List<Filter>) = incoming
            override suspend fun queryStored(filters: List<Filter>, timeoutMs: Long) = stored()
            override suspend fun queryAvailable(filters: List<Filter>, timeoutMs: Long) = available()
            override suspend fun publishConfirmed(event: NostrEvent, timeoutMs: Long): Boolean { sent.add(event); return true }
            override suspend fun publishConfirmedGuarded(
                event: NostrEvent, generation: Long, stillAllowed: () -> Boolean, timeoutMs: Long,
            ): Boolean = if (generation == publicationGeneration() && stillAllowed()) {
                sent.add(event)
                true
            } else false
        })
    }
    private val storage = object : AssignmentStorage { var value: String? = null; override suspend fun load() = value; override suspend fun save(encrypted: String) { value = encrypted } }

    private fun TestScope.work(f: Fixture, sk: ByteArray? = authoritySk, nowMs: () -> Long = { 200_000 }) =
        RoomWork(room, key, host, f.transport, storage, backgroundScope, now = { 200 }, nowMs = nowMs, authority = authority, authoritySecretKey = sk)

    /** The meeting policy carried by a posted control event, checked as every other device checks it. */
    private fun posted(event: NostrEvent): MeetingPolicy {
        val message = assertNotNull(decodeChatEvent(event, room, key, 200, channel = "control"))
        val signed = assertNotNull(decodeMeetingOp(message.body))
        assertTrue(verifyMeetingPolicy(room, signed.policy, signed.sig, authority))
        return signed.policy
    }

    @Test fun live_audio_controls_arrive_while_assignment_history_is_pending_and_after_it_fails() = runTest {
        val history = CompletableDeferred<List<NostrEvent>>()
        val f = fixture(stored = { history.await() }, available = { emptyList() })
        val work = RoomWork(room, key, guest, f.transport, storage, backgroundScope, now = { 200 }, authority = authority)
        val opening = async { assertFailsWith<IllegalStateException> { work.open() } }
        runCurrent()

        suspend fun broadcast(policy: MeetingPolicy): SignedMeetingPolicy {
            val audio = signAudioMeeting(room, policy.version, authoritySk)
            val signed = SignedMeetingPolicy(policy, signMeetingPolicy(room, policy, authoritySk), audio)
            f.incoming.emit(encodeChatEvent(encodeMeetingOp(signed), host.participant, host.credential, room, key,
                host.deviceSecretKey, 200, channel = "control", credentialRoomId = room))
            runCurrent()
            return signed
        }

        val audience = MeetingPolicy(true, listOf(host.participant), 200_000)
        assertEquals(broadcast(audience), work.meeting.state.value.policy)
        assertFalse(opening.isCompleted)

        history.completeExceptionally(IllegalStateException("Assignment replay unavailable"))
        assertEquals("Assignment replay unavailable", opening.await().message)
        assertFalse(work.journal.state.value.ready)

        val stage = MeetingPolicy(true, listOf(host.participant, guest.participant).sorted(), 200_001)
        assertEquals(broadcast(stage), work.meeting.state.value.policy)
        work.close()
    }

    @Test fun only_the_device_holding_the_authority_key_can_run_a_meeting() = runTest {
        for (sk in listOf(null, ByteArray(32) { 6 })) {
            val f = fixture()
            val work = work(f, sk)
            work.open()
            assertFalse(work.moderator)
            assertFailsWith<IllegalStateException> { work.setMeetingMode(true) }
            assertFailsWith<IllegalStateException> { work.setSpeaker(guest.participant, true) }
            assertTrue(f.sent.none { event -> decodeChatEvent(event, room, key, 200, channel = "control")?.let { decodeMeetingOp(it.body) } != null })
            assertNull(work.meeting.state.value.meeting)
            work.close()
        }
    }

    @Test fun meeting_mode_puts_the_host_on_the_stage_and_every_change_outranks_the_last() = runTest {
        val f = fixture()
        var clock = 200_000L
        val work = work(f) { clock }
        work.open()
        assertTrue(work.moderator)
        work.setMeetingMode(true)
        val on = posted(f.sent.last())
        assertEquals(MeetingPolicy(true, listOf(host.participant), 200_001), on, "on, then the host added: two versions on")
        assertEquals(on, work.meeting.state.value.meeting, "adopted here at once")
        // A clock that went back still moves the version on.
        clock = 1_000
        work.setSpeaker(guest.participant, true)
        val withGuest = posted(f.sent.last())
        assertEquals(listOf(host.participant, guest.participant).sorted(), withGuest.speakers)
        assertEquals(200_002, withGuest.version)
        work.setSpeaker(guest.participant, false)
        assertEquals(MeetingPolicy(true, listOf(host.participant), 200_003), posted(f.sent.last()))
        work.setMeetingMode(false)
        assertEquals(MeetingPolicy(false, listOf(host.participant), 200_004), work.meeting.state.value.meeting)
        work.close()
    }

    @Test fun retrying_room_creation_keeps_the_newer_stage_policy() = runTest {
        val relay = fixture()
        val version = 199_000L
        val work = work(relay)
        try {
            work.publishInitialModeration(version, audio = true)
            assertEquals(MeetingPolicy(true, listOf(host.participant), version), work.meeting.state.value.meeting)
            assertTrue(work.meeting.state.value.liveAudio)
            work.setSpeaker(guest.participant, true)
            val updated = work.meeting.state.value.policy
            val published = relay.sent.size
            work.publishInitialModeration(version, audio = true)
            assertEquals(updated, work.meeting.state.value.policy)
            assertEquals(published, relay.sent.size)
        } finally {
            work.close()
        }
    }

    private fun roleRoster(member: RoomIdentity, role: String?, revision: Long): NostrEvent {
        val roomScope = "0".repeat(32)
        val roles = JsonArray(if (role == null) emptyList() else listOf(
            JsonArray(listOf(JsonPrimitive(member.participant), JsonPrimitive(role))),
        ))
        val signedFields = JsonArray(listOf(
            JsonPrimitive("kithmoot/v1/call-studio-roles"),
            JsonPrimitive(room), JsonPrimitive(roomScope), JsonPrimitive(0),
            JsonPrimitive(host.participant), JsonPrimitive(revision), roles,
        ))
        val signature = Schnorr.sign(Digests.sha256(signedFields.toString().toByteArray()), authoritySk, ByteArray(32)).toHex()
        val body = buildJsonObject {
            put("op", "studio-roles")
            put("call", roomScope)
            put("epoch", 0)
            put("owner", host.participant)
            put("revision", revision)
            put("roles", roles)
            put("sig", signature)
        }.toString()
        return encodeChatEvent(body, host.participant, host.credential, room, key, host.deviceSecretKey, 200, channel = CALL_STUDIO_CHANNEL)
    }

    @Test fun ordinary_mix_syncs_and_only_current_moderated_roles_can_edit() = runTest {
        val call = "9".repeat(32)
        fun participants() = listOf(host, guest).map { identity ->
            val roster = RosterEntry(identity.participant, identity.devicePubkey, identity.credential,
                updatedAt = 200, call = CallMembership(call, 199))
            Participant(identity.participant, listOf(roster), null, null)
        }
        val ownerRelay = fixture()
        val guestRelay = fixture()
        val owner = RoomWork(room, key, host, ownerRelay.transport, storage, backgroundScope,
            now = { 200 }, nowMs = { 200_005 }, authority = authority, authoritySecretKey = authoritySk,
            stageCall = { call }, stageParticipants = ::participants)
        val listener = RoomWork(room, key, guest, guestRelay.transport, storage, backgroundScope,
            now = { 200 }, nowMs = { 200_006 }, authority = authority, stageCall = { call }, stageParticipants = ::participants)
        val gain = CallStudioControl.GAIN
        val mute = CallStudioControl.MUTE
        val source = "${host.participant}:mic"
        fun inspect(event: NostrEvent) = assertNotNull(decodeChatEvent(event, room, key, 200, channel = CALL_STUDIO_CHANNEL))
        try {
            owner.open()
            listener.open()
            runCurrent()
            listener.editStudioMix(assertNotNull(listener.currentMix()).scope, source, gain, -6)
            val ordinaryEdit = guestRelay.sent.last()
            assertEquals(200_006L, inspect(ordinaryEdit).sentAtMs)
            assertEquals(-6, decodeCallStudioMixChange(inspect(ordinaryEdit).body)?.value)
            ownerRelay.incoming.emit(ordinaryEdit)
            runCurrent()
            val ordinary = assertNotNull(owner.currentMix())
            assertEquals(-6, ordinary.value(source, gain))
            assertEquals(0.25, ordinary.playbackGain(source, 0.5), 0.002)

            owner.setMeetingMode(true, audio = true)
            guestRelay.incoming.emit(ownerRelay.sent.last())
            runCurrent()
            val oldScope = assertNotNull(listener.currentMix()).scope
            assertEquals(emptySet(), assertNotNull(listener.currentMix()).editable)
            assertFailsWith<IllegalStateException> { listener.editStudioMix(oldScope, source, mute, 1) }

            val firstIndex = ownerRelay.sent.size
            owner.editStudioMix(assertNotNull(owner.currentMix()).scope, CALL_STUDIO_MASTER, gain, 3)
            val signed = assertNotNull(decodeCallStudioRolePolicy(inspect(ownerRelay.sent[firstIndex]).body))
            assertTrue(verifyCallStudioRolePolicy(room, signed, authority))
            for (event in ownerRelay.sent.drop(firstIndex)) guestRelay.incoming.emit(event)
            runCurrent()
            assertEquals(3, listener.currentMix()?.value(CALL_STUDIO_MASTER, gain))
            assertEquals(0, listener.currentMix()?.value(source, gain))

            val roster = roleRoster(guest, "moderator", 200_007)
            ownerRelay.incoming.emit(roster)
            guestRelay.incoming.emit(roster)
            runCurrent()
            val moderator = assertNotNull(listener.currentMix())
            assertEquals(setOf(mute), moderator.editable)
            assertEquals(0, moderator.value(CALL_STUDIO_MASTER, gain))
            assertFailsWith<IllegalStateException> { listener.editStudioMix(moderator.scope, source, gain, 12) }
            listener.editStudioMix(moderator.scope, source, mute, 1)
            val delegatedMute = guestRelay.sent.last()
            ownerRelay.incoming.emit(delegatedMute)
            runCurrent()
            assertEquals(0.0, owner.currentMix()?.playbackGain(source, 0.8))
            assertEquals(0.8, owner.currentMix()?.playbackGain("${host.participant}:screen-audio", 0.8))

            val revocation = roleRoster(guest, null, 200_008)
            ownerRelay.incoming.emit(revocation)
            guestRelay.incoming.emit(revocation)
            ownerRelay.incoming.emit(delegatedMute)
            runCurrent()
            assertEquals(0.8, owner.currentMix()?.playbackGain(source, 0.8))
            assertFailsWith<IllegalStateException> { listener.editStudioMix(moderator.scope, source, mute, 0) }

            owner.setMeetingMode(false)
            runCurrent()
            assertEquals(-6, owner.currentMix()?.value(source, gain))
        } finally {
            owner.close()
            listener.close()
        }
    }

    @Test fun delegates_request_stage_changes_and_only_the_owner_signs_them() = runTest {
        val member = PrimaryIdentity.create(room, 1000, 100, ByteArray(32) { 7 }, ByteArray(32) { 8 })
        var call = "9".repeat(32)
        var activeDevices = true
        fun participants() = listOf(host, member, guest).map { person ->
            val roster = RosterEntry(person.participant, person.devicePubkey, person.credential, updatedAt = 200,
                call = CallMembership(if (person == member && !activeDevices) "8".repeat(32) else call, 199))
            Participant(person.participant, listOf(roster), null, null)
        }
        val ownerRelay = fixture()
        val memberRelay = fixture()
        val owner = RoomWork(room, key, host, ownerRelay.transport, storage, backgroundScope,
            now = { 200 }, nowMs = { 200_000 }, authority = authority, authoritySecretKey = authoritySk,
            stageCall = { call }, stageParticipants = ::participants)
        val delegate = RoomWork(room, key, member, memberRelay.transport, storage, backgroundScope,
            now = { 200 }, authority = authority, stageCall = { call }, stageParticipants = ::participants)
        try {
            owner.open()
            delegate.open()
            runCurrent()
            owner.setMeetingMode(true, audio = true)
            memberRelay.incoming.emit(ownerRelay.sent.last())
            runCurrent()
            assertTrue(delegate.meeting.state.value.liveAudio)

            suspend fun setRole(role: String?, revision: Long) {
                val roster = roleRoster(member, role, revision)
                ownerRelay.incoming.emit(roster)
                memberRelay.incoming.emit(roster)
                runCurrent()
            }

            setRole("host", 200_001)
            assertFalse(delegate.canManageStage)
            assertFailsWith<IllegalStateException> { delegate.setSpeaker(guest.participant, true) }

            setRole("moderator", 200_002)
            assertTrue(delegate.canManageStage)
            assertFailsWith<IllegalStateException> { delegate.setMeetingMode(false) }
            delegate.setSpeaker(guest.participant, true)
            val requested = memberRelay.sent.last()
            val request = assertNotNull(decodeChatEvent(requested, room, key, 200, channel = CALL_STUDIO_CHANNEL))
            assertTrue(assertNotNull(decodeCallStudioStageRequest(request.body)).speaking)
            assertFalse(guest.participant in delegate.meeting.state.value.meeting!!.speakers)

            // An otherwise legitimate signed request cannot travel from a member's off-call device.
            activeDevices = false
            ownerRelay.incoming.emit(requested)
            runCurrent()
            assertFalse(guest.participant in owner.meeting.state.value.meeting!!.speakers)

            activeDevices = true
            ownerRelay.incoming.emit(requested)
            runCurrent()
            assertFalse(guest.participant in owner.meeting.state.value.meeting!!.speakers)
            delegate.setSpeaker(guest.participant, true)
            ownerRelay.incoming.emit(memberRelay.sent.last())
            runCurrent()
            assertTrue(guest.participant in posted(ownerRelay.sent.last()).speakers)
            memberRelay.incoming.emit(ownerRelay.sent.last())
            runCurrent()
            assertTrue(guest.participant in delegate.meeting.state.value.meeting!!.speakers)
            assertTrue(delegate.meeting.state.value.liveAudio)

            setRole("admin", 200_003)
            delegate.setSpeaker(guest.participant, false)
            val removal = memberRelay.sent.last()

            val firstCall = call
            call = "a".repeat(32)
            ownerRelay.incoming.emit(removal)
            runCurrent()
            assertTrue(guest.participant in owner.meeting.state.value.meeting!!.speakers)
            call = firstCall

            delegate.setSpeaker(guest.participant, false)
            ownerRelay.incoming.emit(memberRelay.sent.last())
            runCurrent()
            assertFalse(guest.participant in owner.meeting.state.value.meeting!!.speakers)
            memberRelay.incoming.emit(ownerRelay.sent.last())
            runCurrent()
            assertTrue(delegate.meeting.state.value.liveAudio)
            delegate.setSpeaker(guest.participant, true)
            val requestBeforeRevocation = memberRelay.sent.last()

            setRole(null, 200_004)
            ownerRelay.incoming.emit(requestBeforeRevocation)
            runCurrent()
            assertFalse(guest.participant in owner.meeting.state.value.meeting!!.speakers)
            assertFalse(delegate.canManageStage)
        } finally {
            owner.close()
            delegate.close()
        }
    }

    @Test fun meeting_controls_load_while_assignment_history_is_unavailable() = runTest {
        val ownerRelay = fixture()
        val owner = work(ownerRelay)
        owner.setMeetingMode(true)
        val start = ownerRelay.sent.single()

        val assignmentHistory = CompletableDeferred<List<NostrEvent>>()
        val guestRelay = fixture(stored = { assignmentHistory.await() }, available = { listOf(start) })
        val listener = RoomWork(room, key, guest, guestRelay.transport, storage, backgroundScope,
            now = { 200 }, authority = authority)
        try {
            val opening = backgroundScope.async { runCatching { listener.open() } }
            runCurrent()
            assertEquals(posted(start), listener.meeting.state.value.meeting,
                "A listener reads the stored speaker policy while assignments are still loading")
            assertFalse(listener.journal.state.value.ready)

            assignmentHistory.completeExceptionally(StoredHistoryUnavailableException())
            assertIs<StoredHistoryUnavailableException>(opening.await().exceptionOrNull())
            assertFalse(listener.journal.state.value.historyComplete)

            owner.setSpeaker(guest.participant, true)
            val promoted = ownerRelay.sent.last()
            guestRelay.incoming.emit(promoted)
            runCurrent()
            assertEquals(posted(promoted), listener.meeting.state.value.meeting)
        } finally {
            listener.close()
            owner.close()
        }
    }

    @Test fun a_raised_hand_comes_down_when_its_owner_is_made_a_speaker() = runTest {
        val f = fixture()
        val work = work(f)
        work.open()
        work.setMeetingMode(true)
        f.incoming.emit(encodeChatEvent(encodeHandOp(true), guest.participant, guest.credential, room, key, guest.deviceSecretKey, 200, channel = "control", credentialRoomId = room))
        runCurrent()
        assertEquals(setOf(guest.participant), work.meeting.state.value.hands.keys)
        work.setSpeaker(guest.participant, true)
        assertTrue(work.meeting.state.value.hands.isEmpty())
        work.close()
    }

    @Test fun a_meeting_that_is_on_is_posted_again_and_one_that_is_off_is_not() = runTest {
        val f = fixture()
        val work = work(f)
        work.open()
        work.setMeetingMode(true)
        val first = f.sent.size
        advanceTimeBy(MEETING_REPOST_SECONDS * 1000 + 1)
        assertEquals(first + 1, f.sent.size)
        assertEquals(work.meeting.state.value.meeting, posted(f.sent.last()), "the very same signed policy")
        work.setMeetingMode(false)
        val afterOff = f.sent.size
        advanceTimeBy(3 * MEETING_REPOST_SECONDS * 1000)
        assertEquals(afterOff, f.sent.size)
        work.close()
    }
}
