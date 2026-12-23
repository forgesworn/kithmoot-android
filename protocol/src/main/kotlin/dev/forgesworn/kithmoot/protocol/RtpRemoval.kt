package dev.forgesworn.kithmoot.protocol

import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.toHex

/** A one-use successor for a participant remaining on the original call.
 * The old authenticated plan bounds the new audience and roles. Neither a
 * signed challenge nor a role claim by itself authorises capture. */
class RtpRemoval internal constructor(
    private val node: NodeRoomRecord,
    private val local: String,
    private val old: RtpPlan,
    private val expires: Long,
    private val presence: () -> RtpPresence?,
    private val removed: () -> Set<String>,
    private val consent: () -> Set<String>,
    private val nowMillis: () -> Long,
    private val monotonic: () -> Long,
    private val current: () -> Boolean,
    private val admit: (RtpDecision) -> SignedRtpCall.Active,
) : AutoCloseable {
    private val started = monotonic()
    private fun remaining() = removed().let { blocked -> old.members.filter { it.participant !in blocked } }
    private val survivors = remaining()
    private val expected = RtpPresence(old.room, old.epoch + 1, old.call, survivors.associate {
        it.device to RtpPresence.Join(it.participant, it.sid, it.join)
    })
    private val used = old.members.flatMap { it.tracks.values }.toSet()
    private val roles = consent().toSet()
    private val tracks = roles.associateWith { Entropy.bytes(16).toHex() }
    private var nonce: String? = null
    private var closed = false

    init {
        require(survivors.size in 2 until old.members.size)
        val allowed = survivors.single { it.device == local }.tracks
        require(roles.isNotEmpty() && allowed.keys.containsAll(roles) &&
            ("screen-audio" !in roles || "screen" in roles))
        checkLive()
    }

    private fun checkLive() {
        check(!closed && current() && monotonic() - started in 0L until 20_000_000_000L &&
            nowMillis() / 1000 < expires && expected == presence() &&
            remaining() == survivors &&
            consent().containsAll(roles))
    }

    fun request(event: NostrEvent, key: ByteArray): NostrEvent {
        try {
            checkLive()
            check(nonce == null && Schnorr.publicKeyHex(key) == local)
            val now = nowMillis() / 1000
            val invite = requireNotNull(readRtpChallenge(node, expected, old.operator, old.serial, roles, event, key, now))
            require(invite.serial == old.serial + 1 && invite.nonce != old.nonce)
            nonce = invite.nonce
            return requestRtpSlots(node, expected, old.operator, invite.serial, invite.nonce, tracks, key, now)
                .also { checkLive() }
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    /** The signed approval is verified again by the serial call owner.
     * Reject even an approved roster if its order, join, publication
     * identities or local source choices diverge from this round. */
    fun accept(decision: RtpDecision): SignedRtpCall.Active {
        try {
            checkLive()
            val plan = decision.plan
            require(plan.room == old.room && plan.call == old.call && plan.epoch == expected.epoch &&
                plan.operator == old.operator && plan.serial == old.serial + 1 && plan.nonce == nonce &&
                decision.permit.expires <= expires && plan.members.size == survivors.size)
            for ((i, member) in plan.members.withIndex()) {
                val previous = survivors[i]
                require(member.copy(tracks = previous.tracks) == previous &&
                    previous.tracks.keys.containsAll(member.tracks.keys) && member.tracks.values.none { it in used })
                if (member.device == local) require(member.tracks == tracks)
            }
            checkLive()
            return admit(decision)
        } finally { close() }
    }

    override fun close() { closed = true; nonce = null }
    override fun toString() = "RtpRemoval(redacted)"
}
