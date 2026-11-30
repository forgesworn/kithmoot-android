package dev.forgesworn.kithmoot

import android.os.Trace

/** Perfetto intervals only while a local system trace is running. The marker
 * carries no room, account or message information. */
object StartupTiming {
    private var waiting = false

    fun activityCreated() {
        if (waiting) Trace.endAsyncSection("KithMoot first readable message", 0)
        waiting = Trace.isEnabled()
        if (waiting) Trace.beginAsyncSection("KithMoot first readable message", 0)
    }

    fun readable() {
        if (!waiting) return
        waiting = false
        Trace.endAsyncSection("KithMoot first readable message", 0)
    }
}
