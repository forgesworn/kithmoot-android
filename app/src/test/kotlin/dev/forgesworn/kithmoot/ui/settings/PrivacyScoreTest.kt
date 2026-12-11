package dev.forgesworn.kithmoot.ui.settings

import dev.forgesworn.kithmoot.account.AccountNetworkMode
import dev.forgesworn.kithmoot.session.FileDestination
import dev.forgesworn.kithmoot.ui.FileChoice
import dev.forgesworn.kithmoot.ui.StartState
import kotlin.test.Test
import kotlin.test.assertEquals

class PrivacyScoreTest {
    @Test fun `score counts five device choices and can reach 100`() {
        val fresh = StartState()
        val protected = fresh.copy(
            hideIpOnCalls = true,
            accountNetworkMode = AccountNetworkMode.PRIVATE_INVITATIONS,
            files = FileChoice(FileDestination.Off(chosen = true)),
            sendDeliveryReceipts = false,
        )
        assertEquals(listOf(0, 0, 0, 0, 0), privacyChecks(fresh, PrivacyStun.DEFAULT, "public servers").map { it.points })
        assertEquals(listOf(35, 20, 20, 15, 10), privacyChecks(protected, PrivacyStun.UNREADABLE, "public servers").map { it.points })
        assertEquals(10, privacyChecks(fresh, PrivacyStun.CHOSEN, "public servers").single { it.id == PrivacyCheckId.STUN }.points)
    }
}
