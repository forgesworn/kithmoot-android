package dev.forgesworn.kithmoot.protocol

import dev.forgesworn.kithmoot.crypto.Digests
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.hexToBytes
import dev.forgesworn.kithmoot.crypto.toHex
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray

/** Private keeper decision. The operator never receives the signed roster. */
data class RtpEndpoint(
    val device: String, val participant: String, val sid: String, val join: String,
    val profile: String, val tracks: Map<String, String>,
) {
    override fun toString() = "RtpEndpoint(redacted)"
}

data class RtpPlan(
    val room: String, val call: String, val epoch: Long, val operator: String,
    val serial: Long, val nonce: String, val members: List<RtpEndpoint>,
) {
    override fun toString() = "RtpPlan(redacted)"
}

/** What the room has to show for this plan to hold. */
fun RtpPlan.roster() = RtpPresence(room, epoch, call, members.associate { it.device to RtpPresence.Join(it.participant, it.sid, it.join) })

data class RtpPermit(val issued: Long, val expires: Long, val signature: String) {
    override fun toString() = "RtpPermit(redacted)"
}

/** The caller pins the node from the room before reading any call instructions. */
object RtpAdmission {
    internal val order = listOf("mic", "camera", "screen", "screen-audio")
    private val sid = Regex("[0-9a-f]{8}")
    private val signature = Regex("[0-9a-f]{128}")

    internal fun checkEndpoint(m: RtpEndpoint, operator: String, publications: MutableSet<String>) {
        require(NodeWire.key.matches(m.device) && m.device != operator &&
            NodeWire.key.matches(m.participant) && m.participant != operator && sid.matches(m.sid) &&
            NodeWire.operation.matches(m.join) && m.profile == "signed-rtp-v1")
        require(m.tracks.size in 1..4 && m.tracks.all { (role, id) ->
            role in order && NodeWire.operation.matches(id) && publications.add(id)
        })
        require("screen-audio" !in m.tracks || "screen" in m.tracks)
    }

    private fun digest(node: NodeRoomRecord, plan: RtpPlan, issued: Long, expires: Long, now: Long): String {
        require(NodeWire.integer(issued) && NodeWire.integer(expires) && NodeWire.integer(now) &&
            issued <= now + 30 && expires > issued && expires - issued <= 300 && expires > now)
        val record = requireNotNull(NodeRooms.read(node.wire, now, node.authority))
        require(record.authority == node.authority && record.event.id == node.event.id && record.room == node.room && record.room == plan.room &&
            expires <= (record.endsAt ?: Long.MAX_VALUE) && issued >= record.event.createdAt - 30)
        require(NodeWire.key.matches(plan.operator) && plan.operator != record.authority && NodeWire.operation.matches(plan.call) &&
            plan.epoch in 0..Int.MAX_VALUE.toLong() && NodeWire.integer(plan.serial) && plan.serial > 0 &&
            NodeWire.operation.matches(plan.nonce) && plan.members.size in 2..32)
        val devices = mutableSetOf<String>()
        val publications = mutableSetOf<String>()
        var presenters = 0
        val rows = buildJsonArray {
            for (m in plan.members.sortedBy { it.device }) {
                require(devices.add(m.device))
                checkEndpoint(m, plan.operator, publications)
                if ("screen" in m.tracks) require(++presenters <= 2)
                add(buildJsonArray {
                    add(m.device); add(m.participant); add(m.sid); add(m.join); add(m.profile)
                    for (role in order) add(m.tracks[role] ?: "")
                })
            }
        }
        val encoded = buildJsonArray {
            add("kithmoot/rtp/plan/v1"); add(record.event.id); add(record.room); add(plan.call); add(plan.epoch)
            add(plan.operator); add("relay"); add(plan.serial); add(plan.nonce); add(rows)
        }
        return Digests.sha256(encoded.toString().encodeToByteArray()).toHex()
    }

    private fun message(digest: String, issued: Long, expires: Long) = Digests.sha256(buildJsonArray {
        add("kithmoot/rtp/permit/v1"); add(digest); add(issued); add(expires)
    }.toString().encodeToByteArray())

    fun sign(node: NodeRoomRecord, plan: RtpPlan, authority: ByteArray, issued: Long, expires: Long): RtpPermit {
        require(Schnorr.publicKeyHex(authority) == node.authority)
        val digest = digest(node, plan, issued, expires, issued)
        return RtpPermit(issued, expires, Schnorr.sign(message(digest, issued, expires), authority).toHex())
    }

    /** Public per-generation routing label. Keep the underlying join private. */
    fun routingLabel(digest: String, device: String, join: String): String {
        require(NodeWire.key.matches(digest) && NodeWire.key.matches(device) && NodeWire.operation.matches(join))
        return Digests.sha256(buildJsonArray {
            add("kithmoot/rtp/route/v1"); add(digest); add(device); add(join)
        }.toString().encodeToByteArray()).toHex()
    }

    /** Use the offer retained locally after gathering, including line endings. */
    fun verifyAnswer(operator: String, digest: String, label: String, offer: String, answer: String, proof: String): Boolean =
        runCatching {
            require(NodeWire.key.matches(operator) && NodeWire.key.matches(digest) &&
                NodeWire.key.matches(label) && signature.matches(proof))
            require(offer.length in 1..1_048_576 && answer.length in 1..1_048_576)
            val message = buildJsonArray {
                add("kithmoot/rtp/answer/v1"); add(digest); add(label)
                add(Digests.sha256(offer.encodeToByteArray()).toHex())
                add(Digests.sha256(answer.encodeToByteArray()).toHex())
            }
            Schnorr.verify(proof.hexToBytes(), Digests.sha256(message.toString().encodeToByteArray()), operator.hexToBytes())
        }.getOrDefault(false)

    fun verify(node: NodeRoomRecord, plan: RtpPlan, permit: RtpPermit, now: Long): String {
        require(signature.matches(permit.signature))
        val digest = digest(node, plan, permit.issued, permit.expires, now)
        require(Schnorr.verify(permit.signature.hexToBytes(), message(digest, permit.issued, permit.expires),
            node.authority.hexToBytes()))
        return digest
    }
}

/** Current verified call roster, including this phone. Exclude other calls.
 * Return no view if admission, node access, epoch or profile is uncertain. */
data class RtpPresence(val room: String, val epoch: Long, val call: String, val devices: Map<String, Join>) {
    data class Join(val participant: String, val sid: String, val join: String) {
        override fun toString() = "Join(redacted)"
    }
    /** Whether this roster has everybody in [approved], on the same join.
     * Say nothing about anybody who has since come: they hold no key and no
     * place at the forwarder until the keeper approves an audience with them. */
    fun shows(approved: RtpPresence): Boolean = room == approved.room && epoch == approved.epoch && call == approved.call &&
        approved.devices.all { (device, join) -> devices[device] == join }
    override fun toString() = "RtpPresence(redacted)"
}

/** One live call join on the serial call executor, across route changes. */
class SignedRtpCall(
    private val node: NodeRoomRecord,
    private val local: String,
    private val presence: () -> RtpPresence?,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val monotonic: () -> Long = System::nanoTime,
) : AutoCloseable {
    private val initial = requireNotNull(presence())
    private val join = requireNotNull(initial.devices[local])
    private var serial = 0L
    private var active: Active? = null
    private var changing = false
    private var closed = false

    init { require(initial.room == node.room) }

    fun open(plan: RtpPlan, permit: RtpPermit, connectedOperator: String): Active {
        check(!closed && !changing)
        changing = true
        try {
            require(plan.members.size in 2..32)
            val snapshot = plan.copy(members = plan.members.map { it.copy(tracks = it.tracks.toMap()) })
            val digest = RtpAdmission.verify(node, snapshot, permit, nowMillis() / 1000)
            require(snapshot.call == initial.call && snapshot.serial > serial)
            if (runCatching { presence()?.epoch }.getOrNull() != snapshot.epoch) {
                active?.current()
                throw IllegalArgumentException("RTP epoch unavailable")
            }
            serial = snapshot.serial
            active?.close()
            check(!closed && snapshot.operator == connectedOperator)
            val next = Active(snapshot, digest, permit.expires)
            active = next
            check(next.current())
            return next
        } finally { changing = false }
    }

    inner class Active internal constructor(private val plan: RtpPlan, private val digest: String, expires: Long) : AutoCloseable {
        private val expected = plan.roster()
        val nodeId = node.event.id
        val binding get() = digest
        val label = RtpAdmission.routingLabel(digest, local, join.join)
        fun authenticate(offer: String, answer: String, proof: String): Boolean {
            if (current() && RtpAdmission.verifyAnswer(plan.operator, digest, label, offer, answer, proof)) return true
            close()
            return false
        }
        val audience = ForwardedAudience(plan.room, plan.call, plan.epoch, digest.take(32),
            plan.members.map { ForwardedAudience.Member(it.device, it.join) }, local, ForwardedAudience.Profile.RTP)
        /** Never play one's own microphone back through a sibling device. */
        val ownDevices get() = plan.members.filter { it.participant == join.participant }.map { it.device }.toSet()
        val tracks get() = plan.members.associate { it.device to it.tracks.toMap() }
        var expiresAt = expires
            private set
        private fun deadline() = monotonic() + (expiresAt * 1000 - nowMillis()).coerceIn(0, 300_000) * 1_000_000L
        private var until = deadline()
        private var stop: (() -> Unit)? = null
        fun remainingMillis() = minOf((until - monotonic()) / 1_000_000, expiresAt * 1000 - nowMillis()).coerceAtLeast(0)
        fun current(): Boolean {
            if (!closed && active === this && expected.devices[local] == join && remainingMillis() > 0 &&
                runCatching { shownBy(presence()) }.getOrDefault(false)) return true
            close()
            return false
        }
        /** The room audio controller must use this exact device and generation. */
        fun admits(device: String, snapshot: RtpPresence): Boolean =
            device == local && shownBy(snapshot) && current()
        /** Compares only, so it is safe under the session's or relay's lock. */
        fun shownBy(snapshot: RtpPresence?): Boolean = snapshot != null && snapshot.shows(expected)

        fun renew(permit: RtpPermit): Boolean {
            if (!current() || permit.expires <= expiresAt) return false
            check(RtpAdmission.verify(node, plan, permit, nowMillis() / 1000) == digest)
            if (!current()) return false
            expiresAt = permit.expires
            until = deadline()
            return current()
        }
        private var recoveryArmed = false

        /** Only the last drained owner can answer one removal invitation.
         * A fresh role choice is required even after successful negotiation. */
        fun afterRemoval(removed: () -> Set<String>, consent: () -> Set<String>): RtpRemoval {
            fun available() = !closed && !changing && active == null && !recoveryArmed &&
                serial == plan.serial && remainingMillis() > 0
            check(available())
            val next = RtpRemoval(node, local, plan, expiresAt, presence, removed, consent, nowMillis, monotonic,
                current = { !closed && !changing && active == null && serial == plan.serial && remainingMillis() > 0 },
                admit = { decision -> open(decision.plan, decision.permit, plan.operator) })
            check(available())
            recoveryArmed = true
            return next
        }

        fun onRetire(action: () -> Unit) {
            check(current() && stop == null)
            stop = action
        }
        override fun close() {
            if (active === this) active = null
            val action = stop
            stop = null
            action?.invoke()
        }
    }

    override fun close() {
        closed = true
        active?.close()
    }
}
