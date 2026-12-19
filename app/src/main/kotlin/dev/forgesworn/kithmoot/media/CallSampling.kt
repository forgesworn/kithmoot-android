package dev.forgesworn.kithmoot.media

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A room's engine survives leaving and rejoining its call. Park each sampler
 * between calls without cancelling an in-flight native stats request. A delay
 * already armed on leave can finish once, then waits for the next join.
 */
internal suspend fun StateFlow<Boolean>.awaitCallSample(intervalMs: Long, onIdle: () -> Unit = {}) {
    while (true) {
        if (!value) {
            onIdle()
            first { it }
        }
        delay(intervalMs)
        if (value) return
    }
}

/** Keep the incoming audio quality window current off-screen without fetching
 * a full WebRTC report for every speaking indicator tick. Wake on return. */
internal suspend fun StateFlow<Boolean>.awaitSpeechSample(visible: StateFlow<Boolean>, onIdle: () -> Unit) {
    awaitCallSample(SPEAKING_SAMPLE_MS, onIdle)
    if (!visible.value) {
        onIdle()
        withTimeoutOrNull(HEALTH_SAMPLE_MS - SPEAKING_SAMPLE_MS) { visible.first { it } }
    }
}
