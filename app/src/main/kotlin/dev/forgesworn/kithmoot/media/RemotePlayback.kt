package dev.forgesworn.kithmoot.media

import org.webrtc.AudioTrack
import java.util.IdentityHashMap

/** One owner per room playback collector. Even the sender and track ID
 * can be identical on the two live connections during a TURN renewal. */
internal class RemotePlayback<T : Any>(
    private val enable: (T, Boolean) -> Unit,
    private val volume: (T, Double) -> Unit,
) {
    private var playing = IdentityHashMap<T, Double>()

    /** Null gain means the room has explicitly withheld playback. */
    fun apply(inputs: List<Pair<T, Double?>>) {
        val next = IdentityHashMap<T, Double>()
        for ((track, gain) in inputs) {
            if (gain != null) next[track] = gain
            else if (!playing.containsKey(track)) runCatching { enable(track, false) }
        }
        // A retired receiver may still be playing but no longer appear in
        // the stream of remote tracks. Silence it before enabling its successor.
        for (old in playing.keys) {
            if (!next.containsKey(old)) runCatching { enable(old, false) }
        }
        playing = next
        for ((track, gain) in next) {
            // Disposal may have overtaken the collector for one participant.
            runCatching {
                volume(track, gain)
                enable(track, true)
            }
        }
    }
}

internal fun remoteAudioPlayback() = RemotePlayback<AudioTrack>(
    enable = { track, play -> track.setEnabled(play) },
    volume = { track, gain -> track.setVolume(gain) },
)
