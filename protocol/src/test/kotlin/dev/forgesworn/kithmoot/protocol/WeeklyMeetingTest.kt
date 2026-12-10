package dev.forgesworn.kithmoot.protocol

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class WeeklyMeetingTest {
    private val web = Json.parseToJsonElement(requireNotNull(javaClass.getResource("/weekly-meeting-web.json")).readText()).jsonObject
    private val webRoom = web.getValue("room").jsonPrimitive.content
    private val webLink = web.getValue("weekly").jsonPrimitive.content
    private val host = ByteArray(32).apply { this[31] = 3 }
    private val now = Instant.parse("2026-03-28T00:00:00Z")

    @Test fun readsTheWebSignatureAndKeepsTheOriginalAdmissionLink() {
        val invite = requireNotNull(WeeklyMeeting.read(webLink, now.epochSecond))
        assertEquals(webRoom, invite.roomLink)
        assertEquals("📅 Weekly notes", invite.schedule.title)
        assertEquals("Europe/London", invite.schedule.zone)
        assertEquals(60, invite.schedule.minutes)
        assertEquals(Instant.parse("2026-04-05T00:30:00Z"), invite.schedule.upcoming(now))
        assertEquals(Instant.parse("2026-10-25T00:30:00Z"),
            invite.schedule.upcoming(Instant.parse("2026-10-24T00:00:00Z")))
    }

    @Test fun changingRoomTimeOrSignatureCannotOpenTheInvitation() {
        assertNull(WeeklyMeeting.read(webLink.replace("minutes=60", "minutes=30"), now.epochSecond))
        assertNull(WeeklyMeeting.read(webLink.replace("invite=", "invite=x"), now.epochSecond))
        assertNull(WeeklyMeeting.read(webLink.replace("sig=", "sig=A"), now.epochSecond))
        assertNull(WeeklyMeeting.read(webLink.replace("https://", "http://"), now.epochSecond))
    }

    @Test fun onlyTheRoomAuthorityCanCreateALink() {
        val schedule = WeeklyMeeting.Schedule("Council meeting", "2026-03-26T20:00", "Europe/London", 60)
        val meeting = WeeklyMeeting.create(webRoom, schedule, host, now.epochSecond)
        assertTrue(WeeklyMeeting.isWeeklyLink(meeting.weeklyLink))
        assertEquals(webRoom, WeeklyMeeting.read(meeting.weeklyLink, now.epochSecond)?.roomLink)
        assertThrows(IllegalArgumentException::class.java) {
            WeeklyMeeting.create(webRoom, schedule, ByteArray(32).apply { this[31] = 2 }, now.epochSecond)
        }
        assertThrows(IllegalArgumentException::class.java) {
            WeeklyMeeting.Schedule("Skipped start", "2026-03-29T01:30", "Europe/London", 60)
        }
    }
}
