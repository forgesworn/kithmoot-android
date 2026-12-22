package dev.forgesworn.kithmoot.session

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.ConcurrentHashMap

enum class TransferKind { UPLOAD, DOWNLOAD }

/**
 * Bounded concurrent transfer scheduler for uploads and downloads.
 *
 * Caps active transfers (default 2) so stalled transfers cannot starve chat
 * sends, edits or calls; deduplicates identical transfer ids; and supports
 * targeted, room-scoped and account-wide cancellation.
 */
class TransferScheduler(
    val maxConcurrent: Int = 2,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    init {
        require(maxConcurrent >= 1) { "maxConcurrent must be at least 1" }
    }

    private data class Entry(
        val id: String,
        val roomId: String?,
        val kind: TransferKind,
        val job: Job,
        val deferred: CompletableDeferred<Any?>,
    )

    private val semaphore = Semaphore(maxConcurrent)
    private val active = ConcurrentHashMap<String, Entry>()

    @Suppress("UNCHECKED_CAST")
    suspend fun <T> schedule(
        id: String,
        roomId: String?,
        kind: TransferKind,
        block: suspend () -> T,
    ): T {
        active[id]?.let { existing ->
            return existing.deferred.await() as T
        }
        val deferred = CompletableDeferred<Any?>()
        val job = scope.launch {
            try {
                val result = semaphore.withPermit { block() }
                deferred.complete(result)
            } catch (cancelled: CancellationException) {
                deferred.cancel(cancelled)
                throw cancelled
            } catch (t: Throwable) {
                deferred.completeExceptionally(t)
            } finally {
                active.remove(id)
            }
        }
        val entry = Entry(id, roomId, kind, job, deferred)
        val raced = active.putIfAbsent(id, entry)
        if (raced != null) {
            job.cancel()
            return raced.deferred.await() as T
        }
        return try {
            deferred.await() as T
        } catch (cancelled: CancellationException) {
            cancel(id)
            throw cancelled
        }
    }

    fun cancel(id: String): Boolean {
        val removed = active.remove(id) ?: return false
        removed.job.cancel(CancellationException("Transfer cancelled"))
        removed.deferred.cancel(CancellationException("Transfer cancelled"))
        return true
    }

    fun cancelRoom(roomId: String, kind: TransferKind? = null): Int {
        var count = 0
        for ((id, entry) in active.entries.toList()) {
            if (entry.roomId == roomId && (kind == null || entry.kind == kind)) {
                if (cancel(id)) count++
            }
        }
        return count
    }

    fun cancelAll(kind: TransferKind? = null): Int {
        var count = 0
        for ((id, entry) in active.entries.toList()) {
            if (kind == null || entry.kind == kind) {
                if (cancel(id)) count++
            }
        }
        return count
    }

    fun activeCount(kind: TransferKind? = null): Int =
        active.values.count { kind == null || it.kind == kind }
}
