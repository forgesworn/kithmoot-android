package dev.forgesworn.kithmoot.service

import android.content.Context
import android.net.ConnectivityManager
import dev.forgesworn.kithmoot.KithMootApplication
import dev.forgesworn.kithmoot.epoch.NativeKeeperJournal
import dev.forgesworn.kithmoot.epoch.RoomRekeyBinding
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.relay.OkHttpRelaySockets
import dev.forgesworn.kithmoot.relay.RelayPool
import dev.forgesworn.kithmoot.storage.NativeKeeperVault
import dev.forgesworn.kithmoot.storage.OwedNotices
import dev.forgesworn.kithmoot.storage.RoomRekeyVault
import dev.forgesworn.kithmoot.storage.SavedRoom
import dev.forgesworn.kithmoot.ui.start.reachesInternet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Gives a room's relays the notices its keeper on this phone still owes them,
 * without opening the room: one that has ended never opens again, and one that
 * was removed cannot.
 */
internal class OwedNoticeSweep(
    private val box: OwedNotices,
    /** The rooms this phone keeps, by id. */
    private val kept: () -> List<String>,
    /** Copies what one room owes into [box]. Throws if it cannot be read now. */
    private val copy: (String) -> Unit,
    /** Who took each event, by its id. Null when the phone has no network to ask over. */
    private val send: suspend (relays: List<String>, events: List<NostrEvent>) -> Map<String, Set<String>>?,
    private val now: () -> Long = { System.currentTimeMillis() / 1000 },
) {
    private val running = Mutex()
    /** When to look through the rooms again. What a room owes changes only while it is open here. */
    @Volatile private var lookAt = 0L

    /** A room this phone keeps has just closed. */
    fun roomClosed() { lookAt = 0 }

    /** One pass, unless another is at work. Rooms that are [open] send their own. */
    suspend fun run(open: (String) -> Boolean) {
        if (!running.tryLock()) return
        try {
            if (lookAt <= now()) {
                lookAt = Long.MAX_VALUE
                for (room in kept()) {
                    // It says so when it closes, but this look may come just before it has gone.
                    if (open(room)) { lookAt = minOf(lookAt, now() + LOOK_AGAIN_SECONDS); continue }
                    try { copy(room) }
                    catch (cancel: CancellationException) { throw cancel }
                    catch (_: Exception) { lookAt = minOf(lookAt, now() + LOOK_AGAIN_SECONDS) }
                }
            }
            for ((relays, owed) in box.due().groupBy { it.relays }) {
                val events = owed.map { it.event }
                val taken = try { send(relays, events) }
                catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { emptyMap() }
                box.tried(events, taken)
            }
        } finally { running.unlock() }
    }

    companion object {
        private const val LOOK_AGAIN_SECONDS = 300L
        /** How long the relays are given to connect and answer. */
        private const val ANSWER_MS = 15_000L

        fun android(app: KithMootApplication) = OwedNoticeSweep(OwedNotices(app),
            kept = { app.savedRooms.list().map { it.id }.filter { app.savedRooms.get(it)?.nativeAuthority?.route?.internet == true } },
            copy = { id -> app.savedRooms.get(id)?.let { keepOwed(app, it) } },
            send = { relays, events ->
                val phone = app.getSystemService(ConnectivityManager::class.java)
                if (phone != null && !phone.getNetworkCapabilities(phone.activeNetwork).reachesInternet()) null
                else {
                    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                    val pool = RelayPool(relays, app.accountNetwork.ordinarySockets(OkHttpRelaySockets()), scope)
                    try { offer(pool, relays, events) } finally { pool.stop(); scope.cancel() }
                }
            })

        /**
         * Copies what [saved] owes its relays to the list that outlives it.
         * Before the room's own stores go: they hold the only other copy.
         */
        fun keepOwed(context: Context, saved: SavedRoom) {
            // Such a room is never kept here, and its relays may only be met over Tor.
            if (saved.anonymous) return
            val binding = saved.nativeAuthority?.takeIf { it.route.internet } ?: return
            keepOwed(OwedNotices(context), binding.relays, NativeKeeperVault.forSavedRoom(context, saved).owedToRelays()) {
                RoomRekeyVault(context, RoomRekeyBinding(binding.room, binding.authority,
                    binding.device, binding.meshScope, binding.relays, binding.route)).notTakenByRelays()
            }
        }
        /** Until it ends, a room sends its own [changes] of key the next time it opens. */
        fun keepOwed(box: OwedNotices, relays: List<String>, owed: NativeKeeperJournal.OwedToRelays, changes: () -> List<NostrEvent>) {
            // First, and by themselves: a change that cannot be read must not cost the link its notice.
            box.keep(owed.notices, relays)
            if (owed.ended) box.keep(changes(), relays)
        }

        /** Offers [events] to every one of [relays] as it connects, and waits for them all, not just the quickest. */
        suspend fun offer(pool: RelayPool, relays: List<String>, events: List<NostrEvent>): Map<String, Set<String>> {
            pool.start()
            events.forEach(pool::publish)
            fun taken() = events.associate { it.id to pool.acknowledgedBy(it.id) }
            withTimeoutOrNull(ANSWER_MS) { while (!taken().values.all { it.containsAll(relays) }) delay(50) }
            return taken()
        }
    }
}
