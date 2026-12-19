package dev.forgesworn.kithmoot.update

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatedNoticeTest {
    @Test
    fun postsOnlyForAnAutomaticInstallThatLanded() {
        assertTrue(UpdatedNotice.shouldPost(marker = 80, runningVersionCode = 80, notificationsAllowed = true))
    }

    @Test
    fun noMarkerMeansTheUpdateWasPressedForOrConfirmedAndNothingIsPosted() {
        assertFalse(UpdatedNotice.shouldPost(marker = null, runningVersionCode = 80, notificationsAllowed = true))
    }

    @Test
    fun aMarkerForAnotherVersionNeverPosts() {
        assertFalse(UpdatedNotice.shouldPost(marker = 79, runningVersionCode = 80, notificationsAllowed = true))
        assertFalse(UpdatedNotice.shouldPost(marker = 81, runningVersionCode = 80, notificationsAllowed = true))
    }

    @Test
    fun withoutNotificationsAllowedNothingIsPosted() {
        assertFalse(UpdatedNotice.shouldPost(marker = 80, runningVersionCode = 80, notificationsAllowed = false))
    }
}
