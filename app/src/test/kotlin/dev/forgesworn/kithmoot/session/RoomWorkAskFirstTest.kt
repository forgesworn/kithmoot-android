package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.protocol.AskFirstState
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.protocol.SignedAskFirstState
import dev.forgesworn.kithmoot.protocol.SignedRoomLink
import dev.forgesworn.kithmoot.protocol.encodeAskFirstStateOp
import dev.forgesworn.kithmoot.protocol.encodeRoomLinkOp
import dev.forgesworn.kithmoot.protocol.signAdmins
import dev.forgesworn.kithmoot.protocol.signAskFirstState
import dev.forgesworn.kithmoot.protocol.signRoomLink
import dev.forgesworn.kithmoot.relay.Filter
import dev.forgesworn.kithmoot.relay.RoomTransport
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A keeper room that asks first, as a member's app reads its control channel: the keeper's
 * signed door state and new link, believed on the authority's signature whoever reposts them,
 * and its knock cards, shown only to the room's admins and only from the keeper itself.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RoomWorkAskFirstTest {
    private val room = "a".repeat(64)
    private val key = ByteArray(32) { 9 }
    private val authorityKey = ByteArray(32) { 3 }
    private val authority = Schnorr.publicKeyHex(authorityKey)
    private val me = PrimaryIdentity.create(room, 1000, 100, ByteArray(32) { 1 }, ByteArray(32) { 4 })
    private val keeper = PrimaryIdentity.create(room, 1000, 100, ByteArray(32) { 2 }, ByteArray(32) { 5 })
    private val otherAdmin = PrimaryIdentity.create(room, 1000, 100, ByteArray(32) { 6 }, ByteArray(32) { 7 })
    private val stranger = PrimaryIdentity.create(room, 1000, 100, ByteArray(32) { 8 }, ByteArray(32) { 10 })

    private inner class Harness(scope: TestScope) {
        var clock = 200L
        val incoming = MutableSharedFlow<NostrEvent>(extraBufferCapacity = 64)
        val sent = mutableListOf<NostrEvent>()
        val transport = object : RoomTransport {
            override fun publish(event: NostrEvent) = error("Unconfirmed send")
            override fun subscribe(filters: List<Filter>) = incoming
            override suspend fun queryStored(filters: List<Filter>, timeoutMs: Long) = emptyList<NostrEvent>()
            override suspend fun publishConfirmed(event: NostrEvent, timeoutMs: Long) = sent.add(event)
            override suspend fun publishConfirmedGuarded(event: NostrEvent, generation: Long, stillAllowed: () -> Boolean, timeoutMs: Long) =
                stillAllowed() && sent.add(event)
        }
        val storage = object : AssignmentStorage {
            var value: String? = null
            override suspend fun load() = value
            override suspend fun save(encrypted: String) { value = encrypted }
        }
        val work = RoomWork(room, key, me, transport, storage, scope.backgroundScope, now = { clock },
            authority = authority, legacyInvitationRoom = true)

        fun bodies() = sent.mapNotNull { decodeChatEvent(it, room, key, clock, channel = CONTROL_CHANNEL)?.body }

        /** The traffic room and key messages are said under: the room's own until a rekey. */
        var traffic = room to key

        suspend fun say(from: PrimaryIdentity, body: String, at: Long = clock) {
            incoming.emit(encodeChatEvent(body, from.participant, from.credential, traffic.first, traffic.second, from.deviceSecretKey, at, channel = CONTROL_CHANNEL))
        }

        suspend fun admins(list: List<String>, host: PrimaryIdentity = keeper, at: Long = clock, epoch: Int = 0) = say(host, buildJsonObject {
            put("op", "admins"); put("host", host.participant); put("epoch", epoch)
            put("admins", JsonArray(list.map(::JsonPrimitive))); put("sig", signAdmins(room, epoch, list, authorityKey))
        }.toString(), at)

        suspend fun door(state: AskFirstState, from: PrimaryIdentity = keeper, signer: ByteArray = authorityKey, at: Long = clock) =
            say(from, encodeAskFirstStateOp(SignedAskFirstState(state, signAskFirstState(room, state, signer))), at)

        suspend fun link(bearer: String, version: Long, rotatedAt: Long = 100, from: PrimaryIdentity = otherAdmin, signer: ByteArray = authorityKey) =
            say(from, encodeRoomLinkOp(SignedRoomLink(bearer, version, rotatedAt, signRoomLink(room, version, rotatedAt, bearer, signer))))

        suspend fun knock(id: String = "knock-0123456789abcdef", name: String = "Rowan", from: PrimaryIdentity = keeper, expiresAt: Long = clock + 85) =
            say(from, """{"op":"approval-request","id":"$id","text":"$name wants to join","options":["let in","not now"],"expiresAt":$expiresAt,"knock":{"name":"$name","verified":false}}""")
    }

    @Test fun `the keeper's signed door state is believed from anybody, newest first, and a forged one is not`() = runTest {
        val h = Harness(this)
        h.work.open(); runCurrent()
        assertNull(h.work.keeperDoor.value)
        h.door(AskFirstState(on = true, can = true, version = 10), signer = ByteArray(32) { 44 }); runCurrent()
        assertNull(h.work.keeperDoor.value, "signed by another key")
        h.door(AskFirstState(on = false, can = true, version = 0), from = stranger); runCurrent()
        assertEquals(AskFirstState(on = false, can = true, version = 0), h.work.keeperDoor.value?.state)
        h.door(AskFirstState(on = true, can = true, version = 10)); runCurrent()
        assertEquals(AskFirstState(on = true, can = true, version = 10), h.work.keeperDoor.value?.state)
        h.door(AskFirstState(on = false, can = true, version = 9)); runCurrent()
        assertTrue(h.work.keeperDoor.value!!.state.on, "an older version never wins")
        // The same version said again tells this device the keeper is still there.
        h.clock = 260
        h.door(AskFirstState(on = true, can = true, version = 10)); runCurrent()
        assertEquals(260, h.work.keeperDoor.value?.heardAt)
        h.work.close()
    }

    @Test fun `the keeper's signed new link is taken once, at its newest version, and a forged one never`() = runTest {
        val h = Harness(this)
        h.work.open(); runCurrent()
        h.link("c4".repeat(32), 50, signer = ByteArray(32) { 44 }); runCurrent()
        assertNull(h.work.keeperLink.value)
        h.link("c4".repeat(32), 50); runCurrent()
        assertEquals("c4".repeat(32), h.work.keeperLink.value?.bearer)
        assertEquals(100, h.work.keeperLink.value?.rotatedAt)
        h.link("d5".repeat(32), 40); runCurrent()
        assertEquals("c4".repeat(32), h.work.keeperLink.value?.bearer)
        h.link("d5".repeat(32), 51); runCurrent()
        assertEquals("d5".repeat(32), h.work.keeperLink.value?.bearer)
        h.work.close()
    }

    @Test fun `a knock card reaches admins only, only from the keeper, and goes when answered or expired`() = runTest {
        val h = Harness(this)
        h.work.open(); runCurrent()
        h.knock(); runCurrent()
        assertTrue(h.work.knocks.value.isEmpty(), "no keeper known yet")
        h.admins(listOf(otherAdmin.participant)); runCurrent()
        assertTrue(h.work.knocks.value.isEmpty(), "not an admin")
        assertFalse(h.work.keeperAdmin.value)
        h.admins(listOf(me.participant, otherAdmin.participant)); runCurrent()
        assertTrue(h.work.keeperAdmin.value)
        // The card that came before the admin list shows once the keeper is known.
        assertEquals(listOf("knock-0123456789abcdef"), h.work.knocks.value.map { it.id })
        assertEquals("Rowan", h.work.knocks.value.single().name)
        // A card from anybody else is not the keeper's.
        h.knock(id = "knock-ffffffffffffffff", from = stranger); runCurrent()
        assertEquals(1, h.work.knocks.value.size)

        // Another admin answered: the card goes here too.
        h.say(otherAdmin, """{"op":"approval","id":"knock-0123456789abcdef","verdict":"let in"}"""); runCurrent()
        assertTrue(h.work.knocks.value.isEmpty())
        // A stranger's answer does not clear a card.
        h.knock(id = "knock-1111111111111111", name = "Sam"); runCurrent()
        h.say(stranger, """{"op":"approval","id":"knock-1111111111111111","verdict":"not now"}"""); runCurrent()
        assertEquals(listOf("knock-1111111111111111"), h.work.knocks.value.map { it.id })
        // Its expiry takes it away.
        h.clock += 85
        advanceTimeBy(85_001); runCurrent()
        assertTrue(h.work.knocks.value.isEmpty())
        h.work.close()
    }

    @Test fun `an admin's answer goes to the keeper as an approval and the card goes`() = runTest {
        val h = Harness(this)
        h.work.open(); runCurrent()
        h.admins(listOf(me.participant)); runCurrent()
        h.knock(); runCurrent()
        h.sent.clear()
        assertFailsWith<IllegalStateException> { h.work.answerKnock("knock-9999999999999999", letIn = true) }
        h.work.answerKnock("knock-0123456789abcdef", letIn = true)
        assertEquals(listOf("""{"op":"approval","id":"knock-0123456789abcdef","verdict":"let in"}"""), h.bodies())
        assertTrue(h.work.knocks.value.isEmpty())
        h.knock(id = "knock-2222222222222222"); runCurrent()
        h.work.answerKnock("knock-2222222222222222", letIn = false)
        assertEquals("""{"op":"approval","id":"knock-2222222222222222","verdict":"not now"}""", h.bodies().last())
        h.work.close()
    }

    @Test fun `a keeper plainly running at this key without a word on its door is told apart from one not heard yet`() = runTest {
        val h = Harness(this)
        h.work.open(); runCurrent()
        // Nothing heard: nothing to say about the keeper.
        assertFalse(h.work.keeperRunning.value)
        // Its signed admin list at this key: it is running here.
        h.admins(listOf(otherAdmin.participant)); runCurrent()
        assertTrue(h.work.keeperRunning.value)
        assertNull(h.work.keeperDoor.value)
        // A new key: it has to say so again there.
        h.work.rekey("b".repeat(64), ByteArray(32) { 8 }, 1); runCurrent()
        h.traffic = "b".repeat(64) to ByteArray(32) { 8 }
        assertFalse(h.work.keeperRunning.value)
        h.admins(listOf(otherAdmin.participant)); runCurrent()
        assertFalse(h.work.keeperRunning.value, "an admin list for the key left is not this key's")
        h.admins(listOf(otherAdmin.participant), epoch = 1); runCurrent()
        assertTrue(h.work.keeperRunning.value)
        h.work.close()
    }

    @Test fun `only an admin of a room with a keeper may ask it to switch, and the ask survives a rekey`() = runTest {
        val h = Harness(this)
        h.work.open(); runCurrent()
        h.sent.clear()
        assertFailsWith<IllegalStateException> { h.work.requestAskFirst(true) }
        h.admins(listOf(otherAdmin.participant)); runCurrent()
        assertFailsWith<IllegalStateException> { h.work.requestAskFirst(true) }
        h.admins(listOf(me.participant)); runCurrent()
        h.work.requestAskFirst(true)
        assertEquals(listOf("""{"op":"ask-first","on":true}"""), h.bodies())
        h.work.rekey("b".repeat(64), ByteArray(32) { 8 }, 1)
        runCurrent()
        // Who the admins are, and the door, are the room's, not an epoch's.
        assertTrue(h.work.keeperAdmin.value)
        assertEquals(keeper.participant, h.work.roomKeeper.value)
        h.work.close()
    }
}
