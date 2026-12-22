package dev.forgesworn.kithmoot.session

import java.util.concurrent.ConcurrentHashMap

/**
 * Local 4-stage chat send latency trace (`enqueue -> publish -> ack -> display`).
 *
 * Records only timestamps, attempt counts and coarse outcomes. Never stores
 * message bodies, attachment names, room secrets or signing keys.
 */
enum class SendTraceOutcome {
    PENDING,
    CONFIRMED,
    REFUSED,
    UNCONFIRMED,
    TIMEOUT,
    EXPIRED,
}

data class SendTraceRecord(
    val id: String,
    val enqueuedAtMs: Long,
    val publishedAtMs: Long? = null,
    val ackedAtMs: Long? = null,
    val displayedAtMs: Long? = null,
    val attempts: Int = 0,
    val outcome: SendTraceOutcome = SendTraceOutcome.PENDING,
) {
    val enqueueToPublishMs: Long? get() = publishedAtMs?.let { (it - enqueuedAtMs).coerceAtLeast(0L) }
    val publishToAckMs: Long? get() = if (publishedAtMs != null && ackedAtMs != null) (ackedAtMs - publishedAtMs).coerceAtLeast(0L) else null
    val ackToDisplayMs: Long? get() = if (ackedAtMs != null && displayedAtMs != null) (displayedAtMs - ackedAtMs).coerceAtLeast(0L) else null
    val totalMs: Long? get() = (displayedAtMs ?: ackedAtMs)?.let { (it - enqueuedAtMs).coerceAtLeast(0L) }
}

class SendTracer(
    private val maxEntries: Int = 128,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = Any()
    private val entries = LinkedHashMap<String, SendTraceRecord>(maxEntries, 0.75f, false)

    fun enqueue(id: String, atMs: Long = clockMs()): SendTraceRecord = synchronized(lock) {
        val existing = entries[id]
        if (existing != null) return existing
        val record = SendTraceRecord(id = id, enqueuedAtMs = atMs)
        entries[id] = record
        trimLocked()
        record
    }

    fun publish(id: String, atMs: Long = clockMs()): SendTraceRecord = synchronized(lock) {
        val current = entries[id] ?: SendTraceRecord(id = id, enqueuedAtMs = atMs)
        val updated = current.copy(
            publishedAtMs = current.publishedAtMs ?: atMs,
            attempts = current.attempts + 1,
        )
        entries[id] = updated
        trimLocked()
        updated
    }

    fun ack(id: String, outcome: SendTraceOutcome = SendTraceOutcome.CONFIRMED, atMs: Long = clockMs()): SendTraceRecord =
        synchronized(lock) {
            val current = entries[id] ?: SendTraceRecord(id = id, enqueuedAtMs = atMs)
            val updated = current.copy(
                ackedAtMs = if (outcome == SendTraceOutcome.CONFIRMED) current.ackedAtMs ?: atMs else current.ackedAtMs,
                outcome = outcome,
            )
            entries[id] = updated
            trimLocked()
            updated
        }

    fun display(id: String, atMs: Long = clockMs()): SendTraceRecord? = synchronized(lock) {
        val current = entries[id] ?: return null
        val updated = current.copy(displayedAtMs = current.displayedAtMs ?: atMs)
        entries[id] = updated
        updated
    }

    fun get(id: String): SendTraceRecord? = synchronized(lock) { entries[id] }

    fun snapshot(): List<SendTraceRecord> = synchronized(lock) { entries.values.toList() }

    fun recentSlowSends(thresholdMs: Long = 5_000L): List<SendTraceRecord> =
        snapshot().filter { (it.totalMs ?: 0L) >= thresholdMs }

    /** Privacy-safe summary lines for SupportReport (counts and p95/max timings only). */
    fun redactedSummary(slowThresholdMs: Long = 5_000L): String? {
        val all = snapshot()
        if (all.isEmpty()) return null
        val confirmed = all.filter { it.outcome == SendTraceOutcome.CONFIRMED }
        val totals = confirmed.mapNotNull { it.totalMs }.sorted()
        val maxTotal = totals.lastOrNull() ?: 0L
        val medianTotal = if (totals.isEmpty()) 0L else totals[totals.size / 2]
        val slow = all.count { (it.totalMs ?: 0L) >= slowThresholdMs }
        val failed = all.count { it.outcome in setOf(SendTraceOutcome.REFUSED, SendTraceOutcome.TIMEOUT, SendTraceOutcome.EXPIRED) }
        return "sends=${all.size} ok=${confirmed.size} fail=$failed slow=$slow medianMs=$medianTotal maxMs=$maxTotal"
    }

    fun clear() = synchronized(lock) { entries.clear() }

    private fun trimLocked() {
        while (entries.size > maxEntries) {
            val oldest = entries.keys.firstOrNull() ?: break
            entries.remove(oldest)
        }
    }
}
