package dev.forgesworn.kithmoot.ui

internal const val VOICE_NOTE_MAX_BYTES = 10 * 1024 * 1024
internal const val VOICE_NOTE_MAX_MS = 120_000

internal interface VoiceNoteCapture : AutoCloseable {
    fun start(onLimit: () -> Unit, onError: () -> Unit)
    fun stop(): Long
    fun listen(onError: () -> Unit)
    fun read(): ByteArray
}

/** A native callback can finish a recording, but only an explicit press can release its bytes. */
internal class VoiceNoteDraft(
    private val capture: VoiceNoteCapture,
    private val allowed: () -> Boolean,
    private val changed: (Phase) -> Unit,
) : AutoCloseable {
    enum class Phase { IDLE, RECORDING, READY, FAILED, CLOSED }
    private var phase = Phase.IDLE

    private fun move(next: Phase) {
        phase = next
        changed(next)
    }

    fun record() {
        if (phase != Phase.IDLE) return
        if (!allowed()) return close()
        try {
            move(Phase.RECORDING)
            capture.start(::stop, ::fail)
        } catch (_: Exception) { fail() }
    }

    fun stop() {
        if (phase != Phase.RECORDING) return
        if (!allowed()) return close()
        try {
            check(capture.stop() in 1L..VOICE_NOTE_MAX_BYTES.toLong())
            move(Phase.READY)
        } catch (_: Exception) { fail() }
    }

    fun listen() {
        if (phase != Phase.READY) return
        if (!allowed()) return close()
        try { capture.listen(::fail) } catch (_: Exception) { fail() }
    }

    fun take(): ByteArray? {
        if (phase != Phase.READY) return null
        if (!allowed()) { close(); return null }
        return try {
            val bytes = capture.read()
            check(bytes.size in 1..VOICE_NOTE_MAX_BYTES)
            close()
            bytes
        } catch (_: Exception) { fail(); null }
    }

    private fun fail() {
        if (phase == Phase.CLOSED || phase == Phase.FAILED) return
        move(Phase.FAILED)
        capture.close()
    }

    override fun close() {
        if (phase == Phase.CLOSED) return
        val released = phase == Phase.FAILED
        move(Phase.CLOSED)
        if (!released) capture.close()
    }
}
