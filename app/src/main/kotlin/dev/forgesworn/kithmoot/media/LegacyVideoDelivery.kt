package dev.forgesworn.kithmoot.media

import dev.forgesworn.kithmoot.session.ParticipantTrack
import dev.forgesworn.kithmoot.session.Roles
import java.math.BigInteger
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

internal data class VideoDeliveryTrack<T : Any>(val mid: String, val trackId: String, val track: T, val deliveredFrames: Long = 0L)
internal data class SampledVideoTrack(val mid: String, val role: String, val trackToken: Any, val deliveredFrames: Long)
internal data class LegacyVideoDeliveryFault(val mid: String, val role: String, val decodedDelta: Long, val deliveredFrames: Long, val stalledMs: Long)
internal enum class LegacyVideoRepairAction { NONE, LEGACY_REBUILD, NODE_RECOVERY }

internal data class LegacyVideoDeliveryTiming(
    val graceMs: Long = 4_000L,
    val stallDurationMs: Long = 4_000L,
    val minDecodedFrames: Long = 6L,
    val minAdvanceSamples: Int = 2,
    val maxDecodeGapMs: Long = 6_000L,
    val cooldownMs: Long = 20_000L,
    val windowMs: Long = 300_000L,
    val maxRepairsInWindow: Int = 2,
    val maxConsecutivePerRole: Int = 2,
    val monitorWindowMs: Long = 45_000L,
)

internal fun isConnectedState(state: String?): Boolean = state == "connected" || state == "completed"

/** Per-track frame counters keyed by track identity. Frame callbacks only increment an atomic counter. */
internal class VideoDeliverySinks<T : Any, S : Any>(
    private val createSink: (onFrame: () -> Unit) -> S,
    private val addSink: (T, S) -> Unit,
    private val removeSink: (T, S) -> Unit,
) {
    private class Entry<S>(createSink: (onFrame: () -> Unit) -> S) {
        val frames = AtomicLong(0L)
        @Volatile var active = true
        val sink: S = createSink { if (active) frames.incrementAndGet() }
    }

    private val entries = IdentityHashMap<T, Entry<S>>()
    private var bound: List<VideoDeliveryTrack<T>> = emptyList()
    private var closed = false
    @Volatile var hasTracks: Boolean = false; private set

    @Synchronized fun sync(tracks: List<VideoDeliveryTrack<T>>) {
        if (closed || (tracks.isEmpty() && entries.isEmpty())) return
        val desired = IdentityHashMap<T, Boolean>(tracks.size).apply { tracks.forEach { put(it.track, true) } }
        for (track in entries.keys.toList()) if (!desired.containsKey(track)) {
            entries.remove(track)?.let { it.active = false; runCatching { removeSink(track, it.sink) } }
        }
        for (item in tracks) if (!entries.containsKey(item.track)) {
            val entry = Entry(createSink)
            if (runCatching { addSink(item.track, entry.sink) }.isSuccess) entries[item.track] = entry else entry.active = false
        }
        bound = tracks.filter { entries.containsKey(it.track) }
        hasTracks = bound.isNotEmpty()
    }

    @Synchronized fun snapshot(): List<VideoDeliveryTrack<T>> = if (closed || bound.isEmpty()) emptyList()
        else bound.mapNotNull { item -> entries[item.track]?.let { item.copy(deliveredFrames = it.frames.get()) } }

    @Synchronized fun close() {
        if (closed) return
        closed = true; hasTracks = false; bound = emptyList()
        for ((track, entry) in entries.entries.toList()) { entry.active = false; runCatching { removeSink(track, entry.sink) } }
        entries.clear()
    }
}

internal fun inboundVideoFramesDecoded(entries: Sequence<StatsEntry>): Map<String, Long> {
    val totals = linkedMapOf<String, Long>()
    for (entry in entries) {
        if (entry.type != "inbound-rtp" || entry.members["isRemote"] == true) continue
        if ((entry.members["kind"] ?: entry.members["mediaType"]) != "video") continue
        val mid = (entry.members["mid"] as? String)?.takeIf { it.isNotBlank() } ?: continue
        val decoded = nonNegativeStatLong(entry.members["framesDecoded"]) ?: continue
        totals[mid] = (totals[mid] ?: 0L) + decoded
    }
    return totals
}

private fun nonNegativeStatLong(value: Any?): Long? = when (value) {
    is BigInteger -> value.takeIf { it.signum() >= 0 && it <= BigInteger.valueOf(Long.MAX_VALUE) }?.toLong()
    is Double -> value.takeIf { it.isFinite() && it >= 0.0 && it < Long.MAX_VALUE.toDouble() }?.toLong()
    is Float -> value.takeIf { it.isFinite() && it >= 0f && it < Long.MAX_VALUE.toFloat() }?.toLong()
    is Number -> value.toLong().takeIf { it >= 0L }
    else -> null
}

private val LEGACY_VIDEO_ROLES = listOf(Roles.CAMERA, Roles.SCREEN)

internal fun <T : Any> resolveActiveLegacyVideoTracks(
    device: String,
    tracked: List<VideoDeliveryTrack<T>>,
    adverts: List<ParticipantTrack>,
    isEligible: (T) -> Boolean,
): List<SampledVideoTrack> {
    val eligible = tracked.filter { it.mid.isNotBlank() && isEligible(it.track) }
    val videoAdverts = adverts.filter { it.device == device && it.role in LEGACY_VIDEO_ROLES }
    if (eligible.isEmpty() || videoAdverts.isEmpty()) return emptyList()
    val blocked = tracked.filter { it.mid.isNotBlank() && !isEligible(it.track) }
        .mapNotNull { b -> videoAdverts.firstOrNull { it.trackId == b.trackId }?.role }.toSet()
    val resolved = resolveRemoteByRole(
        remote = eligible, device = { device }, trackId = { it.trackId }, receiving = { true },
        roleForTrackId = { _, id -> videoAdverts.firstOrNull { it.trackId == id }?.role }, valueFor = { it },
        advertisedRoles = { LEGACY_VIDEO_ROLES.filter { r -> r !in blocked && videoAdverts.any { it.role == r } } },
    )
    return LEGACY_VIDEO_ROLES.mapNotNull { role ->
        val bound = resolved[roleKey(device, role)] ?: return@mapNotNull null
        val muted = videoAdverts.firstOrNull { it.trackId == bound.trackId && it.role == role }?.muted
            ?: videoAdverts.filter { it.role == role }.all { it.muted }
        if (muted) null else SampledVideoTrack(bound.mid, role, bound.track, bound.deliveredFrames)
    }
}

internal class LegacyVideoDeliveryBudget(private val timing: LegacyVideoDeliveryTiming = LegacyVideoDeliveryTiming()) {
    private val repairs = ArrayDeque<Long>()
    private var lastRepairAt: Long? = null
    private val consecutiveByRole = mutableMapOf<String, Int>()
    private fun prune(now: Long) { while (repairs.firstOrNull()?.let { now - it >= timing.windowMs } == true) repairs.removeFirst() }

    @Synchronized fun canRepair(role: String, now: Long): Boolean {
        prune(now)
        if (lastRepairAt?.let { now - it < timing.cooldownMs } == true) return false
        return repairs.size < timing.maxRepairsInWindow && (consecutiveByRole[role] ?: 0) < timing.maxConsecutivePerRole
    }

    @Synchronized fun recordRepair(role: String, now: Long): Int {
        prune(now); repairs.addLast(now); lastRepairAt = now
        consecutiveByRole[role] = (consecutiveByRole[role] ?: 0) + 1
        return repairs.size
    }

    @Synchronized fun noteHealthyDelivery(role: String) { consecutiveByRole.remove(role) }
    @Synchronized fun hasUnverifiedRepair(): Boolean = consecutiveByRole.isNotEmpty()
}

internal class LegacyVideoDeliveryBudgets(private val timing: LegacyVideoDeliveryTiming = LegacyVideoDeliveryTiming()) {
    private val byDevice = ConcurrentHashMap<String, LegacyVideoDeliveryBudget>()
    fun forDevice(device: String): LegacyVideoDeliveryBudget = byDevice.computeIfAbsent(device) { LegacyVideoDeliveryBudget(timing) }
    fun clear() = byDevice.clear()
}

/** Bounded state machine armed after a Profile 1 local rollback or repair. */
internal class LegacyVideoDeliveryWatch(
    private val budget: LegacyVideoDeliveryBudget = LegacyVideoDeliveryBudget(),
    private val timing: LegacyVideoDeliveryTiming = LegacyVideoDeliveryTiming(),
) {
    private data class Stall(val startedAt: Long, val baselineDecoded: Long, var lastAdvanceAt: Long, var advanceSamples: Int)
    private data class TrackState(val trackToken: Any, val role: String, val eligibleSince: Long, var lastDecoded: Long?, var lastDelivered: Long, var stall: Stall? = null)

    @Volatile var isArmed: Boolean = budget.hasUnverifiedRepair(); private set
    private var postRepairOnly: Boolean = isArmed
    private var armedAt: Long? = null
    private var connectedSince: Long? = null
    private val tracks = linkedMapOf<String, TrackState>()

    @Synchronized fun arm(postRepair: Boolean = false) {
        if (postRepair && isArmed && !postRepairOnly) return
        isArmed = true; postRepairOnly = postRepair; armedAt = null; tracks.clear()
    }

    @Synchronized fun onConnectionState(state: String, now: Long) {
        if (isConnectedState(state)) { if (connectedSince == null) connectedSince = now }
        else { connectedSince = null; tracks.clear() }
    }

    @Synchronized fun clear() { isArmed = false; postRepairOnly = false; armedAt = null; connectedSince = null; tracks.clear() }

    @Synchronized fun sample(now: Long, connected: Boolean, activeTracks: List<SampledVideoTrack>, decodedByMid: Map<String, Long>): LegacyVideoDeliveryFault? {
        if (!isArmed) return null
        if (!connected) { connectedSince = null; tracks.clear(); return null }
        val connSince = connectedSince ?: now.also { connectedSince = it }
        val armedStart = armedAt ?: now.also { armedAt = it }
        // A blocked repair (for example a listener without a local track)
        // must not extend monitoring until an unrelated change much later.
        if (now - armedStart >= timing.monitorWindowMs) {
            clear()
            return null
        }
        tracks.keys.retainAll(activeTracks.mapTo(mutableSetOf()) { it.mid })

        var fault: LegacyVideoDeliveryFault? = null
        for (item in activeTracks) {
            val decoded = decodedByMid[item.mid]; val delivered = item.deliveredFrames; val existing = tracks[item.mid]
            if (existing == null || existing.trackToken !== item.trackToken || existing.role != item.role) {
                tracks[item.mid] = TrackState(item.trackToken, item.role, now, decoded, delivered); continue
            }
            val pastGrace = now - maxOf(connSince, existing.eligibleSince) >= timing.graceMs
            if (delivered != existing.lastDelivered) {
                val advanced = delivered > existing.lastDelivered
                existing.lastDelivered = delivered; existing.lastDecoded = decoded; existing.stall = null
                if (advanced && pastGrace) budget.noteHealthyDelivery(item.role)
                continue
            }
            if (existing.stall != null && now - existing.stall!!.lastAdvanceAt > timing.maxDecodeGapMs) existing.stall = null
            if (decoded == null) continue
            val prevDecoded = existing.lastDecoded; existing.lastDecoded = decoded
            if (prevDecoded == null || decoded < prevDecoded || !pastGrace) { existing.stall = null; continue }
            if (decoded == prevDecoded) continue
            val stall = existing.stall
            if (stall == null) { existing.stall = Stall(now, prevDecoded, now, 1); continue }
            stall.lastAdvanceAt = now; stall.advanceSamples += 1
            val decodedDelta = decoded - stall.baselineDecoded; val stalledMs = now - stall.startedAt
            if (fault == null && stalledMs >= timing.stallDurationMs && decodedDelta >= timing.minDecodedFrames &&
                stall.advanceSamples >= timing.minAdvanceSamples && budget.canRepair(item.role, now)) {
                fault = LegacyVideoDeliveryFault(item.mid, item.role, decodedDelta, delivered, stalledMs)
            }
        }
        if (fault == null && postRepairOnly && !budget.hasUnverifiedRepair()) clear()
        return fault
    }

    @Synchronized fun onRepairTriggered(role: String, now: Long): Int {
        tracks.clear(); armedAt = now; return budget.recordRepair(role, now)
    }
}

internal fun executeLegacyVideoRepair(
    fault: LegacyVideoDeliveryFault,
    now: Long,
    watch: LegacyVideoDeliveryWatch,
    eligible: Boolean,
    canOffer: Boolean,
    nodeManaged: Boolean,
    nodeReady: Boolean,
    askNodeRecovery: () -> Unit,
    rebuildLegacy: () -> Boolean,
    logRepair: (path: String, repairs: Int) -> Unit,
): LegacyVideoRepairAction = when {
    !eligible || !canOffer -> LegacyVideoRepairAction.NONE
    nodeManaged -> if (!nodeReady) LegacyVideoRepairAction.NONE else {
        logRepair("node-recovery", watch.onRepairTriggered(fault.role, now)); askNodeRecovery(); LegacyVideoRepairAction.NODE_RECOVERY
    }
    !rebuildLegacy() -> LegacyVideoRepairAction.NONE
    else -> { logRepair("legacy-rebuild", watch.onRepairTriggered(fault.role, now)); LegacyVideoRepairAction.LEGACY_REBUILD }
}
