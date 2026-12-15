package dev.forgesworn.kithmoot.media

import android.content.Context
import dev.forgesworn.kithmoot.storage.EncryptedRoomStorage
import dev.forgesworn.kithmoot.storage.RoomStorage

/**
 * The [SpryWithdrawal] records, in their own encrypted store in the no-backup
 * directory, as the pairing is: never synced, published or backed up. Every
 * read goes to storage, which is the truth; a store that cannot be read
 * throws, and callers treat that as gating, never as "no records".
 */
internal class SpryWithdrawalStore(private val storage: RoomStorage) {
    constructor(context: Context) : this(EncryptedRoomStorage(context.applicationContext, ALIAS, LIMIT))

    companion object {
        const val ALIAS = "kithmoot.spry-withdrawals.v1"
        /**
         * 64 live records of up to about 9 KB each (two 2 KB endpoints and 64
         * keys) and 256 expired ones of up to about 4.5 KB: some 1.7 MB at
         * worst, so 2 MiB, not the 128 KiB first planned.
         */
        const val LIMIT = 2 * 1024 * 1024
        private val lock = Any()
    }

    private fun load(): SpryWithdrawalBook = SpryWithdrawal.book(storage.read())

    /** Writes [records] beside every damaged entry, which is never dropped. */
    private fun store(book: SpryWithdrawalBook, records: List<SpryWithdrawal>) {
        if (records.isEmpty() && book.damaged.isEmpty()) { storage.reset(); return }
        val bytes = SpryWithdrawal.encode(records, book.damaged)
        if (bytes.size > LIMIT) throw SpryWithdrawalFull()
        storage.write(bytes)
    }

    fun all(): List<SpryWithdrawal> = synchronized(lock) { load().records }

    /** The room's records, and whether a damaged entry may be one of them; that gates the room as an unreadable store would. */
    fun room(participant: String, room: String): Pair<List<SpryWithdrawal>, Boolean> = synchronized(lock) {
        val book = load()
        book.records.filter { it.inRoom(participant, room) } to book.damages(participant, room)
    }

    fun forRoom(participant: String, room: String): List<SpryWithdrawal> = all().filter { it.inRoom(participant, room) }

    fun get(id: String): SpryWithdrawal? = all().firstOrNull { it.id == id }

    /** Add [record], or replace the one with its id. Throws [SpryWithdrawalFull] past the live cap; damaged entries count as live. */
    fun put(record: SpryWithdrawal) = synchronized(lock) {
        val book = load()
        val replacing = book.records.any { it.id == record.id && it.live }
        if (record.live && !replacing && book.records.count { it.live && it.id != record.id } + book.damaged.size >= SPRY_WITHDRAWAL_LIVE_CAP) throw SpryWithdrawalFull()
        store(book, spryWithdrawalAdmit(book.records, record))
    }

    /** Replace the record with [record]'s id; false, writing nothing, when it is gone. */
    fun update(record: SpryWithdrawal): Boolean = change(record.id) { record }

    /** Change the record [id] in place, read and written under one lock; false when it is gone. */
    fun change(id: String, change: (SpryWithdrawal) -> SpryWithdrawal): Boolean = synchronized(lock) {
        val book = load()
        val current = book.records.firstOrNull { it.id == id } ?: return@synchronized false
        val next = change(current)
        store(book, spryWithdrawalCapExpired(book.records.map { if (it.id == id) next else it }))
        true
    }

    fun remove(id: String): Boolean = removeWhere { it.id == id } > 0

    /** Delete every record [match] names; how many went. Damaged entries stay. */
    fun removeWhere(match: (SpryWithdrawal) -> Boolean): Int = synchronized(lock) {
        val book = load()
        val kept = book.records.filterNot(match)
        if (kept.size != book.records.size) store(book, kept)
        book.records.size - kept.size
    }
}
