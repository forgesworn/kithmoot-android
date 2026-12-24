package dev.forgesworn.kithmoot.ui.settings

import dev.forgesworn.kithmoot.account.AccountNetworkMode
import dev.forgesworn.kithmoot.session.FileDestination
import dev.forgesworn.kithmoot.ui.FileChoice
import dev.forgesworn.kithmoot.ui.StartState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PrivacyScoreTest {
    @Test fun `the default earns encryption and phone-free credit while owned routes add points`() {
        val fresh = StartState()
        val protected = fresh.copy(
            hideIpOnCalls = true,
            accountNetworkMode = AccountNetworkMode.PRIVATE_INVITATIONS,
            files = FileChoice(FileDestination.Off(chosen = true)),
            sendDeliveryReceipts = false,
        )
        val calls = CallPrivacy(hideIp = true, stun = PrivacyRoute(PrivacyTrust.OFF, "Skipped"))
        val controlled = calls.copy(turn = PrivacyRoute(PrivacyTrust.CONTROLLED, "Your relay"))
        val initial = privacyChecks(fresh, CallPrivacy())
        assertEquals(55, initial.sumOf { it.points })
        assertEquals(100, initial.sumOf { it.max })
        assertEquals(85, privacyChecks(protected, calls).sumOf { it.points })
        assertEquals(90, privacyChecks(protected, controlled).sumOf { it.points })
        val fallback = calls.copy(turn = PrivacyRoute(PrivacyTrust.CONTROLLED_FALLBACK, "Your relay with default fallback"))
        assertEquals(88, privacyChecks(protected, fallback).sumOf { it.points })
    }

    @Test fun `a public relay in a mixed list still exposes room metadata`() {
        val owned = "wss://example.test"
        assertEquals(PrivacyTrust.CONTROLLED, privacyRelayRoute(listOf(owned), controlled = true).trust)
        assertEquals(PrivacyTrust.PUBLIC, privacyRelayRoute(listOf(owned, "wss://relay.primal.net/")).trust)
    }

    @Test fun `public storage stays public inside a room's configured list`() {
        assertEquals(PrivacyTrust.OFF, privacyRoomFiles(emptyList()).trust)
        assertEquals(PrivacyTrust.CHOSEN, privacyRoomFiles(listOf("https://files.example.test")).trust)
        assertEquals(PrivacyTrust.PUBLIC, privacyRoomFiles(listOf("https://files.example.test", "https://blossom.ditto.pub")).trust)
    }

    @Test
    fun `STUN counts a public server, the person's own, or nobody`() {
        fun points(route: PrivacyRoute) = callPrivacyChecks(CallPrivacy(stun = route), peers = 5, stun = 4, turn = 5)
            .single { it.id == PrivacyCheckId.STUN }
        val standard = privacyStunRoute(listOf("stun:stun.l.google.com:19302", "stun:stun.cloudflare.com:3478"), off = false)
        assertEquals("Includes public STUN · Google (stun.l.google.com), Cloudflare (stun.cloudflare.com).", standard.service)
        assertEquals(0, points(standard).points)
        assertTrue("can see your IP address" in points(standard).detail)
        assertEquals(2, points(privacyStunRoute(listOf("stun:stun.example.org:3478"), off = false)).points)
        assertEquals(4, points(privacyStunRoute(emptyList(), off = true)).points)
        assertEquals("STUN is off on this device.", points(privacyStunRoute(emptyList(), off = true)).detail)
        assertEquals(PrivacyTrust.UNKNOWN, privacyStunRoute(emptyList(), off = false).trust)
    }
}
