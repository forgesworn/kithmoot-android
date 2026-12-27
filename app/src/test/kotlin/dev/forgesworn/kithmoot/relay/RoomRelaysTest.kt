package dev.forgesworn.kithmoot.relay

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.*

class RoomRelaysTest {
    @Test fun aSavedRoomAlsoReadsTheRelaysItsLinksName() {
        // The saved copy lost a relay that the room's link, and so its history, still uses.
        val relays = RoomRelays.atOpen(
            listOf("wss://nos.lol", "wss://relay.primal.net"),
            listOf(listOf("wss://nos.lol/", "wss://relay.primal.net/", "wss://history.example/")),
        )
        assertEquals(listOf("wss://nos.lol", "wss://relay.primal.net", "wss://history.example/"), relays)
    }

    @Test fun savedRelaysStayFirstAndDuplicatesAcrossLinksCollapse() {
        val relays = RoomRelays.atOpen(
            listOf("wss://saved.example"),
            listOf(listOf("wss://A.example:443/", "wss://saved.example/"), listOf("wss://a.example")),
        )
        assertEquals(listOf("wss://saved.example", "wss://A.example:443/"), relays)
    }

    @Test fun invalidLinkRelaysAreSkippedAndTheTotalIsCapped() {
        val many = (1..40).map { "wss://r$it.example" }
        val relays = RoomRelays.atOpen(listOf("wss://saved.example"), listOf(listOf("https://not-a-relay", "not a url") + many))
        assertEquals(RoomRelays.MAX, relays.size)
        assertEquals("wss://saved.example", relays.first())
        assertFalse(relays.any { !it.startsWith("wss://") })
    }

    private fun wss(vararg hosts: String) = hosts.map { "wss://$it/" }
    private val today = wss("relay.primal.net", "relay.ditto.pub", "nostr.data.haus")

    @Test fun aRoomMadeOnAnyEarlierDefaultsGainsTodays() {
        // Every default set shipped before the present one, here and on the web.
        val shipped = listOf(
            wss("relay.damus.io", "nos.lol"), wss("relay.damus.io", "nos.lol", "relay.primal.net"),
            wss("nos.lol", "relay.primal.net"), wss("nos.lol", "relay.primal.net", "relay.trotters.cc"),
            wss("nos.lol", "relay.primal.net", "nostr.mom"), wss("relay.primal.net", "nostr.oxtr.dev", "relay.nostr.net"),
            wss("relay.primal.net", "nostr.oxtr.dev", "relay.ditto.pub"), wss("relay.primal.net", "relay.ditto.pub", "offchain.pub"),
            wss("relay.trotters.cc", "relay.primal.net", "relay.ditto.pub", "offchain.pub"),
        )
        for (made in shipped) {
            val missing = RoomRelays.missingDefaults(made)
            assertEquals(today.filter { it !in made }, missing, made.toString())
            assertTrue((made + missing).containsAll(today))
            assertEquals(emptyList(), RoomRelays.missingDefaults(made + missing))
        }
        // However they are spelt.
        assertEquals(wss("relay.ditto.pub", "nostr.data.haus"), RoomRelays.missingDefaults(listOf("wss://NOS.LOL", "wss://relay.primal.net")))
    }

    @Test fun aRoomSomebodyMayHaveChosenTheRelaysOfGainsNothing() {
        for (made in listOf(emptyList(), wss("nos.lol"), wss("relay.trotters.cc", "offchain.pub"), wss("mine.example", "offchain.pub"),
            wss("relay.primal.net", "relay.ditto.pub"), today, DEFAULT_PUBLIC_RELAYS.map { it.url }, listOf("not a relay", "wss://nos.lol/", "wss://relay.primal.net/")))
            assertEquals(emptyList(), RoomRelays.missingDefaults(made), made.toString())
    }

    @Test fun formerAndPresentDefaultsNeverOverlap() {
        assertEquals(emptyList(), DEFAULT_PUBLIC_RELAYS.map { it.url }.filter { it in FORMER_DEFAULT_RELAYS })
    }

    @Test fun openingAddsNothingUnasked() {
        val made = wss("relay.primal.net", "relay.ditto.pub", "offchain.pub")
        assertEquals(made, RoomRelays.atOpen(made, emptyList()))
        // The room's own first, then this device's, then today's.
        assertEquals(made + "wss://own.example" + "wss://nostr.data.haus/",
            RoomRelays.atOpen(listOf("wss://own.example"), listOf(RoomRelays.missingDefaults(made)), room = made))
    }

    @Test fun aSavedListIsOfferedItsFormerDefaultsSwapped() {
        val own = RelayChoice("wss://mine.example/", write = false)
        val swap = assertNotNull(RoomRelays.withTodaysDefaults(listOf(own) + wss("relay.primal.net", "relay.ditto.pub").map { RelayChoice(it) } + RelayChoice("wss://offchain.pub")))
        assertEquals(listOf("wss://offchain.pub"), swap.from)
        assertEquals(wss("nostr.data.haus"), swap.to)
        assertEquals(listOf(own) + today.map { RelayChoice(it) }, swap.choices)
        assertNull(RoomRelays.withTodaysDefaults(listOf(own)))
        assertNull(RoomRelays.withTodaysDefaults((today + "wss://offchain.pub/").map { RelayChoice(it) }))
    }

    @Test fun aLongSavedListLosesNoneOfItsOwnRelays() {
        val own = (1..15).map { RelayChoice("wss://own$it.example/") }
        val swap = assertNotNull(RoomRelays.withTodaysDefaults(own + RelayChoice("wss://offchain.pub/")))
        assertEquals(wss("relay.primal.net"), swap.to)
        assertEquals(own + RelayChoice("wss://relay.primal.net/"), swap.choices)
    }

    @Test fun theOwnerCanAddTheOnesOfTodaysTheRoomLacks() {
        assertEquals(wss("nostr.data.haus"), RoomRelays.toAdd(listOf("wss://relay.primal.net", "wss://relay.ditto.pub/", "wss://offchain.pub/")))
        assertEquals(today, RoomRelays.toAdd(wss("mine.example")))
        assertEquals(emptyList(), RoomRelays.toAdd(today))
    }

    @Test fun theRoomsOwnRelaysComeFirstAndAreNeverCut() {
        val room = (1..8).map { "wss://room$it.example/" } + (1..8).map { "wss://op$it.example/" }
        val saved = (1..10).map { "wss://own$it.example" }
        val relays = RoomRelays.atOpen(saved, listOf(listOf("wss://linked.example/")), room = room)
        // Sixteen room relays fill the pool: this device's own are what the cap cuts.
        assertEquals(room, relays)
        val some = RoomRelays.atOpen(saved, emptyList(), room = room.take(8))
        assertEquals(room.take(8) + saved.take(8), some)
    }

    @Test fun aRoomRelayThisDeviceAlreadySavedKeepsItsSavedSpellingAndOpensOnce() {
        val relays = RoomRelays.atOpen(listOf("wss://own.example", "wss://shared.example"), emptyList(), room = listOf("wss://shared.example/"))
        assertEquals(listOf("wss://shared.example", "wss://own.example"), relays)
        assertEquals(setOf("wss://shared.example"), RoomRelays.ofRoom(relays, listOf("wss://shared.example/")))
        assertEquals(listOf("wss://new.example/"), RoomRelays.missing(relays, listOf("wss://shared.example/", "wss://new.example/")))
    }

    @Test fun aStaleLinkCannotDisplaceTheRoomsRelays() {
        // A bookmark names only B; the room was made on A.
        val relays = RoomRelays.atOpen(listOf("wss://b.example"), listOf(listOf("wss://b.example/")), room = listOf("wss://a.example/"))
        assertEquals(listOf("wss://a.example/", "wss://b.example"), relays)
    }

    @Test fun aLinkNamesAtMostEightRelaysTheRoomsOwnFirst() {
        val own = (1..10).map { "wss://own$it.example" }
        val room = (1..3).map { "wss://room$it.example/" }
        val pool = RoomRelays.atOpen(own, emptyList(), room = room)
        assertEquals(13, pool.size)
        val link = RoomRelays.forLink(pool, room)
        assertEquals(8, link.size)
        assertEquals(room + own.take(5), link)
        // The room's order wins even when the pool lists its relays later.
        assertEquals(room + own.take(5), RoomRelays.forLink(own + room, room))
    }

    @Test fun aRoomWithMoreThanEightRelaysFillsTheLinkWithThem() {
        val room = (1..10).map { "wss://room$it.example/" }
        val pool = RoomRelays.atOpen(listOf("wss://own.example"), emptyList(), room = room)
        assertEquals(room.take(8), RoomRelays.forLink(pool, room))
    }

    @Test fun aLinkKeepsThePoolsSpellingAndNamesEachRelayOnce() {
        val pool = listOf("wss://own.example", "wss://shared.example", "wss://own.example/")
        assertEquals(listOf("wss://shared.example", "wss://own.example"), RoomRelays.forLink(pool, listOf("wss://shared.example/")))
    }

    @Test fun aLinkNeverNamesARoomRelayThePoolDoesNotUse() {
        // A sheltered or Tor-only room turned this room relay away.
        val pool = listOf("ws://own.example/events")
        assertEquals(pool, RoomRelays.forLink(pool, listOf("wss://public.example/")))
    }

    private val onion = "ws://2gzyxa5ihm7nsggfxnu52rck2vv4rvmdlkiu3zzui5du4xyclen53wid.onion/"

    @Test fun aTorOnlyRoomUsesOnlyTheRoomRelaysTheTorGuardAccepts() {
        val torOnly: (String) -> Boolean = { url -> runCatching { TorOnlyRelayUrls.normalise(url) }.isSuccess }
        val room = listOf("wss://public.example/", onion, "wss://other.example/")
        val split = RoomRelays.guarded(room, torOnly)
        assertEquals(listOf(onion), split.accepted)
        assertEquals(listOf("wss://public.example/", "wss://other.example/"), split.refused)
        // Merged into the pool, nothing the guard refused gets in.
        val own = listOf("ws://duckduckgogg42xjoc72x3sjasowoarfbgcmvfimaftt6twagswzczad.onion")
        val pool = RoomRelays.atOpen(own, emptyList(), room = split.accepted)
        assertEquals(listOf(onion) + own, pool)
        TorOnlyRelayUrls.assertRoomTransport(pool, emptyList())
    }

    @Test fun aGuardThatThrowsRefusesAndNoGuardAcceptsAll() {
        val room = listOf("wss://a.example/", "wss://b.example/")
        assertEquals(RoomRelays.Guarded(emptyList(), room), RoomRelays.guarded(room) { error("bad") })
        assertEquals(RoomRelays.Guarded(room, emptyList()), RoomRelays.guarded(room, null))
    }

    @Test fun aRoomSaysHowManyRoomRelaysItLeftOut() {
        assertNull(RoomRelays.refusalNotice(0, torOnly = true))
        assertEquals("2 room relays aren't reachable over Tor, so you may miss people who use only those.",
            RoomRelays.refusalNotice(2, torOnly = true))
        assertEquals("1 room relay isn't in your circle, so you may miss people who use only that one.",
            RoomRelays.refusalNotice(1, torOnly = false))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun `only one of the room's own relays accepting counts, however late`() = runTest {
        val accepted = mutableSetOf("wss://nostr.data.haus")
        val room = wss("offchain.pub", "nos.lol")
        backgroundScope.launch { delay(4_000); accepted += "wss://nos.lol" }
        assertTrue(RoomRelays.acceptedByRoom(room) { accepted })
        assertEquals(4_000, currentTime)
        assertFalse(RoomRelays.acceptedByRoom(room) { setOf("wss://nostr.data.haus") })
        assertEquals(14_000, currentTime)
        assertTrue(RoomRelays.acceptedByRoom(emptyList()) { emptySet() }, "A room that names none has nothing better to wait for")
        assertEquals(14_000, currentTime)
    }
}
