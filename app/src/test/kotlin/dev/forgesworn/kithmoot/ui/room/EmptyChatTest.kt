package dev.forgesworn.kithmoot.ui.room

import dev.forgesworn.kithmoot.relay.HistoryCatchUpStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** An empty chat never claims "Nothing said yet." until history checks genuinely finish (or the room is nearby). */
class EmptyChatTest {
    @Test fun aTorOnlyRoomWithNoRelaySaysItsHistoryComesFromItsRelays() {
        val text = emptyChat(query = "", torOnly = true, relaysUp = 0, catchUpStatus = HistoryCatchUpStatus.OFFLINE)
        assertTrue(text.startsWith("This Tor-only room keeps no messages on this phone."))
        assertTrue("show once one answers" in text)
    }

    @Test fun aConnectedRoomStillCheckingHistoryDoesNotSayNothingSaidYet() {
        assertEquals("Checking relays for earlier messages…", emptyChat(query = "", torOnly = true, relaysUp = 1))
        assertEquals("Checking relays for earlier messages…", emptyChat(query = "", torOnly = false, relaysUp = 2))
        assertEquals(
            "Checking relays for earlier messages…",
            emptyChat(query = "", torOnly = false, relaysUp = 2, catchUpStatus = HistoryCatchUpStatus.CATCHING_UP),
        )
        assertEquals(
            "Some relays have not finished checking yet.",
            emptyChat(query = "", torOnly = false, relaysUp = 1, catchUpStatus = HistoryCatchUpStatus.PARTIALLY_SYNCHRONISED),
        )
    }

    @Test fun anUpToDateRoomWithNoMessagesSaysNothingSaidYet() {
        assertEquals(
            "Nothing said yet.",
            emptyChat(query = "", torOnly = true, relaysUp = 1, catchUpStatus = HistoryCatchUpStatus.UP_TO_DATE),
        )
        assertEquals(
            "Nothing said yet.",
            emptyChat(query = "", torOnly = false, relaysUp = 2, catchUpStatus = HistoryCatchUpStatus.UP_TO_DATE),
        )
    }

    @Test fun aRoomStillConnectingIsNotCalledEmpty() {
        assertEquals("Messages show once the room connects.", emptyChat(query = "", torOnly = false, relaysUp = 0))
        assertEquals(
            "Messages show once the room connects.",
            emptyChat(query = "", torOnly = false, relaysUp = 0, catchUpStatus = HistoryCatchUpStatus.OFFLINE),
        )
    }

    @Test fun aNearbyRoomHasNoRelaysToWaitFor() {
        assertEquals("Nothing said yet.", emptyChat(query = "", torOnly = false, relaysUp = 0, nearby = true))
    }

    @Test fun aSearchWithNoHitsSaysSoInEveryRoom() {
        assertEquals("No matching messages.", emptyChat(query = "lab", torOnly = true, relaysUp = 0))
    }
}
