package dev.forgesworn.kithmoot.storage

import android.content.Context
import dev.forgesworn.kithmoot.protocol.NostrEvent
import kotlinx.serialization.json.*

/**
 * Notices this phone signed as a room's keeper that the room's relays have yet
 * to take: a link that was retired, or a room that was ended. They outlive the
 * room, which may be over or removed before a relay can be reached.
 *
 * Only finished, signed events are kept, the same ones the relays are to be
 * given, so nothing here can open a room or sign anything. A notice every relay
 * has taken leaves its id behind: a room still saved here goes on offering it.
 */
internal class OwedNotices(
    private val vault: RoomStorage,
    private val clock: () -> Long = { System.currentTimeMillis() / 1000 },
    private val schedule: Schedule = shared,
) {
    /** When something is next due, so a sweep that looks every few seconds
     * decrypts the list only when there is something to send. Null until read. */
    internal class Schedule { var next: Long? = null }

    /** One notice, for the [relays] that have not taken it. */
    class Owed(val event: NostrEvent, val relays: List<String>)

    constructor(context: Context) : this(EncryptedRoomStorage(context, "kithmoot.owed-notices.v1", MOST_BYTES * 2,
        "KithMoot owed notices v1".toByteArray(Charsets.UTF_8)))

    /** Keep [events] for [relays], but for those kept or finished already. */
    fun keep(events: List<NostrEvent>, relays: List<String>): Unit = synchronized(lock) {
        if (events.isEmpty() || relays.isEmpty()) return
        val rows = load()
        val known = rows.mapTo(HashSet()) { it.id }
        val now = clock()
        val added = events.distinctBy { it.id }.filter { it.id !in known }.map { Row(it.id, it, relays.distinct(), emptySet(), now, 0, now) }
        if (added.isNotEmpty()) save(rows + added)
    }

    /** Those whose next try has come, in the order they were signed. */
    fun due(): List<Owed> = synchronized(lock) {
        val now = clock()
        if ((schedule.next ?: 0) > now) return emptyList()
        load().filter { it.event != null && it.after <= now }.map { Owed(requireNotNull(it.event), it.relays - it.taken) }
    }

    /** What came of a try: who took each event, by its id. Null when the
     * phone had no network, which says nothing about the relays: it looks
     * again soon, and no try is counted. */
    fun tried(events: List<NostrEvent>, taken: Map<String, Set<String>>?): Unit = synchronized(lock) {
        val asked = events.mapTo(HashSet()) { it.id }
        val now = clock()
        save(load().map { row ->
            if (row.id !in asked || row.event == null) return@map row
            if (taken == null) return@map row.copy(after = now + FIRST_PAUSE)
            val told = row.taken + taken[row.id].orEmpty().intersect(row.relays.toSet())
            val tries = row.tries + 1
            when {
                told.containsAll(row.relays) -> row.finished()
                tries >= LEAST_TRIES && now - row.since > KEEP_SECONDS -> row.finished()
                else -> row.copy(taken = told, tries = tries,
                    after = now + minOf(LONGEST_PAUSE, FIRST_PAUSE shl minOf(tries - 1, 16)))
            }
        })
    }

    private data class Row(val id: String, val event: NostrEvent?, val relays: List<String>, val taken: Set<String>,
        val since: Long, val tries: Int, val after: Long) {
        fun finished() = Row(id, null, emptyList(), emptySet(), since, 0, 0)
    }

    private fun load(): List<Row> {
        val bytes = vault.read()
        val rows = if (bytes == null) emptyList() else try {
            Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonArray.map { value ->
                val row = value.jsonObject
                Row(row.getValue("id").jsonPrimitive.content, row["event"]?.jsonObject?.let(NostrEvent::fromJson),
                    row["relays"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty(),
                    row["taken"]?.jsonArray?.mapTo(LinkedHashSet()) { it.jsonPrimitive.content }.orEmpty(),
                    row.getValue("since").jsonPrimitive.long, row["tries"]?.jsonPrimitive?.int ?: 0, row["after"]?.jsonPrimitive?.long ?: 0)
            }
        } finally { bytes.fill(0) }
        schedule.next = next(rows)
        return rows
    }

    private fun save(rows: List<Row>) {
        schedule.next = null
        val kept = withinBounds(rows)
        vault.write(JsonArray(kept.map(::encode)).toString().toByteArray(Charsets.UTF_8))
        schedule.next = next(kept)
    }

    /** A full list lets go of finished ones first, then the oldest: keeping
     * one never stands in the way of removing a room. */
    private fun withinBounds(rows: List<Row>): List<Row> {
        val sizes = rows.associateWith { encode(it).toString().toByteArray(Charsets.UTF_8).size + 1 }
        var over = sizes.values.sum() - MOST_BYTES
        if (over <= 0) return rows
        val gone = HashSet<String>()
        for (row in rows.sortedWith(compareBy<Row> { it.event != null }.thenBy { it.since })) {
            if (over <= 0) break
            gone += row.id; over -= sizes.getValue(row)
        }
        return rows.filter { it.id !in gone }
    }

    private fun encode(row: Row) = buildJsonObject {
        put("id", row.id); put("since", row.since)
        if (row.event != null) {
            put("event", row.event.toJson())
            put("relays", JsonArray(row.relays.map(::JsonPrimitive))); put("taken", JsonArray(row.taken.map(::JsonPrimitive)))
            put("tries", row.tries); put("after", row.after)
        }
    }
    private fun next(rows: List<Row>): Long = rows.filter { it.event != null }.minOfOrNull { it.after } ?: Long.MAX_VALUE

    companion object {
        /** The first pause after a try, doubling to the longest. */
        const val FIRST_PAUSE = 60L
        const val LONGEST_PAUSE = 6 * 3600L
        /** How long a relay that never answers is asked, and the fewest times: a phone left off for a month still tries. */
        const val KEEP_SECONDS = 30L * 86_400
        const val LEAST_TRIES = 8
        const val MOST_BYTES = 512 * 1024
        private val lock = Any()
        private val shared = Schedule()
    }
}
