package dev.forgesworn.kithmoot.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RemotePlaybackTest {
    private data class Receiver(val id: String) {
        var audible = false
        var gain = 1.0
    }

    @Test fun handoverMutesTheOldNativeObjectBeforePlayingItsReplacement() {
        val original = Receiver("mic")
        val replacement = Receiver("mic")
        val share = Receiver("share")
        val events = mutableListOf<String>()
        val playback = RemotePlayback<Receiver>(
            enable = { track, play ->
                if (track.audible != play) events += "${track.id} $play ${track.gain}"
                track.audible = play
            },
            volume = { track, gain -> track.gain = gain },
        )
        playback.apply(listOf(original to 0.4, share to 0.2))
        events.clear()
        playback.apply(listOf(replacement to 0.3, share to 0.2))
        assertEquals(listOf("mic false 0.4", "mic true 0.3"), events)
        assertFalse(original.audible)
        assertTrue(replacement.audible)
        assertTrue(share.audible)
        playback.apply(emptyList())
        assertFalse(replacement.audible)
        assertFalse(share.audible)
        playback.apply(listOf(replacement to 0.5))
        assertTrue(replacement.audible)
        assertFalse(original.audible)
    }

    @Test fun anAlreadyDisposedTrackDoesNotBlockTheOthers() {
        val retired = Receiver("old")
        val current = Receiver("current")
        val playback = RemotePlayback<Receiver>(
            enable = { track, play ->
                if (!play && track === retired) error("disposed")
                track.audible = play
            },
            volume = { track, gain -> track.gain = gain },
        )
        playback.apply(listOf(retired to 1.0))
        playback.apply(listOf(current to 0.1))
        assertTrue(current.audible)
        assertEquals(0.1, current.gain)
    }
}
