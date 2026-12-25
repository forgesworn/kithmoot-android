package dev.forgesworn.kithmoot.storage

import android.content.Context
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.session.FILE_KEY_DELETE_SECONDS
import dev.forgesworn.kithmoot.session.OwnFileKey
import dev.forgesworn.kithmoot.session.deleteUploadedMedia
import dev.forgesworn.kithmoot.session.mediaAuthorisation
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

/** This device's file key (session/OwnFileServer.kt), device-encrypted and never backed up. */
fun ownFileKey(context: Context) = OwnFileKey(EncryptedRoomStorage(context, "kithmoot.file-key.v1", 64, "KithMoot file key v1".toByteArray(Charsets.UTF_8)))

/**
 * The permission sent for a delete. The kept one lasts until the room's files
 * are due, and a person's own Wildbloom Node takes none that lives longer than
 * five minutes. The file key outlives the room, so what it signed is signed
 * again as it is sent.
 */
internal fun sentDeletion(kept: NostrEvent, origin: String, hash: String, now: Long, fileKey: () -> ByteArray?): NostrEvent {
    val own = fileKey()?.takeIf { Schnorr.publicKeyHex(it) == kept.pubkey } ?: return kept
    return mediaAuthorisation("delete", hash, origin, own, now, now + FILE_KEY_DELETE_SECONDS)
}

/** Device-encrypted, narrowly scoped delete permissions survive a room wipe until the host confirms deletion. */
class MediaUploadLedger internal constructor(
    private val vault: RoomStorage,
    private val fileKey: () -> ByteArray?,
    private val clock: () -> Long = { System.currentTimeMillis() / 1000 },
    private val deleteFile: suspend (origin: String, hash: String, permission: NostrEvent) -> Boolean = { origin, hash, permission -> deleteUploadedMedia(origin, hash, permission) },
    private val deleteGroupFile: suspend (url: String, permission: NostrEvent) -> Boolean = { url, permission ->
        dev.forgesworn.kithmoot.session.deleteGroupBlob(url, permission) is dev.forgesworn.kithmoot.session.GroupBlobDeleteOutcome.Deleted },
) {
    constructor(context: Context) : this(EncryptedRoomStorage(context, "kithmoot.media-uploads.v1"), ownFileKey(context)::existing)
    private fun load(): List<JsonObject> = vault.read()?.let { bytes -> try { Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonArray.map { it.jsonObject } } finally { bytes.fill(0) } }.orEmpty()
    private fun save(entries: List<JsonObject>) { val bytes = JsonArray(entries).toString().toByteArray(); try { vault.write(bytes) } finally { bytes.fill(0) } }
    fun record(room: String, origin: String, hash: String, deletion: NostrEvent) = synchronized(lock) {
        val entries = withSpace()
        save(entries + buildJsonObject { put("room", room); put("origin", origin); put("hash", hash); put("deletion", deletion.toJson()) })
    }
    /**
     * A file this device put on one of a room's own storage nodes (S5): its
     * exact URL and a single-use delete token for it, which a node takes for a
     * week. Recorded once the node has the file. [due] can sign it again, so
     * one that has run out is let go only when the journal needs the space: the
     * claim stays with the group, whose keeper can remove it.
     */
    fun recordGroup(room: String, url: String, hash: String, deletion: NostrEvent) = synchronized(lock) {
        val entries = withSpace()
        save(entries + buildJsonObject { put("room", room); put("url", url); put("hash", hash); put("group", true); put("deletion", deletion.toJson()) })
    }
    /** The journal, with room for one more: when it is full, permissions that ran out before anybody used them make way. */
    private fun withSpace(): List<JsonObject> {
        val all = load()
        val now = clock()
        val entries = if (all.size < MOST_ENTRIES) all else all.filterNot { it["due"]?.jsonPrimitive?.booleanOrNull != true && it.kept().ranOut(now) }
        require(entries.size < MOST_ENTRIES) { "The file cleanup journal is full. Retry pending deletions first." }
        return entries
    }
    /** How many files this device sent in [room] that a server can still be asked to delete, and has not been. */
    fun sentFrom(room: String): Int = synchronized(lock) {
        val canAsk = askable()
        load().filter { it.isIn(room) && canAsk(it) }.mapNotNull { it["hash"] }.distinct().size
    }
    /** Whether an entry's permission still works, or can be signed again: a group's by [due]'s renew, a person's own server's by the file key. */
    private fun askable(): (JsonObject) -> Boolean {
        val now = clock()
        val own by lazy { fileKey()?.let { key -> try { Schnorr.publicKeyHex(key) } finally { key.fill(0) } } }
        return { entry ->
            val kept = entry.kept()
            kept != null && (entry["group"]?.jsonPrimitive?.booleanOrNull == true || !kept.ranOut(now) || kept.pubkey == own)
        }
    }
    private fun JsonObject.kept(): NostrEvent? = runCatching { NostrEvent.fromJson(getValue("deletion").jsonObject) }.getOrNull()
    private fun NostrEvent?.ranOut(now: Long) = (this?.tagValue("expiration")?.toLongOrNull() ?: 0) <= now
    /**
     * Ask for one file, or for every file of [room] but those in [keep], to be
     * deleted. [renew] signs a group file's delete again: the one kept with it
     * lasts a week. Returns how many files were asked for.
     */
    fun due(room: String? = null, hash: String? = null, keep: Set<String> = emptySet(),
        renew: ((url: String, hash: String) -> NostrEvent?)? = null): Int = synchronized(lock) {
        val entries = load()
        val asked = HashSet<String>()
        val canAsk = askable()
        val updated = entries.map { entry ->
            val file = entry["hash"]?.jsonPrimitive?.content
            if (!((room != null && entry.isIn(room) && file !in keep) || (hash != null && file == hash))) return@map entry
            if (file != null && canAsk(entry)) asked += file
            val fresh = entry["url"]?.jsonPrimitive?.content?.let { url -> file?.let { renew?.invoke(url, it) } }
            JsonObject(entry.filterKeys { it != "room" } + ("due" to JsonPrimitive(true)) + ("after" to JsonPrimitive(clock() + GRACE_SECONDS)) +
                listOfNotNull(fresh?.let { "deletion" to it.toJson() }))
        }
        if (updated != entries) save(updated)
        asked.size
    }
    private fun JsonObject.isIn(room: String) = this["room"]?.jsonPrimitive?.content == room
    /**
     * Asks for a few of the files that are due, longest-waiting first. One that
     * does not go waits longer each time, so a server that has gone never holds
     * up the files behind it.
     */
    suspend fun retry() {
        if (!retrying.compareAndSet(false, true)) return
        try {
            val now = clock()
            val entries = synchronized(lock) { load().filter { it["due"]?.jsonPrimitive?.booleanOrNull == true && it.after() <= now &&
                it.getValue("hash").jsonPrimitive.content !in inFlight } }
            for (entry in entries.sortedBy { it.after() }.take(8)) {
                val done = try { finished(entry, now) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { false }
                synchronized(lock) {
                    save(load().mapNotNull { held -> if (!held.isSameFile(entry)) held else if (done) null else held.waitingLonger() })
                }
            }
        } finally { retrying.set(false) }
    }
    /** True when [entry] needs no more asking: its file has gone, or nothing here can ask for it any more. */
    private suspend fun finished(entry: JsonObject, now: Long): Boolean {
        val kept = entry.kept() ?: return true
        if (entry["group"]?.jsonPrimitive?.booleanOrNull == true)
            return kept.ranOut(now) || deleteGroupFile(entry.getValue("url").jsonPrimitive.content, kept)
        val origin = entry.getValue("origin").jsonPrimitive.content
        val hash = entry.getValue("hash").jsonPrimitive.content
        val permission = sentDeletion(kept, origin, hash, now, fileKey)
        return permission.ranOut(now) || deleteFile(origin, hash, permission)
    }
    private fun JsonObject.after() = this["after"]?.jsonPrimitive?.longOrNull ?: 0
    private fun JsonObject.isSameFile(other: JsonObject) = listOf("hash", "origin", "url").all { this[it] == other[it] }
    private fun JsonObject.waitingLonger(): JsonObject {
        val tries = (this["tries"]?.jsonPrimitive?.intOrNull ?: 0) + 1
        val wait = (GRACE_SECONDS shl tries.coerceAtMost(10)).coerceAtMost(LONGEST_WAIT_SECONDS)
        return JsonObject(this + ("tries" to JsonPrimitive(tries)) + ("after" to JsonPrimitive(clock() + wait)))
    }
    fun begin(hash: String) = synchronized(lock) { inFlight.add(hash); Unit }
    fun finish(hash: String) = synchronized(lock) { inFlight.remove(hash); Unit }
    companion object {
        private const val MOST_ENTRIES = 1000
        /** Time for a send already on its way to finish before its file goes. */
        private const val GRACE_SECONDS = 90L
        /** No longer than this, so a phone that was offline for days asks soon after it is back. */
        private const val LONGEST_WAIT_SECONDS = 60L * 60
        private val retrying = java.util.concurrent.atomic.AtomicBoolean(); private val lock = Any(); private val inFlight = HashSet<String>()
    }
}
