package dev.forgesworn.kithmoot.media

import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.protocol.*
import dev.forgesworn.kithmoot.session.Roles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs

/** What a device's place in a forwarded call needs from its room. */
internal interface ForwardedRoom {
    val node: NodeRoomRecord
    val device: String
    /** This device's own key. Never copied, logged or kept. */
    val key: ByteArray
    /** Who the room shows on this call, or null between keys and whenever
     * this device's own admission is uncertain. */
    fun presence(): RtpPresence?
    /** This join has ended: left, removed, closed, or another call. */
    fun over(): Boolean
    /** True once the room's relay has confirmed it. */
    suspend fun send(event: NostrEvent, current: () -> Boolean): Boolean
}

/** The media keys of one approved audience, held by whoever owns its media. */
internal interface ForwardedKeys {
    /** The member whose keys these are, once they are in use here. */
    fun receive(event: NostrEvent): String?
    /** Whose media this device can open so far. */
    fun heard(): Set<String>
    /** This device's own keys, sealed for one member. */
    fun sealedFor(device: String): NostrEvent?
    /** The same keys sealed afresh, for a member who has not had them. */
    fun sealedAgain(device: String): NostrEvent?
}

/** When to say again that something has not arrived. The relay keeps none of
 * these messages, so one sent while a device reconnects is lost. */
private val CHASE_MS = listOf(2_000L, 5_000L, 12_000L)
private const val UNHEARD_MS = 17_000L
/** The keeper renews well before this much is left. */
private const val UNRENEWED_MS = 80_000L
private const val ASK_MS = 20_000L

/** This device's place in a call that the room's node forwards, for one join.
 *
 * The keeper invites, this device asks for what it wants to publish, and the
 * keeper approves an audience. A later approval replaces the audience at once.
 * A lost message or a relay that comes and goes leaves the present audience
 * alone: the node, the room's roster and the approval's deadline each end it
 * by themselves. Use on one serial dispatcher. */
internal class ForwardedRtpMember(
    private val room: ForwardedRoom, private val calls: SignedRtpCall, private val operator: String,
    private val scope: CoroutineScope,
    /** What this person would publish now. The keeper may allow less. A place
     * for a source turns nothing on. Nothing yet means not ready for a call. */
    private val wants: () -> Set<String>,
    /** The keeper approved a new audience. The previous one has ended. */
    private val onAudience: (SignedRtpCall.Active, RtpPlan) -> ForwardedKeys,
    private val seconds: () -> Long = { System.currentTimeMillis() / 1000 },
    private val monotonic: () -> Long = { System.nanoTime() / 1_000_000 },
) : AutoCloseable {
    private class Round(val serial: Long, val nonce: String, val epoch: Long)
    private class Asked(val round: Round, val tracks: Map<String, String>, val until: Long)
    private class Audience(val approval: SignedRtpCall.Active, val plan: RtpPlan, val round: Round, val keys: ForwardedKeys)

    private var closed = false
    private var epoch = requireNotNull(room.presence()).epoch
    /** The latest round that this device has a place in. */
    @Volatile var serial = 0L
        private set
    private var asked: Asked? = null
    private var last: Round? = null
    /** An invitation that came before this device was ready to answer. */
    private var offered: Pair<Round, Set<String>>? = null
    private var current: Audience? = null
    private var waiting: RtpDecision? = null
    private var ahead: NostrEvent? = null
    /** Media keys for the audience that is being approved, ahead of its approval. */
    private val early = mutableMapOf<String, List<NostrEvent>>()
    /** What came while the room was between keys. */
    private val unread = ArrayDeque<NostrEvent>()
    private val repeated = mutableMapOf<String, Long>()
    private val jobs = mutableSetOf<Job>()
    private var chasing: Job? = null

    private fun later(block: suspend CoroutineScope.() -> Unit): Job =
        scope.launch(block = block).also { job -> jobs += job; job.invokeOnCompletion { scope.launch { jobs -= job } } }

    override fun close() {
        if (closed) return
        closed = true
        chasing?.cancel()
        jobs.toList().forEach { it.cancel() }
        current?.approval?.close()
        calls.close()
        current = null; asked = null; waiting = null; ahead = null; offered = null
        early.clear(); unread.clear()
    }

    private fun live(): Boolean {
        if (closed) return false
        // Removed: the node has already cut this device off. Stop here too.
        if (room.over()) { close(); return false }
        val now = room.presence() ?: return false
        if (now.epoch != epoch) {
            // Somebody was removed or the room's key moved on. Nothing asked
            // for or approved before that applies now.
            epoch = now.epoch
            asked = null; waiting = null; last = null; offered = null
            early.clear()
            current?.approval?.close()
            ahead?.let(unread::add)
            ahead = null
        }
        return true
    }

    /** The room changed: somebody came or went, or its key moved on. */
    fun changed() {
        if (!live()) return
        while (unread.isNotEmpty() && !closed) handle(unread.removeFirst())
        open()
    }

    private fun send(event: NostrEvent, allowed: () -> Boolean) {
        later {
            for (attempt in 1..3) {
                if (!allowed()) return@later
                // The reader keeps one copy.
                if (runCatching { room.send(event, allowed) }.getOrDefault(false)) return@later
                delay(attempt * 400L)
            }
        }
    }

    private fun ask(round: Round, roles: Set<String>): Boolean {
        val chosen = wants().filter { it in roles }.toSet().let { if (Roles.SCREEN in it) it else it - Roles.SCREEN_AUDIO }
        if (chosen.isEmpty()) return false
        offered = null
        val request = Asked(round, chosen.associateWith { Entropy.bytes(16).toHex() }, monotonic() + ASK_MS)
        asked = request
        val pending = { live() && asked === request }
        say(round, request.tracks, pending)
        for (ms in CHASE_MS.take(2)) later { delay(ms); if (pending()) say(round, request.tracks, pending) }
        return true
    }

    /** Tell the keeper, or one other member, what this device is to publish.
     * They may have it even if the relay's receipt was lost. */
    private fun say(round: Round, tracks: Map<String, String>, allowed: () -> Boolean, to: String = room.node.authority) {
        val presence = room.presence()?.takeIf { it.epoch == round.epoch } ?: return
        val event = runCatching {
            requestRtpSlots(room.node, presence, operator, round.serial, round.nonce, tracks, room.key, seconds(), to)
        }.getOrNull() ?: return
        send(event, allowed)
    }

    private fun stillIn(audience: Audience) = live() && current === audience && audience.approval.current()

    /** Ask each person whose media key has not come for it, and the keeper
     * for a renewal that should be here by now. */
    private fun chase(audience: Audience) {
        chasing?.cancel()
        val from = monotonic()
        val tracks = audience.plan.members.single { it.device == room.device }.tracks
        val everybody = audience.plan.members.map { it.device }.toSet() - room.device
        chasing = later {
            var step = 0
            var renewal = Long.MIN_VALUE / 2
            var gaveUp = false
            while (isActive) {
                delay(500)
                if (closed || current !== audience) return@later
                // Between keys. The room says when that is over.
                if (!stillIn(audience)) continue
                val at = monotonic()
                if (step < CHASE_MS.size && at - from >= CHASE_MS[step]) {
                    step++
                    for (device in everybody - audience.keys.heard()) say(audience.round, tracks, { stillIn(audience) }, device)
                }
                // Nothing else will bring it. Start again with everybody's new keys.
                if (!gaveUp && at - from >= UNHEARD_MS) {
                    gaveUp = true
                    if (!audience.keys.heard().containsAll(everybody)) ask(audience.round, RtpRoles)
                }
                if (audience.approval.remainingMillis() < UNRENEWED_MS && at - renewal >= 20_000) {
                    renewal = at
                    say(audience.round, tracks, { stillIn(audience) })
                }
            }
        }
    }

    /** Somebody in this audience has not had this device's keys. */
    private fun repeat(event: NostrEvent): Boolean {
        val audience = current?.takeIf { it.approval.current() } ?: return false
        val said = readRtpRepeat(room.node, event, room.key, seconds()) ?: return false
        val member = audience.plan.members.singleOrNull { it.device == said.device } ?: return true
        val at = monotonic()
        if (said.serial != audience.round.serial || said.nonce != audience.round.nonce || said.join != member.join ||
            said.tracks != member.tracks || at - (repeated[said.device] ?: (Long.MIN_VALUE / 2)) < 1_500) return true
        val keys = audience.keys.sealedAgain(said.device) ?: return true
        repeated[said.device] = at
        send(keys) { stillIn(audience) }
        return true
    }

    private fun invited(event: NostrEvent): Boolean {
        val here = room.presence() ?: return false
        fun read(at: RtpPresence) = readRtpChallenge(room.node, at, operator, maxOf(serial, asked?.round?.serial ?: 0), null,
            event, room.key, seconds())
        val next = read(here)
        if (next == null) {
            // The keeper moves to a new key before anybody else has seen it.
            if (read(here.copy(epoch = here.epoch + 1)) == null) return false
            ahead = event
            return true
        }
        val round = Round(next.serial, next.nonce, here.epoch)
        if (abs(seconds() - next.createdAt) <= 20 && !ask(round, next.roles)) offered = round to next.roles
        return true
    }

    private fun decided(event: NostrEvent): Boolean {
        val decision = readRtpDecision(room.node, event, room.key, seconds()) ?: return false
        val plan = decision.plan
        val here = room.presence()?.devices?.get(room.device) ?: return true
        val mine = plan.members.singleOrNull { it.device == room.device } ?: return true
        if (plan.call != room.presence()?.call || plan.epoch != epoch || mine.join != here.join || mine.sid != here.sid) return true
        val now = current
        if (now != null && now.approval.binding == decision.digest && now.approval.current()) { now.approval.renew(decision.permit); return true }
        if (plan.serial <= serial) return true
        // The node has already ended the previous audience.
        serial = plan.serial
        last = Round(plan.serial, plan.nonce, plan.epoch)
        now?.approval?.close()
        waiting = null
        val wanted = asked
        if (wanted != null && wanted.round.serial > plan.serial) return true
        asked = null
        // It cannot authorise anything this device did not ask to publish.
        if (wanted == null || wanted.round.serial != plan.serial || wanted.round.nonce != plan.nonce ||
            monotonic() >= wanted.until || wanted.tracks != mine.tracks) { early.clear(); return true }
        waiting = decision
        open()
        return true
    }

    /** Wait until this device has also heard that everybody in the audience
     * is here. The keeper can hear it first. */
    private fun open() {
        val decision = waiting ?: return
        val plan = decision.plan
        if (!live() || waiting !== decision || room.presence()?.shows(plan.roster()) != true) return
        waiting = null
        val audience = try {
            val approval = calls.open(plan, decision.permit, operator)
            try { Audience(approval, plan, checkNotNull(last), onAudience(approval, plan)) }
            catch (failure: Throwable) { approval.close(); throw failure }
        } catch (_: Exception) { current = null; early.clear(); return }
        current = audience
        repeated.clear()
        val held = early.values.flatten()
        early.clear()
        for (event in held) if (audience.approval.current()) audience.keys.receive(event)
        for (device in plan.members.map { it.device } - room.device)
            audience.keys.sealedFor(device)?.let { event -> send(event) { stillIn(audience) } }
        chase(audience)
    }

    fun receive(event: NostrEvent) {
        if (event.kind != KIND_SIGNAL_WRAP || closed) return
        if (!live()) {
            if (closed) return
            // The room's key is moving on. Read it when that is done.
            if (unread.size >= 32) unread.removeFirst()
            unread.addLast(event)
            return
        }
        handle(event)
    }

    private fun handle(event: NostrEvent) {
        val audience = current?.takeIf { it.approval.current() }
        if (audience != null && audience.keys.receive(event) != null) return
        if (decided(event) || invited(event) || repeat(event) || asked == null && waiting == null) return
        val (from, _) = rtpGrantSender(event, room.key, room.node.room, seconds()) ?: return
        // Perhaps ahead of the room showing who sent it, too. Only the
        // approval says whose is of any use.
        if (from == room.device) return
        val list = early[from].orEmpty()
        if (list.any { it.id == event.id }) return
        if (from !in early && early.size >= EARLY_PEOPLE) {
            // Anybody in the room can send one. People on the call come first.
            val shown = room.presence()?.devices?.keys.orEmpty()
            early.remove(early.keys.firstOrNull { it !in shown }?.takeIf { from in shown } ?: return)
        }
        early[from] = (list + event).takeLast(4)
    }

    /** This device is ready now, or its connection cannot be used any more.
     * Ask the keeper for a new place, by asking for new publications in the
     * round it last heard of. False if there is nothing to refer to: wait to
     * be invited. */
    fun again(): Boolean {
        if (!live()) return false
        val request = asked
        // An answer is still due.
        if (waiting != null || request != null && monotonic() < request.until - ASK_MS / 2) return true
        offered?.let { (round, roles) -> return ask(round, roles) }
        val round = request?.round ?: last ?: return false
        return ask(round, RtpRoles)
    }

    val approved: Boolean get() = !closed && current?.approval?.current() == true

    private companion object {
        val RtpRoles = setOf(Roles.MIC, Roles.CAMERA, Roles.SCREEN, Roles.SCREEN_AUDIO)
        const val EARLY_PEOPLE = 31
    }
}
