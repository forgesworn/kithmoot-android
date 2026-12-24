package dev.forgesworn.kithmoot.media

import org.webrtc.AudioTrack
import org.webrtc.AudioTrackSink
import java.util.IdentityHashMap

/** Live levels and bounded peak snapshots, replaced each poll; never saved or sent. */
data class CallAudioActivity(val microphone: Double? = null, val microphoneWaveform: List<Float> = emptyList(),
    /** Microphone-only readings, keyed by the device holding that person's mic. */
    val microphones: Map<String, AudioReading> = emptyMap(), val roomId: String? = null,
    /** Somebody else's sound is playing and this device is not speaking: its microphone is hearing them. */
    val microphoneHearsOthers: Boolean = false,
    /** Identifies fresh meter readings even when consecutive samples are identical. */
    val microphoneSample: Long = 0,
    /** Local setup only. A present sample with no peak means the call still owns the recorder. */
    val privateMicrophone: MicrophoneTestSample? = null)
data class MicrophoneTestSample(val sample: Long, val peak: Float?)
data class DeviceAudioActivity(val microphone: Double? = null, val incoming: Map<String, Double?> = emptyMap(), val sample: Long = 0,
    val microphoneWaveform: List<Float> = emptyList(), val incomingWaveforms: Map<String, List<Float>> = emptyMap(),
    val microphones: Map<String, AudioReading> = emptyMap(),
    /** Somebody else's sound is playing and this device is not speaking: its microphone is hearing them. */
    val microphoneHearsOthers: Boolean = false,
    val privateMicrophone: MicrophoneTestSample? = null)
data class AudioReading(val level: Double?, val waveform: List<Float> = emptyList())

internal data class PeerAudioActivity(val incoming: AudioReading?, val microphone: AudioReading?)

/** The latest PCM block reduced to 128 min/max pairs. No accumulating audio buffer. */
internal class WaveformMeter {
    private val level = LevelMeter()
    // Audio callbacks arrive every 10 ms. Only the most recent block's
    // trace survives until the UI reads it. Keep a primitive scratch buffer
    // and snapshot it once per drain so old readings never change.
    private val peaks = FloatArray(256)
    private val pcm = ByteArray(4096 * 2)
    private var peakCount = 0
    @Synchronized fun addPcm16(buffer: java.nio.ByteBuffer, bytes: Int) {
        // A per-sample direct ByteBuffer read on both passes is costly on
        // Android's audio threads. Copy the bounded trace once in bulk.
        val length = minOf(bytes, buffer.limit()).coerceAtLeast(0)
        val count = minOf(length, pcm.size) / 2
        val buckets = minOf(128, count)
        buffer.duplicate().apply { position(0) }.get(pcm, 0, count * 2)
        try {
            // Even an oversized callback contributes its entire RMS window.
            if (length > pcm.size) level.addPcm16(buffer, length)
            else level.addPcm16(pcm, count * 2)
            for (bucket in 0 until buckets) {
                var low = Short.MAX_VALUE.toInt()
                var high = Short.MIN_VALUE.toInt()
                for (i in bucket * count / buckets until (bucket + 1) * count / buckets) {
                    val value = (pcm[2 * i].toInt() and 0xff) or (pcm[2 * i + 1].toInt() shl 8)
                    if (value < low) low = value
                    if (value > high) high = value
                }
                peaks[2 * bucket] = low / 32768f
                peaks[2 * bucket + 1] = high / 32768f
            }
            peakCount = 2 * buckets
        } finally {
            pcm.fill(0, 0, count * 2)
        }
    }
    @Synchronized fun drain(): AudioReading {
        val rms = level.drain()
        val trace = if (peakCount == 0) emptyList() else peaks.copyOf(peakCount).asList()
        peakCount = 0
        return AudioReading(rms, trace)
    }
}

/** Some phones hand over sound in bursts longer than one look at the meter.
 * Keep the last reading through a short gap, so that a person who is being
 * heard does not blink to having no sound at all. */
internal class SteadyReading(private val gap: Int = 4) {
    private var last: AudioReading? = null
    private var empty = 0
    fun next(reading: AudioReading): AudioReading {
        if (reading.level != null) { empty = 0; last = reading; return reading }
        if (++empty > gap) last = null
        return last ?: reading
    }
    fun forget() { last = null }
}

/** Owned alongside a peer's receivers; detach before disposing that peer. */
internal class TrackAudioActivity(private val metering: () -> Boolean = { true }) {
    private class Input(metering: () -> Boolean) {
        val meter = WaveformMeter()
        val steady = SteadyReading()
        @Volatile var active = true
        val sink = AudioTrackSink { buffer, bits, _, channels, frames, _ ->
            if (active && metering() && bits == 16 && channels > 0 && frames > 0) meter.addPcm16(buffer, frames * channels * 2)
        }
    }
    private val inputs = IdentityHashMap<AudioTrack, Input>()
    private var closed = false

    // Owner-thread operations, as with the recording adapter. Native removal
    // can wait for a callback, so callbacks never acquire an owner lock.
    @Synchronized fun setTracks(tracks: List<AudioTrack>) {
        if (closed) return
        for (track in inputs.keys.toList()) if (tracks.none { it === track }) {
            val input = inputs.remove(track)!!
            input.active = false
            runCatching { track.removeSink(input.sink) }
        }
        for (track in tracks) if (!inputs.containsKey(track)) {
            val input = Input(metering)
            inputs[track] = input
            runCatching { track.addSink(input.sink) }.onFailure {
                input.active = false
                inputs.remove(track)
            }
        }
    }

    fun drain(allowed: List<AudioTrack>): AudioReading? = drain(allowed, emptyList()).incoming

    @Synchronized fun drain(allowed: List<AudioTrack>, microphones: List<AudioTrack>): PeerAudioActivity {
        // Drain once: a second read would consume the waveform intended for
        // the person's tile. Shared playback must never become their mic cue.
        val readings = inputs.mapNotNull { (track, input) ->
            val value = input.steady.next(input.meter.drain())
            if (allowed.none { it === track }) { input.steady.forget(); null } else (track to value).takeIf { value.level != null }
        }
        return PeerAudioActivity(readings.maxByOrNull { it.second.level ?: 0.0 }?.second,
            readings.filter { (track, _) -> microphones.any { it === track } }.maxByOrNull { it.second.level ?: 0.0 }?.second)
    }

    @Synchronized fun close() { setTracks(emptyList()); closed = true }
}
