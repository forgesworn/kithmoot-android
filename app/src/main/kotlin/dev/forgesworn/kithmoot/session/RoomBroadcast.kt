package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.crypto.Digests
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.hexToBytes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal enum class BroadcastChannel(val wire: String, val ttl: Long?) {
    STUDIO("call-studio", null),
    PREPARATION("broadcast-preparation", 300),
    LIVE("broadcast-live", 16),
}

internal data class BroadcastEndpoint(val participant: String, val device: String, val join: String)
internal data class BroadcastAttendance(
    val epochId: String, val epoch: Int, val call: String, val meeting: Long, val me: BroadcastEndpoint,
)
internal data class BroadcastRoom(
    val attendance: BroadcastAttendance,
    val endpoints: Map<String, BroadcastEndpoint>,
    val names: Map<String, String>,
)

data class BroadcastGuestNotice(
    val offer: String,
    val producer: String,
    val url: String,
    val audioOnly: Boolean,
    val live: Boolean,
    val choice: Choice,
) {
    enum class Choice { ASK, ALLOWED, PRIVATE }
}

private data class Destination(val url: String, val audioOnly: Boolean)
private data class Request(
    val offer: String, val producer: BroadcastEndpoint, val destination: Destination, val revision: Long,
)
private data class Live(val request: Request, val run: String, val expiresAt: Long)
private data class ReceivedMessage(val message: ChatMessage, val body: JsonObject)
private data class ScopedMessage(val message: ChatMessage, val body: JsonObject, val sender: BroadcastEndpoint) {
    val operation: String? get() = body.string("op")
}
private data class StudioRoles(val revision: Long, val signature: String, val producers: Set<String>)

/** An approval can only originate from a tap in this instance. Relay history
 * can restore a warning or a withdrawal, but cannot grant a device lease. */
internal class RoomBroadcastGuest(
    private val roomId: String,
    private val authority: String,
    private val readRoom: () -> BroadcastRoom?,
    private val subscribe: (BroadcastAttendance) -> Flow<Pair<BroadcastChannel, ChatMessage>>,
    private val publish: suspend (BroadcastAttendance, BroadcastChannel, String, () -> Boolean) -> Boolean,
    private val nowMs: () -> Long,
) {
    private val lock = Any()
    private val messages = mutableMapOf<BroadcastChannel, MutableList<ReceivedMessage>>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val mutableNotice = MutableStateFlow<BroadcastGuestNotice?>(null)
    val notice: StateFlow<BroadcastGuestNotice?> = mutableNotice.asStateFlow()
    private var binding: BroadcastAttendance? = null
    private var roles: StudioRoles? = null
    private var request: Request? = null
    private var live: Live? = null
    private var approval: Approval? = null
    private var declined: String? = null
    private var pending: Any? = null
    private var pendingAllow: Request? = null

    // The transport may check this from its own socket thread.
    @Volatile private var writePermit: Any? = null
    private data class Approval(val request: Request, var run: Live? = null, var renewedAt: Long? = null)

    suspend fun watch() = coroutineScope {
        var subscription: Job? = null
        var renewal: Job? = null
        try {
            while (isActive) {
                val room = readRoom()
                val attendance = room?.attendance
                if (attendance != binding || (attendance != null && subscription?.isActive != true)) {
                    subscription?.cancelAndJoin()
                    synchronized(lock) {
                        retireApproval()
                        if (writePermit === pending) writePermit = null
                        pending = null
                        pendingAllow = null
                        if (attendance != binding) {
                            messages.clear()
                            roles = null
                            binding = attendance
                        }
                        request = null
                        live = null
                    }
                    subscription = attendance?.let { current -> launch {
                        try {
                            subscribe(current).collect { (channel, message) ->
                                synchronized(lock) {
                                    if (binding == current) receive(channel, message, current)
                                }
                                wake.trySend(Unit)
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            // The next clock tick reopens a failed subscription.
                        }
                    } }
                }
                val next = synchronized(lock) {
                    refresh(room?.takeIf { subscription?.isActive == true })
                    val approved = approval
                    val run = approved?.run
                    val now = nowMs()
                    val last = approved?.renewedAt
                    if (run != null && last?.let { now - it >= 5_000 } != false && renewal?.isActive != true) {
                        approved.renewedAt = now
                        Triple(checkNotNull(attendance), run, approved)
                    } else null
                }
                if (next != null) {
                    val (current, run, permission) = next
                    renewal = launch {
                        if (!send(current, BroadcastChannel.LIVE, response(current, "renew", run.request.offer, run.run)) {
                                writePermit === permission && nowMs() < run.expiresAt
                            }) {
                            synchronized(lock) {
                                // A confirmed first lease is required before any feed can include this device.
                                // Give a dropped write another chance while the producer's lease is fresh.
                                if (approval === permission) permission.renewedAt = nowMs() - 4_000
                            }
                        }
                    }
                }
                withTimeoutOrNull(if (attendance == null) 1_500 else 500) { wake.receive() }
            }
        } finally {
            synchronized(lock) {
                retireApproval()
                if (writePermit === pending) writePermit = null
                pending = null
                pendingAllow = null
                mutableNotice.value = null
            }
            subscription?.cancel()
            renewal?.cancel()
        }
    }

    fun retire() {
        synchronized(lock) {
            retireApproval()
            pendingAllow?.let { declined = it.offer }
            pending = null
            pendingAllow = null
            writePermit = null
            mutableNotice.value = null
        }
        wake.trySend(Unit)
    }

    suspend fun answer(offer: String, allow: Boolean): Boolean {
        val room = readRoom() ?: return false
        val attendance = room.attendance
        val (request, run, attempt) = synchronized(lock) {
            refresh(room)
            val current = live?.request ?: request
            if (binding != attendance || current?.offer != offer ||
                (pending != null && (allow || pendingAllow?.offer != offer))) return false
            val existing = approval
            if (allow && (live != null || existing != null || declined == offer)) return false
            if (!allow && live != null && existing?.request != current) return false
            val run = existing?.run ?: live
            clearApproval()
            if (!allow) declined = offer
            val attempt = Any()
            pending = attempt
            pendingAllow = current.takeIf { allow }
            writePermit = attempt
            refresh(room)
            Triple(current, run, attempt)
        }
        val channel = if (run == null) BroadcastChannel.PREPARATION else BroadcastChannel.LIVE
        val op = when {
            allow -> "allow"
            run != null -> "withdraw"
            else -> "private"
        }
        val sent = try {
            send(attendance, channel, response(attendance, op, offer, run?.run)) { writePermit === attempt }
        } catch (cancelled: CancellationException) {
            synchronized(lock) {
                if (pending === attempt) {
                    pending = null
                    pendingAllow = null
                }
                if (writePermit === attempt) writePermit = null
            }
            throw cancelled
        }
        val latest = readRoom()
        synchronized(lock) {
            if (pending !== attempt) return false
            pending = null
            pendingAllow = null
            writePermit = null
            refresh(latest)
            val current = latest?.attendance == attendance && binding == attendance && this.request == request
            if (allow && sent && current && declined != offer) {
                val onAir = live
                if (onAir == null || onAir.request == request) {
                    approval = Approval(request, run = onAir).also { writePermit = it }
                    refresh(latest)
                    wake.trySend(Unit)
                    return true
                }
            }
            return !allow && sent
        }
    }

    private suspend fun send(
        attendance: BroadcastAttendance, channel: BroadcastChannel, body: String, allowed: () -> Boolean,
    ): Boolean = try {
        publish(attendance, channel, body, allowed)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

    private fun clearApproval() {
        if (writePermit === approval) writePermit = null
        approval = null
    }

    private fun retireApproval() {
        approval?.let { declined = it.request.offer }
        clearApproval()
    }

    private fun receive(channel: BroadcastChannel, message: ChatMessage, attendance: BroadcastAttendance) {
        val now = nowMs()
        if (channel == BroadcastChannel.STUDIO) {
            val incoming = readRoles(message, attendance, now, roomId, authority) ?: return
            val before = roles
            if (before == null || incoming.revision > before.revision ||
                (incoming.revision == before.revision && incoming.signature > before.signature)) roles = incoming
            return
        }
        if (!token.matches(message.id) || message.body.length > 512 || !fresh(message, channel, now)) return
        val body = parse(message.body) ?: return
        if (body.string("call") != attendance.call || body.integer("epoch") != attendance.epoch.toLong()) return
        val held = messages.getOrPut(channel) { mutableListOf() }
        if (held.any { it.message.id == message.id && it.message.device == message.device }) return
        held.removeAll { !fresh(it.message, channel, now) }
        held.add(ReceivedMessage(message, body))
        held.sortWith(compareByDescending<ReceivedMessage> { it.message.millis }.thenByDescending { it.message.id })
        if (held.size > 256) held.removeAt(held.lastIndex)
    }

    private fun refresh(room: BroadcastRoom?) {
        val now = nowMs()
        val policy = roles
        if (room == null || room.attendance != binding || policy == null) {
            retireApproval()
            if (writePermit === pending) writePermit = null
            request = null
            live = null
            mutableNotice.value = null
            return
        }
        val prep = entries(BroadcastChannel.PREPARATION, room, now)
        for (message in prep) {
            if (message.operation == "private" && message.sender == room.attendance.me && message.body.size == 5) {
                val mine = message.body.string("offer")
                if (mine == request?.offer || mine == approval?.request?.offer) declined = mine
            }
        }
        request = prep.firstNotNullOfOrNull { entry ->
            val candidate = verifiedRequest(entry, policy, room, "offer", 7, entry.message.id)
            candidate?.takeUnless { prep.any { item -> item.operation == "cancel" &&
                item.body.size == 5 && item.body.string("offer") == candidate.offer && item.sender == candidate.producer } }
        }
        if (request?.offer != declined && request?.offer != null &&
            prep.any { it.operation == "private" && it.sender == room.attendance.me && it.body.size == 5 &&
                it.body.string("offer") == request?.offer }) declined = request?.offer
        val liveEntries = entries(BroadcastChannel.LIVE, room, now)
        live = liveEntries.firstNotNullOfOrNull { entry ->
            val offer = entry.body.string("offer")?.takeIf(token::matches) ?: return@firstNotNullOfOrNull null
            val run = entry.body.string("run")?.takeIf(token::matches) ?: return@firstNotNullOfOrNull null
            val candidate = verifiedRequest(entry, policy, room, "live", 9, offer) ?: return@firstNotNullOfOrNull null
            if (liveEntries.any { it.operation == "end" && it.body.size == 6 && it.sender == candidate.producer &&
                    it.body.string("offer") == offer && it.body.string("run") == run }) null
            else Live(candidate, run, entry.message.millis + 16_000)
        }
        val onAir = live
        approval?.let { approved ->
            val previous = approved.run
            val withdrawn = onAir != null && liveEntries.any { it.operation == "withdraw" && it.body.size == 6 &&
                it.sender == room.attendance.me && it.body.string("offer") == onAir.request.offer && it.body.string("run") == onAir.run }
            val cancelled = prep.any { it.operation == "cancel" && it.body.size == 5 &&
                it.sender == approved.request.producer && it.body.string("offer") == approved.request.offer }
            if (approved.request.offer == declined || withdrawn || cancelled || approved.request.revision != policy.revision ||
                room.endpoints[approved.request.producer.device] != approved.request.producer ||
                (request != approved.request && onAir?.request != approved.request) ||
                (onAir != null && onAir.request != approved.request) ||
                (previous != null && (now >= previous.expiresAt || onAir?.run != previous.run))) {
                // Never resume a retired run from out-of-order heartbeat history.
                retireApproval()
            } else if (onAir != null) approved.run = onAir
        }
        val shown = onAir?.request ?: request
        if (writePermit === pending && (shown == null || pendingAllow?.let { it != shown || it.offer == declined } == true)) {
            writePermit = null
        }
        mutableNotice.value = shown?.let {
            BroadcastGuestNotice(it.offer, room.names[it.producer.participant] ?: it.producer.participant.take(12),
                it.destination.url, it.destination.audioOnly, onAir != null, when {
                    approval?.request == it -> BroadcastGuestNotice.Choice.ALLOWED
                    onAir != null || declined == it.offer -> BroadcastGuestNotice.Choice.PRIVATE
                    else -> BroadcastGuestNotice.Choice.ASK
                })
        }
    }

    private fun entries(channel: BroadcastChannel, room: BroadcastRoom, now: Long) =
        messages[channel].orEmpty().mapNotNull { (message, body) ->
            if (!fresh(message, channel, now)) return@mapNotNull null
            val sender = room.endpoints[message.device] ?: return@mapNotNull null
            if (sender.participant != message.participant || sender.join != body.string("join")) null
            else ScopedMessage(message, body, sender)
        }
}

private val token = Regex("[0-9a-f]{32}")
private val pubkey = Regex("[0-9a-f]{64}")
private val signature = Regex("[0-9a-f]{128}")
private val youtube = Regex("UC[A-Za-z0-9_-]{22}")
private val xSpace = Regex("https://x\\.com/i/spaces/[A-Za-z0-9]{1,64}")
private val producerRoles = setOf("admin", "host", "co-host")
private val studioRoles = producerRoles + "moderator"
private val roomScope = "0".repeat(32)
private val ChatMessage.millis: Long get() = sentAtMs ?: sentAt * 1000

private fun parse(body: String): JsonObject? = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull()
private fun JsonElement?.string(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
private fun JsonObject.string(key: String): String? = get(key).string()
private fun JsonObject.integer(key: String): Long? = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }
    ?.content?.toLongOrNull()?.takeIf { it in 0..9_007_199_254_740_991 }

private fun fresh(message: ChatMessage, channel: BroadcastChannel, now: Long): Boolean =
    if (channel == BroadcastChannel.LIVE) message.millis in (now - 15_999)..(now + 3_000)
    else message.sentAt in (now / 1000 - 299)..(now / 1000 + 5)

private fun verifiedRequest(
    entry: ScopedMessage, policy: StudioRoles, room: BroadcastRoom, operation: String, size: Int, offer: String,
): Request? {
    val body = entry.body
    if (entry.operation != operation || body.size != size || policy.revision <= 0 ||
        entry.sender.participant !in policy.producers || body.integer("roleRevision") != policy.revision ||
        body.integer("meetingVersion") != room.attendance.meeting) return null
    val destination = when {
        "youtubeChannel" !in body -> body.string("xSpace")?.takeIf(xSpace::matches)?.let { Destination(it, true) }
        "xSpace" !in body -> body.string("youtubeChannel")?.takeIf(youtube::matches)
            ?.let { Destination("https://www.youtube.com/channel/$it", false) }
        else -> null
    } ?: return null
    return Request(offer, entry.sender, destination, policy.revision)
}

private fun readRoles(message: ChatMessage, attendance: BroadcastAttendance, now: Long, room: String, authority: String): StudioRoles? {
    if (message.body.length > 4096 || message.sentAt > now / 1000 + 5) return null
    val body = parse(message.body) ?: return null
    if (body.size != 7 || body.string("op") != "studio-roles" || body.string("call") != roomScope ||
        body.integer("epoch") != attendance.epoch.toLong()) return null
    val owner = body.string("owner")?.takeIf(pubkey::matches) ?: return null
    val revision = body.integer("revision")?.takeIf { it <= (message.sentAt + 6) * 1000 } ?: return null
    val sig = body.string("sig")?.takeIf(signature::matches) ?: return null
    val roles = (body["roles"] as? JsonArray)?.takeIf { it.size <= 20 } ?: return null
    val producers = mutableSetOf(owner)
    var previous = ""
    for (value in roles) {
        val pair = (value as? JsonArray)?.takeIf { it.size == 2 } ?: return null
        val participant = pair[0].string()?.takeIf { pubkey.matches(it) && it != owner && it > previous } ?: return null
        val role = pair[1].string()?.takeIf { it in studioRoles } ?: return null
        if (role in producerRoles) producers.add(participant)
        previous = participant
    }
    val preimage = JsonArray(listOf(JsonPrimitive("kithmoot/v1/call-studio-roles"), JsonPrimitive(room),
        JsonPrimitive(roomScope), JsonPrimitive(attendance.epoch), JsonPrimitive(owner), JsonPrimitive(revision), roles))
    val verified = Schnorr.verify(sig.hexToBytes(), Digests.sha256(preimage.toString().encodeToByteArray()), authority.hexToBytes())
    return if (verified) StudioRoles(revision, sig, producers) else null
}

private fun response(attendance: BroadcastAttendance, op: String, offer: String, run: String?) = buildJsonObject {
    put("call", attendance.call)
    put("epoch", attendance.epoch)
    put("join", attendance.me.join)
    put("op", op)
    put("offer", offer)
    run?.let { put("run", it) }
}.toString()
