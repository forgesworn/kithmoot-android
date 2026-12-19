package dev.forgesworn.kithmoot.update

import dev.forgesworn.kithmoot.protocol.UpdateManifest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomaticApplyTest {
    private val published = java.time.Instant.parse("2026-12-18T10:00:00Z").toEpochMilli()
    private val now = published + 60_000
    private fun update(code: Long = 80, flag: Boolean = true, at: Long? = published) =
        UpdateManifest.AndroidUpdate("0.7.0", code, 2000, "cd".repeat(32), "k.apk", null, emptyList(), published = at, applyWhenIdle = flag)

    private val ok = AutomaticApply.Inputs(
        automaticOn = true, directProduction = true, ready = true, update = update(), readyVersionCode = 80, nowMs = now,
        foreground = true, surfaceMounted = true, snoozedUntilMs = 0, attempted = emptySet(), busy = emptySet(), mayInstallPackages = true,
    )

    @Test
    fun aFlaggedVerifiedUpdateOnAnIdleScreenMayCountDown() {
        assertNull(AutomaticApply.refusal(ok))
    }

    @Test
    fun eachConditionAloneStopsIt() {
        assertNotNull(AutomaticApply.refusal(ok.copy(automaticOn = false)))
        assertNotNull(AutomaticApply.refusal(ok.copy(directProduction = false)))
        assertNotNull(AutomaticApply.refusal(ok.copy(ready = false)))
        assertNotNull(AutomaticApply.refusal(ok.copy(update = null)))
        assertNotNull(AutomaticApply.refusal(ok.copy(readyVersionCode = 79)))
        assertNotNull(AutomaticApply.refusal(ok.copy(mayInstallPackages = false)))
        assertNotNull(AutomaticApply.refusal(ok.copy(foreground = false)))
        assertNotNull(AutomaticApply.refusal(ok.copy(surfaceMounted = false)))
        assertEquals("busy: call", AutomaticApply.refusal(ok.copy(busy = setOf(Busy.CALL))))
        for (reason in Busy.entries) assertNotNull(reason.name, AutomaticApply.refusal(ok.copy(busy = setOf(reason))))
    }

    @Test
    fun withoutTheFlagTheReleaseGetsTheNoticeOnly() {
        assertNotNull(AutomaticApply.refusal(ok.copy(update = update(flag = false))))
    }

    @Test
    fun thereIsNoAgeRequirement() {
        // Moments after release, before it, or with no release time: only the flag decides.
        assertNull(AutomaticApply.refusal(ok.copy(nowMs = published + 1)))
        assertNull(AutomaticApply.refusal(ok.copy(nowMs = published - 1_000)))
        assertNull(AutomaticApply.refusal(ok.copy(update = update(at = null))))
    }

    @Test
    fun oneAutomaticAttemptPerVersionPerProcess() {
        assertNotNull(AutomaticApply.refusal(ok.copy(attempted = setOf(80))))
        // Another release is a fresh start.
        assertNull(AutomaticApply.refusal(ok.copy(attempted = setOf(79))))
        assertNull(AutomaticApply.refusal(ok.copy(update = update(code = 81), readyVersionCode = 81, attempted = setOf(80))))
    }

    @Test
    fun cancelSnoozesForAnHourAndNoLonger() {
        val until = now + AutomaticApply.SNOOZE_MS
        assertNotNull(AutomaticApply.refusal(ok.copy(snoozedUntilMs = until)))
        assertNotNull(AutomaticApply.refusal(ok.copy(snoozedUntilMs = now + 1)))
        assertNull(AutomaticApply.refusal(ok.copy(snoozedUntilMs = now)))
        assertNull(AutomaticApply.refusal(ok.copy(snoozedUntilMs = now - 1)))
    }

    @Test
    fun aSnoozeFurtherAheadThanAnHourMeansTheClockMovedBackAndIsIgnored() {
        assertTrue(AutomaticApply.snoozed(now + AutomaticApply.SNOOZE_MS, now))
        assertFalse(AutomaticApply.snoozed(now + AutomaticApply.SNOOZE_MS + 1, now))
    }

    private val ours = "dev.forgesworn.kithmoot"

    @Test
    fun silentInstallNeedsUsAsInstallerOfRecord() {
        assertTrue(AutomaticApply.silentInstallAllowed(installer = ours, updateOwner = null, ourPackage = ours))
        assertTrue(AutomaticApply.silentInstallAllowed(installer = ours, updateOwner = ours, ourPackage = ours))
    }

    @Test
    fun theFirstUpdateAfterABrowserOrFileManagerInstallAlwaysAsks() {
        assertFalse(AutomaticApply.silentInstallAllowed(installer = "com.android.chrome", updateOwner = null, ourPackage = ours))
        assertFalse(AutomaticApply.silentInstallAllowed(installer = "com.google.android.documentsui", updateOwner = null, ourPackage = ours))
    }

    @Test
    fun noRecordedInstallerAsks() {
        assertFalse(AutomaticApply.silentInstallAllowed(installer = null, updateOwner = null, ourPackage = ours))
    }

    @Test
    fun anotherUpdateOwnerAsksEvenWhenWeAreTheInstaller() {
        assertFalse(AutomaticApply.silentInstallAllowed(installer = ours, updateOwner = "dev.zapstore.app", ourPackage = ours))
    }

    @Test
    fun theCountdownIsTenSecondsAndAnyTouchRestartsIt() {
        val countdown = Countdown()
        countdown.start(1_000)
        assertEquals(10, countdown.seconds(1_000))
        assertEquals(10, countdown.seconds(1_500))
        assertEquals(9, countdown.seconds(2_000))
        assertEquals(1, countdown.seconds(10_500))
        assertFalse(countdown.expired(10_999))
        assertTrue(countdown.expired(11_000))
        assertEquals(0, countdown.seconds(11_000))
        // A touch at 5 s puts the deadline back to 15 s.
        countdown.touch(5_000)
        assertFalse(countdown.expired(11_000))
        assertEquals(10, countdown.seconds(5_000))
        assertTrue(countdown.expired(15_000))
    }

    @Test
    fun aCountdownThatKeepsBeingTouchedNeverFinishes() {
        val countdown = Countdown()
        countdown.start(0)
        var t = 0L
        repeat(100) { t += 5_000; countdown.touch(t); assertFalse(countdown.expired(t + 1)) }
    }

    @Test
    fun theCountdownIsNotKeptToTheChatsList() {
        // The person is in a room with nothing unfinished: the gate is empty, a screen is mounted, and it counts down.
        val gate = IdleGate()
        gate.report(Any(), emptySet())
        assertNull(AutomaticApply.refusal(ok.copy(busy = gate.busy.value)))
        // Nothing mounted to show it on any screen means no countdown; the Chats list is not required.
        assertNotNull(AutomaticApply.refusal(ok.copy(surfaceMounted = false)))
        // What an open room still holds back is exactly its unfinished work.
        gate.report(Any(), setOf(Busy.COMPOSER))
        assertEquals("busy: composer", AutomaticApply.refusal(ok.copy(busy = gate.busy.value)))
    }

    @Test
    fun theCountdownShowsInsideANoticeWhenOneIsOnScreenAndOverTheScreenOtherwise() {
        val ready = AppUpdates.State.Ready("0.7.0")
        assertEquals(CountdownSurface.OVERLAY, countdownSurface(ready, counting = 10, inlineOnScreen = false))
        assertEquals(CountdownSurface.INLINE, countdownSurface(ready, counting = 10, inlineOnScreen = true))
        // No countdown running, or not a verified release waiting: nothing to show.
        assertEquals(CountdownSurface.NONE, countdownSurface(ready, counting = null, inlineOnScreen = false))
        assertEquals(CountdownSurface.NONE, countdownSurface(AppUpdates.State.Current, counting = 10, inlineOnScreen = false))
        assertEquals(CountdownSurface.NONE, countdownSurface(AppUpdates.State.Available("0.7.0", false), counting = 10, inlineOnScreen = false))
    }
}
