package dev.forgesworn.kithmoot.media

import android.media.AudioRecord
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The bundled recorder marks "the native side has initialised recording" before
 * it tries to open the microphone, and clears the mark only when the native
 * side later stops recording. When opening fails (most often because the
 * microphone permission has not been given yet), the native side never
 * started, so it never stops: the mark stays, and every later attempt in this
 * process is refused as "InitRecording called twice without StopRecording".
 * The microphone then shows as on and sends nothing until the app restarts.
 *
 * After a failed initialisation, with no recorder open, the mark is false by
 * definition. This puts it back, so the next attempt can open the microphone.
 * Returns whether anything was cleared.
 */
internal fun repairRecorderInit(recorder: Any): Boolean = runCatching {
    val type = recorder.javaClass
    fun field(name: String) = type.getDeclaredField(name).apply { isAccessible = true }
    synchronized(field("audioRecordStateLock").get(recorder)) {
        // The SDK can report an unusable AudioRecord before releasing it.
        // Leave every live or unrecognised handle untouched.
        val handle = field("audioRecord").get(recorder)
        if (handle != null && (handle !is AudioRecord || handle.state != AudioRecord.STATE_UNINITIALIZED)) {
            return@runCatching false
        }
        val initialised = field("nativeCalledInitRecording").get(recorder) as AtomicBoolean
        val started = field("nativeCalledStartRecording").get(recorder) as AtomicBoolean
        val cleared = initialised.getAndSet(false)
        started.getAndSet(false) || cleared
    }
}.getOrDefault(false)
