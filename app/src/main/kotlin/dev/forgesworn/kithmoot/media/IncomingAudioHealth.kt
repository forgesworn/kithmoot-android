package dev.forgesworn.kithmoot.media

import kotlin.math.roundToInt

private const val SAMPLE_INTERVAL_MS = 2_000
private const val WINDOW_MS = 10_000
private const val MIN_JUDGED_MS = 6_000
private const val STALE_MS = 5_000

internal data class IncomingAudioWindow(
    val filled: Double, val events: Int, val loss: Double?, val jitterBufferMs: Double?,
) {
    val patchy get() = filled >= 0.02 && events >= 3
}

/** Recent audio concealment on one peer connection, from its existing speech stats. */
internal class IncomingAudioHealth {
    private data class Reading(
        val time: Long, val packets: Double, val samples: Double, val concealed: Double,
        val silent: Double, val events: Double, val lost: Double?, val delay: Double?, val emitted: Double?,
    ) {
        fun resetSince(before: Reading): Boolean =
            packets < before.packets || samples < before.samples || concealed < before.concealed ||
                silent < before.silent || events < before.events ||
                (emitted != null && before.emitted != null && emitted < before.emitted)
    }

    private val streams = mutableMapOf<String, ArrayDeque<Reading>>()
    private var lastUpdate: Long? = null

    @Synchronized
    fun update(now: Long, stats: Sequence<CallRouteStat>) {
        val last = lastUpdate
        if (last != null && now - last < SAMPLE_INTERVAL_MS) return
        if (last != null && now - last > STALE_MS) streams.clear()
        lastUpdate = now

        val seen = mutableSetOf<String>()
        for (stat in stats) {
            val members = stat.members
            if (stat.type != "inbound-rtp" || members["isRemote"] == true ||
                (members["kind"] ?: members["mediaType"]) != "audio"
            ) continue
            val next = read(now, members) ?: continue
            if (!seen.add(stat.id)) continue
            val list = streams.getOrPut(stat.id) { ArrayDeque() }
            if (list.lastOrNull()?.let(next::resetSince) == true) list.clear()
            list.addLast(next)
            // Keep one reading before the window so its interval can be clipped.
            while (list.size > 2 && list[1].time <= now - WINDOW_MS) list.removeFirst()
        }
        streams.keys.retainAll(seen)
    }

    @Synchronized
    fun window(now: Long): IncomingAudioWindow? = streams.values.mapNotNull { window(it, now) }
        .maxWithOrNull(compareBy({ it.patchy }, { it.filled }))

    private fun read(now: Long, members: Map<String, Any?>): Reading? {
        fun number(key: String) = (members[key] as? Number)?.toDouble()?.takeIf(Double::isFinite)
        fun counter(key: String) = number(key)?.takeIf { it >= 0 }
        return Reading(
            now, counter("packetsReceived") ?: return null, counter("totalSamplesReceived") ?: return null,
            counter("concealedSamples") ?: return null, counter("silentConcealedSamples") ?: 0.0,
            counter("concealmentEvents") ?: return null, number("packetsLost"),
            counter("jitterBufferDelay"), counter("jitterBufferEmittedCount"),
        )
    }

    private fun window(readings: ArrayDeque<Reading>, now: Long): IncomingAudioWindow? {
        if (now - readings.last().time > STALE_MS) return null
        val from = now - WINDOW_MS
        var judged = 0L
        var samples = 0.0
        var audible = 0.0
        var events = 0.0
        var packets = 0.0
        var lost = 0.0
        var lossKnown = true
        var delay = 0.0
        var emitted = 0.0
        for (i in 1 until readings.size) {
            val (a, b) = readings[i - 1] to readings[i]
            val interval = b.time - maxOf(a.time, from)
            val received = b.packets - a.packets
            if (interval <= 0 || received <= 0) continue
            val share = interval.toDouble() / (b.time - a.time)
            judged += interval
            samples += (b.samples - a.samples) * share
            audible += ((b.concealed - a.concealed) - (b.silent - a.silent)).coerceAtLeast(0.0) * share
            events += (b.events - a.events) * share
            packets += received * share
            if (a.lost == null || b.lost == null) lossKnown = false
            else lost += (b.lost - a.lost).coerceAtLeast(0.0) * share
            if (a.delay != null && b.delay != null && b.delay >= a.delay && a.emitted != null && b.emitted != null) {
                delay += (b.delay - a.delay) * share
                emitted += (b.emitted - a.emitted) * share
            }
        }
        if (judged < MIN_JUDGED_MS || samples <= 0) return null
        return IncomingAudioWindow(
            (audible / samples).coerceAtMost(1.0), events.roundToInt(),
            if (lossKnown) lost / (packets + lost) else null,
            emitted.takeIf { it > 0 }?.let { delay / it * 1000 },
        )
    }
}
