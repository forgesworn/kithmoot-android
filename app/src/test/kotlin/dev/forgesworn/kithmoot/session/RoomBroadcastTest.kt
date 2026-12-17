package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.protocol.CallMembership
import dev.forgesworn.kithmoot.protocol.KIND_ROSTER
import dev.forgesworn.kithmoot.protocol.MeetingPolicy
import dev.forgesworn.kithmoot.protocol.SignedMeetingPolicy
import dev.forgesworn.kithmoot.protocol.decodeRosterEvent
import dev.forgesworn.kithmoot.protocol.signMeetingPolicy
import dev.forgesworn.kithmoot.support.FakeRelay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class RoomBroadcastTest {
    @Test
    fun `consent and renewal use the active Android roster token and withdrawal stops the lease`() = runTest {
        val test = Fixture(this)
        test.join()
        test.roles()
        test.offer()
        runCurrent()
        val guest = test.guest
        assertEquals("https://x.com/i/spaces/Example", guest.notice.value?.url)
        assertEquals(BroadcastGuestNotice.Choice.ASK, guest.notice.value?.choice)

        val attendance = test.roster(test.phone)
        assertTrue(Regex("[0-9a-f]{8}").matches(checkNotNull(attendance.sid)))
        assertTrue(guest.answer(OFFER, allow = true))
        assertEquals(attendance.callJoin, test.writes(BroadcastChannel.PREPARATION).single()["join"])
        assertEquals("allow", test.writes(BroadcastChannel.PREPARATION).single()["op"])

        test.live()
        runCurrent()
        assertTrue(guest.notice.value?.live == true)
        assertEquals(BroadcastGuestNotice.Choice.ALLOWED, guest.notice.value?.choice)
        assertEquals(RUN, test.writes(BroadcastChannel.LIVE).single()["run"])
        assertEquals("renew", test.writes(BroadcastChannel.LIVE).single()["op"])

        advanceTimeBy(5_001)
        runCurrent()
        assertEquals(listOf("renew", "renew"), test.liveWrites())
        assertTrue(guest.answer(OFFER, allow = false))
        assertEquals(BroadcastGuestNotice.Choice.PRIVATE, guest.notice.value?.choice)
        test.live()
        advanceTimeBy(5_001)
        runCurrent()
        assertEquals(listOf("renew", "renew", "withdraw"), test.liveWrites())
        assertFalse(guest.answer(OFFER, allow = true))
    }

    @Test
    fun `YouTube permission names the channel and cannot follow a destination change`() = runTest {
        val test = Fixture(this)
        test.join()
        test.roles()
        test.offer(destination = YOUTUBE_CHANNEL, destinationField = "youtubeChannel")
        runCurrent()

        val guest = test.guest
        val notice = checkNotNull(guest.notice.value)
        assertEquals("https://www.youtube.com/channel/$YOUTUBE_CHANNEL", notice.url)
        assertFalse(notice.audioOnly)
        assertEquals(BroadcastGuestNotice.Choice.ASK, notice.choice)
        assertEquals(emptyList(), test.writes(BroadcastChannel.PREPARATION))

        assertTrue(guest.answer(OFFER, allow = true))
        test.live(destination = YOUTUBE_CHANNEL, destinationField = "youtubeChannel")
        runCurrent()
        assertEquals(BroadcastGuestNotice.Choice.ALLOWED, guest.notice.value?.choice)
        assertEquals(listOf("renew"), test.liveWrites())

        val secondChannel = "UC" + "b".repeat(22)
        advanceTimeBy(1_000)
        test.live(destination = secondChannel, destinationField = "youtubeChannel")
        runCurrent()
        val changedNotice = checkNotNull(guest.notice.value)
        assertEquals("https://www.youtube.com/channel/$secondChannel", changedNotice.url)
        assertEquals(BroadcastGuestNotice.Choice.PRIVATE, changedNotice.choice)
        advanceTimeBy(5_001)
        runCurrent()
        assertEquals(listOf("renew"), test.liveWrites())
    }

    @Test
    fun `a foreign destination or attendance stays private and expired runs cannot restart`() = runTest {
        val test = Fixture(this)
        test.join()
        test.roles()
        test.offer()
        runCurrent()
        assertTrue(test.guest.answer(OFFER, allow = true))

        test.live()
        runCurrent()
        assertEquals(listOf("renew"), test.liveWrites())
        advanceTimeBy(16_500)
        runCurrent()
        val expired = test.liveWrites().size
        assertEquals(BroadcastGuestNotice.Choice.PRIVATE, test.guest.notice.value?.choice)
        test.live()
        runCurrent()
        assertEquals(expired, test.liveWrites().size)

        val original = test.roster(test.phone)
        test.leaveAndRejoin()
        val newAttendance = test.roster(test.phone)
        assertEquals(original.sid, newAttendance.sid)
        assertNotEquals(original.callJoin, newAttendance.callJoin)
        test.roles()
        test.offer(id = SECOND_OFFER)
        // Start a new run with a different destination from the accepted offer.
        runCurrent()
        advanceTimeBy(16_500)
        runCurrent()
        assertTrue(test.guest.answer(SECOND_OFFER, allow = true))
        test.live(offer = SECOND_OFFER, destination = "https://x.com/i/spaces/Different")
        runCurrent()
        assertEquals(BroadcastGuestNotice.Choice.PRIVATE, test.guest.notice.value?.choice)
        assertEquals(expired, test.liveWrites().size)
    }

    @Test
    fun `role authority and host attendance are verified before asking a guest`() = runTest {
        val test = Fixture(this)
        test.join()
        test.roles(signature = "ff".repeat(64))
        test.offer()
        runCurrent()
        assertNull(test.guest.notice.value)
        test.roles()
        test.offer(join = "bc".repeat(16), id = SECOND_OFFER)
        runCurrent()
        assertEquals(OFFER, test.guest.notice.value?.offer)
        test.roles(moderator = true)
        test.roles()
        test.offer(revision = 3_000)
        runCurrent()
        assertNull(test.guest.notice.value)
        assertFalse(test.guest.answer(OFFER, allow = true))
        assertEquals(emptyList(), test.writes(BroadcastChannel.PREPARATION))
    }

    @Test
    fun `relay replay and a brief loss of connectivity cannot revive approval`() = runTest {
        val test = Fixture(this)
        test.join()
        test.roles()
        test.offer()
        runCurrent()
        assertTrue(test.guest.answer(OFFER, allow = true))
        test.live()
        runCurrent()
        assertEquals(listOf("renew"), test.liveWrites())

        test.relay.reachable = false
        advanceTimeBy(1_000)
        runCurrent()
        assertNull(test.guest.notice.value)
        test.relay.reachable = true
        advanceTimeBy(1_000)
        test.live()
        runCurrent()
        assertEquals(BroadcastGuestNotice.Choice.PRIVATE, test.guest.notice.value?.choice)
        advanceTimeBy(5_001)
        runCurrent()
        assertEquals(listOf("renew"), test.liveWrites())
    }

    @Test
    fun `Android host only sends after a guest renews and permanently stops on withdrawal`() = runTest {
        val test = Fixture(this)
        test.join()
        test.roles()
        runCurrent()

        val offer = test.producer.prepareYouTube(YOUTUBE_CHANNEL)
        runCurrent()
        assertEquals(offer, test.guest.notice.value?.offer)
        assertEquals(BroadcastProducerNotice(offer, 0), test.producer.producerNotice.value)
        var sourceOpened = false
        val refused = runCatching { test.producer.produceBroadcast(offer, audioOnly = false) { _, _, _ -> sourceOpened = true } }
        assertFalse(sourceOpened)
        assertEquals("At least one device needs to allow its media before you go live.", refused.exceptionOrNull()?.message)
        assertTrue(test.guest.answer(offer, allow = true))
        runCurrent()
        assertEquals(BroadcastProducerNotice(offer, 1), test.producer.producerNotice.value)

        var permission: BroadcastOutputPermit? = null
        val output = backgroundScope.async {
            runCatching {
                test.producer.produceBroadcast(offer, audioOnly = false) { destination, admitted, allowed ->
                    assertEquals("https://www.youtube.com/channel/$YOUTUBE_CHANNEL", destination)
                    val expected = BroadcastEndpoint(test.phone.participant, test.phone.devicePubkey,
                        checkNotNull(test.roster(test.phone).callJoin))
                    assertEquals(setOf(expected), admitted)
                    assertEquals(listOf("renew"), test.liveWrites())
                    permission = allowed
                    awaitCancellation()
                }
            }
        }
        advanceTimeBy(500)
        runCurrent()
        val allowed = checkNotNull(permission)
        assertTrue(allowed.validate())
        advanceTimeBy(306_000)
        runCurrent()
        assertTrue(allowed.validate())
        assertTrue(test.guest.answer(offer, allow = false))
        advanceTimeBy(500)
        runCurrent()
        assertFalse(allowed.validate())
        assertFalse(allowed.current())
        assertTrue(output.await().isFailure)
        assertEquals("withdraw", test.liveWrites().last())
    }

    @Test
    fun `Android X Space producer preserves the approved link and stops when the guest withdraws`() = runTest {
        val test = Fixture(this)
        test.join()
        test.roles()
        runCurrent()

        val offer = test.producer.prepareSpace("$X_SPACE?s=20")
        runCurrent()
        assertEquals(X_SPACE, test.guest.notice.value?.url)
        assertTrue(test.guest.notice.value?.audioOnly == true)
        assertEquals(BroadcastProducerNotice(offer, 0, audioOnly = true), test.producer.producerNotice.value)
        assertTrue(test.guest.answer(offer, allow = true))
        runCurrent()
        assertEquals(BroadcastProducerNotice(offer, 1, audioOnly = true), test.producer.producerNotice.value)

        val wrongDestination = runCatching {
            test.producer.produceBroadcast(offer, audioOnly = false) { _, _, _ -> error("Unexpected output") }
        }
        assertEquals("This broadcast request changed.", wrongDestination.exceptionOrNull()?.message)
        var permit: BroadcastOutputPermit? = null
        val output = backgroundScope.async {
            runCatching {
                test.producer.produceBroadcast(offer, audioOnly = true) { destination, admitted, permission ->
                    assertEquals(X_SPACE, destination)
                    assertEquals(setOf(test.phone.devicePubkey), admitted.map { it.device }.toSet())
                    permit = permission
                    awaitCancellation()
                }
            }
        }
        advanceTimeBy(500)
        runCurrent()
        val allowed = checkNotNull(permit)
        assertTrue(allowed.validate())
        assertTrue(test.guest.notice.value?.live == true)
        assertTrue(test.guest.answer(offer, allow = false))
        advanceTimeBy(500)
        runCurrent()
        assertFalse(allowed.current())
        assertTrue(output.await().isFailure)
        assertEquals("withdraw", test.liveWrites().last())
    }

    @Test
    fun `the producer can cancel a preparation before starting`() = runTest {
        val test = Fixture(this)
        test.join()
        test.roles()
        runCurrent()

        val offer = test.producer.prepareYouTube(YOUTUBE_CHANNEL)
        runCurrent()
        assertTrue(test.guest.answer(offer, allow = true))
        runCurrent()
        assertTrue(test.producer.cancelBroadcast(offer))
        runCurrent()
        assertNull(test.producer.producerNotice.value)
        assertNull(test.guest.notice.value)
        val refusal = runCatching { test.producer.produceBroadcast(offer, audioOnly = false) { _, _, _ -> error("Unexpected source opening") } }
        assertEquals("This broadcast request changed.", refusal.exceptionOrNull()?.message)
    }

    private class Fixture(private val scope: TestScope) {
        val room = Fixtures.room()
        val relay = FakeRelay().apply { replays = true }
        val phone = Fixtures.primary(room, 1, 2)
        val host = Fixtures.primary(room, 70, 71)
        val authorityKey = Fixtures.key(90)
        val call = CallMembership("aa".repeat(16), 2)
        val meeting = MeetingPolicy(true, listOf(host.participant, phone.participant).sorted(), 1_000)
        val meetingState = MutableStateFlow(MeetingSnapshot(SignedMeetingPolicy(meeting,
            signMeetingPolicy(room.roomId, meeting, authorityKey))))
        private val timing = Fixtures.QUIET.copy(heartbeatIntervalMs = 30_000, announceJitterMs = 0, callHeardSeconds = 90)
        private val phoneSession = session(phone)
        private val hostSession = session(host)
        var guest = checkNotNull(phoneSession.broadcastGuest(meetingState) { true })
        val producer = checkNotNull(hostSession.broadcastGuest(meetingState) { true })
        private var index = 1

        private fun session(identity: RoomIdentity) = RoomSession(
            room, identity, relay.transport(), scope.backgroundScope, timing,
            now = { scope.currentTime / 1_000 }, nowMs = { scope.currentTime }, authority = AUTHORITY, epochSettleMs = 0,
        )

        suspend fun join() {
            scope.advanceTimeBy(2_000)
            phoneSession.join()
            hostSession.join()
            phoneSession.setCall(call)
            hostSession.setCall(call)
            scope.backgroundScope.launch { guest.watch() }
            scope.backgroundScope.launch { producer.watch() }
            scope.runCurrent()
        }

        fun leaveAndRejoin() {
            phoneSession.setCall(null)
            phoneSession.setCall(call)
            scope.advanceTimeBy(501)
            scope.runCurrent()
        }

        fun roster(who: RoomIdentity) = checkNotNull(relay.published.lastOrNull {
            it.kind == KIND_ROSTER && it.pubkey == who.devicePubkey
        }?.let { decodeRosterEvent(it, room.roomId, room.roomKey, scope.currentTime / 1_000) })

        fun roles(moderator: Boolean = false, signature: String = if (moderator) MODERATOR_SIGNATURE else HOST_SIGNATURE) {
            // Produced by signStudioRoles in KithMoot's TypeScript client for these fixture keys.
            val assignment = if (moderator) "moderator" else "host"
            val revision = if (moderator) 3_000 else 2_000
            val body = """{"op":"studio-roles","call":"${"0".repeat(32)}","epoch":0,"owner":"$OWNER","revision":$revision,"roles":[["${host.participant}","$assignment"]],"sig":"$signature"}"""
            send(BroadcastChannel.STUDIO, body)
        }

        fun offer(
            id: String = OFFER, join: String = checkNotNull(roster(host).callJoin), revision: Long = 2_000,
            destination: String = X_SPACE, destinationField: String = "xSpace",
        ) = send(BroadcastChannel.PREPARATION, payload("offer", join, null, destination, destinationField, revision), id)

        fun live(offer: String = OFFER, destination: String = X_SPACE, destinationField: String = "xSpace") =
            send(BroadcastChannel.LIVE, payload("live", checkNotNull(roster(host).callJoin), offer, destination, destinationField, 2_000))

        private fun payload(
            op: String, join: String, offer: String?, destination: String, destinationField: String, revision: Long,
        ) = buildJsonObject {
            put("call", call.id)
            put("epoch", 0)
            put("join", join)
            put("op", op)
            put(destinationField, destination)
            put("roleRevision", revision)
            put("meetingVersion", meeting.version)
            if (offer != null) {
                put("offer", offer)
                put("run", RUN)
            }
        }.toString()

        private fun send(channel: BroadcastChannel, body: String, id: String = (index++).toString(16).padStart(32, '0')) {
            val at = scope.currentTime / 1_000
            relay.publish(encodeChatEvent(body, host.participant, host.credential, room.roomId, room.roomKey,
                host.deviceSecretKey, at, id = id, channel = channel.wire, sentAtMs = scope.currentTime))
        }

        fun writes(channel: BroadcastChannel): List<Map<String, String>> = relay.published.filter {
            it.pubkey == phone.devicePubkey && it.kind == KIND_CHAT
        }.mapNotNull { event ->
            decodeChatEvent(event, room.roomId, room.roomKey, event.createdAt, channel = channel.wire)
                ?.let { Json.parseToJsonElement(it.body).jsonObject.mapValues { (_, field) -> field.jsonPrimitive.content } }
        }
        fun liveWrites() = writes(BroadcastChannel.LIVE).map { it["op"] }
    }

    private companion object {
        const val X_SPACE = "https://x.com/i/spaces/Example"
        const val YOUTUBE_CHANNEL = "UCAAAAAAAAAAAAAAAAAAAAAA"
        val OFFER = "ac".repeat(16)
        val SECOND_OFFER = "ad".repeat(16)
        val RUN = "dd".repeat(16)
        const val AUTHORITY = "e1acf9ece70d64f11b80347863e7a675fc4788e589bb7ac12c481fd887aad029"
        const val OWNER = "115d10549b0e40f8d63c176cf30304400cb3de0e342e5e6a4856d6c289891a82"
        const val HOST_SIGNATURE = "397e5b7307c6e53c17f51d2b340d14c82ab5ab644f76344601ad9f11e4a90135ca3216c31962a2ae522e0638d9af5d643d2a755d5e40478223ad7368e7b53c0c"
        const val MODERATOR_SIGNATURE = "5faff375d791d25b8581bb115c64b0c0a38eaa49e6985a24548b55a8767b10098df69aa97a5b2a27d671a8d6ea7639af0648ebde41e15dfef2214332da00d67c"
    }
}
