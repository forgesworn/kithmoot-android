package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.crypto.hexToBytes
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.epoch.EpochPhase
import dev.forgesworn.kithmoot.epoch.EpochVault
import dev.forgesworn.kithmoot.epoch.MemberEpochResponder
import dev.forgesworn.kithmoot.epoch.asDesk
import dev.forgesworn.kithmoot.protocol.KIND_INVITATION_REQUEST
import dev.forgesworn.kithmoot.protocol.KIND_MEMBER_EPOCH_GRANT
import dev.forgesworn.kithmoot.protocol.KIND_MEMBER_EPOCH_REQUEST
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.protocol.RekeyNotice
import dev.forgesworn.kithmoot.protocol.RoomEpoch
import dev.forgesworn.kithmoot.protocol.RoomInvitation
import dev.forgesworn.kithmoot.protocol.RoomPolicy
import dev.forgesworn.kithmoot.protocol.KindredTier
import dev.forgesworn.kithmoot.protocol.decodeAskFirstStateOp
import dev.forgesworn.kithmoot.protocol.decodeInvitationUrl
import dev.forgesworn.kithmoot.protocol.decodeRoomLinkOp
import dev.forgesworn.kithmoot.protocol.deriveEpoch
import dev.forgesworn.kithmoot.protocol.encodeInvitationUrl
import dev.forgesworn.kithmoot.protocol.verifyAskFirstState
import dev.forgesworn.kithmoot.protocol.verifyRoomLink
import dev.forgesworn.kithmoot.storage.MemoryStorage
import dev.forgesworn.kithmoot.storage.SavedRoom
import dev.forgesworn.kithmoot.support.FakeRelay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A member's phone following a browser maker's switch to asking first, from what the web sends:
 * fold-kit's scheduled rekey sealed to this phone, then the maker's signed `link` and
 * `ask-first-state` ops, exactly as `main.ts` writes them (`browser-room-switch-web.json`).
 * The phone stays in, on the new key, with no knock; keeps the new link with the maker's
 * rotatedAt; hands the key to nobody; and catches up from the maker alone.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BrowserRoomSwitchTest {
    private val web: JsonObject = Json.parseToJsonElement(
        requireNotNull(javaClass.getResourceAsStream("/browser-room-switch-web.json")).use { it.readBytes().toString(Charsets.UTF_8) },
    ).jsonObject
    private fun text(name: String) = web.getValue(name).jsonPrimitive.content
    private val roomSecret = text("roomSecretHex").hexToBytes()
    private val stable = Fixtures.room()
    private val authority = text("authority")
    private val epoch1 = RoomEpoch(1, text("epoch1SecretHex").hexToBytes())
    private val rekey = NostrEvent.fromJson(web.getValue("rekey"))
    private val relays = listOf("wss://relay.example")

    private fun vault(): EpochVault = EpochVault(MemoryStorage(), MemoryStorage()).also {
        it.initialise(stable.roomId, authority, roomSecret, 0)
    }

    /** What `RoomViewModel.commitRoomEpoch` does with a gate call, minus cadence. */
    private fun commit(vault: EpochVault, event: NostrEvent, notice: RekeyNotice): EpochGateResult {
        val durable = requireNotNull(vault.get(stable.roomId))
        if (notice.catchUp) vault.beginCatchUp(stable.roomId, durable.currentEpoch, notice, event.id, null, 0)
        else vault.beginTransition(stable.roomId, durable.currentEpoch, notice, event.id, null, 0)
        vault.activate(stable.roomId, notice.epoch, 0)
        return EpochGateResult.COMMITTED
    }

    private fun TestScope.member(relay: FakeRelay, vault: EpochVault, identity: PrimaryIdentity): RoomSession {
        val desk = MemberEpochResponder(
            stable.roomId, authority, identity.deviceSecretKey, stable.roomKey, null,
            current = { vault.get(stable.roomId)?.takeIf { it.phase == EpochPhase.ACTIVE && it.currentEpoch > 0 }?.let { RoomEpoch(it.currentEpoch, it.currentSecret) } },
            secretAt = { vault.secretAt(stable.roomId, it) },
            rekeyAt = { vault.rekeyAt(stable.roomId, it) },
            removed = { vault.get(stable.roomId)?.removed.orEmpty() },
            known = { true },
            closed = { vault.get(stable.roomId)?.phase == EpochPhase.CLOSED },
            now = { currentTime / 1000 },
            random = { 0.5 },
        ).asDesk()
        return session(
            stable, identity, relay, authority = authority,
            epochGate = { event, notice -> commit(vault, event, notice) },
            memberEpochDesk = desk,
            onEpochHistory = { secrets, rekeys, leftAt -> vault.remember(stable.roomId, secrets, rekeys, leftAt) },
        )
    }

    /** The member's room as a browser's walk-in group link left it: the maker's link, no key of its own. */
    private fun joined(policy: RoomPolicy? = null, ends: Long? = null): SavedRoom {
        val who = Fixtures.primary(stable, 5, 6)
        val link = RoomInvitation(ByteArray(32) { 9 }, authority, persistent = true)
        return SavedRoom.create(roomSecret, who, encodeInvitationUrl("https://kithmoot.example/j/", link, relays, policy),
            relays, "Workshop", 0, null, authority, ends = ends)
    }

    @Test fun `the fixture is this room, this member and the web's own scheduled rekey`() {
        assertEquals(stable.roomId, text("roomId"))
        assertEquals(Fixtures.primary(stable, 5, 6).devicePubkey, text("memberDevice"))
        assertEquals(authority, rekey.pubkey)
    }

    @Test fun `a member follows a browser maker's switch from the web's rekey and signed link, with no knock`() = runTest {
        val relay = FakeRelay()
        val memberVault = vault()
        val identity = Fixtures.primary(stable, 5, 6)
        val live = member(relay, memberVault, identity)
        live.join()
        runCurrent()
        assertFalse(live.followsAuthorityOnly)

        // The maker's scheduled rekey, which removes nobody: this phone follows it like any other.
        relay.publish(rekey)
        runCurrent()
        assertEquals(1, live.epochKeys().epoch)
        assertIs<RoomEpochState.Active>(live.epochState.value)

        // Then its ops on the control channel, checked against the inviter this phone pinned.
        val link = assertNotNull(decodeRoomLinkOp(text("linkBody")))
        assertTrue(verifyRoomLink(stable.roomId, link.version, link.rotatedAt, link.bearer, link.sig, authority))
        assertEquals(web.getValue("rotatedAt").jsonPrimitive.long, link.rotatedAt)
        val state = assertNotNull(decodeAskFirstStateOp(text("stateBody")))
        assertTrue(verifyAskFirstState(stable.roomId, state.state, state.sig, authority))
        assertTrue(state.state.on)

        val saved = joined()
        assertTrue(askFirstRoom(saved, keeper = false, bothy = false))
        val durable = assertNotNull(memberVault.get(stable.roomId))
        val step = followAnnouncedLink(saved, link, RoomEpoch(durable.currentEpoch, durable.currentSecret), browserRoom = true, now = 10)
        val kept = assertIs<AnnouncedLinkStep.Keep>(step).room
        live.stopMemberEpochDesk()

        // The room's link is the maker's version 8 one now, naming this room and its pinned maker.
        val invitation = assertNotNull(decodeInvitationUrl(kept.joinUrl)).invitation
        assertEquals(stable.roomId, invitation.ownerApprovedRoom)
        assertEquals(authority, invitation.canonicalInviter)
        assertEquals(text("bearer"), invitation.bearer.toHex())
        // Kept as the maker signed it: this epoch, from the room's rotatedAt, its desk the maker's.
        val approved = assertNotNull(kept.ownerApprovedEpoch)
        assertEquals(1, approved.key.epoch)
        assertContentEquals(epoch1.secret, approved.key.secret)
        assertEquals(link.rotatedAt, approved.rotatedAt)
        assertTrue(approved.desk)
        // Saying it again changes nothing.
        assertIs<AnnouncedLinkStep.Ignore>(followAnnouncedLink(kept, link, RoomEpoch(1, epoch1.secret), browserRoom = true, now = 10))

        // It never knocked: it keeps talking on the room's new key.
        assertEquals(0, relay.countOfKind(KIND_INVITATION_REQUEST))
        live.sendChat("still here after the switch")
        assertEquals(deriveEpoch(epoch1).id, relay.published.last().tagValue("d"))

        // Hands the key to nobody and asks the maker alone from now on.
        assertTrue(live.followsAuthorityOnly)
        val behind = Fixtures.primary(stable, 1, 2)
        val asking = session(stable, behind, relay, authority = authority, expectedEpoch = 1,
            epochGate = { _, _ -> EpochGateResult.COMMITTED })
        asking.join()
        runCurrent()
        advanceTimeBy(5_000)
        runCurrent()
        assertTrue(relay.countOfKind(KIND_MEMBER_EPOCH_REQUEST) > 0)
        assertEquals(0, relay.countOfKind(KIND_MEMBER_EPOCH_GRANT))

    }

    @Test fun `the maker's switch turns the key for everybody here and itself, removing nobody and naming the members`() = runTest {
        val relay = FakeRelay()
        val makerVault = vault()
        val makerIdentity = Fixtures.primary(stable, 1, 2)
        val maker = session(stable, makerIdentity, relay, authority = authority,
            epochGate = { event, notice -> commit(makerVault, event, notice) },
            onEpochHistory = { secrets, rekeys, leftAt -> makerVault.remember(stable.roomId, secrets, rekeys, leftAt) })
        val memberIdentity = Fixtures.primary(stable, 5, 6)
        val member = member(relay, vault(), memberIdentity)
        maker.join()
        member.join()
        runCurrent()
        // Somebody the room knew who is offline now stays on the list the desk asks.
        val away = Fixtures.primary(stable, 9, 10).participant

        assertEquals(1, maker.rekeyScheduled(text("authoritySecretHex").hexToBytes(), listOf(away)))
        runCurrent()
        assertEquals(1, maker.epochKeys().epoch)
        assertEquals(maker.epochKeys().id, member.epochKeys().id)
        assertIs<RoomEpochState.Active>(member.epochState.value)
        assertEquals(1, assertNotNull(makerVault.get(stable.roomId)).currentEpoch)
        val event = relay.published.single { it.kind == dev.forgesworn.kithmoot.protocol.KIND_ROOM_REKEY }
        val notice = assertNotNull(dev.forgesworn.kithmoot.protocol.decodeRekeyEvent(event, stable.roomId, authority,
            deriveEpoch(RoomEpoch(0, roomSecret)), memberIdentity.deviceSecretKey))
        assertTrue(notice.scheduled)
        assertEquals(emptyList<String>(), notice.removed)
        assertEquals(listOf(makerIdentity.participant, memberIdentity.participant, away).map(String::lowercase).sorted(), notice.members)
        // Nobody knocked, and the call's room goes on.
        assertEquals(0, relay.countOfKind(KIND_INVITATION_REQUEST))
    }

    /** The maker's phone with the room open, and, when [desk], answering for the key as the view model does once the room asks first. */
    private class Maker(val session: RoomSession, val vault: EpochVault, val known: dev.forgesworn.kithmoot.epoch.RoomMembers, val cards: MutableList<String>) {
        /** The maker's phone is away: its desk hears nothing and answers nothing. */
        @Volatile var away = false
    }

    private fun TestScope.maker(relay: FakeRelay, desk: Boolean = false): Maker {
        val authoritySecret = text("authoritySecretHex").hexToBytes()
        val makerVault = vault()
        val known = dev.forgesworn.kithmoot.epoch.RoomMembers(MemoryStorage())
        val cards = mutableListOf<String>()
        var made: Maker? = null
        val makerIdentity = Fixtures.primary(stable, 1, 2)
        val responder = dev.forgesworn.kithmoot.epoch.EpochRecoveryResponder(makerVault, stable.roomId, authoritySecret, stable.roomKey, null,
            now = { currentTime / 1000 }, known = { it == makerIdentity.participant.lowercase() || known.knows(stable.roomId, it) },
            onUnknown = { it.participant.lowercase().let { p -> if (p !in cards) cards += p } }, requireKnown = { true })
        val live = session(stable, makerIdentity, relay, authority = authority,
            epochGate = { event, notice -> commit(makerVault, event, notice) },
            onEpochHistory = { secrets, rekeys, leftAt -> makerVault.remember(stable.roomId, secrets, rekeys, leftAt) },
            epochResponder = if (desk) ({ request -> if (made?.away == true) null else responder.answer(request) }) else null,
            onMembers = { members -> known.setMembers(stable.roomId, members) })
        return Maker(live, makerVault, known, cards).also { made = it }
    }

    /** A member's device coming back after the switch, reading only what the relays kept. */
    private suspend fun TestScope.comesBack(relay: FakeRelay, identity: PrimaryIdentity, vault: EpochVault, newKeyId: String) {
        val back = session(stable, identity, relay, authority = authority,
            epochGate = { event, notice -> commit(vault, event, notice) })
        back.join()
        runCurrent()
        assertEquals(1, back.epochKeys().epoch)
        assertIs<RoomEpochState.Active>(back.epochState.value)
        back.sendChat("back after the switch")
        assertEquals(newKeyId, relay.published.last().tagValue("d"))
        assertEquals(0, relay.countOfKind(KIND_INVITATION_REQUEST))
        back.leave()
    }

    @Test fun `a member offline through the switch comes back on the new key while the maker is away, and talks with no knock`() = runTest {
        val relay = FakeRelay().apply { replays = true }
        val maker = maker(relay)
        maker.session.join()
        runCurrent()
        // A member who was here earlier, and is offline as the room changes.
        val away = Fixtures.primary(stable, 5, 6)
        val awayVault = vault()
        val earlier = session(stable, away, relay, authority = authority,
            epochGate = { event, notice -> commit(awayVault, event, notice) })
        earlier.join()
        runCurrent()
        earlier.leave()
        runCurrent()
        assertFalse(maker.session.hasParticipant(away.participant))

        assertEquals(1, maker.session.rekeyScheduled(text("authoritySecretHex").hexToBytes(), emptyList()))
        runCurrent()
        // The whole member list at the switch, the offline member included.
        assertTrue(maker.known.knows(stable.roomId, away.participant))
        val newKey = maker.session.epochKeys().id
        // Nobody is online to hand the key on: the copy sealed to their device is all they have.
        maker.session.leave()
        runCurrent()
        comesBack(relay, away, awayVault, newKey)
        assertEquals(emptyList<String>(), maker.cards)
    }

    @Test fun `a maker who opens the room after a member left still seals the new key to them, from what they said`() = runTest {
        val relay = FakeRelay().apply { replays = true }
        val away = Fixtures.primary(stable, 5, 6)
        val awayVault = vault()
        val earlier = session(stable, away, relay, authority = authority,
            epochGate = { event, notice -> commit(awayVault, event, notice) })
        earlier.join()
        runCurrent()
        earlier.sendChat("see you next week")
        runCurrent()
        earlier.leave()
        runCurrent()
        // Presence is ephemeral: a relay keeps the chat, not who was here.
        relay.published.removeAll { it.kind == dev.forgesworn.kithmoot.protocol.KIND_ROSTER }

        advanceTimeBy(3_600_000)
        val maker = maker(relay)
        maker.session.join()
        runCurrent()
        assertFalse(maker.session.hasParticipant(away.participant))
        assertEquals(1, maker.session.rekeyScheduled(text("authoritySecretHex").hexToBytes(), emptyList()))
        runCurrent()
        assertTrue(maker.known.knows(stable.roomId, away.participant))
        val newKey = maker.session.epochKeys().id
        maker.session.leave()
        runCurrent()
        comesBack(relay, away, awayVault, newKey)
    }

    @Test fun `a device the room never saw asks quietly and raises the maker's card, and is in once let in, while a member's new device needs no card`() = runTest {
        val relay = FakeRelay().apply { replays = true }
        val maker = maker(relay, desk = true)
        maker.session.join()
        val member = Fixtures.primary(stable, 5, 6)
        val here = session(stable, member, relay, authority = authority,
            epochGate = { _, _ -> EpochGateResult.COMMITTED })
        here.join()
        runCurrent()
        assertEquals(1, maker.session.rekeyScheduled(text("authoritySecretHex").hexToBytes(), emptyList()))
        runCurrent()
        here.leave()
        runCurrent()

        // The same member on a phone the room has not seen: known by who they are, so no card.
        val secondPhone = Fixtures.primary(stable, 5, 24)
        val second = session(stable, secondPhone, relay, authority = authority, expectedEpoch = 1,
            epochGate = { event, notice -> commit(vault(), event, notice) })
        backgroundScope.launch { second.join() }
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(1, second.epochKeys().epoch)
        assertIs<RoomEpochState.Active>(second.epochState.value)
        assertEquals(emptyList<String>(), maker.cards)
        second.leave()
        runCurrent()

        // A fresh guest key, say the member's new phone without their account: it waits, and the maker gets a card.
        val stranger = Fixtures.primary(stable, 23, 25)
        val strangerVault = vault()
        val fresh = session(stable, stranger, relay, authority = authority, expectedEpoch = 1,
            epochGate = { event, notice -> commit(strangerVault, event, notice) })
        backgroundScope.launch { fresh.join() }
        advanceTimeBy(120_000)
        runCurrent()
        val waiting = assertIs<RoomEpochState.RecoveryNeeded>(fresh.epochState.value)
        assertTrue(waiting.waitingToBeLetIn)
        // Nothing to press: it goes on asking by itself.
        assertTrue(waiting.askingOnItsOwn)
        assertEquals(listOf(stranger.participant.lowercase()), maker.cards)
        assertEquals(0, relay.countOfKind(KIND_INVITATION_REQUEST))

        // Let in from the card, and in at its next ask, with no Retry.
        maker.known.letIn(stable.roomId, stranger.participant)
        advanceTimeBy(LET_IN_LAST_ASK_MS * 2)
        runCurrent()
        assertEquals(1, fresh.epochKeys().epoch)
        assertIs<RoomEpochState.Active>(fresh.epochState.value)
    }

    /** The maker after the switch, with its desk, and a device the room does not know waiting on it. */
    private suspend fun TestScope.waitingOnTheMaker(relay: FakeRelay, stranger: PrimaryIdentity): Pair<Maker, RoomSession> {
        val maker = maker(relay, desk = true)
        maker.session.join()
        runCurrent()
        assertEquals(1, maker.session.rekeyScheduled(text("authoritySecretHex").hexToBytes(), emptyList()))
        runCurrent()
        val fresh = session(stable, stranger, relay, authority = authority, expectedEpoch = 1,
            epochGate = { event, notice -> commit(vault(), event, notice) })
        backgroundScope.launch { fresh.join() }
        advanceTimeBy(1_000)
        runCurrent()
        return maker to fresh
    }

    @Test fun `asking on its own soon after the knock, then less often, it stops when the wait runs out and Ask again still works`() = runTest {
        val relay = FakeRelay().apply { replays = true }
        val stranger = Fixtures.primary(stable, 23, 25)
        val (maker, fresh) = waitingOnTheMaker(relay, stranger)
        val asks = { relay.countOfKind(dev.forgesworn.kithmoot.protocol.KIND_EPOCH_REQUEST) }
        val knocked = asks()
        // Soon after the knock.
        advanceTimeBy(LET_IN_FIRST_ASK_MS * 3)
        runCurrent()
        assertTrue(asks() > knocked)
        // Then less often: no more than one ask per first gap over the whole wait.
        advanceTimeBy(LET_IN_WAIT_SECONDS * 1000)
        runCurrent()
        assertTrue(asks() - knocked <= LET_IN_WAIT_SECONDS * 1000 / LET_IN_LAST_ASK_MS + 3, "asked ${asks() - knocked} times")
        val ranOut = assertIs<RoomEpochState.RecoveryNeeded>(fresh.epochState.value)
        assertTrue(ranOut.waitingToBeLetIn)
        assertFalse(ranOut.askingOnItsOwn)
        val stopped = asks()
        advanceTimeBy(5 * 60_000)
        runCurrent()
        assertEquals(stopped, asks())
        assertEquals(listOf(stranger.participant.lowercase()), maker.cards)

        // Let in late: Ask again finds the door open.
        maker.known.letIn(stable.roomId, stranger.participant)
        backgroundScope.launch { fresh.retryEpoch() }
        advanceTimeBy(5_000)
        runCurrent()
        assertIs<RoomEpochState.Active>(fresh.epochState.value)
        assertEquals(1, fresh.epochKeys().epoch)
    }

    @Test fun `one waiting through the maker's absence is in once the maker is back and lets it in, and a device that leaves stops asking`() = runTest {
        val relay = FakeRelay().apply { replays = true }
        val stranger = Fixtures.primary(stable, 23, 25)
        val (maker, fresh) = waitingOnTheMaker(relay, stranger)
        val asks = { relay.countOfKind(dev.forgesworn.kithmoot.protocol.KIND_EPOCH_REQUEST) }
        assertEquals(listOf(stranger.participant.lowercase()), maker.cards)

        // The maker's phone goes away before it ever sees the card; the device goes on asking, to nobody.
        maker.away = true
        maker.cards.clear()
        advanceTimeBy(3 * 60_000)
        runCurrent()
        assertTrue(assertIs<RoomEpochState.RecoveryNeeded>(fresh.epochState.value).askingOnItsOwn)
        assertEquals(emptyList<String>(), maker.cards)
        // Back: the next ask brings the card up, and once let in the device is in with nothing pressed.
        maker.away = false
        advanceTimeBy(LET_IN_LAST_ASK_MS * 2)
        runCurrent()
        assertEquals(listOf(stranger.participant.lowercase()), maker.cards)
        maker.known.letIn(stable.roomId, stranger.participant)
        advanceTimeBy(LET_IN_LAST_ASK_MS * 2)
        runCurrent()
        assertIs<RoomEpochState.Active>(fresh.epochState.value)

        // Another that leaves while waiting asks no more.
        val other = session(stable, Fixtures.primary(stable, 27, 28), relay, authority = authority, expectedEpoch = 1,
            epochGate = { event, notice -> commit(vault(), event, notice) })
        backgroundScope.launch { other.join() }
        advanceTimeBy(30_000)
        runCurrent()
        assertTrue(assertIs<RoomEpochState.RecoveryNeeded>(other.epochState.value).askingOnItsOwn)
        other.leave()
        runCurrent()
        val left = asks()
        advanceTimeBy(5 * 60_000)
        runCurrent()
        assertEquals(left, asks())
    }

    @Test fun `nothing changes before the new key, and a link from ahead of this clock is kept once it catches up`() {
        val link = assertNotNull(decodeRoomLinkOp(text("linkBody")))
        val saved = joined()
        assertIs<AnnouncedLinkStep.Ignore>(followAnnouncedLink(saved, link, RoomEpoch(0, roomSecret), browserRoom = true, now = 10))
        assertIs<AnnouncedLinkStep.Ignore>(followAnnouncedLink(saved, link, null, browserRoom = true, now = 10))
        val later = assertIs<AnnouncedLinkStep.Later>(followAnnouncedLink(saved, link, epoch1, browserRoom = true, now = link.rotatedAt - 30))
        assertEquals(31, later.seconds)
        assertIs<AnnouncedLinkStep.Keep>(followAnnouncedLink(saved, link, epoch1, browserRoom = true, now = link.rotatedAt))
        // A keeper's room, a node's or a Bothy's is not this switch's.
        assertIs<AnnouncedLinkStep.Ignore>(followAnnouncedLink(saved, link, epoch1, browserRoom = false, now = 10))
    }

    @Test fun `a paired phone shares the maker's new link without keeping it, and only a room that can keep it offers the maker's switch`() {
        val link = assertNotNull(decodeRoomLinkOp(text("linkBody")))
        val owner = Fixtures.primary(stable, 5, 6)
        val paired = Fixtures.secondary(stable, owner, 7)
        val linkUrl = encodeInvitationUrl("https://kithmoot.example/j/", RoomInvitation(ByteArray(32) { 9 }, authority, persistent = true), relays)
        val room = SavedRoom.create(roomSecret, paired, linkUrl, relays, "Workshop", 0, null, authority)
        val shared = assertIs<AnnouncedLinkStep.ShareOnly>(followAnnouncedLink(room, link, epoch1, browserRoom = true, now = 10))
        assertEquals(stable.roomId, assertNotNull(decodeInvitationUrl(shared.url)).invitation.ownerApprovedRoom)
        assertFalse(room.canKeepKnockingLink)
        assertTrue(joined().canKeepKnockingLink)
    }

    @Test fun `asking off lets a knock straight in unless somebody was removed, and the newest signed word decides`() {
        val on = dev.forgesworn.kithmoot.protocol.AskFirstState(on = true, can = true, version = 4)
        val off = on.copy(on = false, version = 5)
        assertTrue(letsKnocksStraightIn(listOf(on, off), emptyList()))
        assertFalse(letsKnocksStraightIn(listOf(on, off), listOf(Fixtures.primary(stable, 9, 10).participant)))
        assertFalse(letsKnocksStraightIn(listOf(off.copy(version = 3), on), emptyList()))
        // Nothing said: a room that knocks asks.
        assertFalse(letsKnocksStraightIn(emptyList(), emptyList()))
    }

    @Test fun `only an open room with no end, no self-destruct and no named members can change`() {
        assertTrue(askFirstRoom(joined(), keeper = false, bothy = false))
        assertFalse(askFirstRoom(joined(), keeper = true, bothy = false))
        assertFalse(askFirstRoom(joined(), keeper = false, bothy = true))
        assertFalse(askFirstRoom(joined(ends = 50_000), keeper = false, bothy = false))
        val named = RoomPolicy(KindredTier.OPEN, members = listOf(authority, Fixtures.primary(stable, 5, 6).participant))
        assertFalse(askFirstRoom(joined(named), keeper = false, bothy = false))
        assertFalse(askFirstRoom(joined(named.copy(quiet = true)), keeper = false, bothy = false))
    }
}
