package dev.forgesworn.kithmoot.media

import dev.forgesworn.kithmoot.session.Roles

/** Local page in the signed publication order. Only ids are passed to
 * the existing pressure controller. The pin and page stay on the device. */
internal class ForwardedCameraPage(val count: Int, val ids: List<String>)

internal fun forwardedCameraPage(
    lines: List<ForwardedRtpLine>, index: Int, size: Int, pin: String? = null,
): ForwardedCameraPage {
    require(size in 1..9)
    val remote = lines.filter { !it.send && it.role == Roles.CAMERA }.map { it.id }
    require(remote.size <= 31 && remote.distinct().size == remote.size)
    require(pin == null || pin in remote)
    val fixed = listOfNotNull(pin)
    val rest = if (pin == null) remote else remote - pin
    val width = size - fixed.size
    // A one-tile pinned view is a spotlight until the viewer unpins.
    val count = if (width == 0) 1 else maxOf(1, (rest.size + width - 1) / width)
    require(index in 0 until count)
    return ForwardedCameraPage(count, fixed + rest.drop(index * width).take(width))
}

/** The operator only needs a per-generation label, sequence and ordered
 * camera publication ids. Never forward local speech or receiver stats. */
internal class ForwardedCameraSelection(val label: String, val sequence: Long, val ids: List<String>)

/** Receiver counters stay on this device. Never infer audible speech
 * from the presence of packets alone. A changed receiver resets deltas. */
internal class ForwardedSoundCounter(
    val receiver: String, val total: Double, val lost: Double, val energy: Double?,
    val packets: Double?, val missing: Double?,
)
internal class ForwardedStreamCounter(val sender: String, val received: Double, val missing: Double, val camera: Boolean = false)
internal class ForwardedAudioFeedback(
    val changed: Boolean, val counters: Map<String, ForwardedSoundCounter>,
    val upload: SpeechCamera, val reportedLoss: Long?,
)

/** One listener, one approved generation. Match the WebRTC gallery's
 * 48 kHz concealed sample policy. Keep both screens and all audio outside
 * this budget. A single troubled speaker can reduce the whole page, unless
 * everybody else's streams are well: all of them come over one connection,
 * so trouble of our own reaches those too. A bad upload is alone with it.
 *
 * One short hold-up anywhere on the way sounds just like a connection that is
 * too small. So as many as had long been well come back in one step. They
 * come back a camera at a time when the trouble lasts. When it comes soon after
 * there were more cameras, those were too many: go back to the number before,
 * and leave longer each time before trying that many again.
 *
 * Lost sound is sent again and mostly comes in time, so voices alone can sound
 * nearly well over a connection that loses half of every picture. When the
 * pictures of several people have holes, keep as many as there is room for.
 * When voices are heard badly too, one is enough until they are well. */
internal class ForwardedRtpGallery(private val limit: Int = 9) {
    init { require(limit in 1..9) }

    /** How many packets came and did not, and whose they are. */
    private class Packets(val sender: String, val received: Double, val missing: Double)
    private class Window(val total: Double, val lost: Double, val packets: Packets) {
        // WebRTC can repair sound even while packets keep going missing.
        // Count one bad interval, never add loss and concealment together.
        // Counter resets, negative loss corrections and absent stats cannot
        // create a second signal. Samples still govern recovery.
        val packetPressure = packets.received >= 0 && packets.missing >= 3 && packets.missing * 20 >= packets.received + packets.missing
        val pressure get() = packetPressure || (lost >= 3 * 960 && lost * 20 >= total)
    }
    /** The streams that nobody is listening to: pictures, and muted sound. */
    private var others = emptyMap<String, ForwardedStreamCounter>()
    // Reports describe this read, even when UI changes arrive between
    // the one-second observations used for camera pressure.
    private var latest = emptyMap<String, ForwardedSoundCounter>()
    private var previous = emptyMap<String, ForwardedSoundCounter>()
    private var bad = 0
    private val recovery = ArrayDeque<Window>()
    private var budget = limit
    private var wanted = 0
    private var well = 0
    /** How many to come back to in one step. */
    private var back = 0
    /** Cameras before there were last more of them, and samples since then. */
    private var before = 0
    private var since = PROVEN
    /** What was too many, samples until it is tried again, and the wait after that. */
    private var tooMany = Int.MAX_VALUE
    private var wait = 0
    private var nextWait = FIRST_WAIT
    /** Samples left for fewer cameras to arrive as chosen. */
    private var settling = 0
    /** Cameras that came during the last sample, and what came and what was
     * missing of all of them since their pictures have had holes. */
    private var coming = emptySet<String>()
    private var holesReceived = 0.0
    private var holesMissing = 0.0
    private var last: Long? = null
    private var sequence = 0L
    private var visible: List<String>? = null

    fun page(ids: List<String>): List<String> {
        require(ids.size <= limit && ids.distinct().size == ids.size)
        val old = shown
        if (ids.size > wanted) well = 0
        wanted = ids.size
        more(old)
        return ids.take(budget)
    }

    private val shown get() = minOf(budget, wanted)
    private fun more(old: Int) {
        if (shown <= old) return
        before = old
        since = 0
    }

    fun selection(label: String, page: List<String>): ForwardedCameraSelection? {
        if (visible == page) return null
        require(page.size <= budget && page.distinct().size == page.size)
        visible = page.toList()
        return ForwardedCameraSelection(label, ++sequence, page.toList())
    }

    private fun reset() {
        bad = 0
        recovery.clear()
    }

    private fun counters(stat: CallRouteStat): ForwardedSoundCounter? {
        fun sample(key: String) = (stat.members[key] as? Number)?.toDouble()?.takeIf {
            it.isFinite() && it in 0.0..9_007_199_254_740_991.0 && it % 1.0 == 0.0
        }
        val total = sample("totalSamplesReceived") ?: return null
        val lost = sample("concealedSamples") ?: return null
        val energy = (stat.members["totalAudioEnergy"] as? Number)?.toDouble()?.takeIf { it.isFinite() && it >= 0.0 }
        return if (lost > total) null else ForwardedSoundCounter(stat.id, total, lost, energy,
            sample("packetsReceived"), sample("packetsLost"))
    }

    fun countersFor(lines: List<ForwardedRtpLine>, audible: Set<String>): Map<String, ForwardedSoundCounter> =
        buildMap {
            for (line in lines) if (!line.send && !line.video && line.mid in audible)
                latest[line.mid]?.let { put(line.id, it) }
        }

    /** Whether a bad stream is bad because of whoever sends it. */
    private fun theirs(window: Window, windows: List<Window>, packets: List<Packets>): Boolean {
        // What would keep a reduced page from growing: 2% or more.
        fun lossy(all: Double, lost: Double) = lost > 0 && lost * 50 >= all
        // Under twenty packets say too little.
        fun clean(all: Double, lost: Double) = all >= 20 && !lossy(all, lost)
        val own = window.packets
        return when {
            lossy(own.received + own.missing, own.missing) -> packets.filter { it.sender != own.sender }.let { rest ->
                val lost = rest.sumOf { maxOf(0.0, it.missing) }
                clean(rest.sumOf { maxOf(0.0, it.received) } + lost, lost)
            }
            // It came too late to be played, but it came.
            lossy(window.total, window.lost) -> windows.filter { it.packets.sender != own.sender }.let { rest ->
                clean(rest.sumOf { it.total } / 960, rest.sumOf { it.lost } / 960)
            }
            else -> false
        }
    }

    /** How many cameras there is room for, if a tenth or more of the pictures is
     * missing even without the worst of them: those of one person, or of fewer
     * than half, who may have a bad upload. Null if there is room for all. */
    private fun room(unheard: Map<String, ForwardedStreamCounter>): Int? {
        val now = mutableSetOf<String>()
        val pictures = mutableListOf<Packets>()
        for ((id, count) in unheard) {
            val old = others[id]
            if (!count.camera || old == null || count.received <= old.received) continue
            now += id
            // What a camera did not send while it was not chosen can look like
            // loss when it comes back.
            if (id in coming) pictures += Packets(count.sender, count.received - old.received, count.missing - old.missing)
        }
        coming = now
        val people = pictures.groupBy { it.sender }.values.map { own -> Packets(own[0].sender, own.sumOf { it.received }, own.sumOf { it.missing }) }
            .sortedByDescending { it.missing / it.received }
        val rest = people.drop(maxOf(1, (people.size + 1) / 2 - 1))
        val missing = rest.sumOf { it.missing }
        val all = missing + rest.sumOf { it.received }
        // While more come than were chosen, the last change has yet to arrive.
        if (now.size > shown || all < 5 || missing * 10 < all) {
            holesReceived = 0.0
            holesMissing = 0.0
            return null
        }
        // Packets sent again are missing in one second and there in the next.
        holesReceived += people.sumOf { it.received }
        holesMissing += people.sumOf { it.missing }
        return (pictures.size * holesReceived / (holesReceived + holesMissing) + .1).toInt()
    }

    /** Supply the mids of the sounds this listener currently plays, and of other
     * people's cameras. A gap, unknown stream, restarted counter or incomplete
     * sample cannot restore cameras. A valid loss measurement still counts
     * during a partial report. */
    fun sample(nowMs: Long, audible: Set<String>, stats: List<CallRouteStat>, senders: Map<String, String> = emptyMap(),
        cameras: Set<String> = emptySet()): Boolean {
        val inbound = stats.filter { it.type == "inbound-rtp" && it.members["isRemote"] != true }
        val (sound, pictures) = inbound.partition { (it.members["kind"] ?: it.members["mediaType"]) == "audio" }
        val rows = sound.groupBy { it.members["mid"] }
        val unheard = (sound.filter { it.members["mid"] !in audible } + pictures).mapNotNull { stat ->
            val sender = senders[stat.members["mid"]] ?: return@mapNotNull null
            val (received, missing) = listOf("packetsReceived", "packetsLost").map { (stat.members[it] as? Number)?.toDouble()?.takeIf { n -> n.isFinite() && n >= 0 } }
            if (received == null || missing == null) null else stat.id to ForwardedStreamCounter(sender, received, missing, stat.members["mid"] in cameras)
        }.toMap()
        val fresh = buildMap {
            for (mid in audible) rows[mid]?.singleOrNull()?.let(::counters)?.let { put(mid, it) }
        }
        latest = fresh
        last?.let { at ->
            if (nowMs - at in 0L..899L) {
                // Never bridge a temporary withdrawal or receiver change
                // into a run of clean windows. Do not count an extra tick.
                if (fresh.keys != audible || fresh.keys != previous.keys ||
                    fresh.any { (mid, value) -> value.receiver != previous[mid]?.receiver }) {
                    previous = previous.filter { (mid, value) -> fresh[mid]?.receiver == value.receiver }
                    reset()
                }
                return false
            }
            if (nowMs - at !in 900L..2500L) {
                previous = emptyMap()
                reset()
            }
        }
        last = nowMs
        val windows = mutableListOf<Window>()
        for ((mid, count) in fresh) {
            val old = previous[mid]?.takeIf { it.receiver == count.receiver } ?: continue
            val total = count.total - old.total
            val lost = count.lost - old.lost
            if (total <= 0 || lost !in 0.0..total) continue
            val known = count.packets != null && old.packets != null && count.missing != null && old.missing != null
            windows.add(Window(total, lost, Packets(senders[mid] ?: mid,
                if (known) count.packets!! - old.packets!! else 0.0, if (known) count.missing!! - old.missing!! else 0.0)))
        }
        val packets = windows.map { it.packets } + unheard.mapNotNull { (id, now) ->
            others[id]?.let { Packets(now.sender, now.received - it.received, now.missing - it.missing) }
        }
        // With nobody to hear there is no voice to put first, and nothing that
        // would bring the cameras back.
        val room = room(unheard).takeIf { audible.isNotEmpty() }
        others = unheard
        val complete = audible.isNotEmpty() && audible == previous.keys && windows.size == audible.size
        previous = fresh
        val worst = windows.filterNot { theirs(it, windows, packets) }.maxWithOrNull(compareBy<Window>({ it.pressure }, { it.lost / it.total }))
            // Whoever is heard badly has only themselves to blame, and the rest is well.
            ?: if (windows.isEmpty()) null else Window(1.0, 0.0, Packets("", 0.0, 0.0))
        if (worst == null || (!complete && !worst.pressure && room == null)) {
            reset()
            return false
        }
        val old = shown
        since = minOf(since + 1, PROVEN)
        if (wait > 0) wait--
        // More come than were chosen. What is heard now is of the number before.
        if (coming.size > old && settling > 0) {
            settling--
            reset()
            return false
        }
        val pressure = worst.pressure || room != null
        bad = if (pressure) bad + 1 else 0
        // One more camera is only being tried. Do not wait for a second bad sample.
        val cut = bad >= 2 || pressure && old > 1 && before > 0 && since < PROVEN
        if (complete && !worst.packetPressure && room == null && budget < limit && worst.total > worst.lost) {
            recovery.addLast(worst)
            if (recovery.size > 5) recovery.removeFirst()
        } else recovery.clear()
        val whole = budget >= wanted
        var next = budget
        if (cut) {
            val fits = (room ?: 1).coerceIn(1, maxOf(1, old - 1))
            val soon = old > 1 && since < PROVEN
            if (soon) {
                // The try itself shows how many there is room for. The number
                // before it was well.
                if (room != null) before = minOf(old - 1, maxOf(before, fits))
                tooMany = if (room != null) before + 1 else old
                wait = nextWait
                nextWait = minOf(LONGEST_WAIT, 2 * nextWait)
            }
            back = if (budget <= 1) 0 else if (well >= PROVEN) limit else if (soon) before else old
            next = if (budget <= 1) 0 else if (worst.pressure) 1 else fits
            // Fewer are not being tried. What waits in line on the way can
            // still spoil a second or two of them.
            since = PROVEN
        } else {
            if (since >= PROVEN && old >= tooMany) {
                // It is not too many any more.
                tooMany = Int.MAX_VALUE
                nextWait = FIRST_WAIT
            }
            if (!pressure && recovery.size == 5 && recovery.sumOf { it.lost } * 50 <= recovery.sumOf { it.total }) {
                val more = maxOf(budget + 1, back)
                next = maxOf(budget, minOf(limit, if (wait > 0) minOf(more, tooMany - 1) else more))
            }
        }
        well = if (whole && !cut) minOf(well + 1, PROVEN) else 0
        if (next == budget) return false
        settling = if (next < budget) SETTLE else 0
        budget = next
        more(old)
        reset()
        return true
    }

    private companion object {
        /** Samples without trouble after which a connection has shown that it
         * can carry the cameras that it has. */
        const val PROVEN = 10
        /** Samples before a number of cameras that was too many is tried again,
         * the first time and at most. Every try costs a second or two of
         * everybody's voice. */
        const val FIRST_WAIT = 10
        const val LONGEST_WAIT = 30
        /** Samples at most in which a smaller choice has yet to take effect. */
        const val SETTLE = 4
    }
}
