package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.protocol.Events
import dev.forgesworn.kithmoot.session.KIND_CHAT
import dev.forgesworn.kithmoot.storage.RoomStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.put
import java.util.concurrent.ConcurrentHashMap

/**
 * What a retained message can honestly promise, which decides what a person may
 * do with it (see `pending-sends.ts` in the web app, which these mirror):
 *
 * - [WAITING]: never offered to a relay. Nothing has left this phone.
 * - [SENDING]: offered to the relays, no answer yet. Held in memory only; a
 *   journal that finds a message mid-send reads it as [UNKNOWN].
 * - [REFUSED]: every relay answered no. Nothing was kept anywhere.
 * - [UNKNOWN]: no relay answered in time. It may have arrived, and once it might
 *   have it never goes back to a state that says otherwise.
 * - [MOVED]: the room's key, credential or access changed before it went. It was
 *   never sent and never will be as it stands.
 */
enum class PendingChatState { WAITING, SENDING, REFUSED, UNKNOWN, MOVED;
    /** Nothing has left this phone, so editing or deleting it can promise that. */
    val clean: Boolean get() = this == WAITING || this == REFUSED || this == MOVED
}

/**
 * Exact, signed messages retained before publication, oldest first. Storage must
 * be atomic and encrypted. Each message is kept as the event that was signed, so
 * a retry offers the very same id and a relay that already has it keeps one copy.
 */
class PendingChatOutbox(
    private val storage: RoomStorage,
    private val roomId: String,
    private val participant: String,
    private val device: String,
    /**
     * Where the journal is read and written. Tests pass an empty context so the
     * work stays on the test scheduler: off it, `runTest` skips virtual time
     * through the session's background timers while the journal is busy, and a
     * session clocked on virtual time can leap days ahead under load.
     */
    private val io: CoroutineContext = Dispatchers.IO,
) {
    /** [text] is kept beside the ciphertext because a message whose room key has
     *  since changed can no longer be read back from the event, and a person must
     *  still be able to copy it out. The journal is encrypted at rest. */
    data class Pending(
        val epochId: String,
        val event: NostrEvent,
        val state: PendingChatState = PendingChatState.WAITING,
        /** Only a plain new message can be put back in the composer; a reaction cannot. */
        val editable: Boolean = true,
        val text: String = "",
        /** The message's own id, which is what the chat's log knows it by; the event id is the relay's. */
        val messageId: String = "",
        /**
         * True for an envelope-2 event, signed by the outer key made for it rather than the device key.
         * The outbox holds no keys, so this is the session's word that it showed the event to be this
         * device's own (`isOwnChatEvent`) before handing it over; the journal is encrypted at rest and
         * bound to this room and device. Written only when true, so an envelope-1 journal is as it was.
         */
        val outer: Boolean = false,
    )
    private data class Journal(val items: List<Pending> = emptyList(), val draft: String = "", val reply: MessageRef? = null)
    private class RoomJournalLock {
        val gate = Mutex()
        var draftGeneration = 0L
    }

    private val binding = locks.computeIfAbsent("$roomId:$participant:$device") { RoomJournalLock() }
    private val gate get() = binding.gate

    /** One editor owns the draft for this exact room and sending identity. */
    inner class Draft internal constructor(val text: String, val reply: MessageRef?, private val generation: Long) {
        suspend fun save(text: String, reply: MessageRef? = null) = gate.withLock { withContext(io) {
            check(generation == binding.draftGeneration) { "The chat draft is no longer open" }
            val bounded = text.takeIf { it.length <= MAX_DRAFT_CHARS }.orEmpty()
            val journal = read()
            if (journal.draft != bounded || journal.reply != reply) write(journal.copy(draft = bounded, reply = reply))
        } }
    }

    suspend fun openDraft(): Draft = gate.withLock { withContext(io) {
        read().let { Draft(it.draft, it.reply, ++binding.draftGeneration) }
    } }

    /** The oldest retained message, the next to go. */
    suspend fun pending(): Pending? = gate.withLock { withContext(io) { read().items.firstOrNull() } }

    suspend fun items(): List<Pending> = gate.withLock { withContext(io) { read().items } }

    suspend fun retain(epochId: String, event: NostrEvent, editable: Boolean = true, text: String = "", messageId: String = "", outer: Boolean = false) = gate.withLock { withContext(io) {
        val journal = read()
        val items = journal.items
        check(items.size < MAX_ITEMS) { "Too many messages are waiting on this phone. Let some send, or remove some, first." }
        check(items.none { it.event.id == event.id }) { "This message is already waiting." }
        verified(event, outer)
        write(journal.copy(items = items + Pending(epochId, event, PendingChatState.WAITING, editable, text, messageId, outer)))
    } }

    /** Transfer an already signed, durably owned message without signing a
     * replacement on retry. An existing row keeps its delivery state, including
     * UNKNOWN or MOVED. The caller's synchronous guard must hold its draft
     * owner across the storage commit, so Forget cannot precede a late write.
     * No network action occurs here. */
    suspend fun retainPrepared(item: Pending, submittedDraft: String? = null, submittedReply: MessageRef? = null,
        commitGuard: ((() -> Unit) -> Unit) = { it() }): Pending =
        gate.withLock { withContext(io) {
            require(item.state == PendingChatState.WAITING) { "A prepared message must start unsent" }
            verified(item.event, item.outer)
            val journal = read()
            val items = journal.items
            val existing = items.firstOrNull { it.event.id == item.event.id }
            if (existing != null) {
                require(existing.copy(state = item.state) == item) { "The retained message does not match its prepared owner" }
            } else {
                check(items.size < MAX_ITEMS) { "Too many messages are waiting on this phone. Let some send, or remove some, first." }
            }
            var committed = false
            commitGuard {
                check(!committed) { "A message handoff may commit only once" }
                // When Send owns this draft, its words leave the composer in
                // the same write that puts the signed event in the outbox.
                val sentDraft = submittedDraft != null && journal.draft == submittedDraft && journal.reply == submittedReply
                if (existing == null) write(journal.copy(
                    items = items + item,
                    draft = if (sentDraft) "" else journal.draft,
                    reply = journal.reply.takeUnless { sentDraft },
                ))
                committed = true
            }
            check(committed) { "The prepared message was not handed to the outbox" }
            existing ?: item
        } }

    /**
     * Records what became of a message. [UNKNOWN] is sticky: a later refusal does
     * not clear the chance that an earlier attempt arrived, and a changed room
     * key does not turn a possibly-sent message into one never sent. [force]
     * restores a state when an attempt turned out never to have been offered.
     * Returns whether anything changed.
     */
    suspend fun setState(eventId: String, state: PendingChatState, force: Boolean = false): Boolean = gate.withLock { withContext(io) {
        require(state != PendingChatState.SENDING) { "Sending is not kept in the journal" }
        val journal = read()
        val items = journal.items
        val current = items.firstOrNull { it.event.id == eventId } ?: return@withContext false
        if (current.state == state || (!force && current.state == PendingChatState.UNKNOWN)) return@withContext false
        write(journal.copy(items = items.map { if (it.event.id == eventId) it.copy(state = state) else it }))
        true
    } }

    /** Drops a message once a relay has confirmed that exact event, or the room shows it. */
    suspend fun confirm(eventId: String) = gate.withLock { withContext(io) {
        // A different operation must never erase another pending signed event.
        val journal = read()
        if (journal.items.any { it.event.id == eventId }) write(journal.copy(items = journal.items.filter { it.event.id != eventId }))
    } }

    /** Marks a message as offered, unless it was taken away meanwhile, and returns it as
     *  it stood. Written down before the offer, so a restart mid-send reads [UNKNOWN]. */
    suspend fun begin(eventId: String): Pending? = gate.withLock { withContext(io) {
        val journal = read()
        val items = journal.items
        val found = items.firstOrNull { it.event.id == eventId } ?: return@withContext null
        if (found.state != PendingChatState.UNKNOWN) write(journal.copy(
            items = items.map { if (it.event.id == eventId) it.copy(state = PendingChatState.UNKNOWN) else it }))
        found
    } }

    /**
     * Swaps [oldEventId] for [fresh], a new signing of the same message, in one write and in the old one's place,
     * so the old event is never offered again and there is no moment with both or neither. False when the old one
     * has gone meanwhile; nothing is written then.
     */
    suspend fun replace(oldEventId: String, fresh: Pending): Boolean = gate.withLock { withContext(io) {
        require(fresh.state == PendingChatState.WAITING) { "A message signed again starts unsent" }
        verified(fresh.event, fresh.outer)
        val journal = read()
        val items = journal.items
        if (items.none { it.event.id == oldEventId }) return@withContext false
        check(items.none { it.event.id == fresh.event.id }) { "This message is already waiting." }
        write(journal.copy(items = items.map { if (it.event.id == oldEventId) fresh else it }))
        true
    } }

    /** Removes and returns a message only when nothing has left this phone. */
    suspend fun take(eventId: String, editableOnly: Boolean = false): Pending? = gate.withLock { withContext(io) {
        val journal = read()
        val items = journal.items
        val found = items.firstOrNull { it.event.id == eventId }?.takeIf { it.state.clean && (it.editable || !editableOnly) }
            ?: return@withContext null
        write(journal.copy(items = items.filter { it.event.id != eventId }))
        found
    } }

    /** Removes a message whatever its state: for one that may already have arrived. */
    suspend fun remove(eventId: String): Pending? = gate.withLock { withContext(io) {
        val journal = read()
        val items = journal.items
        val found = items.firstOrNull { it.event.id == eventId } ?: return@withContext null
        write(journal.copy(items = items.filter { it.event.id != eventId }))
        found
    } }

    suspend fun clear() = gate.withLock { withContext(io) {
        binding.draftGeneration++
        storage.reset()
    } }

    private fun verified(event: NostrEvent, outer: Boolean) {
        require((event.pubkey == device || outer) && event.kind == KIND_CHAT && Events.verify(event))
        require(event.toJson().toString().toByteArray(Charsets.UTF_8).size <= MAX_EVENT_BYTES) { "Pending message is too large" }
    }

    private fun write(journal: Journal) {
        if (journal.items.isEmpty() && journal.draft.isEmpty() && journal.reply == null) { storage.reset(); return }
        val draft = journal.draft.takeIf { it.isNotEmpty() }?.let(::JsonPrimitive)
        val value = buildJsonObject {
            put("v", 2); put("room", roomId); put("participant", participant); put("device", device)
            if (draft != null) put("draft", draft)
            journal.reply?.let { put("reply", it.toJson()) }
            put("items", buildJsonArray {
                journal.items.forEach { item ->
                    add(buildJsonObject {
                        put("epoch", item.epochId); put("event", item.event.toJson())
                        put("state", item.state.name.lowercase()); put("editable", item.editable); put("text", item.text); put("messageId", item.messageId)
                        if (item.outer) put("outer", true)
                    })
                }
            })
        }.toString().toByteArray(Charsets.UTF_8)
        try {
            val draftBytes = draft?.toString()?.encodeToByteArray()?.let { bytes ->
                bytes.size.also { bytes.fill(0) } + ",\"draft\":".length
            } ?: 0
            require(value.size - draftBytes - (journal.reply?.toJson()?.toString()?.encodeToByteArray()?.size ?: 0) <= MAX_OUTBOX_BYTES + 10 && value.size <= MAX_FILE_BYTES) { "The queue on this phone is full. Let a message send or remove one, then try again." }
            storage.write(value)
        } finally { value.fill(0) }
    }

    private fun read(): Journal {
        val bytes = storage.read() ?: return Journal()
        try {
            require(bytes.size <= MAX_FILE_BYTES)
            val root = Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject
            val version = root.getValue("v").jsonPrimitive.int
            require(version == 1 || version == 2)
            require(root.getValue("room").jsonPrimitive.content == roomId)
            require(root.getValue("participant").jsonPrimitive.content == participant)
            require(root.getValue("device").jsonPrimitive.content == device)
            // The one-slot journal could not say whether its message had gone,
            // and published straight after keeping it: so it may have.
            val rows: List<JsonObject> = if (version == 1) listOf(root) else root.getValue("items").jsonArray.map { it.jsonObject }
            require(rows.size <= MAX_ITEMS)
            val draft = root["draft"]?.jsonPrimitive?.let { require(it.isString); it.content }.orEmpty()
            require(draft.length <= MAX_DRAFT_CHARS)
            val items = rows.map { row ->
                val event = NostrEvent.fromJson(row.getValue("event"))
                val outer = row["outer"]?.jsonPrimitive?.boolean ?: false
                verified(event, outer)
                val state = if (version == 1) PendingChatState.UNKNOWN else when (row["state"]?.jsonPrimitive?.content) {
                    "waiting" -> PendingChatState.WAITING
                    "refused" -> PendingChatState.REFUSED
                    "moved" -> PendingChatState.MOVED
                    else -> PendingChatState.UNKNOWN
                }
                Pending(row.getValue("epoch").jsonPrimitive.content, event, state,
                    row["editable"]?.jsonPrimitive?.boolean ?: false, row["text"]?.jsonPrimitive?.content.orEmpty(), row["messageId"]?.jsonPrimitive?.content.orEmpty(), outer)
            }
            return Journal(items, draft, parseMessageRef(root["reply"]))
        } finally { bytes.fill(0) }
    }

    companion object {
        private val locks = ConcurrentHashMap<String, RoomJournalLock>()
        /** The most unsent messages a room keeps, as the web app does. */
        const val MAX_ITEMS = 50
        /** One event is bounded by the relays long before this; the file holds many. */
        const val MAX_EVENT_BYTES = 64 * 1024
        const val MAX_DRAFT_CHARS = 100_000
        private const val MAX_OUTBOX_BYTES = 2 * 1024 * 1024
        // Up to six JSON bytes per draft character, plus its field.
        const val MAX_FILE_BYTES = MAX_OUTBOX_BYTES + 6 * MAX_DRAFT_CHARS + 1024
    }
}
