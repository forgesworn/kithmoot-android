package dev.forgesworn.kithmoot.relay

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class RelayCatchUpPhase {
    CHECKING,
    COMPLETE,
    CAPPED,
    TIMEOUT,
    REFUSED,
    DISCONNECTED,
    LOST_EVENTS,
}

data class RelayCatchUpUpdate(
    val url: String,
    val phase: RelayCatchUpPhase,
    val eventsSeen: Int = 0,
    val reason: String? = null,
    val permanent: Boolean = false,
)

enum class HistoryCatchUpStatus(val label: String) {
    OFFLINE("Offline"),
    CATCHING_UP("Catching up"),
    PARTIALLY_SYNCHRONISED("Partially synchronised"),
    UP_TO_DATE("Up to date"),
}

data class RelayCheckState(
    val url: String,
    val phase: RelayCatchUpPhase = RelayCatchUpPhase.CHECKING,
    val reason: String? = null,
    val permanent: Boolean = false,
    val autoRetries: Int = 0,
    val eventsSeen: Int = 0,
    val checkedAt: Long? = null,
)

data class HistoryCatchUpView(
    val status: HistoryCatchUpStatus,
    val label: String = status.label,
    val detail: String = "",
    /** True only when all required read relays confirmed a loss-free uncapped window (or non-relay room). */
    val canShowEmptyChat: Boolean = status == HistoryCatchUpStatus.UP_TO_DATE,
    /** True when the user can retry unfinished relays without disturbing working ones. */
    val canRetry: Boolean = false,
    val unfinishedRelays: List<String> = emptyList(),
    val lastConfirmedAt: Long? = null,
    val relays: List<RelayCheckState> = emptyList(),
    val relayDetail: String = "",
)

interface CatchUpSubscriptionControl {
    /** Re-request history from ONLY the named unfinished read relays without disturbing healthy relays. */
    fun retryRelays(urls: Set<String>, force: Boolean = false)
}

/**
 * Implemented by relay-backed transports that expose independent per-relay
 * catch-up status and targeted unfinished-relay retry control. Kept separate
 * from [RoomTransport] so plain `RoomTransport by inner` delegates continue to
 * intercept [RoomTransport.subscribeCatchingUp].
 */
interface MonitoredCatchUpTransport : RoomTransport {
    fun subscribeCatchingUpMonitored(
        filters: () -> List<Filter>,
        skewSeconds: Long,
        onRelay: (RelayCatchUpUpdate) -> Unit = {},
        onControl: (CatchUpSubscriptionControl) -> Unit = {},
        onComplete: () -> Unit = {},
    ): kotlinx.coroutines.flow.Flow<dev.forgesworn.kithmoot.protocol.NostrEvent>
}

val AUTO_RETRY_DELAYS_MS: List<Long> = listOf(3_000L, 8_000L, 20_000L)

fun relayHostLabel(url: String): String =
    runCatching { URI(url).host?.takeIf { it.isNotBlank() } }.getOrNull() ?: "Unknown relay"

private fun formatCheckedTime(unixSeconds: Long): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(unixSeconds * 1_000L))

fun computeHistoryCatchUpView(
    relays: List<RelayCheckState>,
    online: Boolean = true,
    lastConfirmedAt: Long? = null,
    relayBacked: Boolean = relays.isNotEmpty(),
    nodeBacked: Boolean = false,
): HistoryCatchUpView {
    if (!relayBacked || relays.isEmpty()) {
        return HistoryCatchUpView(
            status = HistoryCatchUpStatus.UP_TO_DATE,
            detail = "",
            canShowEmptyChat = true,
            canRetry = false,
            unfinishedRelays = emptyList(),
            lastConfirmedAt = lastConfirmedAt,
            relays = emptyList(),
        )
    }

    val complete = relays.filter { it.phase == RelayCatchUpPhase.COMPLETE }
    val unfinished = relays.filter { it.phase != RelayCatchUpPhase.COMPLETE }
    val unfinishedUrls = unfinished.map { it.url }
    val failedNonChecking = unfinished.filter { it.phase != RelayCatchUpPhase.CHECKING }
    val relayDetail = if (nodeBacked || !online || failedNonChecking.isEmpty()) "" else unfinished.joinToString("\n") { entry ->
        val reason = when (entry.phase) {
            RelayCatchUpPhase.CHECKING -> "retrying"
            RelayCatchUpPhase.CAPPED -> "reached page limit"
            RelayCatchUpPhase.TIMEOUT -> "timed out"
            RelayCatchUpPhase.DISCONNECTED -> "connection failed"
            RelayCatchUpPhase.LOST_EVENTS -> "events dropped"
            RelayCatchUpPhase.REFUSED -> when (entry.reason) {
                "authentication required", "rate limited", "closed by relay" -> entry.reason
                else -> "refused"
            }
            RelayCatchUpPhase.COMPLETE -> "checked"
        }
        "${relayHostLabel(entry.url)} ($reason)"
    }

    if (!online || relays.all { it.phase == RelayCatchUpPhase.DISCONNECTED }) {
        val last = lastConfirmedAt?.let { " Last confirmed check at ${formatCheckedTime(it)}." }.orEmpty()
        return HistoryCatchUpView(
            status = HistoryCatchUpStatus.OFFLINE,
            detail = when {
                !online -> "Waiting for a network connection."
                nodeBacked -> "Lost contact with this room’s node."
                else -> "No relay is connected."
            } + " Showing saved messages.$last",
            relayDetail = relayDetail,
            canShowEmptyChat = false,
            canRetry = online,
            unfinishedRelays = unfinishedUrls,
            lastConfirmedAt = lastConfirmedAt,
            relays = relays,
        )
    }

    if (complete.size == relays.size) {
        return HistoryCatchUpView(
            status = HistoryCatchUpStatus.UP_TO_DATE,
            detail = if (nodeBacked) "Checked this room’s node for recent messages."
                else "All configured relays checked for this window. Older history can still have gaps.",
            canShowEmptyChat = true,
            canRetry = false,
            unfinishedRelays = emptyList(),
            lastConfirmedAt = lastConfirmedAt,
            relays = relays,
        )
    }

    if (failedNonChecking.isEmpty()) {
        val detail = if (nodeBacked) {
            "Checking this room’s node for missed messages."
        } else if (complete.isNotEmpty()) {
            "Checked ${complete.size} of ${relays.size} relays. Checking remaining relays for missed messages."
        } else {
            "Checking relays for missed messages."
        }
        return HistoryCatchUpView(
            status = HistoryCatchUpStatus.CATCHING_UP,
            detail = detail,
            canShowEmptyChat = false,
            canRetry = false,
            unfinishedRelays = unfinishedUrls,
            lastConfirmedAt = lastConfirmedAt,
            relays = relays,
        )
    }

    val prefix = when {
        nodeBacked -> "The check on this room’s node is incomplete."
        complete.isNotEmpty() -> "${complete.size} of ${relays.size} relays checked."
        else -> "No relay finished checking."
    }
    return HistoryCatchUpView(
        status = HistoryCatchUpStatus.PARTIALLY_SYNCHRONISED,
        detail = "$prefix Some messages may be missing.",
        relayDetail = relayDetail,
        canShowEmptyChat = false,
        canRetry = unfinishedUrls.isNotEmpty(),
        unfinishedRelays = unfinishedUrls,
        lastConfirmedAt = lastConfirmedAt,
        relays = relays,
    )
}

/**
 * Owns per-relay catch-up state and bounded automatic retries for one room
 * epoch/route. Calling [reset] or [close] cancels every scheduled retry so
 * account, route, epoch or room changes never trigger stale retries.
 */
class HistoryCatchUpController(
    relays: List<String>,
    private val scope: CoroutineScope,
    private val onRetry: (urls: Set<String>, force: Boolean) -> Unit,
    relayBacked: Boolean = relays.isNotEmpty(),
    online: Boolean = true,
    initialLastConfirmedAt: Long? = null,
    private val retryDelaysMs: List<Long> = AUTO_RETRY_DELAYS_MS,
    private val now: () -> Long = { System.currentTimeMillis() / 1_000L },
    private val onConfirmed: (Long) -> Unit = {},
    private val nodeBacked: Boolean = false,
) {
    private val lock = Any()
    private val entries = LinkedHashMap<String, RelayCheckState>()
    private val retryJobs = LinkedHashMap<String, Job>()
    private var isRelayBacked = relayBacked
    private var isOnline = online
    private var lastConfirmedAt = initialLastConfirmedAt
    private var generation = 0L
    private var closed = false

    private val _view: MutableStateFlow<HistoryCatchUpView>
    val view: StateFlow<HistoryCatchUpView>

    init {
        for (url in relays) entries[url] = RelayCheckState(url = url)
        _view = MutableStateFlow(computeLocked())
        view = _view.asStateFlow()
    }

    fun reset(relays: List<String>, relayBacked: Boolean = relays.isNotEmpty(), lastConfirmedAt: Long? = this.lastConfirmedAt) {
        val next = synchronized(lock) {
            if (closed) return
            generation++
            cancelTimersLocked()
            entries.clear()
            isRelayBacked = relayBacked
            this.lastConfirmedAt = lastConfirmedAt
            for (url in relays) entries[url] = RelayCheckState(url = url)
            computeLocked()
        }
        _view.value = next
    }

    fun setOnline(online: Boolean) {
        var retryTargets: Set<String> = emptySet()
        val next = synchronized(lock) {
            if (closed || isOnline == online) return
            isOnline = online
            if (!online) {
                cancelTimersLocked()
                for ((url, entry) in entries) {
                    if (entry.phase == RelayCatchUpPhase.COMPLETE)
                        entries[url] = entry.copy(phase = RelayCatchUpPhase.DISCONNECTED)
                }
            } else {
                val unfinished = entries.values.filter {
                    it.phase != RelayCatchUpPhase.COMPLETE && !it.permanent && it.phase != RelayCatchUpPhase.CAPPED
                }
                if (unfinished.isNotEmpty()) {
                    retryTargets = unfinished.mapTo(LinkedHashSet()) { it.url }
                    for (entry in unfinished) {
                        entries[entry.url] = entry.copy(phase = RelayCatchUpPhase.CHECKING, reason = null, autoRetries = 0)
                    }
                }
            }
            computeLocked()
        }
        _view.value = next
        if (retryTargets.isNotEmpty()) onRetry(retryTargets, false)
    }

    fun onRelayUpdate(update: RelayCatchUpUpdate) {
        var confirmed: Long? = null
        val next = synchronized(lock) {
            if (closed || !isOnline) return
            val existing = entries[update.url] ?: RelayCheckState(url = update.url).also {
                isRelayBacked = true
            }
            when (update.phase) {
                RelayCatchUpPhase.COMPLETE -> {
                    cancelTimerLocked(update.url)
                    entries[update.url] = existing.copy(
                        phase = RelayCatchUpPhase.COMPLETE,
                        reason = null,
                        permanent = false,
                        eventsSeen = update.eventsSeen,
                        checkedAt = now(),
                        autoRetries = 0,
                    )
                    if (isRelayBacked && entries.isNotEmpty() && entries.values.all { it.phase == RelayCatchUpPhase.COMPLETE }) {
                        val at = now()
                        lastConfirmedAt = at
                        confirmed = at
                    }
                }
                RelayCatchUpPhase.CHECKING -> {
                    cancelTimerLocked(update.url)
                    entries[update.url] = existing.copy(
                        phase = RelayCatchUpPhase.CHECKING,
                        permanent = false,
                        reason = null,
                    )
                }
                else -> {
                    val updated = existing.copy(
                        phase = update.phase,
                        reason = update.reason,
                        permanent = update.permanent,
                        eventsSeen = update.eventsSeen,
                    )
                    entries[update.url] = updated
                    if (update.phase == RelayCatchUpPhase.CAPPED || update.permanent) {
                        cancelTimerLocked(update.url)
                    } else {
                        scheduleAutoRetryLocked(update.url, updated)
                    }
                }
            }
            computeLocked()
        }
        _view.value = next
        confirmed?.let(onConfirmed)
    }

    /** Explicit manual retry for unfinished relays only; leaves complete relays untouched. */
    fun retryUnfinished(): Set<String> {
        val unfinished: Set<String>
        val next = synchronized(lock) {
            if (closed || !isOnline) return emptySet()
            unfinished = entries.values.filter { it.phase != RelayCatchUpPhase.COMPLETE }.mapTo(LinkedHashSet()) { it.url }
            if (unfinished.isEmpty()) return emptySet()
            for (url in unfinished) {
                cancelTimerLocked(url)
                val existing = entries[url] ?: continue
                entries[url] = existing.copy(
                    phase = RelayCatchUpPhase.CHECKING,
                    reason = null,
                    permanent = false,
                    autoRetries = 0,
                )
            }
            computeLocked()
        }
        _view.value = next
        onRetry(unfinished, true)
        return unfinished
    }

    fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            generation++
            cancelTimersLocked()
        }
    }

    private fun scheduleAutoRetryLocked(url: String, entry: RelayCheckState) {
        if (!isOnline || closed || retryJobs[url]?.isActive == true) return
        if (entry.autoRetries >= retryDelaysMs.size) return
        val delayMs = retryDelaysMs[entry.autoRetries]
        val expectedGen = generation
        retryJobs[url] = scope.launch {
            delay(delayMs)
            val shouldRetry = synchronized(lock) {
                retryJobs.remove(url)
                if (closed || generation != expectedGen || !isOnline) return@synchronized false
                val current = entries[url] ?: return@synchronized false
                if (current.phase == RelayCatchUpPhase.COMPLETE || current.phase == RelayCatchUpPhase.CAPPED || current.permanent) {
                    return@synchronized false
                }
                entries[url] = current.copy(
                    autoRetries = current.autoRetries + 1,
                    phase = RelayCatchUpPhase.CHECKING,
                    reason = null,
                )
                _view.value = computeLocked()
                true
            }
            if (shouldRetry) onRetry(setOf(url), false)
        }
    }

    private fun cancelTimerLocked(url: String) {
        retryJobs.remove(url)?.cancel()
    }

    private fun cancelTimersLocked() {
        retryJobs.values.forEach { it.cancel() }
        retryJobs.clear()
    }

    private fun computeLocked(): HistoryCatchUpView =
        computeHistoryCatchUpView(entries.values.toList(), isOnline, lastConfirmedAt, isRelayBacked, nodeBacked)
}
