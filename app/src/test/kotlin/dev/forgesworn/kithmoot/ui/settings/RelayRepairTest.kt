package dev.forgesworn.kithmoot.ui.settings

import dev.forgesworn.kithmoot.session.RoomRelaysAsked
import kotlin.test.*

class RelayRepairTest {
    private val shared = listOf("wss://mine.example/", "wss://silent.example/")
    private fun pool(silent: String, vararg more: Pair<String, String>) = mapOf("wss://mine.example" to "Connected", "wss://silent.example" to silent) + more

    @Test fun theMakerIsOfferedARelayForEveryone() {
        val offer = assertNotNull(relayRepairOffer(RoomRelayRole.MAKER, shared, pool("Connection failed; retrying")))
        assertEquals("silent.example isn't answering this phone. Add another relay so everyone in the room can still reach each other.", offer.text)
        assertEquals("wss://relay.primal.net/", offer.relay)
        assertEquals("Add relay.primal.net for everyone", offer.label)
    }

    @Test fun everyWayARelayCanBeSilentCounts() {
        // The pool's own words for it (RelayPool.kt).
        for (silent in listOf("Connection failed; retrying", "No answer; retrying", "Disconnected; retrying", "Reconnecting"))
            assertNotNull(relayRepairOffer(RoomRelayRole.MAKER, shared, pool(silent)), silent)
        for (other in listOf("Connected", "Connected; relay asked to slow down", "Connecting", "Not connected", "Relay asked to slow down; waiting", "No authentication answer; retrying"))
            assertNull(relayRepairOffer(RoomRelayRole.MAKER, shared, pool(other)), other)
    }

    @Test fun oneAlreadyAnsweringHereIsPreferredAndAFailingOneIsNeverOffered() {
        assertEquals("wss://relay.ditto.pub/", relayRepairOffer(RoomRelayRole.MAKER, shared, pool("Reconnecting", "wss://relay.ditto.pub" to "Connected"))?.relay)
        assertEquals("wss://relay.ditto.pub/", relayRepairOffer(RoomRelayRole.MAKER, shared, pool("Reconnecting", "wss://relay.primal.net/" to "Connection failed; retrying"))?.relay)
    }

    @Test fun aMemberIsToldWhoCanUnlessTheyAlreadyUseIt() {
        val offer = assertNotNull(relayRepairOffer(RoomRelayRole.MEMBER, shared, pool("Reconnecting")))
        assertNull(offer.relay)
        assertNull(offer.label)
        assertContains(offer.text, "Only the person who made this room")
        assertNull(relayRepairOffer(RoomRelayRole.MEMBER, shared, pool("Reconnecting", "wss://relay.primal.net" to "Connected")))
    }

    @Test fun nothingIsOfferedWhileThePhoneItselfIsOffline() {
        assertNull(relayRepairOffer(RoomRelayRole.MAKER, shared, shared.associateWith { "Connection failed; retrying" }))
    }

    @Test fun nothingIsOfferedWhenNothingIsWrongOrNothingCanBeDone() {
        assertNull(relayRepairOffer(RoomRelayRole.MAKER, listOf("wss://silent.example/") + dev.forgesworn.kithmoot.relay.RoomRelays.toAdd(emptyList()), pool("Reconnecting")))
        assertNull(relayRepairOffer(null, shared, pool("Reconnecting")))
    }

    @Test fun `the answer says who has not heard`() {
        val room = listOf("wss://offchain.pub/", "wss://nos.lol/")
        assertEquals("Everyone in this room will add this relay the next time their app hears from it." to false,
            roomRelaysAskedNotice(RoomRelaysAsked.EVERYONE, room))
        assertEquals("Everyone in this room will add this relay the next time their app hears from it. offchain.pub and nos.lol didn't confirm, so anyone who can only reach those relays won't hear yet." to false,
            roomRelaysAskedNotice(RoomRelaysAsked.SOME, room))
        assertTrue(roomRelaysAskedNotice(RoomRelaysAsked.SOME, room.take(1)).first.endsWith("anyone who can only reach that relay won't hear yet."))
        assertTrue(roomRelaysAskedNotice(RoomRelaysAsked.NOBODY, room).second)
    }

    @Test fun `a room lists the relays it uses, the silent one included`() {
        val view = RoomRelaysView(mapOf("wss://mine.example" to "Connected", "wss://silent.example" to "Disconnected; retrying", "wss://nostr.data.haus" to "Connected"),
            listOf("wss://silent.example/", "wss://mine.example/", "wss://dropped.example/"))
        assertEquals(listOf(
            RoomRelaysView.Row("wss://silent.example/", "Disconnected; retrying", true),
            RoomRelaysView.Row("wss://mine.example/", "Connected", true),
            RoomRelaysView.Row("wss://dropped.example/", "Not connected", true),
            RoomRelaysView.Row("wss://nostr.data.haus", "Connected", false)), view.rows)
        assertEquals(1, view.issues)
    }
}
