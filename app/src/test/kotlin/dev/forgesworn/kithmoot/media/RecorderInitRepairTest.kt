package dev.forgesworn.kithmoot.media

import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.*

class RecorderInitRepairTest {
    /** The four fields of the bundled recorder that the repair reads, by the same names. */
    @Suppress("unused")
    private class Recorder(private var audioRecord: Any?, init: Boolean, start: Boolean = false) {
        private val audioRecordStateLock = Any()
        private val nativeCalledInitRecording = AtomicBoolean(init)
        private val nativeCalledStartRecording = AtomicBoolean(start)
        val marks get() = nativeCalledInitRecording.get() to nativeCalledStartRecording.get()
    }

    @Test fun `a failed open leaves no mark behind, so the next attempt may open the microphone`() {
        val recorder = Recorder(null, init = true)
        assertTrue(repairRecorderInit(recorder)); assertEquals(false to false, recorder.marks)
        assertFalse(repairRecorderInit(recorder))
        val both = Recorder(null, init = true, start = true)
        assertTrue(repairRecorderInit(both)); assertEquals(false to false, both.marks)
    }
    @Test fun `an open recorder is never touched`() {
        val recorder = Recorder(Any(), init = true, start = true)
        assertFalse(repairRecorderInit(recorder)); assertEquals(true to true, recorder.marks)
    }
    @Test fun `an unfamiliar recorder is left alone without an error`() { assertFalse(repairRecorderInit(Any())) }
}
