package dev.forgesworn.kithmoot.media

import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.node.ForwardedCallNode
import dev.forgesworn.kithmoot.node.NodeRequestException
import dev.forgesworn.kithmoot.node.callEnded
import dev.forgesworn.kithmoot.protocol.KIND_SIGNAL_WRAP
import dev.forgesworn.kithmoot.protocol.NodeRoomRecord
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.protocol.RtpAdmission
import dev.forgesworn.kithmoot.protocol.RtpPermit
import dev.forgesworn.kithmoot.protocol.RtpPlan
import dev.forgesworn.kithmoot.protocol.RtpPresence
import dev.forgesworn.kithmoot.protocol.RtpRequest
import dev.forgesworn.kithmoot.protocol.projectRtpRoutes
import dev.forgesworn.kithmoot.protocol.readRtpRequest
import dev.forgesworn.kithmoot.protocol.sealRtpChallenges
import dev.forgesworn.kithmoot.protocol.sealRtpDecisions
import dev.forgesworn.kithmoot.session.Roles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Why somebody who is on the call is not in its audience. */
internal enum class ForwardedOutside { NO_ACCESS, NOT_PERMITTED, NO_ANSWER, FULL }

internal data class ForwardedKeeperState(
    val phase: Phase = Phase.WAITING,
    val digest: String? = null,
    val members: List<String> = emptyList(),
    val outside: Map<String, ForwardedOutside> = emptyMap(),
    /** The last thing the node or a round failed on. Cleared by a success. */
    val trouble: String? = null,
) {
    enum class Phase { WAITING, CONVENING, OPEN }
    override fun toString() = "ForwardedKeeperState(phase=$phase, people=${members.size}, outside=${outside.values}, trouble=$trouble)"
}

/** What the keeper of a call reads of its room. */
internal interface ForwardedKeeperRoom {
    val node: NodeRoomRecord
    val device: String
    /** Everybody now on the call who could take part, and nobody else. Null
     * while the room itself is uncertain. */
    fun roster(): RtpPresence?
    /** Devices that show a screen, or are about to. */
    fun presenting(): Set<String>
    /** May this device publish this kind of source? Read before each decision. */
    fun permits(device: String, participant: String, role: String): Boolean
    /** When this device's access to the node ends, in seconds, if it has any. */
    fun access(device: String): Long?
}

/** A connection to the room's relay for the keeper alone. The relay counts
 * each connection's subscriptions and messages, and the room's own carries
 * chat, files and presence. */
internal interface ForwardedLine {
    /** False if the relay did not confirm it. */
    suspend fun send(event: NostrEvent, current: () -> Boolean): Boolean
    fun close()
}

/** Invitations and approvals, on a line that is ready when somebody has to be
 * removed, and on another when there is more to send than one may carry. */
internal class ForwardedWriter(private val first: ForwardedLine, private val connect: () -> ForwardedLine,
    private val scope: CoroutineScope, private val monotonic: () -> Long) : AutoCloseable {
    private var line = first
    private var since = monotonic()
    private var frames = 0
    private var closed = false

    fun ready(more: Int): ForwardedLine {
        check(!closed)
        val now = monotonic()
        if (now - since >= 60_000) { since = now; frames = 0 }
        if (frames + more > FRAMES) {
            val old = line
            line = connect(); since = now; frames = 0
            // Let what it is still sending finish.
            if (old !== first) scope.launch { try { delay(5000) } finally { old.close() } }
        }
        frames += more
        return line
    }
    override fun close() { closed = true; if (line !== first) line.close() }

    private companion object {
        /** The node's relay takes 120 frames a minute from each connection,
         * and the connection's own checks use some of them. */
        const val FRAMES = 80
    }
}

/** The keeper's side of a call that the room's node forwards, for as long as
 * the call lasts. One thing happens at a time: a round that approves a new
 * audience, or a renewal of the present one.
 *
 * Until the node is told to open the next audience, a round that fails leaves
 * the running call alone. From then on the old audience is over, so a failure
 * calls for another round at once. Everything here runs on [scope]'s one
 * dispatcher, which must take one thing at a time. */
internal class ForwardedKeeper(
    private val room: ForwardedKeeperRoom,
    private val operator: String,
    /** Signs approvals. It never leaves this device. */
    private val authority: ByteArray,
    private val calls: ForwardedCallNode,
    private val writer: ForwardedWriter,
    private val scope: CoroutineScope,
    /** For a member on this same device, which reads its messages at once. */
    private val own: (NostrEvent) -> Unit,
    /** The highest round that this device has taken part in. Whoever kept the
     * call until now may have a faster clock. */
    private val taken: () -> Long,
    private val onState: (ForwardedKeeperState) -> Unit,
    private val now: () -> Long,
    private val monotonic: () -> Long,
) : AutoCloseable {
    private class Row(val device: String, val join: RtpPresence.Join, val roles: Set<String>) {
        fun same(other: Row) = device == other.device && join == other.join
    }
    private class Live(val digest: String, val plan: RtpPlan, val rows: List<Row>, var expires: Long, var permit: RtpPermit) { var lost = false }
    private class Round(val roster: RtpPresence, val serial: Long, val nonce: String, val rows: List<Row>) {
        val replies = mutableMapOf<String, RtpRequest>()
        val answered = Channel<Unit>(Channel.CONFLATED)
    }
    private class Silent(val join: String, val times: Int, var until: Long)
    private class Strike(val times: Int, val due: Long)

    private val node = room.node
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var live: Live? = null
    private var round: Round? = null
    private var serial = 0L
    private var phase = ForwardedKeeperState.Phase.WAITING
    private var trouble: String? = null
    private var convened: Long? = null
    private var noticed: Long? = null
    private var hurry = false
    private var renewAfter = 0L
    private var failures = 0
    private var blockedUntil = 0L
    private var stated: ForwardedKeeperState? = null
    private var closed = false
    /** Admitted devices that asked for a new place, and when each may have it. */
    private val again = mutableMapOf<String, Long>()
    private val strikes = mutableMapOf<String, Strike>()
    private val repeated = mutableMapOf<String, Long>()
    /** Devices that did not answer. Try each again later, less and less often. */
    private val silent = mutableMapOf<String, Silent>()
    /** The latest invitations, so that a late answer still counts for something. */
    private val recent = ArrayDeque<String>()
    private val outside = mutableMapOf<String, ForwardedOutside>()
    private var running: Job? = null

    fun start() { running = scope.launch { run() } }
    val digest: String? get() = live?.takeIf { !it.lost }?.digest

    /** Somebody came, went or changed what they show. */
    fun changed() { wake.trySend(Unit); round?.answered?.trySend(Unit) }
    /** Access or permissions changed somewhere the room cannot show. */
    fun refresh() { renewAfter = 0; changed() }

    /** Stop keeping. People on the call carry on until their approval ends,
     * so that this device can come back to it. */
    override fun close() {
        if (closed) return
        closed = true
        running?.cancel()
        round = null
        writer.close()
    }

    private fun state() {
        if (closed) return
        val value = ForwardedKeeperState(phase, digest, live?.rows?.map { it.device }.orEmpty(), outside.toMap(), trouble)
        if (value == stated) return
        stated = value
        onState(value)
    }

    /** Everyone who should be in the audience now, and what each may publish.
     * People already in it come first if there are too many. */
    private fun wanted(roster: RtpPresence): List<Row> {
        outside.clear()
        val at = now(); val presenting = room.presenting()
        fun member(device: String) = live?.rows?.any { it.device == device } == true
        fun presents(device: String) = live?.plan?.members?.any { it.device == device && Roles.SCREEN in it.tracks } == true
        val rows = mutableListOf<Row>()
        for ((device, join) in roster.devices.toSortedMap()) {
            val quiet = silent[device]
            if (quiet != null && quiet.join != join.join) silent -= device
            val until = room.access(device)
            if (until == null || until - at < ACCESS_S) { outside[device] = ForwardedOutside.NO_ACCESS; continue }
            val permitted = ROLES.filter { room.permits(device, join.participant, it) }.toSet()
            val roles = if (Roles.SCREEN in permitted && device in presenting) permitted else permitted - SCREENS
            if (roles.isEmpty()) { outside[device] = ForwardedOutside.NOT_PERMITTED; continue }
            if (quiet != null && quiet.join == join.join && monotonic() < quiet.until) { outside[device] = ForwardedOutside.NO_ANSWER; continue }
            rows += Row(device, join, roles)
        }
        rows.sortBy { !member(it.device) }
        for (row in rows.drop(MOST)) outside[row.device] = ForwardedOutside.FULL
        val here = rows.take(MOST)
        // Two people can present. Whoever already does keeps their place.
        val presenters = here.filter { Roles.SCREEN in it.roles }.sortedBy { !presents(it.device) }.take(2).toSet()
        return here.map { if (it in presenters) it else Row(it.device, it.join, it.roles - SCREENS) }.filter { it.roles.isNotEmpty() }.sortedBy { it.device }
    }

    private enum class Why { NOW, SOON }
    /** What a new audience is needed for. [Why.NOW] if the present one is
     * over, or holds something it no longer may. */
    private fun reason(rows: List<Row>, roster: RtpPresence): Why? {
        val at = live ?: return if (rows.size >= 2) Why.NOW else null
        if (at.lost || at.plan.epoch != roster.epoch || at.expires <= now()) return Why.NOW
        var why: Why? = null
        var asking = 0
        for (row in at.rows) {
            val present = rows.find { it.same(row) } ?: return Why.NOW
            val had = at.plan.members.single { it.device == row.device }.tracks
            if (had.keys.any { !room.permits(row.device, row.join.participant, it) }) return Why.NOW
            val due = again[row.device]?.let { it <= monotonic() } == true
            if (due) asking++
            if (due || Roles.SCREEN in present.roles && Roles.SCREEN !in had) why = Why.SOON
        }
        // Not one person's network, then, but what they share.
        if (asking * 2 > at.rows.size) return Why.NOW
        return why ?: if (rows.size > at.rows.size) Why.SOON else null
    }

    fun receive(event: NostrEvent) {
        if (closed || event.kind != KIND_SIGNAL_WRAP || event.content.length > 8192 || recent.isEmpty()) return
        val asked = readRtpRequest(node, event, authority, now()) ?: return
        val device = asked.endpoint.device
        val at = round
        val open = live
        if (at != null && asked.nonce == at.nonce) {
            // Check each one as it comes, so that a bad one is that person's alone.
            val row = at.rows.find { it.device == device }
            if (row == null || device in at.replies || !permitted(row, asked, at)) return
            at.replies[device] = asked
            at.answered.trySend(Unit)
        } else if (open != null && asked.nonce == open.plan.nonce) {
            val had = open.plan.members.find { it.device == device } ?: return
            if (had.join != asked.endpoint.join || device in again) return
            val time = monotonic()
            if (had.tracks == asked.endpoint.tracks) {
                // It has not had the approval, or the renewal, that it was sent.
                if (repeated[device]?.let { time - it < 1500 } == true) return
                repeated[device] = time
                // Sealed afresh, because an old message would be refused.
                val line = writer.ready(1)
                sealRtpDecisions(node, open.plan, open.permit, authority, now(), device).forEach { (to, sealed) -> send(line, to, sealed) { still(open) } }
                return
            }
            val before = strikes[device]
            val times = if (open.rows.size > 2 && before != null && time - before.due < STEADY_MS) before.times + 1 else 0
            val due = time + AGAIN_MS[minOf(times, AGAIN_MS.lastIndex)]
            strikes[device] = Strike(times, due)
            again[device] = due
            wake.trySend(Unit)
        } else if (asked.nonce in recent && silent[device]?.join == asked.endpoint.join) {
            // Too late for its own round, but ready for the next.
            silent -= device
            wake.trySend(Unit)
        }
    }

    private fun permitted(row: Row, asked: RtpRequest, at: Round): Boolean = asked.endpoint.let {
        asked.call == at.roster.call && asked.operator == operator && asked.epoch == at.roster.epoch && asked.serial == at.serial &&
            it.participant == row.join.participant && it.sid == row.join.sid && it.join == row.join.join && row.roles.containsAll(it.tracks.keys)
    }

    private fun still(at: Live) = !closed && live === at && !at.lost && room.roster()?.epoch == at.plan.epoch

    private fun send(line: ForwardedLine, device: String, event: NostrEvent, current: () -> Boolean) {
        if (device == room.device) { own(event); return }
        // Whoever misses one asks for it again.
        scope.launch { for (attempt in 1..3) { if (!current() || line.send(event, current)) break; delay(attempt * 400L) } }
    }

    private fun missed(row: Row, ms: Long) {
        val times = (silent[row.device]?.times ?: 0) + 1
        silent[row.device] = Silent(row.join.join, times, monotonic() + minOf(60_000, ms shl minOf(times - 1, 10)))
    }

    /** Approve a new audience from [rows]. */
    private suspend fun convene(roster: RtpPresence, rows: List<Row>, urgent: Boolean) {
        // Above anything that another device, or this one before, has used.
        serial = maxOf(serial, taken()).plus(1).coerceAtLeast(now())
        val at = Round(roster, serial, Entropy.bytes(16).toHex(), rows)
        round = at
        recent.addFirst(at.nonce)
        while (recent.size > 4) recent.removeLast()
        phase = ForwardedKeeperState.Phase.CONVENING
        state()
        // Give up as soon as somebody in it leaves or is removed.
        fun valid(who: List<Row> = rows): Boolean {
            val shown = room.roster() ?: return false
            return !closed && round === at && shown.epoch == roster.epoch && who.all { shown.devices[it.device] == it.join }
        }
        convened = monotonic()
        val roles = rows.associate { it.device to it.roles }
        fun invite(to: Set<String>) {
            val line = writer.ready(to.size)
            sealRtpChallenges(node, roster, operator, at.serial, at.nonce, roles, authority, now(), to).forEach { (device, event) -> send(line, device, event) { valid() } }
        }
        try {
            invite(roles.keys)
            val until = monotonic() + REPLY_MS
            var reminded = false
            while (at.replies.size < rows.size && valid()) {
                val wait = (if (reminded) until else until - REPLY_MS + REMIND_MS) - monotonic()
                if (wait > 0) withTimeoutOrNull(wait) { at.answered.receive() }
                else if (!reminded) {
                    // Their subscription may have started after the first one was sent.
                    reminded = true
                    invite(roles.keys - at.replies.keys)
                } else break
            }
            if (!valid()) { hurry = urgent; return }
            val (here, missing) = rows.partition { it.device in at.replies }
            for (row in here) silent -= row.device
            for (row in missing) {
                val present = !urgent && live?.rows?.any { it.same(row) } == true
                missed(row, if (present) 1000 else 10_000)
                // Somebody in the running call may only have missed a message.
                // Ask once more before going on without them.
                if (present && silent.getValue(row.device).times == 1) { silent.getValue(row.device).until = 0; convened = monotonic(); return }
            }
            if (!urgent && reason(here, roster) == null) return
            if (here.size < 2) { if (urgent) drop(); return }

            val plan = RtpPlan(node.room, roster.call, roster.epoch, operator, at.serial, at.nonce, here.map { at.replies.getValue(it.device).endpoint })
            val issued = now()
            val permit = RtpAdmission.sign(node, plan, authority, issued, ending(here, issued + FIRST_S))
            val decisions = sealRtpDecisions(node, plan, permit, authority, issued)
            val routes = projectRtpRoutes(node, plan, permit, issued)
            val line = writer.ready(decisions.size)
            if (!valid(here) || here.any { row -> row.roles.any { !room.permits(row.device, row.join.participant, it) } }) { hurry = true; return }
            val before = live
            try { calls.open(routes) } catch (refused: NodeRequestException) {
                trouble = refused.code ?: "node"
                if (refused.code == "call-access-changed") {
                    // Refused before anything changed. The node knows of
                    // somebody's access ending that this device does not, most
                    // likely a newcomer's.
                    val fresh = here.filter { row -> before?.rows?.any { it.same(row) } != true }
                    for (row in fresh) missed(row, 10_000)
                    if (fresh.isEmpty()) pauseAfterFailure()
                } else {
                    // The node ends the old audience before it starts the next,
                    // so there may be neither.
                    live?.lost = true
                    hurry = true
                    pauseAfterFailure()
                }
                return
            }
            val opened = Live(routes.digest, plan, here, permit.expires, permit)
            live = opened
            again.clear()
            renewAfter = 0
            trouble = null
            // Do not wait. Somebody may have to be removed while these are sent.
            for ((device, event) in decisions) send(line, device, event) { still(opened) }
        } finally {
            if (round === at) round = null
            phase = if (digest != null) ForwardedKeeperState.Phase.OPEN else ForwardedKeeperState.Phase.WAITING
            state()
        }
    }

    /** No approval may outlast the room or the access of anybody in it. */
    private fun ending(rows: List<Row>, wanted: Long) = minOf(wanted, node.endsAt ?: Long.MAX_VALUE, rows.minOf { room.access(it.device) ?: 0 })

    /** Try again soon, then less often. */
    private fun pauseAfterFailure() { blockedUntil = monotonic() + minOf(10_000, 250L shl minOf(failures++, 10)) }

    /** When a round may begin. Every audience costs each person a message to
     * every other, and the relay counts them, so the arrivals of a large call
     * share one. Nobody waits when the present audience is over. */
    private fun startAfter(why: Why, people: Int, at: Long): Long {
        if (why == Why.NOW) return maxOf(blockedUntil, if (live != null) 0 else convened?.plus(1000) ?: 0)
        val since = noticed ?: at.also { noticed = it }
        return maxOf(blockedUntil, since + SETTLE_MS, convened?.plus(people * 1000L) ?: 0)
    }

    /** Nobody is left to hear anybody. */
    private fun drop() {
        val old = live ?: return
        live = null
        again.clear()
        scope.launch { try { calls.withdraw(old.digest) } catch (_: NodeRequestException) { /* It ends with its approval. */ } }
    }

    private suspend fun renew(at: Live) {
        val issued = now(); val expires = ending(at.rows, issued + RENEWED_S)
        renewAfter = monotonic() + 5000
        if (expires - at.expires < 5) { renewAfter = monotonic() + 15_000; return }
        try {
            val permit = RtpAdmission.sign(node, at.plan, authority, issued, expires)
            val decisions = sealRtpDecisions(node, at.plan, permit, authority, issued)
            val line = writer.ready(decisions.size)
            calls.renew(at.digest, expires)
            if (!still(at)) return
            trouble = null
            at.expires = expires
            at.permit = permit
            for ((device, event) in decisions) send(line, device, event) { still(at) }
        } catch (refused: NodeRequestException) {
            // The present approval still runs. Keep trying until it does not.
            trouble = refused.code ?: "node"
            if (refused.callEnded) at.lost = true
        }
        state()
    }

    private suspend fun run() {
        while (scope.isActive && !closed) {
            val at = monotonic()
            var wait = 30_000L
            val roster = room.roster()
            if (roster != null) {
                val rows = wanted(roster)
                var why = reason(rows, roster)
                if (hurry && why != null) why = Why.NOW
                hurry = false
                if (live != null && rows.size < 2) { drop(); why = null }
                if (why == null) noticed = null
                val open = live
                if (why != null) {
                    val from = startAfter(why, rows.size, at)
                    if (from <= at) {
                        noticed = null
                        try { convene(roster, rows, why == Why.NOW) } catch (cancelled: CancellationException) { throw cancelled }
                        catch (failure: Exception) {
                            android.util.Log.w("KithMootMedia", "forwarded call round failed: ${whereItFailed(failure)}")
                            trouble = "round"
                            pauseAfterFailure()
                        }
                        if (digest != null && live !== open) failures = 0
                        continue
                    }
                    wait = from - at
                } else if (open != null) {
                    val due = (open.expires - RENEW_S - now()) * 1000
                    if (due <= 0 && at >= renewAfter) { renew(open); continue }
                    wait = maxOf(due, renewAfter - at, 100)
                }
                for (quiet in silent.values) if (quiet.until > at) wait = minOf(wait, quiet.until - at)
                for (due in again.values) if (due > at) wait = minOf(wait, due - at)
                for (row in live?.rows.orEmpty()) wait = minOf(wait, maxOf(100, ((room.access(row.device) ?: 0) - ACCESS_S - now()) * 1000))
                phase = if (digest != null) ForwardedKeeperState.Phase.OPEN else if (why != null) ForwardedKeeperState.Phase.CONVENING else ForwardedKeeperState.Phase.WAITING
                state()
            }
            withTimeoutOrNull(wait) { wake.receive() }
        }
    }

    private companion object {
        const val MOST = 32
        val ROLES = listOf(Roles.MIC, Roles.CAMERA, Roles.SCREEN, Roles.SCREEN_AUDIO)
        val SCREENS = setOf(Roles.SCREEN, Roles.SCREEN_AUDIO)
        const val FIRST_S = 210L
        const val RENEWED_S = 270L
        /** Renew with this long still to run, which leaves time to try again. */
        const val RENEW_S = 110L
        /** Leave a device out of new approvals this long before its access ends. */
        const val ACCESS_S = 45L
        const val REPLY_MS = 2500L
        const val REMIND_MS = 800L
        const val SETTLE_MS = 250L
        /** A new place for one person interrupts everybody. Give it at once the
         * first time, then keep somebody waiting longer each time it did not last. */
        val AGAIN_MS = longArrayOf(0, 15_000, 60_000, 240_000, 600_000)
        const val STEADY_MS = 60_000L
    }
}
