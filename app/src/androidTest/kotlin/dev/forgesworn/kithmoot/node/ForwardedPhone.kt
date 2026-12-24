package dev.forgesworn.kithmoot.node

import android.os.SystemClock
import dev.forgesworn.kithmoot.media.WebRtcEngine
import dev.forgesworn.kithmoot.session.Roles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.webrtc.AudioTrack
import org.webrtc.AudioTrackSink
import org.webrtc.VideoSink
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.sin

/** Sound that could be heard and pictures that came from one device. */
internal class Received { val loudMs = AtomicLong(); val frames = AtomicLong() }

/** What the phone tells the computer twice a second. A device's name here is
 * a few letters of a throwaway key. */
internal suspend fun phoneRow(engine: WebRtcEngine, out: Boolean, received: Map<String, Received>): JsonObject {
    val routes = engine.callConnections().values.map { it.route }.distinct()
    return buildJsonObject {
        val connections = engine.connections.value
        put("at", SystemClock.elapsedRealtime()); put("out", out)
        put("notice", engine.fleetwingNotice.value ?: "")
        put("connected", connections.values.count { it == "connected" }); put("others", connections.size)
        engine.forwardedKeeper?.let { kept -> putJsonObject("keeper") {
            put("phase", kept.phase.name); put("people", kept.members.size); put("trouble", kept.trouble ?: "")
            putJsonArray("outside") { kept.outside.values.forEach { add(JsonPrimitive(it.name)) } }
        } }
        putJsonArray("routes") { routes.forEach { add(JsonPrimitive(it)) } }
        // What each person's sound meter reads, or null while it has nothing to go by.
        putJsonObject("meters") {
            val levels = engine.audioActivity.value
            put("sample", levels.sample)
            engine.remoteTracks.value.filter { it.role == Roles.MIC }.forEach { put(it.device.take(6), levels.microphones[it.device]?.level) }
        }
        put("why", runCatching {
            val meters = WebRtcEngine::class.java.getDeclaredField("forwardedMeters").apply { isAccessible = true }.get(engine) as Map<*, *>
            meters.entries.joinToString { (device, meter) ->
                val inputs = meter!!.javaClass.getDeclaredField("inputs").apply { isAccessible = true }.get(meter) as Map<*, *>
                val now = engine.remoteTracks.value.filter { it.device == device }.map { it.track }
                "${(device as String).take(6)} listens to ${inputs.keys.map { track -> now.indexOfFirst { it === track } }} of ${now.size}"
            }
        }.getOrElse { it.toString() })
        putJsonObject("received") {
            // Only those whose tracks the call offers now.
            engine.remoteTracks.value.map { it.device to it.role }.distinct().forEach { (device, role) ->
                val row = received["$device $role"] ?: return@forEach
                put("${device.take(6)} $role", if (role == Roles.MIC || role == Roles.SCREEN_AUDIO) row.loudMs.get() else row.frames.get())
            }
        }
    }
}

/** Count what arrives, beside whoever plays and draws it. */
internal fun countArriving(engine: WebRtcEngine, scope: CoroutineScope, received: ConcurrentHashMap<String, Received>): Job {
    val attached = mutableMapOf<Any, () -> Unit>()
    return scope.launch(Dispatchers.Default.limitedParallelism(1)) {
        engine.remoteTracks.collect { tracks ->
            val current = tracks.associateBy { it.track as Any }
            (attached.keys - current.keys).forEach { gone -> attached.remove(gone)?.let { runCatching(it) } }
            for ((track, row) in current) if (track !in attached) {
                val count = received.getOrPut("${row.device} ${row.role}", ::Received)
                when (track) {
                    is AudioTrack -> {
                        val sink = AudioTrackSink { data, bits, rate, channels, frames, _ ->
                            if (bits != 16 || rate <= 0) return@AudioTrackSink
                            val samples = data.duplicate().order(ByteOrder.nativeOrder()).asShortBuffer()
                            var square = 0.0
                            val total = minOf(samples.remaining(), frames * channels)
                            for (i in 0 until total) { val value = samples.get(i) / 32768.0; square += value * value }
                            if (total > 0 && square / total > 0.0001) count.loudMs.addAndGet(1000L * frames / rate)
                        }
                        track.addSink(sink); attached[track] = { track.removeSink(sink) }
                    }
                    is VideoTrack -> {
                        val sink = VideoSink { count.frames.incrementAndGet() }
                        track.addSink(sink); attached[track] = { track.removeSink(sink) }
                    }
                }
            }
        }
    }
}

/** The emulator has no microphone. Give the recorder short notes of changing
 * pitch where its samples arrive, before anything the app does to them:
 * a steady tone would be taken for noise, or for the others' echo. */
internal fun speak(engine: WebRtcEngine) {
    val input = WebRtcEngine::class.java.getDeclaredField("audioDevice").run { isAccessible = true; get(engine) as JavaAudioDeviceModule }.audioInput
    val field = input.javaClass.getDeclaredField("audioBufferCallback").apply { isAccessible = true }
    val app = field.get(input) as JavaAudioDeviceModule.AudioBufferCallback
    var at = 0L
    field.set(input, JavaAudioDeviceModule.AudioBufferCallback { buffer, format, channels, rate, bytes, time ->
        val samples = buffer.duplicate().order(ByteOrder.nativeOrder()).apply { position(0) }.asShortBuffer()
        for (frame in 0 until bytes / (2 * channels)) {
            val note = at / (rate / 4); val within = at % (rate / 4)
            val value = if (within < rate / 5) (9000 * sin(2 * PI * (550 + 90 * (note % 7)) * within / rate)).toInt().toShort() else 0
            for (channel in 0 until channels) samples.put(frame * channels + channel, value)
            at++
        }
        app.onBuffer(buffer, format, channels, rate, bytes, time)
    })
}
