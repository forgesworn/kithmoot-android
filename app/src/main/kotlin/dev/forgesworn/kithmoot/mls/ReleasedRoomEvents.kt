package dev.forgesworn.kithmoot.mls

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** One SessionDriver serves several rooms on the same box. Its callbacks are
 * synchronous inside round(), under the caller's round lock. Reject events
 * outside that window rather than handing them to another room. */
internal class ReleasedRoomEvents {
    private var current: MutableList<Any>? = null

    @Synchronized fun add(events: List<Any>) {
        checkNotNull(current) { "No active room round" }.addAll(events)
    }

    @Synchronized private fun begin() {
        check(current == null) { "Room round already in progress" }
        current = mutableListOf()
    }

    @Synchronized private fun finish(): List<Any> = checkNotNull(current).also { current = null }

    /** Persist released events even if cancellation coincides with the last
     * callback. Only local work belongs in persist. Signing and other steps
     * run in the caller's cancellable context after a successful return. */
    suspend fun <T> collectRound(run: suspend () -> T, persist: suspend (List<Any>) -> Unit): T {
        begin()
        val result = try {
            run()
        } catch (fault: Throwable) {
            try { save(finish(), persist) }
            catch (error: Exception) { fault.addSuppressed(error) }
            throw fault
        }
        save(finish(), persist)
        currentCoroutineContext().ensureActive()
        return result
    }

    private suspend fun save(ready: List<Any>, persist: suspend (List<Any>) -> Unit) {
        if (ready.isNotEmpty()) withContext(NonCancellable) { persist(ready) }
    }
}
