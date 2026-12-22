package dev.forgesworn.kithmoot.storage

import android.content.Context
import dev.forgesworn.kithmoot.crypto.Digests
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.session.*
import kotlinx.serialization.json.*
import java.util.concurrent.ConcurrentHashMap

/** Verified ordinary chat retained for reading. The projected rows never enter a live session or its receipt writer. */
data class SavedConversation(val messages: List<ChatMessage> = emptyList(), val read: MessageRef? = null,
    val updatedAt: Long? = null, val checkedAt: Long? = null)

internal fun SavedRoom.keepsConversation() = persistent && !anonymous && policy?.quiet != true &&
    ends == null && !destruct && !retired && !movedOn

internal class ConversationHistory(private val storage: RoomStorage, private val scope: String) {
    private class Binding { var generation = 0L; var revision = 0L }
    private val binding = locks.computeIfAbsent(scope) { Binding() }
    private val generation = synchronized(binding) { binding.generation }

    private var cached: SavedConversation? = null
    private var cachedEpoch = -1
    private var cachedRevision = -1L

    private fun remember(epoch: Int, state: SavedConversation): SavedConversation {
        cached = state
        cachedEpoch = epoch
        cachedRevision = binding.revision
        return state
    }

    fun load(epoch: Int, now: Long? = null): SavedConversation = synchronized(binding) {
        check(generation == binding.generation)
        if (now == null && cachedEpoch == epoch && cachedRevision == binding.revision) cached?.let { return it }
        val data = storage.read() ?: return remember(epoch, SavedConversation())
        try {
            val root = Json.parseToJsonElement(data.decodeToString()).jsonObject
            require(root["scope"]?.jsonPrimitive?.content == scope && root["v"]?.jsonPrimitive?.int == 1)
            if (root.getValue("epoch").jsonPrimitive.int != epoch) return remember(epoch, SavedConversation())
            val decoded = root.getValue("rows").jsonArray.map { decode(it.jsonObject) }
            val filtered = if (now != null) decoded.filter { it.disappearsAt == null || it.disappearsAt > now } else decoded
            remember(epoch, SavedConversation(filtered,
                parseMessageRef(root["read"]), root["updated"]?.jsonPrimitive?.long, root["checked"]?.jsonPrimitive?.long))
        } finally { data.fill(0) }
    }

    /** Every writer rechecks its room generation under the same lock as Forget. */
    fun merge(epoch: Int, additions: List<ChatMessage>, now: Long, checkedAt: Long? = null, current: () -> Boolean): SavedConversation? =
        synchronized(binding) {
            if (generation != binding.generation || !current()) return null
            val before = load(epoch)
            val eligible = additions.filter { it.disappearsAt == null && it.roomLogo == null && it.board == null && it.assignment == null &&
                (it.isConversation() || it.poll is ChatPoll.Vote || it.replaces != null || it.retracts != null) }
            val rows = (before.messages + eligible).distinctBy { refOf(it) }.sortedWith(compareMessages).takeLast(MAX_ROWS)
            val checked = listOfNotNull(before.checkedAt, checkedAt).maxOrNull()
            if (rows == before.messages && checked == before.checkedAt) return before
            write(epoch, before.copy(messages = rows, updatedAt = if (rows == before.messages) before.updatedAt else now,
                checkedAt = checked))
        }

    fun mark(epoch: Int, read: MessageRef) = synchronized(binding) {
        if (generation != binding.generation) return@synchronized
        val before = load(epoch)
        if (read != before.read && before.messages.any { refOf(it) == read }) write(epoch, before.copy(read = read))
    }

    fun forget() = synchronized(binding) {
        binding.generation++
        storage.reset()
    }

    private fun write(epoch: Int, state: SavedConversation): SavedConversation {
        val encoded = state.messages.map(::encode)
        var remaining = MAX_BYTES - 2048
        var start = encoded.size
        while (start > 0) {
            remaining -= encoded[start - 1].toString().encodeToByteArray().size + 1
            if (remaining < 0) break
            start--
        }
        val kept = state.copy(messages = state.messages.drop(start))
        val bytes = buildJsonObject {
            put("v", 1); put("scope", scope); put("epoch", epoch); kept.updatedAt?.let { put("updated", it) }; kept.checkedAt?.let { put("checked", it) }
            kept.read?.let { put("read", it.toJson()) }; put("rows", JsonArray(encoded.drop(start)))
        }.toString().encodeToByteArray()
        try { storage.write(bytes) } finally { bytes.fill(0) }
        binding.revision++
        return remember(epoch, kept)
    }

    private fun encode(m: ChatMessage) = buildJsonObject {
        put("id", m.id); put("author", m.participant); put("device", m.device); put("time", m.sentAt); put("body", m.body)
        m.name?.let { put("name", it) }; m.sentAtMs?.let { put("ms", it) }
        m.reply?.let { put("reply", it.toJson()) }; m.thread?.let { put("thread", it.toJson()) }
        m.replaces?.let { put("replaces", it) }; m.retracts?.let { put("retracts", it) }
        m.mentions?.let { put("mentions", JsonArray(it.map(::JsonPrimitive))) }
        m.poll?.let { put("poll", it.toJson()) }
        if (m.attachments.isNotEmpty()) put("files", JsonArray(m.attachments.map { it.toJson() }))
        if (m.artwork.isNotEmpty()) put("art", JsonArray(m.artwork.map { it.toJson() }))
    }

    private fun decode(o: JsonObject): ChatMessage {
        fun text(k: String) = o[k]?.jsonPrimitive?.content
        return ChatMessage(requireNotNull(text("id")), requireNotNull(text("author")), requireNotNull(text("device")),
            requireNotNull(text("body")), o.getValue("time").jsonPrimitive.long, text("name"), o["ms"]?.jsonPrimitive?.long,
            reply = parseMessageRef(o["reply"]), thread = parseMessageRef(o["thread"]),
            replaces = text("replaces"), retracts = text("retracts"),
            mentions = o["mentions"]?.jsonArray?.let(::normaliseMentions),
            attachments = o["files"]?.jsonArray?.mapNotNull(::parseAttachment).orEmpty(),
            artwork = o["art"]?.jsonArray?.mapNotNull(::parseArtwork).orEmpty(), poll = parseChatPoll(o["poll"]))
    }

    companion object {
        private const val MAX_BYTES = 4 * 1024 * 1024
        private const val MAX_ROWS = 2000
        private val locks = ConcurrentHashMap<String, Binding>()
        fun onDevice(context: Context, room: String, participant: String, device: String): ConversationHistory {
            val scope = Digests.sha256("room-chat:$room:$participant:$device".encodeToByteArray()).toHex()
            return ConversationHistory(EncryptedRoomStorage(context, "kithmoot.chat-history.$scope", MAX_BYTES,
                scope.encodeToByteArray()), scope)
        }
    }
}
