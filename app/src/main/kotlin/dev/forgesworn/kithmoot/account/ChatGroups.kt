package dev.forgesworn.kithmoot.account

import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.protocol.Events
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.relay.Filter
import dev.forgesworn.kithmoot.relay.RoomTransport
import java.security.MessageDigest
import java.text.Normalizer
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

data class ChatGroup(val id: String, val name: String, val background: String? = null,
    val text: String? = null, val image: String? = null)

data class ChatLayout(
    val ready: Boolean = false,
    val online: Boolean = false,
    val waiting: Boolean = false,
    val error: String? = null,
    val groups: List<ChatGroup> = emptyList(),
    val moves: Map<String, String> = emptyMap(),
    val pins: Map<String, Boolean> = emptyMap(),
)

sealed interface ChatGroupEdit {
    data class Save(val id: String?, val name: String, val background: String? = null,
        val text: String? = null, val image: String? = null, val original: ChatGroup? = null,
        val chats: Set<String> = emptySet()) : ChatGroupEdit
    data class Delete(val id: String) : ChatGroupEdit
    data class Order(val ids: List<String>) : ChatGroupEdit
    data class Move(val chat: String, val to: String?) : ChatGroupEdit
    data class Pin(val chat: String, val pinned: Boolean) : ChatGroupEdit
}

internal data class ImportChatPins(val ids: Set<String>) : ChatGroupEdit

private val control = Regex("[\\p{Cc}\\u202a-\\u202e\\u2066-\\u2069]")
internal fun chatGroupName(value: String): String {
    val clean = Normalizer.normalize(value, Normalizer.Form.NFC).replace(control, "").trim { it.isWhitespace() || it == '\uFEFF' }
    return clean.substring(0, clean.offsetByCodePoints(0, minOf(60, clean.codePointCount(0, clean.length))))
}
private val groupId = Regex("[a-f0-9]{32}")
private val chatId = Regex("[a-f0-9]{64}")
private val colour = Regex("#[a-fA-F0-9]{6}")
private val imageData = Regex("data:image/(jpe?g|webp|png);base64,[a-z0-9+/]+=*", RegexOption.IGNORE_CASE)
internal fun isChatGroupColour(value: String) = colour.matches(value)

private fun JsonElement.string() = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
private fun nullableString(value: JsonElement, test: (String) -> Boolean) = value == JsonNull || value.string()?.let(test) == true
private fun json(value: String?): JsonElement = value?.let(::JsonPrimitive) ?: JsonNull

internal data class ChatLayoutEntry(val field: String, val id: String, val value: JsonElement, val clock: Long, val writer: String) {
    val key get() = "$field:$id"
    val shard get() = when (field) {
        "image" -> "image-$id"
        "group", "colours" -> "group-$id"
        "order" -> "layout"
        else -> id.take(2)
    }
    fun wire() = JsonArray(listOf(JsonPrimitive(field), JsonPrimitive(id), value, JsonPrimitive(clock), JsonPrimitive(writer)))
    fun wins(old: ChatLayoutEntry?) = old == null || clock > old.clock || clock == old.clock && writer > old.writer

    companion object {
        fun parse(raw: JsonElement, now: Long): ChatLayoutEntry? {
            val list = raw as? JsonArray ?: return null
            if (list.size != 5) return null
            val field = list[0].string() ?: return null
            val id = list[1].string() ?: return null
            val clock = (list[3] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull ?: return null
            val writer = list[4].string() ?: return null
            if (!groupId.matches(writer) || clock !in 0..now + 86_400_000) return null
            val value = list[2]
            val valid = when (field) {
                "group" -> groupId.matches(id) && nullableString(value) { it.isNotEmpty() && chatGroupName(it) == it }
                "colours" -> groupId.matches(id) && value is JsonArray && value.size == 2 && value.all { nullableString(it, colour::matches) }
                "image" -> groupId.matches(id) && nullableString(value) { it.length <= 24000 && imageData.matches(it) }
                "move" -> chatId.matches(id) && nullableString(value, groupId::matches)
                "pin" -> chatId.matches(id) && value is JsonPrimitive && !value.isString && value.booleanOrNull != null
                "order" -> id.isEmpty() && value is JsonArray && value.size <= 250 && value.toSet().size == value.size &&
                    value.all { it.string()?.let(groupId::matches) == true }
                else -> false
            }
            return if (valid) ChatLayoutEntry(field, id, value, clock, writer) else null
        }
    }
}

/** Wire-compatible with the browser. The opaque address identifies an
 * installation's shard. Register stamps let other installations merge it. */
internal class ChatGroupSync(
    private val signer: ParticipantSigner, private val storage: ProjectStorage,
    private val transport: RoomTransport?, private val scope: CoroutineScope,
    private val current: () -> Boolean, private val canSync: () -> Boolean,
    private val changed: (ChatLayout) -> Unit, private val beforePublish: suspend () -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
) {
    companion object {
        const val LABEL = "kithmoot.chat-groups.v1"
        private const val KIND = 30078
        private val shardName = Regex("layout|[a-f0-9]{2}|(?:group|image)-[a-f0-9]{32}")
        internal fun address(writer: String, shard: String): String =
            MessageDigest.getInstance("SHA-256").digest("$writer:$shard".toByteArray()).toHex()
        private fun tags(address: String) = listOf(listOf("d", address), listOf("l", LABEL))
    }
    private data class Saved(val entry: ChatLayoutEntry, val pending: Boolean)
    private val gate = Mutex()
    private val work = Channel<Unit>(Channel.CONFLATED)
    private val entries = mutableMapOf<String, Saved>()
    private val seen = linkedSetOf<String>()
    private val writer = Entropy.bytes(16).toHex()
    private val sentAt = mutableMapOf<String, Long>()
    private var acquired = false
    private var ready = false
    private var waiting = false
    private val online get() = transport != null && signer.canEncrypt && current() && canSync()

    suspend fun run() = coroutineScope {
        try {
            gate.withLock {
                storage.acquire()
                acquired = true
                val cached = storage.load()?.let { Json.parseToJsonElement(it).jsonArray }.orEmpty()
                for (item in cached) {
                    val saved = item.jsonArray
                    val entry = ChatLayoutEntry.parse(saved[0], now()) ?: continue
                    entries[entry.key] = Saved(entry, saved[1].jsonPrimitive.boolean)
                }
                ready = true
                report()
            }
            if (online) {
                launch {
                    val filter = Filter(kinds = listOf(KIND), authors = listOf(signer.pubkey), tags = mapOf("#l" to listOf(LABEL)))
                    transport!!.subscribe(listOf(filter)).collect { event ->
                        try { receive(event) }
                        catch (error: CancellationException) { throw error }
                        catch (_: Exception) { if (current()) gate.withLock { report("A chat group update could not be read.") } }
                    }
                }
                for (signal in work) {
                    try { flush() }
                    catch (error: Exception) {
                        if (error is CancellationException && error !is TimeoutCancellationException) throw error
                        gate.withLock { waiting = true; report() }
                        delay(30_000)
                        work.trySend(Unit)
                    }
                }
            } else awaitCancellation()
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) { if (current()) gate.withLock { report("Chat groups could not be opened.") } }
        finally { withContext(NonCancellable) { gate.withLock { if (acquired) storage.release(); acquired = false; ready = false } } }
    }

    init { work.trySend(Unit) }

    private fun snapshot(error: String? = null): ChatLayout {
        val order = (entries["order:"]?.entry?.value as? JsonArray).orEmpty().mapNotNull { it.string() }
        val names = entries.values.map { it.entry }.filter { it.field == "group" && it.value != JsonNull }.associateBy { it.id }
        val groups = (order + names.keys.sorted()).distinct().mapNotNull { id ->
            val name = names[id]?.value?.string() ?: return@mapNotNull null
            val colours = entries["colours:$id"]?.entry?.value as? JsonArray
            ChatGroup(id, name, colours?.get(0)?.string(), colours?.get(1)?.string(), entries["image:$id"]?.entry?.value?.string())
        }
        val moves = entries.values.map { it.entry }.filter { it.field == "move" && it.value.string() in names }
            .associate { it.id to it.value.string()!! }
        val pins = entries.values.map { it.entry }.filter { it.field == "pin" }.associate { it.id to it.value.jsonPrimitive.boolean }
        return ChatLayout(ready, online, waiting, error, groups, moves, pins)
    }
    private fun report(error: String? = null) { if (current()) changed(snapshot(error)) }
    private suspend fun persist(values: Map<String, Saved>) {
        storage.save(JsonArray(values.values.map { JsonArray(listOf(it.entry.wire(), JsonPrimitive(it.pending))) }).toString())
        entries.clear()
        entries.putAll(values)
    }

    fun change(edit: ChatGroupEdit) {
        scope.launch {
            gate.withLock {
                if (!ready || !current()) return@withLock
                try {
                    val next = entries.toMutableMap()
                    fun set(field: String, id: String, value: JsonElement) {
                        val old = next["$field:$id"]?.entry
                        if (old?.value == value) return
                        val entry = ChatLayoutEntry(field, id, value, maxOf(now(), (old?.clock ?: 0) + 1), writer)
                        require(ChatLayoutEntry.parse(entry.wire(), now()) != null)
                        next[entry.key] = Saved(entry, true)
                    }
                    val ids = snapshot().groups.map { it.id }
                    fun order(items: List<String>) = set("order", "", JsonArray(items.map(::JsonPrimitive)))
                    when (edit) {
                        is ChatGroupEdit.Save -> {
                            val id = edit.id ?: Entropy.bytes(16).toHex()
                            if (edit.id != null) require(id in ids) else require(ids.size < 250)
                            val name = chatGroupName(edit.name)
                            require(name.isNotEmpty())
                            require(edit.chats.isEmpty() || edit.id == null && edit.chats.size == 2)
                            if (name != edit.original?.name) set("group", id, json(name))
                            if (edit.background != edit.original?.background || edit.text != edit.original?.text) {
                                set("colours", id, JsonArray(listOf(json(edit.background), json(edit.text))))
                            }
                            if (edit.image != edit.original?.image) set("image", id, json(edit.image))
                            if (edit.id == null) order(ids + id)
                            for (chat in edit.chats) set("move", chat, json(id))
                        }
                        is ChatGroupEdit.Delete -> {
                            set("group", edit.id, JsonNull)
                            if ("image:${edit.id}" in next) set("image", edit.id, JsonNull)
                            order(ids - edit.id)
                        }
                        is ChatGroupEdit.Order -> order(edit.ids)
                        is ChatGroupEdit.Move -> {
                            require(edit.to == null || edit.to in ids)
                            set("move", edit.chat, json(edit.to))
                        }
                        is ChatGroupEdit.Pin -> set("pin", edit.chat, JsonPrimitive(edit.pinned))
                        is ImportChatPins -> for (id in edit.ids) {
                            if (chatId.matches(id) && "pin:$id" !in next) {
                                val legacy = ChatLayoutEntry("pin", id, JsonPrimitive(true), 0, writer)
                                next[legacy.key] = Saved(legacy, true)
                            }
                        }
                    }
                    if (next != entries) persist(next)
                    report()
                    work.trySend(Unit)
                } catch (error: CancellationException) { throw error }
                catch (_: Exception) { report("That chat group change could not be saved.") }
            }
        }
    }

    private suspend fun receive(event: NostrEvent) {
        val address = event.tags.firstOrNull()?.getOrNull(1) ?: return
        if (!online || event.kind != KIND || event.pubkey != signer.pubkey || event.content.length > 90000 ||
            !chatId.matches(address) || event.tags != tags(address) || !Events.verify(event) || !seen.add(event.id)) return
        if (seen.size > 2048) seen.remove(seen.first())
        val raw = Json.parseToJsonElement(signer.nip44Decrypt(signer.pubkey, event.content)).jsonObject
        if (raw["v"] != JsonPrimitive(1)) return
        val from = raw["writer"]?.string()?.takeIf(groupId::matches) ?: return
        val shard = raw["shard"]?.string()?.takeIf(shardName::matches) ?: return
        if (address(from, shard) != address) return
        val wire = raw["entries"] as? JsonArray ?: return
        if (wire.size > 1200) return
        val incoming = wire.map { ChatLayoutEntry.parse(it, now())?.takeIf { entry -> entry.shard == shard } ?: return }
        gate.withLock {
            if (!online) return
            val next = entries.toMutableMap()
            for (entry in incoming) if (entry.wins(next[entry.key]?.entry)) next[entry.key] = Saved(entry, false)
            if (next != entries) { persist(next); report() }
        }
    }

    private suspend fun flush() {
        val relay = transport ?: return
        while (online) {
            val (shard, readyToSend) = gate.withLock {
                val shard = entries.values.firstOrNull { it.pending }?.entry?.shard
                if (shard == null) {
                    if (waiting) { waiting = false; report() }
                    return
                }
                shard to entries.values.map { it.entry }.filter { it.shard == shard }
            }
            val at = maxOf(now() / 1000, (sentAt[shard] ?: 0) + 1)
            val tags = tags(address(writer, shard))
            val raw = buildJsonObject {
                put("v", 1)
                put("writer", writer)
                put("shard", shard)
                put("entries", JsonArray(readyToSend.map { it.wire() }))
            }
            beforePublish()
            if (!online) return
            val content = signer.nip44Encrypt(signer.pubkey, raw.toString())
            if (!online) return
            val event = signer.sign(KIND, at, tags, content)
            if (!online) return
            require(event.kind == KIND && event.pubkey == signer.pubkey && event.createdAt == at &&
                event.tags == tags && event.content == content && Events.verify(event))
            beforePublish()
            if (!online) return
            sentAt[shard] = at
            check(relay.publishConfirmedGuarded(event, relay.publicationGeneration(), { online }))
            gate.withLock {
                if (!online) return
                val next = entries.toMutableMap()
                for (entry in readyToSend) if (next[entry.key] == Saved(entry, true)) next[entry.key] = Saved(entry, false)
                if (next != entries) persist(next)
            }
        }
    }
}
