package dev.forgesworn.kithmoot.ui.settings

import dev.forgesworn.kithmoot.account.AccountNetworkMode
import dev.forgesworn.kithmoot.protocol.AskFirstState
import dev.forgesworn.kithmoot.ui.StartState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivacyJourneyTest {
    private val managed = PrivacyRoute(PrivacyTrust.CONTROLLED, "Managed service")
    private val public = PrivacyRoute(PrivacyTrust.PUBLIC, "Public service")
    private val off = PrivacyRoute(PrivacyTrust.OFF, "Disabled")

    @Test
    fun laterSetupLightsUpWithoutSkippingMissingLevels() {
        val state = StartState(publicProfiles = true, sendDeliveryReceipts = true)
        val journey = devicePrivacyJourney(state, CallPrivacy(hideIp = true, stun = public, turn = managed))
        assertEquals(1, privacyLevel(journey))
        assertTrue(journey[3].ready)
        assertTrue(journey[6].ready)
        assertFalse(journey[8].ready)
        assertTrue(journey.drop(8).all { it.future })
    }

    @Test
    fun privateInvitationsAlsoPauseProfileLookups() {
        val state = StartState(publicProfiles = true, sendDeliveryReceipts = false,
            accountNetworkMode = AccountNetworkMode.PRIVATE_INVITATIONS)
        val journey = devicePrivacyJourney(state, CallPrivacy(hideIp = true, turn = off))
        assertEquals(3, privacyLevel(journey))
        assertTrue(journey[5].ready)
        assertFalse(journey[3].ready)
    }

    @Test
    fun unknownCallRouteCannotConfirmRelayOnlySetup() {
        val journey = devicePrivacyJourney(StartState(), CallPrivacy(hideIp = true))
        assertFalse(journey[3].ready)
    }

    @Test
    fun roomWithoutCallsCanAdvanceWithLocalServices() {
        val journey = roomPrivacyJourney(true, true, true, managed, off, CallPrivacy(turn = off))
        assertEquals(8, privacyLevel(journey))
        assertFalse(journey.last().ready)
    }

    @Test
    fun publicFallbackKeepsControlledRoomServicesIncomplete() {
        val fallback = managed.copy(trust = PrivacyTrust.CONTROLLED_FALLBACK)
        val journey = roomPrivacyJourney(true, false, false, managed, off, CallPrivacy(hideIp = true, turn = fallback))
        assertEquals(7, privacyLevel(journey))
        assertFalse(journey[7].requirements.last().second)
    }

    private val chosen = PrivacyRoute(PrivacyTrust.CHOSEN, "Chosen service")
    private fun room(powers: RoomPrivacyPowers, approvedOrNamed: Boolean = false, relays: PrivacyRoute = public,
        files: PrivacyRoute = PrivacyRoute(PrivacyTrust.UNKNOWN, "Members choose"), call: CallPrivacy = CallPrivacy(hideIp = true, stun = off, turn = public)) =
        roomPrivacyJourney(approvedOrNamed, false, false, relays, files, call, powers)

    @Test
    fun browserRoomMakerTurnsAskingFirstOnFromTheJoinStepAsTheWebDoes() {
        // Off: the maker's own walk-in group room, whose link lets anybody in.
        val off = room(RoomPrivacyPowers(RoomDoor.WALK_IN, maker = true,
            browserAskFirst = browserAskFirstSwitch(BrowserAskFirst(maker = true, knocks = false))))[1]
        assertFalse(off.ready)
        assertEquals("Turn it on to approve everyone who joins.", off.step)
        assertEquals("Anyone with the link can join without asking.", off.observed)
        assertNull(off.action)
        val ready = off.toggle!!
        assertEquals(ASK_FIRST_LABEL, ready.label)
        assertEquals(StepSwitchStatus.READY, ready.status)
        assertFalse(ready.checked)
        // Pending: the switch shows where it is going and cannot be turned meanwhile.
        val pending = browserAskFirstSwitch(BrowserAskFirst(maker = true, knocks = false, pendingTo = true))
        assertEquals(StepSwitchStatus.PENDING, pending.status)
        assertTrue(pending.checked)
        assertFalse(pending.enabled)
        assertEquals(CHANGING, pending.note)
        // On: the link knocks and, said or not, the room asks; only this phone lets people in.
        val on = room(RoomPrivacyPowers(RoomDoor.OWNER, maker = true,
            browserAskFirst = browserAskFirstSwitch(BrowserAskFirst(maker = true, knocks = true))), approvedOrNamed = true)[1]
        assertTrue(on.ready)
        assertEquals("Joining needs your approval. Only this phone can let people in.", on.observed)
        assertTrue(on.toggle!!.checked)
        assertEquals(StepSwitchStatus.READY, on.toggle!!.status)
        // Turned off again: the link still knocks, and this phone lets people straight in.
        val stopped = room(RoomPrivacyPowers(RoomDoor.OWNER, maker = true,
            browserAskFirst = browserAskFirstSwitch(BrowserAskFirst(maker = true, knocks = true, on = false))))[1]
        assertFalse(stopped.ready)
        assertFalse(stopped.toggle!!.checked)
        assertEquals("Anyone with the link can join. This phone lets them straight in.", stopped.observed)
        // A change that did not happen says what to do next, and can be tried again.
        val failed = browserAskFirstSwitch(BrowserAskFirst(maker = true, knocks = false, failed = "Could not tell the room. Check your connection, then try again."))
        assertEquals(StepSwitchStatus.FAILED, failed.status)
        assertTrue(failed.enabled)
    }

    @Test
    fun browserRoomMembersSeeTheSwitchLockedWithWhoCanChangeIt() {
        val before = room(RoomPrivacyPowers(RoomDoor.OTHERS,
            browserAskFirst = browserAskFirstSwitch(BrowserAskFirst(maker = false, knocks = false))))[1]
        assertEquals("", before.step)
        assertEquals(StepSwitchStatus.LOCKED, before.toggle!!.status)
        assertEquals(ONLY_MAKER_CAN, before.toggle!!.note)
        assertFalse(before.toggle!!.enabled)
        val after = room(RoomPrivacyPowers(RoomDoor.OWNER,
            browserAskFirst = browserAskFirstSwitch(BrowserAskFirst(maker = false, knocks = true, on = true))), approvedOrNamed = true)[1]
        assertTrue(after.toggle!!.checked)
        assertEquals("Joining needs approval from the person who made this room.", after.observed)
        // A room that cannot change here, such as one moved to a node, keeps its way: no switch.
        assertNull(room(RoomPrivacyPowers(RoomDoor.WALK_IN, maker = true, move = true))[1].toggle)
    }

    @Test
    fun keeperRoomSaysWhoDecidesWhoJoinsWithNoButton() {
        for (powers in listOf(RoomPrivacyPowers(RoomDoor.KEEPER, keeper = true), RoomPrivacyPowers(RoomDoor.KEEPER, maker = true, move = true, keeper = true))) {
            val join = room(powers)[1]
            assertFalse(join.ready)
            assertNull(join.action)
            assertEquals("Anyone with the link can join. This room’s keeper lets them in.", join.observed)
            assertEquals("Only whoever runs this room’s keeper can change who can join.", join.step)
        }
    }

    private fun keeper(askFirst: KeeperAskFirst, approvedOrNamed: Boolean = false) =
        room(RoomPrivacyPowers(RoomDoor.KEEPER, keeper = true, askFirst = askFirst), approvedOrNamed)[1]
    private val off0 = AskFirstState(on = false, can = true, version = 0)
    private val on5 = AskFirstState(on = true, can = true, version = 5)

    @Test
    fun anAdminTurnsAskingOnWithASwitchOnTheStepItself() {
        val join = keeper(KeeperAskFirst(off0, admin = true))
        assertFalse(join.ready)
        assertNull(join.action)
        assertEquals("Turn it on to approve everyone who joins.", join.step)
        assertEquals("Anyone with the link can join. This room’s keeper lets them in.", join.observed)
        val toggle = join.toggle!!
        assertEquals("Ask before letting people in", toggle.label)
        assertEquals(StepSwitchStatus.READY, toggle.status)
        assertFalse(toggle.checked)
        assertNull(toggle.note)
    }

    @Test
    fun aKeeperThatDidNotChangeSaysWhatToDoAndTheSwitchCanBeTurnedAgain() {
        val failed = keeper(KeeperAskFirst(off0, admin = true, failed = KEEPER_DID_NOT_ANSWER))
        assertFalse(failed.ready)
        val toggle = failed.toggle!!
        assertEquals(StepSwitchStatus.FAILED, toggle.status)
        assertTrue(toggle.enabled)
        assertFalse(toggle.checked)
        assertEquals(KEEPER_DID_NOT_ANSWER, toggle.note)
    }

    @Test
    fun theSwitchWaitsForTheKeepersSignedWordThenTheLevelIsMet() {
        val pending = keeper(KeeperAskFirst(off0, admin = true, pendingTo = true))
        assertFalse(pending.ready)
        assertEquals(StepSwitchStatus.PENDING, pending.toggle!!.status)
        assertTrue(pending.toggle!!.checked)
        assertEquals("Waiting for this room’s keeper…", pending.toggle!!.note)
        val on = keeper(KeeperAskFirst(on5, admin = true))
        assertTrue(on.ready)
        assertTrue(on.toggle!!.checked)
        assertEquals(StepSwitchStatus.READY, on.toggle!!.status)
        assertEquals("Joining needs approval. This room’s keeper asks its admins about everyone new.", on.observed)
        // A room whose link knocks but whose keeper stopped asking is not met, whatever else says it knocks.
        assertFalse(keeper(KeeperAskFirst(on5.copy(on = false), admin = true), approvedOrNamed = true).ready)
        val failed = keeper(KeeperAskFirst(off0, admin = true, failed = "This room’s keeper didn’t answer. Try again."))
        assertEquals(StepSwitchStatus.FAILED, failed.toggle!!.status)
        assertFalse(failed.toggle!!.checked)
        assertEquals("This room’s keeper didn’t answer. Try again.", failed.toggle!!.note)
    }

    @Test
    fun aMemberSeesTheStateButCannotChangeIt() {
        for (state in listOf(off0, on5)) {
            val join = keeper(KeeperAskFirst(state, admin = false))
            assertEquals(state.on, join.ready)
            assertEquals(StepSwitchStatus.LOCKED, join.toggle!!.status)
            assertEquals(state.on, join.toggle!!.checked)
            assertEquals("Only this room’s admins can change this.", join.toggle!!.note)
            assertEquals("", join.step)
        }
    }

    @Test
    fun aKeeperThatCannotAskFirstSaysSoAndAnOldOneNeedsAnUpdate() {
        val old = keeper(KeeperAskFirst(null, silent = true, admin = true))
        assertNull(old.toggle)
        assertNull(old.action)
        assertEquals("This room’s keeper needs an update to ask first.", old.step)
        assertEquals("Anyone with the link can join. This room’s keeper lets them in.", old.observed)
        val cannot = keeper(KeeperAskFirst(off0.copy(can = false), admin = true))
        assertEquals(StepSwitchStatus.LOCKED, cannot.toggle!!.status)
        assertEquals("This room’s keeper can’t ask first. Whoever runs it can change that.", cannot.toggle!!.note)
        // Not heard yet: nothing is said, neither a switch nor that it needs an update.
        val unheard = keeper(KeeperAskFirst(null, admin = true))
        assertNull(unheard.toggle)
        assertNull(unheard.action)
        assertEquals("", unheard.step)
        assertNull(unheard.observed)
    }

    @Test
    fun linkRoomsOfferTheMakersNodeOrSayWhoCan() {
        val phone = room(RoomPrivacyPowers(RoomDoor.THIS_DEVICE))[1]
        assertEquals("This phone asks you before letting anyone in. Other members’ devices answer the link too and may let people straight in.", phone.observed)
        assertEquals("Only the person who made this room can change who can join.", phone.step)
        assertNull(phone.action)
        val pair = room(RoomPrivacyPowers(RoomDoor.WALK_IN, maker = true))[1]
        assertEquals("To approve everyone who joins, pair your KithMoot node, then move this room to it.", pair.step)
        assertEquals(PrivacyAction.PairNode, pair.action)
        assertEquals("Pair your node", pair.actionLabel)
        val move = room(RoomPrivacyPowers(RoomDoor.WALK_IN, maker = true, move = true))[1]
        assertEquals(PrivacyAction.MoveRoom, move.action)
        assertEquals("Move room to your node", move.actionLabel)
        assertEquals("Anyone with the link can ask to join. Other members’ devices let them in.", room(RoomPrivacyPowers(RoomDoor.OTHERS))[1].observed)
        assertEquals(PrivacyAction.ReplaceKey, room(RoomPrivacyPowers(RoomDoor.LEGACY, recover = true))[1].action)
        assertTrue(room(RoomPrivacyPowers(RoomDoor.LEGACY))[1].step.contains("Start a new room"))
        assertNull(room(RoomPrivacyPowers(RoomDoor.BOTHY))[1].action)
        val native = room(RoomPrivacyPowers(RoomDoor.NATIVE, maker = true))[1]
        assertNull(native.action)
        assertTrue(native.step.startsWith("This phone already asks you"))
        val met = room(RoomPrivacyPowers(RoomDoor.WALK_IN, maker = true, move = true), approvedOrNamed = true)[1]
        assertTrue(met.ready)
        assertNull(met.action)
    }

    @Test
    fun roomStorageAndRoutesNeverOpenThePlainScoreList() {
        val member = room(RoomPrivacyPowers())
        assertNull(member[3].action)
        assertEquals("Only the person who made this room can change its route.", member[3].step)
        assertNull(member[4].action)
        assertEquals("Each person here chooses where their own files go, in Settings. Only a room with a keeper can share one place for everyone.", member[4].step)
        assertTrue(room(RoomPrivacyPowers(RoomDoor.KEEPER, keeper = true))[4].step.startsWith("Only whoever runs this room’s keeper"))
        assertNull(member[7].action)
        val mover = room(RoomPrivacyPowers(maker = true, move = true))
        assertEquals(PrivacyAction.MoveRoom, mover[3].action)
        assertEquals(PrivacyAction.MoveRoom, mover[7].action)
        // The maker without a paired node is told how, never that only the maker can.
        val unpaired = room(RoomPrivacyPowers(maker = true))
        assertEquals(PrivacyAction.PairNode, unpaired[3].action)
        assertEquals("Pair your KithMoot node, then move this room to it to choose its route yourself.", unpaired[3].step)
        assertEquals(unpaired[3].step, unpaired[7].step)
        assertEquals(PrivacyAction.PairNode, unpaired[7].action)
        assertNull(room(RoomPrivacyPowers(RoomDoor.BOTHY, maker = true, move = true))[3].action)
        val node = room(RoomPrivacyPowers(node = true), approvedOrNamed = true, relays = chosen, files = off,
            call = CallPrivacy(true, off, chosen))
        assertTrue(node.take(7).drop(3).all { it.ready && it.action == null })
        assertNull(node[7].action)
        assertEquals("Only whoever runs this room’s node controls its route.", node[7].step)
        for (step in room(RoomPrivacyPowers()) + node) assertTrue(step.action != PrivacyAction.Files)
        // A node runs its own calls: nothing in this phone's call settings changes them.
        assertTrue(node.none { it.action == PrivacyAction.Calls || it.action == PrivacyAction.CallRelays })
    }

    @Test
    fun callStepsOpenThisPhonesCallSettingsWhereTheyDecide() {
        val direct = room(RoomPrivacyPowers(), call = CallPrivacy(hideIp = false, stun = public, turn = public))
        assertEquals(PrivacyAction.Calls, direct[5].action)
        assertEquals("For direct calls, turn on Hide my IP address and test a connection.", direct[5].step)
        assertEquals(PrivacyAction.CallRelays, direct[6].action)
        assertEquals("Review call relays", direct[6].actionLabel)
        // Route and files are met, so the services step points at the call relay.
        val callsOnly = room(RoomPrivacyPowers(), relays = PrivacyRoute(PrivacyTrust.CONTROLLED, "Own relay"), files = off)
        assertEquals(PrivacyAction.CallRelays, callsOnly[7].action)
        assertEquals("Pair a Spry call relay with no public fallback, or run one on this phone.", callsOnly[7].step)
        for (step in room(RoomPrivacyPowers()) + direct) assertFalse(step.step.contains("Settings →"))
    }
}
