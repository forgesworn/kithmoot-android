package dev.forgesworn.kithmoot.ui.settings

import dev.forgesworn.kithmoot.relay.RelayHealth
import kotlin.test.*

class RelayRepairTest {
    private val shared = listOf("wss://relay.primal.net/", "wss://silent.example/")
    private fun health(silent: String) = mapOf("wss://relay.primal.net" to RelayHealth("Connected"), "wss://silent.example" to RelayHealth(silent))

    @Test fun theMakerIsOfferedAWorkingRelayForEveryone() {
        val offer = assertNotNull(relayRepairOffer(RoomRelayRole.MAKER, shared, shared, health("Connection failed; retrying")))
        assertEquals("silent.example isn't answering this phone. Add a working relay so everyone in the room can still reach each other.", offer.text)
        assertEquals("wss://relay.ditto.pub/", offer.relay)
        assertEquals("Add relay.ditto.pub for everyone", offer.label)
    }

    @Test fun aMemberIsToldWhoCanUnlessTheyAlreadyUseIt() {
        val offer = assertNotNull(relayRepairOffer(RoomRelayRole.MEMBER, shared, shared, health("Reconnecting")))
        assertNull(offer.relay)
        assertNull(offer.label)
        assertContains(offer.text, "Only the person who made this room")
        assertNull(relayRepairOffer(RoomRelayRole.MEMBER, shared, shared + "wss://relay.ditto.pub", health("Reconnecting")))
    }

    @Test fun nothingIsOfferedWhenNothingIsWrongOrNothingCanBeDone() {
        assertNull(relayRepairOffer(RoomRelayRole.MAKER, shared, shared, health("Connected")))
        assertNull(relayRepairOffer(RoomRelayRole.MAKER, shared, shared, health("Connecting")))
        assertNull(relayRepairOffer(null, shared, shared, health("Reconnecting")))
        // Another connection to it is up: it is answering.
        assertNull(relayRepairOffer(RoomRelayRole.MAKER, shared, shared, health("Some connections are retrying")))
    }
}
