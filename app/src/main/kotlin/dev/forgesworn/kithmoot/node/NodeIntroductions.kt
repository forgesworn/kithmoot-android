package dev.forgesworn.kithmoot.node

import android.content.Context
import dev.forgesworn.kithmoot.account.ParticipantSigner
import dev.forgesworn.kithmoot.account.publicKeyFrom
import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.Nip44
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.hexToBytes
import dev.forgesworn.kithmoot.protocol.Events
import dev.forgesworn.kithmoot.protocol.NodeRoomRecord
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.storage.EncryptedRoomStorage
import dev.forgesworn.kithmoot.storage.RoomStorage
import kotlinx.serialization.json.*

private const val INTRODUCTION_KIND = 20479
private const val INTRODUCTION_TTL = 86_400L
private const val INTRODUCTION_PREFIX = "kithmoot-intro1:"
private const val MAX_INTRODUCTION = 4096

internal data class NodeIntroduction(
    val id: String, val sponsor: String, val applicant: String, val issuedAt: Long, val expiresAt: Long, val bot: Boolean,
) {
    fun active(now: Long): Boolean = issuedAt <= now + 60 && now < expiresAt
    override fun toString(): String = "NodeIntroduction(redacted)"
}

/** A signed introduction travels only in a NIP-44 envelope addressed to the keeper's room key. */
internal object NodeIntroductionWire {
    fun canSponsorBot(node: NodeRoomRecord, now: Long): Boolean = node.endsAt?.let { it in now + 1..now + INTRODUCTION_TTL } == true

    suspend fun create(node: NodeRoomRecord, signer: ParticipantSigner, guest: String, now: Long, bot: Boolean): String {
        val applicant = requireNotNull(publicKeyFrom(guest.trim())) { "Enter the account’s npub or public key." }
        require(applicant != signer.pubkey) { "Choose another person to introduce." }
        val expiry = minOf(now + INTRODUCTION_TTL, node.endsAt ?: Long.MAX_VALUE)
        require(expiry > now) { "This room has ended." }
        require(!bot || canSponsorBot(node, now)) { "Choose a meeting ending within 24 hours to sponsor a bot." }
        val payload = buildJsonArray {
            add(1); add(node.event.id); add(applicant); add(expiry)
            if (bot) add("bot")
        }.toString()
        val event = signer.sign(INTRODUCTION_KIND, now, emptyList(), payload)
        require(event.pubkey == signer.pubkey && event.createdAt == now && event.content == payload && read(node, event) != null) {
            "The signer returned an invalid introduction."
        }
        val sender = Entropy.bytes(32)
        try {
            val shared = Nip44.conversationKey(sender, node.authority.hexToBytes())
            try {
                return INTRODUCTION_PREFIX + Schnorr.publicKeyHex(sender) + ':' + Nip44.encrypt(event.toCompactJson(), shared)
            } finally { shared.fill(0) }
        } finally { sender.fill(0) }
    }

    fun open(node: NodeRoomRecord, authority: ByteArray, input: String): NodeIntroduction? = runCatching {
        require(input.startsWith(INTRODUCTION_PREFIX) && input.length <= MAX_INTRODUCTION)
        require(Schnorr.publicKeyHex(authority) == node.authority)
        val parts = input.removePrefix(INTRODUCTION_PREFIX).split(':', limit = 3)
        require(parts.size == 2 && NodeEvidence.key.matches(parts[0]))
        val shared = Nip44.conversationKey(authority, parts[0].hexToBytes())
        try {
            val fields = Json.parseToJsonElement(Nip44.decrypt(parts[1], shared)).jsonObject
            require(fields.keys == setOf("kind", "pubkey", "created_at", "tags", "content", "id", "sig"))
            require(NodeEvidence.number(fields, "kind") == INTRODUCTION_KIND.toLong() && fields["tags"] == JsonArray(emptyList()))
            NodeEvidence.number(fields, "created_at")
            for (name in listOf("pubkey", "content", "id", "sig")) NodeEvidence.string(fields, name)
            read(node, NostrEvent.fromJson(fields))
        } finally { shared.fill(0) }
    }.getOrNull()

    private fun read(node: NodeRoomRecord, event: NostrEvent): NodeIntroduction? = runCatching {
        require(event.kind == INTRODUCTION_KIND && event.tags.isEmpty() && event.content.length <= 240)
        require(NodeEvidence.key.matches(event.pubkey) && event.createdAt in 0..9_007_199_254_740_991L && Events.verify(event))
        val data = Json.parseToJsonElement(event.content).jsonArray
        require(data.size in 4..5 && data[0] == JsonPrimitive(1) && data[1] == JsonPrimitive(node.event.id))
        val applicant = (data[2] as? JsonPrimitive)?.takeIf { it.isString }?.content
        require(applicant != null && NodeEvidence.key.matches(applicant) && applicant != event.pubkey)
        val expires = (data[3] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
        require(expires != null && expires in event.createdAt + 1..minOf(event.createdAt + INTRODUCTION_TTL, node.endsAt ?: Long.MAX_VALUE))
        val bot = data.size == 5
        require(!bot || (data[4] == JsonPrimitive("bot") && expires == node.endsAt))
        NodeIntroduction(event.id, event.pubkey, applicant, event.createdAt, expires, bot)
    }.getOrNull()
}

/** Reviewed group membership is a ceiling; removing an account takes effect immediately. */
internal data class NodeSponsorGroup(val id: String, val members: List<String>)
internal data class NodeSponsors(val direct: List<String> = emptyList(), val group: NodeSponsorGroup? = null)

internal class NodeIntroductions(
    private val storage: RoomStorage,
    private val node: NodeRoomRecord,
    private val currentGroup: (String) -> List<String>,
) {
    private data class Snapshot(val policy: NodeSponsors = NodeSponsors(), val envelopes: List<String> = emptyList())

    fun forget() = synchronized(lock) { storage.reset() }

    fun sponsors(): NodeSponsors = synchronized(lock) { read().policy }

    fun saveSponsors(expected: NodeSponsors, next: NodeSponsors, authority: ByteArray, now: Long, permitted: () -> Boolean) {
        synchronized(lock) {
            val existing = read()
            check(existing.policy == expected && permitted()) { "The sponsor list changed. Review it again." }
            val direct = next.direct.distinct().sorted()
            require(direct.all(NodeEvidence.key::matches))
            val group = next.group
            require(group == null || currentGroup(group.id) == group.members) { "The group changed. Review its accounts again." }
            require((direct + group?.members.orEmpty()).distinct().size <= MAX_SPONSORS) { "Choose up to 64 sponsors for this room." }
            val policy = NodeSponsors(direct, group)
            val keep = eligible(existing, authority, now).filter { approved(policy, it.second.sponsor) }.map { it.first }
            check(permitted())
            write(Snapshot(policy, keep))
        }
    }

    fun add(input: String, authority: ByteArray, now: Long, permitted: () -> Boolean): Boolean = synchronized(lock) {
        check(permitted())
        val envelope = input.trim()
        val entry = NodeIntroductionWire.open(node, authority, envelope)?.takeIf { it.active(now) }
            ?: throw IllegalArgumentException("Use a valid, unexpired introduction for this room.")
        val existing = read()
        require(approved(existing.policy, entry.sponsor)) { "This account is not an approved sponsor for this room." }
        val old = eligible(existing, authority, now)
        if (old.any { it.second.id == entry.id }) return false
        require(old.size < MAX_ENTRIES) { "Remove an introduction before adding another." }
        check(permitted())
        write(existing.copy(envelopes = old.map { it.first } + envelope))
        true
    }

    fun list(authority: ByteArray, now: Long): List<NodeIntroduction> = synchronized(lock) {
        eligible(read(), authority, now).map { it.second }
    }

    fun remove(id: String, authority: ByteArray, now: Long, permitted: () -> Boolean) {
        synchronized(lock) {
            val snapshot = read()
            val keep = eligible(snapshot, authority, now).filter { it.second.id != id }.map { it.first }
            check(permitted())
            write(snapshot.copy(envelopes = keep))
        }
    }

    private fun approved(policy: NodeSponsors, account: String): Boolean =
        account in policy.direct || policy.group?.let { group ->
            account in group.members && runCatching { account in currentGroup(group.id) }.getOrDefault(false)
        } == true

    private fun eligible(snapshot: Snapshot, authority: ByteArray, now: Long): List<Pair<String, NodeIntroduction>> =
        snapshot.envelopes.mapNotNull { envelope ->
            NodeIntroductionWire.open(node, authority, envelope)?.takeIf {
                it.active(now) && approved(snapshot.policy, it.sponsor)
            }?.let { envelope to it }
        }

    private fun read(): Snapshot {
        val bytes = storage.read() ?: return Snapshot()
        try {
            require(bytes.size <= MAX_BYTES)
            val document = Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)).jsonObject
            if (document["descriptor"] != JsonPrimitive(node.event.id)) return Snapshot()
            fun keys(items: JsonArray): List<String> = items.also { require(it.size <= MAX_SPONSORS) }.map {
                (it as JsonPrimitive).also { key -> require(key.isString && NodeEvidence.key.matches(key.content)) }.content
            }
            val direct = keys(document.getValue("sponsors").jsonArray)
            val group = (document["group"] as? JsonObject)?.let {
                val id = NodeEvidence.string(it, "id")
                require(id.matches(Regex("[a-zA-Z0-9_-]{1,64}")))
                NodeSponsorGroup(id, keys(it.getValue("members").jsonArray))
            }
            val envelopes = document.getValue("envelopes").jsonArray
            require(envelopes.size <= MAX_ENTRIES)
            return Snapshot(NodeSponsors(direct, group), envelopes.map {
                (it as JsonPrimitive).also { text -> require(text.isString && text.content.length <= MAX_INTRODUCTION) }.content
            })
        } finally { bytes.fill(0) }
    }

    private fun write(snapshot: Snapshot) {
        val bytes = buildJsonObject {
            put("descriptor", node.event.id)
            put("sponsors", JsonArray(snapshot.policy.direct.map(::JsonPrimitive)))
            snapshot.policy.group?.let { group ->
                put("group", buildJsonObject { put("id", group.id); put("members", JsonArray(group.members.map(::JsonPrimitive))) })
            }
            put("envelopes", JsonArray(snapshot.envelopes.map(::JsonPrimitive)))
        }.toString().encodeToByteArray()
        try { storage.write(bytes) } finally { bytes.fill(0) }
    }

    companion object {
        private const val MAX_SPONSORS = 64
        private const val MAX_ENTRIES = 24
        private const val MAX_BYTES = MAX_ENTRIES * MAX_INTRODUCTION + 12_288
        private val lock = Any()

        fun android(context: Context, participant: String, node: NodeRoomRecord, currentGroup: (String) -> List<String>): NodeIntroductions {
            require(NodeEvidence.key.matches(participant))
            val alias = "kithmoot.node-introductions.v1.$participant.${node.room}"
            return NodeIntroductions(EncryptedRoomStorage(context, alias, MAX_BYTES, alias.encodeToByteArray()), node, currentGroup)
        }
    }
}
