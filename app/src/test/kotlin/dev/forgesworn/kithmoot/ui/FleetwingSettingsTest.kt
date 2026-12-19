package dev.forgesworn.kithmoot.ui

import kotlin.test.*

class FleetwingSettingsTest {
    @Test fun `docking and returning show the preference for the next room in both directions`() {
        assertFalse(StartState().requireFleetwing)
        for (initial in listOf(false, true)) {
            val open = StartState(requireFleetwing = initial)
            val visitor = open.copy()
            val account = open.copy(requireFleetwing = !initial)
            assertEquals(!initial, visitor.forCallSettings(account).requireFleetwing)
            assertEquals(!initial, account.forCallSettings(account).requireFleetwing)
            assertEquals(initial, open.requireFleetwing)
        }
    }
}
