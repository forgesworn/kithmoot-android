package dev.forgesworn.kithmoot.ui.settings

import dev.forgesworn.kithmoot.account.AccountNetworkMode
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
    fun keeperRoomSaysWhoDecidesWhoJoinsWithNoButton() {
        for (powers in listOf(RoomPrivacyPowers(RoomDoor.KEEPER, keeper = true), RoomPrivacyPowers(RoomDoor.KEEPER, maker = true, move = true, keeper = true))) {
            val join = room(powers)[1]
            assertFalse(join.ready)
            assertNull(join.action)
            assertEquals("Anyone with the link can join. This room’s keeper lets them in.", join.observed)
            assertEquals("Only whoever runs this room’s keeper can change who can join.", join.step)
        }
    }

    @Test
    fun linkRoomsOfferTheMakersNodeOrSayWhoCan() {
        val phone = room(RoomPrivacyPowers(RoomDoor.THIS_DEVICE))[1]
        assertEquals("This phone asks you before letting anyone in. Other members’ devices answer the link too and may let people straight in.", phone.observed)
        assertEquals("Only the person who made this room can change who can join.", phone.step)
        assertNull(phone.action)
        assertEquals("To approve everyone who joins, pair your KithMoot node in Settings, then move this room to it.",
            room(RoomPrivacyPowers(RoomDoor.WALK_IN, maker = true))[1].step)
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
        assertNull(unpaired[3].action)
        assertEquals("Pair your KithMoot node in Settings, then move this room to it to choose its route yourself.", unpaired[3].step)
        assertEquals(unpaired[3].step, unpaired[7].step)
        assertNull(room(RoomPrivacyPowers(RoomDoor.BOTHY, maker = true, move = true))[3].action)
        val node = room(RoomPrivacyPowers(node = true), approvedOrNamed = true, relays = chosen, files = off,
            call = CallPrivacy(true, off, chosen))
        assertTrue(node.take(7).drop(3).all { it.ready && it.action == null })
        assertNull(node[7].action)
        assertEquals("Only whoever runs this room’s node controls its route.", node[7].step)
        for (step in room(RoomPrivacyPowers()) + node) assertTrue(step.action != PrivacyAction.Files && step.action != PrivacyAction.CallRelays)
    }
}
