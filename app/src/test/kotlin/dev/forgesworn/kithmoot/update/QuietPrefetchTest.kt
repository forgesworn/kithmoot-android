package dev.forgesworn.kithmoot.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuietPrefetchTest {
    private val ok = QuietPrefetch.Conditions(
        automaticOn = true, debuggable = false, productionId = true, installedFrom = InstalledFrom.DIRECT,
        mayInstallPackages = true, unmetered = true, batterySaver = false,
    )

    @Test
    fun aDirectProductionInstallOnAnUnmeteredNetworkMayPrefetch() {
        assertNull(QuietPrefetch.refusal(ok))
    }

    @Test
    fun eachConditionAloneStopsIt() {
        assertEquals("automatic updates are off", QuietPrefetch.refusal(ok.copy(automaticOn = false)))
        assertEquals("a debug build", QuietPrefetch.refusal(ok.copy(debuggable = true)))
        assertEquals("not the production build", QuietPrefetch.refusal(ok.copy(productionId = false)))
        assertEquals("installed through a store", QuietPrefetch.refusal(ok.copy(installedFrom = InstalledFrom.ZAPSTORE)))
        assertEquals("installing apps is not allowed yet", QuietPrefetch.refusal(ok.copy(mayInstallPackages = false)))
        assertEquals("the network is metered", QuietPrefetch.refusal(ok.copy(unmetered = false)))
        assertEquals("battery saver is on", QuietPrefetch.refusal(ok.copy(batterySaver = true)))
    }

    @Test
    fun aDebugBuildWithTheSwitchTurnedOnStillNeverPrefetches() {
        assertEquals("a debug build", QuietPrefetch.refusal(ok.copy(debuggable = true, automaticOn = true)))
    }

    @Test
    fun eitherUnmeteredCapabilityCounts() {
        assertTrue(QuietPrefetch.unmetered(notMetered = true, temporarilyNotMetered = false))
        assertTrue(QuietPrefetch.unmetered(notMetered = false, temporarilyNotMetered = true))
        assertTrue(QuietPrefetch.unmetered(notMetered = true, temporarilyNotMetered = true))
        assertFalse(QuietPrefetch.unmetered(notMetered = false, temporarilyNotMetered = false))
    }
}
