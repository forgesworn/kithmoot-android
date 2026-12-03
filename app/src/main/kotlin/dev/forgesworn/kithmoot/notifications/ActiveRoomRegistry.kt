package dev.forgesworn.kithmoot.notifications

/**
 * Room ids this process currently has a `RoomViewModel` open for: the call
 * room and, beside it, a visited chat-only room (see `MainActivity`'s
 * `visitor` instance).
 *
 * The background call listener (`service/BackgroundCallListenerService.kt`)
 * skips every room named here - that room's own `IncomingCallRingCoordinator`
 * already rings for it over the live connection, and ringing twice for the
 * same call would be worse than the background listener staying quiet.
 */
object ActiveRoomRegistry {
    // Counted, not a set: a room closed and reopened at once may see the
    // close's unmark land after the reopen's mark.
    private val open = mutableMapOf<String, Int>()
    private val listeners = java.util.concurrent.CopyOnWriteArraySet<(String) -> Unit>()

    fun mark(roomId: String) {
        if (roomId.isEmpty()) return
        val first = synchronized(open) { open.merge(roomId, 1, Int::plus) == 1 }
        if (first) listeners.forEach { it(roomId) }
    }

    fun unmark(roomId: String) {
        val last = synchronized(open) {
            val count = open[roomId] ?: return
            if (count <= 1) { open.remove(roomId); true } else { open[roomId] = count - 1; false }
        }
        if (last) listeners.forEach { it(roomId) }
    }

    /** The background service hands a room over at once rather than at its next tick. */
    fun listen(listener: (String) -> Unit) { listeners.add(listener) }

    fun unlisten(listener: (String) -> Unit) { listeners.remove(listener) }

    fun isOpen(roomId: String): Boolean = synchronized(open) { open.containsKey(roomId) }

    /** How many marks [roomId] holds now: zero once every open has closed. */
    internal fun marks(roomId: String): Int = synchronized(open) { open[roomId] ?: 0 }

    /**
     * One opening of [roomId]: it marks the room at most once however many
     * times [mark] is called, and unmarks it at most once however many times
     * [release] is. A room's open marks it from more than one place (a node
     * room before its session starts and again once it is live), and one
     * close must undo them all, or the room stays open to the background
     * listener for the life of the process and never rings again. A late
     * [release] of an earlier opening touches only its own mark, never a
     * newer opening's.
     */
    class Lease(val roomId: String) {
        private var state = 0 // 0 unmarked, 1 marked, 2 released

        fun mark() {
            val now = synchronized(this) { if (state == 0) { state = 1; true } else false }
            if (now) mark(roomId)
        }

        fun release() {
            val was = synchronized(this) { state.also { state = 2 } }
            if (was == 1) unmark(roomId)
        }
    }
}

/**
 * The open marks one `RoomViewModel` holds: at most one [ActiveRoomRegistry.Lease],
 * for the room it has open. Opening the same room again, as a node room does
 * once before its session starts and once when it goes live, keeps the one
 * lease; [take] hands it to the close, which releases it exactly once.
 */
class RoomOpenMarks {
    private var lease: ActiveRoomRegistry.Lease? = null

    @Synchronized
    fun open(roomId: String) {
        if (roomId.isEmpty()) return
        val held = lease?.takeIf { it.roomId == roomId }
            ?: ActiveRoomRegistry.Lease(roomId).also { lease?.release(); lease = it }
        held.mark()
    }

    /** The current opening's lease, now the closer's to release. */
    @Synchronized
    fun take(): ActiveRoomRegistry.Lease? = lease.also { lease = null }
}
