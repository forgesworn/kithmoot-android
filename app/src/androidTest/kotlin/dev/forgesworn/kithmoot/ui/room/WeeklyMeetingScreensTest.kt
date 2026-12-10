package dev.forgesworn.kithmoot.ui.room

import android.provider.CalendarContract
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.forgesworn.kithmoot.protocol.WeeklyMeeting
import dev.forgesworn.kithmoot.protocol.createRoomInvitation
import dev.forgesworn.kithmoot.protocol.encodeInvitationUrl
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.time.Instant

class WeeklyMeetingScreensTest {
    @get:Rule val compose = createComposeRule()
    private val host = createRoomInvitation(persistent = true)
    private val room = encodeInvitationUrl("https://kithmoot.app/j/", host.invitation, emptyList())
    private val now = Instant.parse("2026-12-10T10:00:00Z")

    @Test fun hostCreatesAndCanShareAWeeklyLinkFromTheEditor() {
        compose.setContent {
            MaterialTheme {
                WeeklyMeetingEditor("Project meeting", {
                    WeeklyMeeting.create(room, it, host.inviterSecretKey, now.epochSecond)
                }, canShare = { true }, onDismiss = {})
            }
        }
        compose.onNodeWithText("Schedule a weekly meeting").assertIsDisplayed()
        compose.onNodeWithText("Create weekly link").performClick()
        compose.onNodeWithText("Share weekly link").assertIsDisplayed()
        compose.onNodeWithText("Add to calendar").assertIsDisplayed()
        compose.onNodeWithText("Download calendar file in browser").assertIsDisplayed()
    }

    @Test fun calendarReceivesAWeeklyRuleAndThePrivateLinkOnlyWhenRequested() {
        val meeting = WeeklyMeeting.create(room, WeeklyMeeting.Schedule(
            "Project meeting", "2026-12-10T20:00", "Europe/London", 50,
        ), host.inviterSecretKey, now.epochSecond)
        val intent = weeklyCalendarIntent(meeting, false, now)
        assertEquals("FREQ=WEEKLY", intent.getStringExtra(CalendarContract.Events.RRULE))
        assertEquals("Europe/London", intent.getStringExtra(CalendarContract.Events.EVENT_TIMEZONE))
        assertEquals(Instant.parse("2026-12-10T20:00:00Z").toEpochMilli(),
            intent.getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, -1))
        assertFalse(intent.hasExtra(CalendarContract.Events.DESCRIPTION))
        assertEquals(meeting.weeklyLink, weeklyCalendarIntent(meeting, true, now)
            .getStringExtra(CalendarContract.Events.DESCRIPTION))
        val download = weeklyCalendarDownloadIntent(meeting)
        assertEquals("/n/weekly-calendar.html", download.data?.path)
        assertEquals(android.net.Uri.parse(meeting.weeklyLink).encodedFragment, download.data?.encodedFragment)
    }
}
