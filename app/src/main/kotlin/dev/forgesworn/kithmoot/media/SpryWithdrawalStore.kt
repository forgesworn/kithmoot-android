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

    private fun load(): List<SpryWithdrawal> = SpryWithdrawal.decode(storage.read())

    private fun store(records: List<SpryWithdrawal>) {
        if (records.isEmpty()) { storage.reset(); return }
        val bytes = SpryWithdrawal.encode(records)
        if (bytes.size > LIMIT) throw SpryWithdrawalFull()
        storage.write(bytes)
    }

    fun all(): List<SpryWithdrawal> = synchronized(lock) { load() }

    fun forRoom(participant: String, room: String): List<SpryWithdrawal> = all().filter { it.inRoom(participant, room) }

    fun get(id: String): SpryWithdrawal? = all().firstOrNull { it.id == id }

    /** Add [record], or replace the one with its id. Throws [SpryWithdrawalFull] past the live cap. */
    fun put(record: SpryWithdrawal) = synchronized(lock) { store(spryWithdrawalAdmit(load(), record)) }

    /** Replace the record with [record]'s id; false, writing nothing, when it is gone. */
    fun update(record: SpryWithdrawal): Boolean = synchronized(lock) {
        val records = load()
        if (records.none { it.id == record.id }) return@synchronized false
        store(spryWithdrawalCapExpired(records.map { if (it.id == record.id) record else it }))
        true
    }

    /** Change the record [id] in place; false when it is gone. */
    fun change(id: String, change: (SpryWithdrawal) -> SpryWithdrawal): Boolean = synchronized(lock) {
        val current = load().firstOrNull { it.id == id } ?: return@synchronized false
        update(change(current))
    }

    fun remove(id: String): Boolean = removeWhere { it.id == id } > 0

    /** Delete every record [match] names; how many went. */
    fun removeWhere(match: (SpryWithdrawal) -> Boolean): Int = synchronized(lock) {
        val records = load()
        val kept = records.filterNot(match)
        if (kept.size != records.size) store(kept)
        records.size - kept.size
    }
}
