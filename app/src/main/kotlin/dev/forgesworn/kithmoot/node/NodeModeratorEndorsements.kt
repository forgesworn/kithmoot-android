package dev.forgesworn.kithmoot.node

import android.content.Context
import dev.forgesworn.kithmoot.account.Bech32
import dev.forgesworn.kithmoot.account.publicKeyFrom
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.protocol.ModeratorEndorsements
import dev.forgesworn.kithmoot.protocol.NodeRoomRecord
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.storage.EncryptedRoomStorage
import dev.forgesworn.kithmoot.storage.RoomStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

internal class NodeModeratorEndorsements(private val node: NodeRoomRecord, private val storage: RoomStorage) {
    data class Policy(val members: List<String> = emptyList(), val event: NostrEvent? = null, val replies: Map<String, String> = emptyMap())

    fun read(): Policy = synchronized(lock) {
        val bytes = storage.read() ?: return Policy()
        try {
            val stored = Json.parseToJsonElement(bytes.decodeToString()).jsonObject
            require(stored["descriptor"] == JsonPrimitive(node.event.id)) { "The room descriptor changed. Reopen its endorsement settings." }
            val members = ModeratorEndorsements.members(stored.getValue("members").jsonArray.map { it.jsonPrimitive.content })
            val event = stored["event"]?.let(NostrEvent::fromJson)
            val replies = stored.getValue("replies").jsonObject.mapValues { it.value.jsonPrimitive.content }
            require(replies.size <= members.size && replies.values.all { it.length <= ModeratorEndorsements.MAX_ENVELOPE } &&
                (event != null || replies.isEmpty()))
            Policy(members, event, replies)
        } finally { bytes.fill(0) }
    }

    fun replace(before: Policy, next: Policy, current: () -> Boolean) = synchronized(lock) {
        check(current() && before == read()) { "The room or endorsement policy changed. Open it again." }
        if (next.members.isEmpty()) {
            storage.reset()
        } else {
            val bytes = buildJsonObject {
                put("descriptor", node.event.id)
                put("members", buildJsonArray { next.members.forEach { add(it) } })
                next.event?.let { put("event", it.toJson()) }
                put("replies", buildJsonObject { next.replies.forEach { (image, envelope) -> put(image, envelope) } })
            }.toString().encodeToByteArray()
            try { storage.write(bytes) } finally { bytes.fill(0) }
        }
    }

    fun forget() = synchronized(lock) { storage.reset() }

    companion object {
        private val lock = Any()

        fun android(context: Context, participant: String, node: NodeRoomRecord): NodeModeratorEndorsements {
            val alias = "kithmoot.node-moderators.v1.$participant.${node.room}.${node.event.id}"
            return NodeModeratorEndorsements(node, EncryptedRoomStorage(context, alias, 16 * ModeratorEndorsements.MAX_ENVELOPE + 8192,
                alias.encodeToByteArray()))
        }
    }
}

internal class NodeModeratorHost(
    private val node: NodeRoomRecord,
    private val store: NodeModeratorEndorsements?,
    private val root: () -> ByteArray?,
    private val now: () -> Long,
    val current: () -> Boolean,
    val call: () -> ModeratorEndorsements.Call?,
    val candidates: () -> List<Pair<String, String>>,
    val moderators: () -> List<Pair<String, String>>,
    private val publish: suspend (ModeratorEndorsements.Call, String, () -> Boolean) -> Unit,
    private val unpublish: suspend (ModeratorEndorsements.Call, String, () -> Boolean) -> Unit,
) {
    data class Progress(val request: ModeratorEndorsements.Request, val count: Int)
    data class State(val members: List<String>, val progress: Progress?)
    val keeper: Boolean get() = store != null

    suspend fun state(): State {
        val expected = call()
        return withContext(Dispatchers.IO) {
            check(current())
            val checked = ownerStore().read()
            val request = runCatching { pending(checked, expected) }.getOrNull()
            State(checked.members, request?.let { Progress(it, checked.replies.size) })
        }
    }

    suspend fun save(text: String) = withContext(Dispatchers.IO) {
        require(text.length <= 2000)
        val store = ownerStore()
        val before = store.read()
        val entries = text.trim().split(Regex("\\s+")).filter(String::isNotEmpty)
        val members = if (entries.isEmpty()) emptyList() else ModeratorEndorsements.members(entries.map {
            requireNotNull(publicKeyFrom(it)) { "Enter public endorsement keys as npubs, one per line." }
        })
        if (members != before.members) store.replace(before, NodeModeratorEndorsements.Policy(members), current)
    }

    suspend fun start(candidate: String) {
        val expected = requireNotNull(call()) { "Join the moderated call first." }
        check(candidates().any { it.first == candidate }) { "Choose someone who is in the call." }
        withContext(Dispatchers.IO) {
            val store = ownerStore()
            val before = store.read()
            val request = authority { ModeratorEndorsements.start(node, expected, candidate, before.members, it, now()) }
            store.replace(before, before.copy(event = request.event, replies = emptyMap())) { current() && call() == expected }
        }
    }

    suspend fun request(recipient: String): String {
        val expected = call()
        return withContext(Dispatchers.IO) {
            val request = pending(ownerStore().read(), expected)
            ModeratorEndorsements.sealRequest(request, recipient)
        }.also { check(current() && call() == expected) }
    }

    suspend fun collect(input: String): Boolean {
        val expected = call()
        return withContext(Dispatchers.IO) {
            val store = ownerStore()
            val before = store.read()
            val request = pending(before, expected)
            val envelope = input.trim()
            val image = authority { ModeratorEndorsements.verify(request, envelope, it) }
            if (image in before.replies) return@withContext false
            check(before.replies.size < request.members.size)
            store.replace(before, before.copy(replies = before.replies + (image to envelope))) { current() && call() == expected }
            true
        }
    }

    suspend fun appoint() {
        val expected = requireNotNull(call()) { "Join the moderated call first." }
        val request = withContext(Dispatchers.IO) {
            val policy = ownerStore().read()
            val request = pending(policy, expected)
            require(policy.replies.size >= 2) { "Collect two distinct endorsements first." }
            authority { key -> require(policy.replies.all { (image, proof) -> ModeratorEndorsements.verify(request, proof, key) == image }) }
            request
        }
        fun stillCurrent() = current() && now() < request.expires
        check(stillCurrent() && call() == expected)
        publish(expected, request.candidate, ::stillCurrent)
    }

    suspend fun revoke(expected: ModeratorEndorsements.Call, key: String) {
        ownerStore()
        check(call() == expected && moderators().any { it.first == key }) { "The room or moderator changed." }
        unpublish(expected, key, current)
    }

    suspend fun review(input: String, keyText: String): ModeratorEndorsements.Request = withContext(Dispatchers.IO) {
        check(current())
        endorsementKey(keyText) { ModeratorEndorsements.review(node, input, it, now()) }
    }.also { check(current()) }

    suspend fun endorse(input: String, reviewed: ModeratorEndorsements.Request, keyText: String): String = withContext(Dispatchers.IO) {
        check(current())
        endorsementKey(keyText) {
            val request = ModeratorEndorsements.review(node, input, it, now())
            check(request.event.id == reviewed.event.id) { "Review the updated request before endorsing." }
            ModeratorEndorsements.endorse(node, request, it, now())
        }
    }.also { check(current() && now() < reviewed.expires) }

    private fun ownerStore(): NodeModeratorEndorsements {
        check(current()) { "Reopen the active room first." }
        return requireNotNull(store) { "Open the room you keep first." }
    }

    private fun pending(policy: NodeModeratorEndorsements.Policy, expected: ModeratorEndorsements.Call?): ModeratorEndorsements.Request {
        val event = requireNotNull(policy.event) { "Start a moderator request first." }
        val request = ModeratorEndorsements.read(node, event, now())
        check(request.call == expected && request.members == policy.members) { "The call or roles changed. Start a new moderator request." }
        return request
    }

    private fun <T> authority(block: (ByteArray) -> T): T {
        val key = requireNotNull(root()) { "The room keeper's authority is unavailable." }
        try {
            check(Schnorr.publicKeyHex(key) == node.authority && current())
            return block(key)
        } finally { key.fill(0) }
    }

    private fun <T> endorsementKey(input: String, block: (ByteArray) -> T): T {
        require(input.length <= 128) { "Enter a private endorsement nsec." }
        val decoded = requireNotNull(Bech32.decode(input.trim())) { "Enter a private endorsement nsec." }
        val (hrp, bytes) = decoded
        try {
            require(hrp == "nsec" && bytes.size == 32) { "Enter a private endorsement nsec." }
            return block(bytes)
        } finally { bytes.fill(0) }
    }
}
