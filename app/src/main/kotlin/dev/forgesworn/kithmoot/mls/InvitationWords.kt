package dev.forgesworn.kithmoot.mls

import dev.forgesworn.kithmoot.crypto.Digests
import dev.forgesworn.kithmoot.crypto.hexToBytes
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.spoken.Encoding
import dev.forgesworn.spoken.Profile
import java.security.SecureRandom

/** The shared KithMoot safety words transcript. Labels stay distinct even for two devices of one account. */
internal object InvitationWords {
    private const val DOMAIN = "kithmoot:private-group-invite"
    private val host = Profile.directional("$DOMAIN:v1", "inviter", "invitee", Encoding.Words(3))
    private val guest = Profile.directional("$DOMAIN:v1", "invitee", "inviter", Encoding.Words(3))

    fun hash(bytes: ByteArray) = Digests.sha256(bytes).toHex()

    // Compact JSON. Every variable field must be exactly 32 bytes of lowercase hex.
    private fun digest(label: String, vararg fields: String): String {
        require(fields.all(ROOM_HEX64::matches)) { "Incomplete invitation details." }
        val json = (listOf("$DOMAIN:$label:v1") + fields).joinToString(",", "[", "]") { "\"" + it + "\"" }
        return hash(json.encodeToByteArray())
    }

    fun commitment(persona: String, nonce: String) = digest("commit", persona, nonce)

    class Pair(val inviter: String, val invitee: String, val binding: String)

    fun derive(inviter: String, invitee: String, joinHash: String, invitationHash: String, committed: String, nonce: String): Pair {
        require(commitment(invitee, nonce) == committed) { "The reply does not match this join code." }
        val material = digest("words-material", inviter, invitee, joinHash, invitationHash, committed, nonce)
        val bytes = material.hexToBytes()
        try {
            val say = host.derive(bytes, 0)
            val hear = guest.derive(bytes, 0)
            check(say != hear) { "The phrases are identical. Start a fresh invitation." }
            return Pair(say, hear, digest("words-binding", material))
        } finally { bytes.fill(0) }
    }
}

/** The canonical join code is also the complete QR frame for this step. This is separate from the engine's original invitation and reply. */
internal class ManualJoinCode private constructor(val persona: String, val device: String, val rendezvous: String,
    val home: String, val commitment: String) {
    val text = "PG1:join-code:$persona:$device:$rendezvous:$home:$commitment"
    val hash = InvitationWords.hash(text.encodeToByteArray())

    init { require(listOf(persona, device, rendezvous, home, commitment).all(ROOM_HEX64::matches)) }

    fun target(expiresAt: Long) = ExperimentalInvitationTarget(persona, device, rendezvous, home, expiresAt, text)

    companion object {
        fun from(details: VmlsInvitationDetails, nonce: String) =
            ManualJoinCode(details.persona, details.device, details.rendezvous, details.home,
                InvitationWords.commitment(details.persona, nonce))

        fun parse(value: String): ManualJoinCode {
            require(value.length == 338 && value.startsWith("PG1:join-code:")) { "Paste one complete join code." }
            val fields = value.split(':')
            require(fields.size == 7) { "Check the join code and try again." }
            return ManualJoinCode(fields[2], fields[3], fields[4], fields[5], fields[6])
        }
    }
}

/** Only hashes, the direction and the expiry go into the encrypted per-account room store. */
data class InvitationDecision(
    val joining: Boolean, val joinHash: String, val commitment: String, val expiresAt: Long,
    val result: String = "pending",
) {
    init {
        require(ROOM_HEX64.matches(joinHash) && ROOM_HEX64.matches(commitment) && expiresAt > 0)
        require(result == "pending" || result == "rejected" || CONFIRMED.matches(result))
    }

    val confirmed get() = CONFIRMED.matches(result)
    private companion object { val CONFIRMED = Regex("confirmed:[0-9a-f]{64}:[0-9a-f]{64}") }
}

/** In-memory UI handle. Deliberately no data-class string representation or saved state. */
class InvitationWordPrompt internal constructor(
    internal val persona: String, internal val session: String, internal val invitation: String,
    internal val snapshot: InvitationDecision, internal val response: String, words: InvitationWords.Pair,
    val reveal: String?,
) {
    val say = if (snapshot.joining) words.invitee else words.inviter
    private val expected = if (snapshot.joining) words.inviter else words.invitee
    internal val confirmation = "confirmed:${words.binding}:$response"

    internal fun matches(heard: String): Boolean =
        heard.length <= 512 && heard.trim().lowercase().replace(Regex("[\\s\\p{Z}\\uFEFF]+"), " ") == expected
}

/** One manual exchange can be on screen. Every transition rechecks the exact stored invitation. */
internal class InvitationWordGate(private val store: VmlsRoomStore, private val now: () -> Long) {
    private class Join(val code: ManualJoinCode, val nonce: ByteArray, var invitation: String? = null)
    private var join: Join? = null
    private var shown: InvitationWordPrompt? = null

    @Synchronized fun clear() {
        join?.nonce?.fill(0)
        join = null
        shown = null
    }

    @Synchronized fun begin(details: VmlsInvitationDetails, random: SecureRandom): String {
        clear()
        val nonce = ByteArray(32).also(random::nextBytes)
        val code = ManualJoinCode.from(details, nonce.toHex())
        join = Join(code, nonce)
        return code.text
    }

    /** A revealed nonce must never be used for another signed invitation. */
    @Synchronized fun bind(invitation: String, persona: String, device: String, rendezvous: String, home: String): ManualJoinCode {
        val draft = checkNotNull(join) { "Make a fresh join code on this device first." }
        val code = draft.code
        check(code.persona == persona && code.device == device && code.rendezvous == rendezvous && code.home == home)
        check(draft.invitation == null || draft.invitation == invitation) { "Make a fresh join code for this invitation." }
        draft.invitation = invitation
        return code
    }

    fun checkCapacity(persona: String, session: String) {
        val room = checkNotNull(store.room(persona, session)) { "Open the group before inviting someone." }
        check(room.joined && !room.ended && room.closing == null)
        check(room.wordChecks.values.count { it.expiresAt > now() } < 64) { "Wait for an older invitation to expire." }
    }

    /** The first write of a new pending room already holds the exact invitation. */
    fun rememberJoin(room: VmlsRoom, invitation: String, code: ManualJoinCode, expiry: Long) {
        require(!room.joined && room.persona == code.persona && room.box == code.home && expiry > now())
        if (store.room(room.persona, room.session) == null) {
            val record = InvitationDecision(true, code.hash, code.commitment, expiry)
            store.put(room.copy(wordChecks = mapOf(invitation to record)))
        } else {
            remember(room.persona, room.session, invitation, code, true, expiry)
        }
    }

    fun remember(persona: String, session: String, invitation: String, code: ManualJoinCode, joining: Boolean, expiry: Long) {
        val record = InvitationDecision(joining, code.hash, code.commitment, expiry)
        check(expiry > now())
        checkNotNull(store.update(persona, session) { room ->
            val existing = room.wordChecks[invitation]
            check(room.closing == null && !room.ended && room.joined != joining)
            if (existing != null) {
                check(existing.copy(result = "pending") == record && existing.result != "rejected")
                room
            } else {
                val retained = room.wordChecks.filterValues { it.expiresAt > now() }
                check(!joining) { "Use a fresh invitation to replace an earlier pending join." }
                check(retained.size < 64) { "Wait for an older invitation to expire." }
                room.copy(wordChecks = retained + (invitation to record))
            }
        })
    }

    /** Call only with the response the native session emitted or witnessed. */
    @Synchronized fun afterReply(persona: String, session: String, invitation: String, other: String,
        response: String, joining: Boolean, reveal: String?): InvitationWordPrompt {
        shown = null
        val saved = read(persona, session, invitation)
        check(saved.joining == joining && saved.result != "rejected")
        val nonce = if (joining) {
            val draft = checkNotNull(join) { "The join code has expired. Start a fresh invitation." }
            check(draft.invitation == invitation && draft.code.hash == saved.joinHash && draft.code.persona == persona)
            draft.nonce.toHex()
        } else requireNotNull(reveal) { "Enter the reveal that came with the reply." }
        val pair = InvitationWords.derive(if (joining) other else persona, if (joining) persona else other,
            saved.joinHash, invitation, saved.commitment, nonce)
        val prompt = InvitationWordPrompt(persona, session, invitation, saved, response, pair, nonce.takeIf { joining })
        check(!saved.confirmed || saved.result == prompt.confirmation) { "The confirmed reply changed. Start again." }
        shown = prompt
        return prompt
    }

    @Synchronized fun prompt(persona: String, session: String) = shown?.takeIf { it.persona == persona && it.session == session }

    /** The sealed original reply can be resent after confirmation. Never recreate a lost reveal. */
    @Synchronized fun confirmedRetry(persona: String, session: String, invitation: String, response: String, joining: Boolean): Boolean {
        val saved = read(persona, session, invitation)
        check(saved.joining == joining && saved.result != "rejected") { "This invitation was stopped. Start again." }
        if (!saved.confirmed) return false
        check(saved.result.endsWith(":$response")) { "The reply changed. Start again." }
        shown = null
        return true
    }

    @Synchronized fun decide(persona: String, session: String, view: InvitationWordPrompt, heard: String?) {
        check(view === prompt(persona, session)) { "Check the current invitation." }
        val saved = read(persona, session, view.invitation)
        check(saved == view.snapshot && saved.result == "pending")
        if (heard != null) require(view.matches(heard)) { "The words do not match. Check with the other person or stop." }
        checkNotNull(store.update(persona, session) { room ->
            check(room.wordChecks[view.invitation] == saved && room.closing == null && !room.ended)
            val next = saved.copy(result = if (heard == null) "rejected" else view.confirmation)
            room.copy(wordChecks = room.wordChecks + (view.invitation to next))
        })
        clear()
    }

    fun requireConfirmed(persona: String, session: String, invitation: String, response: String) {
        val saved = read(persona, session, invitation)
        check(!saved.joining && saved.confirmed && saved.result.endsWith(":$response")) {
            "Compare and confirm the safety words for this reply first."
        }
    }

    fun requiresComparison(selected: Boolean, persona: String, session: String) =
        selected || store.room(persona, session)?.wordChecks?.isNotEmpty() == true

    fun allowsWelcome(persona: String, session: String): Boolean {
        val room = store.room(persona, session) ?: return false
        val saved = room.wordChecks.values.singleOrNull { it.joining } ?: return false
        return !room.joined && room.closing == null && saved.confirmed && saved.expiresAt > now()
    }

    private fun read(persona: String, session: String, invitation: String): InvitationDecision {
        val room = checkNotNull(store.room(persona, session))
        val saved = checkNotNull(room.wordChecks[invitation]) { "Start with a fresh join code." }
        check(saved.expiresAt > now() && !room.ended && room.closing == null && room.joined != saved.joining)
        return saved
    }
}
