package dev.forgesworn.kithmoot.ui.room

import dev.forgesworn.kithmoot.ui.RoomState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CallComfortTest {
    @Test fun `audio and mute allow timeout without withdrawing the call notification`() {
        val audio = RoomState(mediaRunning = true, onCall = true, micOn = true,
            mediaConnections = mapOf("other" to "connected"))
        assertTrue(inACall(audio.onCall, audio.mediaRunning, audio.micOn, audio.cameraOn, audio.screenOn))
        assertFalse(keepCallScreenAwake(audio, false))
        assertFalse(keepCallScreenAwake(audio.copy(micMuted = true), false))
        assertFalse(keepCallScreenAwake(audio.copy(micOn = false), false))
    }

    @Test fun `visible incoming video local capture and foreground recording prevent timeout`() {
        val call = RoomState(mediaRunning = true, onCall = true)
        assertTrue(keepCallScreenAwake(call, true))
        assertTrue(keepCallScreenAwake(call.copy(cameraOn = true), false))
        assertTrue(keepCallScreenAwake(call.copy(screenOn = true), false))
        assertTrue(keepCallScreenAwake(call.copy(nativeRecording = true), false))
        assertFalse(keepCallScreenAwake(call.copy(mediaRunning = false), true))
    }

    @Test
    fun `off when nothing is on`() {
        assertFalse(isOnCall(micOn = false, cameraOn = false, screenOn = false))
    }

    @Test
    fun `on when only mic is on`() {
        assertTrue(isOnCall(micOn = true, cameraOn = false, screenOn = false))
    }

    @Test
    fun `on when only camera is on`() {
        assertTrue(isOnCall(micOn = false, cameraOn = true, screenOn = false))
    }

    @Test
    fun `on when only screen share is on`() {
        assertTrue(isOnCall(micOn = false, cameraOn = false, screenOn = true))
    }

    @Test
    fun `on when everything is on`() {
        assertTrue(isOnCall(micOn = true, cameraOn = true, screenOn = true))
    }

    @Test
    fun `matches the call tab live label for every combination`() {
        for (mic in listOf(false, true)) {
            for (camera in listOf(false, true)) {
                for (screen in listOf(false, true)) {
                    val expected = mic || camera || screen
                    assertEquals(expected, isOnCall(mic, camera, screen), "mic=$mic camera=$camera screen=$screen")
                }
            }
        }
    }
}

/**
 * "On the call" means membership, never "the media engine is running".
 *
 * The engine runs from the moment any room opens, because opening a room is
 * how you hear the people already in it. Reading that as being on a call told
 * a person who was only listening that they were on one, offered them Leave
 * as their only option, held their screen awake and showed an in-call
 * notification - while the Mac beside them, reading the roster, correctly
 * said nobody was on a call at all.
 */
class InACallTest {

    @Test
    fun `opening a room and listening is not being in a call`() {
        assertFalse(
            inACall(onCall = false, mediaRunning = true, micOn = false, cameraOn = false, screenOn = false),
        )
    }

    @Test
    fun `declaring membership is being in a call, with nothing switched on`() {
        // Somebody on the call from a train, camera and microphone off. The
        // whole reason the field exists.
        assertTrue(
            inACall(onCall = true, mediaRunning = true, micOn = false, cameraOn = false, screenOn = false),
        )
    }

    @Test
    fun `live local media is being in a call before the declaration lands`() {
        assertTrue(
            inACall(onCall = false, mediaRunning = true, micOn = true, cameraOn = false, screenOn = false),
        )
        assertTrue(
            inACall(onCall = false, mediaRunning = true, micOn = false, cameraOn = false, screenOn = true),
        )
    }

    @Test
    fun `a connection carrying somebody else's media counts only where it is asked about`() {
        // The notification does not ask, and gets the default.
        assertTrue(
            inACall(onCall = false, mediaRunning = true, micOn = false, cameraOn = false, screenOn = false, connected = true),
        )
        assertFalse(
            inACall(onCall = false, mediaRunning = true, micOn = false, cameraOn = false, screenOn = false),
        )
    }

    @Test
    fun `a leave that stopped the media stack ends it whatever is stale`() {
        assertFalse(
            inACall(onCall = false, mediaRunning = false, micOn = true, cameraOn = true, screenOn = true, connected = true),
        )
    }

    @Test
    fun `the phone keeping a room stays on only while somebody waits to be let in`() {
        val asked = RoomState(letInAsks = listOf(dev.forgesworn.kithmoot.ui.LetInAsk("41".repeat(32), "Alex")))
        assertFalse(keepAwakeToLetIn(asked), "Another kind of room answers with its screen off")
        val binding = dev.forgesworn.kithmoot.epoch.NativeKeeperBinding("1".repeat(64), "2".repeat(64), "3".repeat(64), "4".repeat(64),
            dev.forgesworn.kithmoot.relay.RoomRoute.NEARBY, emptyList())
        val keeping = asked.copy(nativeHosting = dev.forgesworn.kithmoot.epoch.NativeHostingState.starting(binding, 1))
        assertTrue(keepAwakeToLetIn(keeping))
        assertFalse(keepAwakeToLetIn(keeping.copy(letInAsks = emptyList())))
    }
}
