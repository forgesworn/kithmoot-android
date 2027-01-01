package dev.forgesworn.kithmoot.ui.room

import dev.forgesworn.kithmoot.ui.RoomState
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CallNoticeTest {
    @Test fun onlyTheTwoRoutineMediaLinesBelongInConnectionDetailsAlone() {
        assertTrue(routineSignedMediaStatus("Fleetwing · Waiting for signed media"))
        assertTrue(routineSignedMediaStatus("Fleetwing · Received signed media"))
        assertFalse(routineSignedMediaStatus("Fleetwing · Waiting for signed media. Connection failed."))
        assertFalse(routineSignedMediaStatus("Some devices cannot exchange media yet."))
        assertFalse(routineSignedMediaStatus("Reconnecting…"))
    }

    @Test fun aMeetingOrAvailableShortcutNeedsSpaceButAnIdleModeratorDoesNot() {
        val host = RoomState(onCall = true, meetingModerator = true)
        assertFalse(meetingNoticeShows(host, moderation = false, mixer = false))
        assertTrue(meetingNoticeShows(host, moderation = true, mixer = false))
        assertFalse(meetingNoticeShows(host.copy(onCall = false), moderation = true, mixer = false))
        val guest = host.copy(meetingModerator = false)
        assertFalse(meetingNoticeShows(guest, moderation = true, mixer = false))
        assertTrue(meetingNoticeShows(guest, moderation = false, mixer = true))
        assertTrue(meetingNoticeShows(guest.copy(meetingOn = true), moderation = false, mixer = false))
    }
}
