package dev.forgesworn.kithmoot.ui.settings

import dev.forgesworn.kithmoot.ui.StartState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class PrivacyDialTest {
    @Test fun everyNumberIsReachableInBothDirectionsAndTheStopsDoNotWrap() {
        fun at(level: Int, last: Int? = null): Int? {
            val angle = Math.toRadians(140.0 + (level - 1) * 28)
            return privacyDialLevel(cos(angle).toFloat(), sin(angle).toFloat(), last)
        }
        for (level in 1..11) {
            assertEquals(level, at(level))
            if (level > 1) assertEquals(level, at(level, level - 1))
            if (level < 11) assertEquals(level, at(level, level + 1))
        }
        assertNull(at(11, 1))
        assertNull(at(1, 11))
        assertNull(privacyDialLevel(0f, .05f))
        assertNull(privacyDialLevel(0f, 1f))
    }

    @Test fun promptHasAndroidScopeAndActionsButNeverCopiesLocalServiceNames() {
        val relay = PrivacyRoute(PrivacyTrust.CHOSEN, "Chosen relay · private.example.org")
        val journey = roomPrivacyJourney(false, false, true, relay, relay, CallPrivacy(turn = relay))
        val selected = journey[6]
        assertTrue(selected.observed!!.contains("private.example.org"))
        val prompt = privacyAgentPrompt(selected, true, 7, "1.2.3")
        assertTrue(prompt.contains("Android 1.2.3 · room privacy · level 7"))
        assertTrue(prompt.contains("room owner"))
        assertTrue(prompt.contains("verify"))
        assertFalse(prompt.contains("private.example.org"))
        val future = privacyAgentPrompt(journey.last(), false, 11, "1.2.3")
        assertTrue(future.contains("in development"))
        assertFalse(future.contains("settings match"))
    }

    @Test fun helpReflectsOnlyCurrentChecksAndTakesYouToAnAvailableSetting() {
        val journey = devicePrivacyJourney(StartState(), CallPrivacy())
        val step = journey[7]
        val prompt = privacyAgentPrompt(step, false, 8, "1.2.3")
        assertTrue(prompt.contains("device privacy · level 8"))
        assertTrue(prompt.contains("To do · Managed call relay"))
        assertEquals(PrivacyAction.AccountNetwork, step.action)
    }
}
