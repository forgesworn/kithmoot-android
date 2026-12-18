package dev.forgesworn.kithmoot.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateWordsTest {
    @Test
    fun aDirectInstallIsToldItChecksDownloadsOnUnmeteredAndInstallsWhenIdle() {
        val words = updateSwitchWords(InstalledFrom.DIRECT)
        assertEquals("Update automatically", updateSwitchTitle(InstalledFrom.DIRECT))
        assertTrue(words, "when KithMoot opens" in words)
        assertTrue(words, "whenever you come back to it" in words)
        assertTrue(words, "about every 30 minutes" in words)
        assertTrue(words, "unmetered" in words)
        assertTrue(words, "without asking" in words)
        assertTrue(words, "battery saver" in words)
        assertTrue(words, "installs only when KithMoot is idle" in words)
        assertTrue(words, "after a 10 second countdown" in words)
        assertTrue(words, "asked to confirm" in words)
        assertFalse(words, "a day" in words)
        assertFalse(words, "20 second" in words)
        assertTrue(words, "Cancel" in words)
        assertTrue(words, "relay" in words)
        assertFalse(words, "six hours" in words)
    }

    @Test
    fun aZapstoreCopyIsOnlyToldItChecks() {
        val words = updateSwitchWords(InstalledFrom.ZAPSTORE)
        assertEquals("Check for updates automatically", updateSwitchTitle(InstalledFrom.ZAPSTORE))
        assertTrue(words, "when KithMoot opens" in words)
        assertTrue(words, "about every 30 minutes" in words)
        assertTrue(words, "never downloads an update itself" in words)
        assertFalse(words, "idle" in words)
        assertFalse(words, "unmetered" in words)
        assertFalse(words, "countdown" in words)
    }

    @Test
    fun theWordsCarryNoEmDash() {
        for (from in InstalledFrom.entries) assertFalse(updateSwitchWords(from).contains('\u2014'))
    }
}

class UpdateCountdownWordsTest {
    @Test
    fun theCaptionReadsUpdatingInTenSeconds() {
        assertEquals("Updating in 10 s", countdownCaption(10))
        assertEquals("Updating in 1 s", countdownCaption(1))
    }

    @Test
    fun theLiveRegionAnnouncesTenSecondsOnceAndHowToStopIt() {
        val words = countdownAnnouncement("0.7.0")
        assertTrue(words, "in 10 seconds" in words)
        assertTrue(words, "Cancel" in words)
        assertFalse(words, "\u2014" in words)
    }
}
