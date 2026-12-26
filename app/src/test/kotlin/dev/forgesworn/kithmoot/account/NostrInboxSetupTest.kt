package dev.forgesworn.kithmoot.account

import kotlin.test.*

class NostrInboxSetupTest {
    @Test fun aRelaySomeConnectionsCannotReachIsSwappedInPlace() {
        val swap = assertNotNull(inboxRelaySwap("wss://relay.primal.net\nwss://nos.lol\nwss://relay.ditto.pub/"))
        assertEquals("wss://relay.primal.net\nwss://nostr.data.haus/\nwss://relay.ditto.pub/", swap.draft)
        assertEquals("Use nostr.data.haus instead", swap.label)
        assertTrue(swap.text.startsWith("nos.lol has stopped answering"))
        assertEquals("wss://relay.primal.net/", inboxRelaySwap("wss://nos.lol/")?.draft)
        assertNull(inboxRelaySwap(swap.draft))
    }

    @Test fun anyOtherListIsLeftAlone() {
        assertNull(inboxRelaySwap(nostrInboxRelayDraft(emptyList())))
        assertNull(inboxRelaySwap("wss://mine.example/, not a relay"))
        assertNull(inboxRelaySwap(""))
    }
}
