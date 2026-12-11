package dev.forgesworn.kithmoot.ui.settings

import dev.forgesworn.kithmoot.account.AccountNetworkMode
import dev.forgesworn.kithmoot.ui.StartState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}
