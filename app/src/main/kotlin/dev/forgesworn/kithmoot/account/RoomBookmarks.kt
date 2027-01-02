package dev.forgesworn.kithmoot.account

import dev.forgesworn.kithmoot.crypto.hexToBytes
import dev.forgesworn.kithmoot.protocol.*
import dev.forgesworn.kithmoot.relay.Filter
import dev.forgesworn.kithmoot.relay.RoomTransport
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import java.util.Base64
import java.util.UUID

/** An invitation, never an admitted device or a copied message archive.
 *  [admission] is the room secret (hex) of a group this account has joined, so
 *  another device opens the room without the group's signed invitation, which
 *  public relays drop within a day or two; or of a room the account keeps on a
 *  node, so a device with the room's [owner] key opens it without the keeper. It sits beside `room` in the record,
 *  is encrypted to the account's own key like the rest of it, and never names a
 *  temporary delegated admission. A relay may keep an old copy of a replaceable
 *  record, so a tombstone removes it only from the record the account reads.
 *  Wire-compatible with `admission` in app/src/room-bookmarks.ts.
 *
 *  A conference room's [endsAt] travels too, so the list on another device
 *  shows it ended without opening it; so do [destruct] and [startsAt], so
 *  another device knows the room self-destructs, and scales its countdown the
 *  same way, without opening it. Wire-compatible with
 *  `endsAt`, `destruct` and `startsAt` in the web client's `room` record. */
data class AccountRoom(val roomId: String, val link: String, val name: String?, val openedAt: Long, val admission: String? = null,
    val endsAt: Long? = null, val destruct: Boolean = false, val startsAt: Long? = null, val owner: AccountRoomOwner? = null,
    /** Personal label, wire-compatible with the web client's encrypted room bookmark. */
    val chatLabel: String? = null) {
    val label: String get() = name ?: "Room ${roomId.take(8)}"
    override fun toString(): String = "AccountRoom($roomId)"
}

/** A room's owner key as the account's devices share it, with the people the
 *  room counts as members and those removed from it (empty for ordinary persistent
 *  rooms). Wire-compatible with `owner` in app/src/room-bookmarks.ts and
 *  app/src/room-owner-share.ts. Both lists only grow, and a removal wins over
 *  membership. This phone keeps what a record carries through its own saves;
 *  nothing here reads the key. */
class AccountRoomOwner private constructor(val key: String, val members: List<String>, val removed: List<String>) {
    override fun equals(other: Any?) = other is AccountRoomOwner && key == other.key && members == other.members && removed == other.removed
    override fun hashCode() = key.hashCode()
    override fun toString(): String = "AccountRoomOwner(…)"
    fun toJson(): JsonObject = buildJsonObject {
        put("key", key); put("members", JsonArray(members.map(::JsonPrimitive))); put("removed", JsonArray(removed.map(::JsonPrimitive)))
    }
    companion object {
        const val LIST_CAP = 256
        private val HEX = Regex("[0-9a-f]{64}")
        private fun list(value: JsonElement?): List<String> = ((value as? JsonArray) ?: JsonArray(emptyList()))
            .mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.takeIf(HEX::matches) }.distinct()
        /** A well-formed owner, or null: a malformed one is dropped, never the record. */
        fun read(value: JsonElement?): AccountRoomOwner? {
            val obj = value as? JsonObject ?: return null
            val key = (obj["key"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf(HEX::matches) ?: return null
            if (key.all { it == '0' }) return null
            val removed = list(obj["removed"]).take(LIST_CAP)
            return AccountRoomOwner(key, list(obj["members"]).filter { it !in removed }.take(LIST_CAP), removed)
        }
        fun of(key: String, members: Collection<String>, removed: Collection<String>): AccountRoomOwner? = read(buildJsonObject {
            put("key", key); put("members", JsonArray(members.map(::JsonPrimitive))); put("removed", JsonArray(removed.map(::JsonPrimitive)))
        })
        /** [held]'s key stays; the lists are joined. */
        fun merge(held: AccountRoomOwner?, incoming: AccountRoomOwner?): AccountRoomOwner? = when {
            held == null -> incoming
            incoming == null -> held
            else -> read(buildJsonObject {
                put("key", held.key)
                put("members", JsonArray((held.members + incoming.members).map(::JsonPrimitive)))
                put("removed", JsonArray((held.removed + incoming.removed).map(::JsonPrimitive)))
            })
        }
    }
}

enum class RoomBookmarkFailure { CACHE, DECRYPTION, LOOKUP }

data class RoomBookmarkSnapshot(val rooms: List<AccountRoom> = emptyList(), val ready: Boolean = false,
    val syncing: Boolean = false, val pending: Int = 0, val error: String? = null,
    val failure: RoomBookmarkFailure? = null)

/** Wire-compatible with app/src/room-bookmarks.ts in the web app. */
class RoomBookmarks(
    private val signer: ParticipantSigner,
    private val transport: RoomTransport,
    private val storage: ProjectStorage,
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
    /** Waits out [AccountWriteHold] before each relay publish. */
    private val beforePublish: suspend () -> Unit = {},
    /**
     * A room the account's records now say was removed, by another of the
     * person's devices or this one: told for each tombstone once the first
     * lookup has settled (so an old tombstone a relay sends before the newer
     * record that replaced it is never mistaken for the latest word), then
     * for each new one as it arrives. Must not block. The app wipes a
     * self-destructing room it still holds; any other room it leaves alone.
     */
    private val onTombstone: (String) -> Unit = {},
) {
    // Validation parses the link, checks the room secret and verifies any
    // owner key. Keep that result for this exact, immutable record. Repeating
    // it for every room on each arrival makes loading the list quadratic.
    private class Record(val event: NostrEvent, val value: JsonObject, val room: AccountRoom?) {
        val roomId get() = value.getValue("roomId").jsonPrimitive.content
        val d get() = event.tags.first { it.firstOrNull() == "d" }[1]
    }
    private val gate = Mutex()
    private val syncGate = Mutex()
    private val sendGate = Mutex()
    private var records = linkedMapOf<String, Record>()
    private var pending = linkedMapOf<String, Record>()
    /** Records this lookup found still on a relay, sent again quietly after
     *  [pending] in case another relay has dropped them. */
    private val resend = ArrayDeque<Record>()
    /** Records already put back by this instance, by `d`. */
    private val repaired = mutableSetOf<String>()
    private var collector: Job? = null
    private var acquired = false
    private var loaded = false
    private var ready = false
    private var syncing = false
    private var fatal: String? = null
    private var error: String? = null
    private var lookupFailure: RoomBookmarkFailure? = null
    @Volatile private var closed = false
    private val mutable = MutableStateFlow(RoomBookmarkSnapshot())
    @Volatile private var removedRoomIds: Set<String> = emptySet()
    fun forgotten(roomId: String): Boolean = roomId in removedRoomIds
    val state: StateFlow<RoomBookmarkSnapshot> = mutable.asStateFlow()
    val identity get() = signer.pubkey
    private fun live() = check(!closed) { "Room sync has closed" }
    private fun emit() {
        val current = records + pending
        removedRoomIds = current.values.filter { it.room == null }.map { it.roomId }.toSet()
        mutable.value = RoomBookmarkSnapshot(current.values.mapNotNull { it.room }
            .sortedWith(compareByDescending<AccountRoom> { it.openedAt }.thenBy { it.roomId }),
            ready && fatal == null && !closed, syncing && !closed, pending.size, fatal ?: error,
            if (fatal != null) RoomBookmarkFailure.CACHE else lookupFailure)
    }
    private fun isRecord(e: NostrEvent): Boolean = e.kind == KIND && e.pubkey == identity &&
        e.content.length <= 60_000 && e.createdAt >= 0 && e.createdAt <= now() / 1000 + 60 &&
        e.tags.count { it.firstOrNull() == "d" } == 1 &&
        e.tags.any { it.size == 2 && it[0] == "d" && ADDRESS.matches(it[1]) } &&
        e.tags.any { it.size >= 2 && it[0] == "l" && it[1] == APP } && Events.verify(e)

    private fun validate(e: NostrEvent, value: JsonObject): Record {
        require(HEX.matches(value.getValue("roomId").jsonPrimitive.content))
        val at = value.getValue("at").jsonPrimitive
        require(!at.isString && at.long in 0..9_007_199_254_740_991L && at.long / 1000 == e.createdAt)
        return Record(e, value, room(value))
    }

    private fun room(value: JsonObject): AccountRoom? {
        val r = value["room"] ?: return null
        val obj = r.jsonObject
        val id = obj.getValue("roomId").jsonPrimitive.content
        require(id == value.getValue("roomId").jsonPrimitive.content)
        val link = obj.getValue("link").jsonPrimitive.content
        val opened = obj.getValue("openedAt").jsonPrimitive
        require(!opened.isString && opened.long >= 0)
        validateLink(link, id, opened.long)
        // Read as the web reads them: an end that is not a positive safe
        // integer, a flag that is not exactly true, or a start that is not a
        // number is dropped, never the record.
        val ends = (obj["endsAt"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.takeIf { it in 1..9_007_199_254_740_991L }
        val destruct = (obj["destruct"] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull == true
        val startsAt = (obj["startsAt"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.takeIf { it >= 0 }
        return AccountRoom(id, link, DisplayName.sanitise(obj["name"]?.jsonPrimitive?.content), opened.long, admission(value, id),
            ends, destruct, startsAt, AccountRoomOwner.read(value["owner"]),
            chatLabel = DisplayName.sanitise((obj["chatLabel"] as? JsonPrimitive)?.takeIf { it.isString }?.content))
    }

    /** A secret is kept only when it derives the room's own id; otherwise the
     *  room is still listed and the secret is ignored. */
    private fun admission(value: JsonObject, roomId: String): String? {
        val secret = (value["admission"] as? JsonObject)?.get("secret")?.jsonPrimitive?.takeIf { it.isString }?.content ?: return null
        if (!HEX.matches(secret)) return null
        return try { secret.takeIf { deriveRoom(it.hexToBytes()).roomId == roomId } } catch (_: Exception) { null }
    }

    private suspend fun persist(next: Map<String, Record> = records, out: Map<String, Record> = pending) {
        live()
        val raw = buildJsonObject {
            put("v", 1); put("identity", identity)
            fun entries(values: Map<String, Record>) = JsonArray(values.values.map {
                buildJsonObject { put("event", it.event.toJson()); put("value", it.value) }
            })
            put("records", entries(next)); put("pending", entries(out))
        }.toString()
        try {
            check(next.size <= 1024 && out.size <= 1024 && raw.toByteArray().size <= MAX_CACHE_BYTES)
            storage.save(raw)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            fatal = "Room sync could not save its cache. Your existing data has been kept."; emit(); throw e
        }
        live()
    }

    suspend fun open() {
        try {
            gate.withLock {
                live(); check(!acquired); storage.acquire(); acquired = true
                storage.load()?.let { raw ->
                    require(raw.toByteArray().size <= MAX_CACHE_BYTES)
                    val root = Json.parseToJsonElement(raw).jsonObject
                    require(root["v"] == JsonPrimitive(1) && root["identity"] == JsonPrimitive(identity))
                    fun read(key: String): LinkedHashMap<String, Record> {
                        val entries = root.getValue(key).jsonArray; require(entries.size <= 1024)
                        val result = linkedMapOf<String, Record>()
                        for (entry in entries) {
                            val obj = entry.jsonObject; val event = NostrEvent.fromJson(obj.getValue("event"))
                            require(isRecord(event))
                            val record = validate(event, obj.getValue("value").jsonObject)
                            require(result.put(record.roomId, record) == null)
                        }
                        return result
                    }
                    records = read("records"); pending = read("pending")
                }
                loaded = true; emit()
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            fatal = "Saved room bookmarks could not be opened. Your data has been kept."; emit(); throw e
        }
        refresh()
    }

    suspend fun refresh() = syncGate.withLock {
        gate.withLock {
            live(); check(loaded && fatal == null)
            syncing = true; ready = false; error = null; lookupFailure = null; emit()
        }
        collector?.cancelAndJoin()
        val filters = listOf(Filter(kinds = listOf(KIND), authors = listOf(identity), tags = mapOf("#l" to listOf(APP))))
        try {
            collector = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                try { transport.subscribe(filters).collect { receive(it) } }
                catch (e: Exception) {
                    if (e is CancellationException) throw e
                    gate.withLock { reportLookupFailure(e); emit() }
                }
            }
            val found = transport.queryAvailable(filters)
            for (event in found) receive(event)
            val tombstoned = gate.withLock { live(); repair(found); ready = collector?.isActive == true; syncing = false; emit()
                if (ready) (records + pending).filterValues { it.value["room"] == null }.keys.toList() else emptyList() }
            tombstoned.forEach { runCatching { onTombstone(it) } }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            gate.withLock { syncing = false; reportLookupFailure(e); emit() }
        }
    }

    private fun reportLookupFailure(error: Exception) {
        ready = false
        if (error is SignerException || lookupFailure == RoomBookmarkFailure.DECRYPTION) {
            lookupFailure = RoomBookmarkFailure.DECRYPTION
            this.error = "Your signer could not decrypt a room bookmark. Allow NIP-44 decryption for KithMoot, then retry room sync."
        } else {
            lookupFailure = RoomBookmarkFailure.LOOKUP
            this.error = "Room lookup could not finish. Check your relay settings, then retry."
        }
    }

    /**
     * Puts back this account's records the relays have lost. Relays drop
     * events, and devices read different relays: a room left on one relay
     * never reaches a device that does not read it, and nothing else would
     * send it again, because the device holding it counts it published. A
     * record no relay returned at its latest goes back into [pending]; every
     * other one is sent again quietly by [retry], since the lookup merges
     * relays and cannot say which still hold it. Each goes back as its exact
     * signed event, so a tombstone and the room it removed keep their order.
     * A lookup that found nothing may only mean no relay answered, so it
     * repairs nothing. Same as `#repair` in app/src/room-bookmarks.ts.
     */
    private suspend fun repair(found: List<NostrEvent>) {
        val seen = HashMap<String, Long>()
        for (event in found) if (isRecord(event)) {
            val d = event.tags.first { it.firstOrNull() == "d" }[1]
            seen[d] = maxOf(seen[d] ?: -1, event.createdAt)
        }
        if (seen.isEmpty()) return
        val lost = linkedMapOf<String, Record>()
        for ((roomId, record) in records) {
            if (roomId in pending || !repaired.add(record.d)) continue
            if ((seen[record.d] ?: -1) >= record.event.createdAt) resend.addLast(record)
            else lost[roomId] = record
        }
        if (lost.isEmpty()) return
        val out = LinkedHashMap(pending).apply { putAll(lost) }
        persist(out = out); pending = out
    }

    private suspend fun receive(event: NostrEvent) {
        val tombstone = receiveLocked(event)
        if (tombstone != null) runCatching { onTombstone(tombstone) }
    }

    /** The room a newly taken tombstone removes, once the first lookup has settled; null otherwise. */
    private suspend fun receiveLocked(event: NostrEvent): String? = gate.withLock {
        live(); if (fatal != null || records.values.any { it.event.id == event.id } || !isRecord(event)) return@withLock null
        // An empty signed record has no ciphertext to send to the signer.
        if (event.content.isEmpty()) return@withLock null
        val text = try { signer.nip44Decrypt(identity, event.content) }
        catch (e: CancellationException) { throw e }
        catch (e: SignerException) { throw e }
        catch (_: Exception) { return@withLock null }
        live()
        val incoming = try { validate(event, Json.parseToJsonElement(text).jsonObject) }
        catch (_: Exception) { return@withLock null }
        val old = records[incoming.roomId]
        if (old != null && !newer(event, old.event)) return@withLock null
        val next = LinkedHashMap(records).apply { put(incoming.roomId, incoming) }
        val out = LinkedHashMap(pending)
        out[incoming.roomId]?.let { if (it.event.id == event.id || newer(event, it.event)) out.remove(incoming.roomId) }
        persist(next, out); records = next; pending = out; emit()
        incoming.roomId.takeIf { ready && incoming.value["room"] == null && (out[incoming.roomId] ?: next[incoming.roomId]) === incoming }
    }

    suspend fun save(room: AccountRoom) {
        validateLink(room.link, room.roomId, room.openedAt)
        require(HEX.matches(room.roomId) && room.openedAt >= 0)
        change(room.roomId, room)
    }

    suspend fun remove(roomId: String) { require(HEX.matches(roomId)); change(roomId, null) }

    private suspend fun change(roomId: String, room: AccountRoom?) {
        gate.withLock {
            live(); check(loaded && fatal == null) { "Room bookmarks are unavailable" }
            val old = pending[roomId] ?: records[roomId]
            val previous = old?.room
            // A save from a device that holds no secret keeps the one the record
            // carries: the record is last-writer-wins and would otherwise drop it.
            // Likewise the end, the start and self-destruct, which no save takes back,
            // and the owner key another of the account's devices shared.
            val cleaned = room?.copy(name = DisplayName.sanitise(room.name), chatLabel = DisplayName.sanitise(room.chatLabel), admission = room.admission ?: previous?.admission,
                endsAt = room.endsAt ?: previous?.endsAt, destruct = room.destruct || previous?.destruct == true,
                startsAt = previous?.startsAt ?: room.startsAt, owner = AccountRoomOwner.merge(room.owner, previous?.owner))
            if (old != null && previous?.link == cleaned?.link && previous?.name == cleaned?.name && previous?.admission == cleaned?.admission &&
                previous?.endsAt == cleaned?.endsAt && previous?.destruct == cleaned?.destruct && previous?.startsAt == cleaned?.startsAt &&
                previous?.owner == cleaned?.owner && previous?.chatLabel == cleaned?.chatLabel) return@withLock
            val at = maxOf(now(), ((old?.event?.createdAt ?: -1) + 1) * 1000)
            check(at <= now() + 60_000) { "Too many room changes at once. Try again shortly." }
            val value = buildJsonObject {
                put("roomId", roomId); put("at", at)
                cleaned?.let { r -> put("room", buildJsonObject {
                    put("roomId", r.roomId); put("link", r.link); r.name?.let { put("name", it) }
                    put("openedAt", r.openedAt); put("readAt", 0)
                    r.chatLabel?.let { put("chatLabel", it) }
                    r.endsAt?.let { put("endsAt", it) }
                    if (r.destruct) put("destruct", true)
                    r.startsAt?.let { put("startsAt", it) }
                }) }
                cleaned?.admission?.let { put("admission", buildJsonObject { put("secret", it) }) }
                cleaned?.owner?.let { put("owner", it.toJson()) }
            }
            val content = signer.nip44Encrypt(identity, value.toString()); live()
            val tags = listOf(listOf("d", old?.d ?: "$APP.${UUID.randomUUID()}"), listOf("l", APP))
            val event = checkedSignedEvent(signer.sign(KIND, at / 1000, tags, content), identity, KIND, at / 1000, tags, content)
            live()
            val out = LinkedHashMap(pending).apply { put(roomId, validate(event, value)) }
            persist(out = out); pending = out; emit()
        }
        sendChanges(roomId)
    }

    /** Retries exact ciphertext already saved before its first publication. */
    suspend fun retry() = sendChanges(null)

    /** A new save sends its own record. A retry visits each outstanding
     * record once, yielding the send lock between attempts so an older
     * repair cannot hold up a new room for the entire backlog. */
    private suspend fun sendChanges(onlyRoom: String?) {
        try {
            val changes = gate.withLock {
                if (onlyRoom == null) pending.values.toList() else listOfNotNull(pending[onlyRoom])
            }
            for (record in changes) sendGate.withLock attempt@{
                beforePublish()
                if (!gate.withLock { live(); check(loaded && fatal == null); pending[record.roomId] === record }) return@attempt
                val accepted = try { transport.publishConfirmed(record.event) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { false }
                gate.withLock {
                    live()
                    if (pending[record.roomId] !== record) return@withLock
                    if (!accepted) {
                        error = SYNC_UNCONFIRMED
                        emit()
                        return@withLock
                    }
                    val next = LinkedHashMap(records)
                    if (next[record.roomId]?.let { newer(it.event, record.event) } != true) next[record.roomId] = record
                    val out = LinkedHashMap(pending).apply { if (get(record.roomId)?.event?.id == record.event.id) remove(record.roomId) }
                    persist(next, out); records = next; pending = out
                    if (out.isEmpty() && lookupFailure == null) error = null
                    emit()
                }
            }
            if (onlyRoom != null) return
            while (true) sendGate.withLock {
                beforePublish()
                val event = gate.withLock {
                    live()
                    // Check the exact record in constant time. A later edit or
                    // removal must not be followed by an old repair.
                    generateSequence { resend.removeFirstOrNull() }.firstOrNull { old ->
                        records[old.roomId] === old && old.roomId !in pending
                    }?.event
                } ?: return
                // Best effort: the relay that dropped it, or the next lookup.
                try { transport.publishConfirmed(event) } catch (e: Exception) { if (e is CancellationException) throw e }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            gate.withLock { error = SYNC_UNCONFIRMED; emit() }
        }
    }

    suspend fun close() {
        closed = true; collector?.cancelAndJoin()
        gate.withLock { if (acquired) { storage.release(); acquired = false }; emit() }
    }

    companion object {
        private const val SYNC_UNCONFIRMED = "Room changes are saved on this phone, but relay sync was not confirmed. Retry room sync."
        const val APP = "kithmoot.rooms.v1"
        const val KIND = 30078
        const val MAX_CACHE_BYTES = 8 * 1024 * 1024
        private val HEX = Regex("[0-9a-f]{64}")
        private val ADDRESS = Regex("kithmoot\\.rooms\\.v1\\.[0-9a-f-]{36}")
        private fun newer(a: NostrEvent, b: NostrEvent) = a.createdAt > b.createdAt || (a.createdAt == b.createdAt && a.id < b.id)

        /** Decode locally; a synced URL must never open a remote website or enrol a device.
         *  A room made on a node is checked as the web checks it: against the
         *  time it was opened, so an ended room stays listed, and only when its
         *  signed record names this room. Its link only asks to join. */
        fun validateLink(link: String, roomId: String, openedAt: Long? = null) {
            require(link.length <= 16_384)
            // A node-room link, long or short, carries no pairing secret.
            NodeRooms.parseLink(link, openedAt ?: (System.currentTimeMillis() / 1000))?.let { node ->
                require(node.room == roomId) { "The hosted room link names another room" }
                return
            }
            val fragment = link.substringAfter('#', "")
            val payload = Json.parseToJsonElement(String(Base64.getUrlDecoder().decode(fragment), Charsets.UTF_8)).jsonObject
            require("c" !in payload && "k" !in payload) { "Pairing links cannot be synced" }
            if (decodeInvitationUrl(link) == null) {
                val legacy = decodeJoinUrl(link)
                try { require(deriveRoom(legacy.secret).roomId == roomId) } finally { legacy.secret.fill(0) }
            }
        }
    }
}
