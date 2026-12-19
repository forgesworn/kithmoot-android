package dev.forgesworn.kithmoot.media

import android.content.Context
import dev.forgesworn.kithmoot.callrelay.RelayIdentityStore
import dev.forgesworn.kithmoot.protocol.SpryOffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * The app-wide worker that settles [SpryWithdrawal] records: the only runner,
 * with one request in flight per record. It runs while the app's process
 * does, never on the main thread, and is started from
 * `KithMootApplication.onCreate`. Callers only await its work: cancelling a
 * caller never cancels a request, so a stop or an unpair cut short still
 * reaches its end. `spry:` records wait while the account network is off.
 */
internal class SpryWithdrawals(
    val store: SpryWithdrawalStore,
    private val node: SpryWithdrawalNode,
    private val allowsNostr: () -> Boolean,
    /** Whether a record's pairing is still this device's: an expired one then keeps its room's gates. */
    private val isCurrent: suspend (SpryWithdrawal) -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Runs before a settled record is deleted: a share:false one saves its room's choice off again, whether or not the room is open. */
    private val onSettled: suspend (SpryWithdrawal) -> Unit = {},
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    /** Bumped on every change to the store; rooms re-read their records on each. [outcomes] by record id. */
    data class Tick(val count: Long, val outcomes: Map<String, SpryWithdrawalOutcome>)

    private val _outcomes = MutableStateFlow(Tick(0, emptyMap()))
    val outcomes: StateFlow<Tick> = _outcomes.asStateFlow()
    private val running = HashMap<String, Deferred<SpryWithdrawalOutcome?>>()
    /** Open rooms' registrar counters, by participant and room. */
    private val rooms = ConcurrentHashMap<String, () -> Long>()
    private val wakes = Channel<Unit>(Channel.CONFLATED)
    /** Backoff kept in memory too: a write that fails must not leave a record due every second. */
    private val held = ConcurrentHashMap<String, Long>()
    private var started = false

    fun start() = synchronized(this) {
        if (started) return@synchronized
        started = true
        scope.launch { loop() }
    }

    fun wake() { wakes.trySend(Unit) }

    /** Write a new record. Blocking storage: call off the main thread. Throws [SpryWithdrawalFull]. */
    fun add(record: SpryWithdrawal) {
        store.put(record)
        changed(record.id, null)
    }

    /** An open room lends its registrar's revision counter while it is open. */
    fun attach(participant: String, room: String, revisions: () -> Long) { rooms["$participant:$room"] = revisions }
    fun detach(participant: String, room: String) { rooms.remove("$participant:$room") }

    /** Run [block] in the worker's scope, so the caller's cancellation does not stop it. */
    fun <T> run(block: suspend () -> T): Deferred<T> = scope.async { block() }

    /** One pass over record [id] now, ignoring backoff; null when it could not run. */
    suspend fun settle(id: String): SpryWithdrawalOutcome? {
        val job = synchronized(running) {
            running[id]?.takeIf { it.isActive } ?: scope.async { attempt(id) }.also { started ->
                running[id] = started
                started.invokeOnCompletion { synchronized(running) { if (running[id] === started) running.remove(id) } }
            }
        }
        return job.await()
    }

    /** prepare(): this room's pending records first, ignoring backoff; withheld ones are not waited for. */
    suspend fun settleNow(participant: String, room: String): Map<String, SpryWithdrawalOutcome?> {
        val ids = try { withContext(Dispatchers.IO) { store.forRoom(participant, room) }.filter { it.state == SpryWithdrawalState.PENDING }.map { it.id } }
            catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { emptyList() }
        return ids.associateWith { settle(it) }
    }

    /** Delete the records of pairing [id] (all, or [expiredOnly]): an unpair, a Forget, or another device clearing it. */
    fun forgetPairing(id: String, expiredOnly: Boolean = false): Int =
        store.removeWhere { it.pairing == id && (!expiredOnly || !it.live) }.also { if (it > 0) changed(null, null) }

    /** A confirmed unpair or Forget of the current pairing, or the current pairing changed: damaged entries go too. */
    fun forgetDamaged() { if (store.clearAllDamaged()) changed(null, null) }

    /** Share turned on in a room: its damaged entries, where their room can be read, go. */
    fun forgetDamaged(participant: String, room: String) { if (store.clearDamaged(participant, room)) changed(null, null) }

    /** Delete a room's records: its share was turned on again. */
    fun remove(recordId: String) { if (store.remove(recordId)) changed(recordId, null) }

    /** Change a record in place and tell the rooms. */
    fun change(recordId: String, change: (SpryWithdrawal) -> SpryWithdrawal): Boolean =
        store.change(recordId, change).also { if (it) changed(recordId, null) }

    /** Keep a renewed recorded offer's expiry, so the token stays redeemable after a restart. */
    fun renewed(offer: SpryOffer) {
        val now = clock() / 1000
        for (record in store.all()) {
            val held = record.offer ?: continue
            if (held.token != offer.token || held.endpoint != offer.endpoint || offer.expiresAt - held.expiresAt < 86_400 || offer.expiresAt <= now) continue
            store.change(record.id) { it.copy(offer = held.copy(expiresAt = offer.expiresAt)) }
        }
    }

    private fun changed(id: String?, outcome: SpryWithdrawalOutcome?) {
        _outcomes.update { tick -> Tick(tick.count + 1, if (id != null && outcome != null) tick.outcomes + (id to outcome) else tick.outcomes) }
    }

    private fun reachable(record: SpryWithdrawal) = !record.endpoint.startsWith("spry:") || allowsNostr()

    private suspend fun expire(record: SpryWithdrawal) {
        val current = try { isCurrent(record) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { true }
        // Deleting a current pairing's record would let the next /v1/grants call renew the old token.
        if (current) store.update(record.expire()) else store.remove(record.id)
        changed(record.id, SpryWithdrawalOutcome.Expired)
    }

    private suspend fun attempt(id: String): SpryWithdrawalOutcome? = try {
        val record = store.get(id)
        when {
            record == null || !record.live -> SpryWithdrawalOutcome.Gone
            clock() >= record.expiresAt -> { expire(record); SpryWithdrawalOutcome.Expired }
            !reachable(record) -> SpryWithdrawalOutcome.Waiting(record)
            else -> {
                val revisions = rooms["${record.participant}:${record.room}"]
                held[id] = clock() + spryWithdrawalBackoff(record.attempts, record.state)
                // Settle owns the offer, keys, state and revision; a share or reason changed meanwhile is kept.
                val settled = spryWithdrawalSettle(record, node, clock, revisions) { next ->
                    store.change(id) { now -> next.copy(share = now.share, reason = now.reason, attempts = now.attempts, nextAt = now.nextAt) }
                }
                val outcome = when (settled) {
                    is SpryWithdrawalOutcome.Settled -> {
                        // Re-sharing follows the record's own share flag as it stands now, never the stored choice.
                        val now = store.get(id)
                        val share = now?.share ?: false
                        if (now != null) try { onSettled(now) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { /* Saved off again at the next room open. */ }
                        store.remove(id)
                        settled.copy(share = share)
                    }
                    is SpryWithdrawalOutcome.Waiting -> settled.also { store.change(id) { it.copy(attempts = it.attempts + 1, nextAt = clock() + spryWithdrawalBackoff(it.attempts, it.state)) } }
                    is SpryWithdrawalOutcome.Withheld -> settled.also {
                        held[id] = clock() + SPRY_WITHDRAWAL_WITHHELD_MS
                        store.change(id) { it.copy(attempts = 0, nextAt = clock() + SPRY_WITHDRAWAL_WITHHELD_MS) }
                    }
                    SpryWithdrawalOutcome.Expired -> settled.also { expire(record) }
                    SpryWithdrawalOutcome.Gone -> settled
                }
                if (outcome !is SpryWithdrawalOutcome.Waiting && outcome !is SpryWithdrawalOutcome.Withheld) held.remove(id)
                changed(id, outcome)
                outcome
            }
        }
    } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }

    /** Runs the due records, then waits for the next one to fall due or a wake. */
    private suspend fun loop() {
        while (scope.isActive) {
            val wait = try { pass() } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { 60_000L }
            withTimeoutOrNull(wait.coerceIn(1_000L, 30L * 60 * 1000)) { wakes.receive() }
        }
    }

    private fun due(record: SpryWithdrawal) = maxOf(record.nextAt, held[record.id] ?: 0L)

    private suspend fun pass(): Long {
        val now = clock()
        for (record in store.all()) {
            if (!record.live) continue
            if (now >= record.expiresAt) { expire(record); continue }
            if (due(record) <= now && reachable(record)) settle(record.id)
        }
        val after = clock()
        val live = store.all().filter { it.live }
        held.keys.retainAll(live.map { it.id }.toSet())
        return live.minOfOrNull { record ->
            minOf(record.expiresAt, if (reachable(record)) due(record) else after + 60_000) - after
        } ?: Long.MAX_VALUE
    }

    companion object {
        /** The app's worker, over the real store and SpryClient. */
        fun android(context: Context, allowsNostr: () -> Boolean): SpryWithdrawals {
            val app = context.applicationContext
            val node = object : SpryWithdrawalNode {
                private fun pairing(record: SpryWithdrawal) = SpryPairing(record.endpoint, record.pairing, requireNotNull(record.secret), null)
                override suspend fun grant(record: SpryWithdrawal) = SpryClient.grant(pairing(record), record.room)
                override suspend fun remove(record: SpryWithdrawal, offer: SpryOffer) = SpryClient.removeGrant(pairing(record), offer)
                override suspend fun devices(record: SpryWithdrawal, offer: SpryOffer, change: SpryDevicesChange, revision: Long) =
                    SpryClient.registerDevices(pairing(record), offer, change, revision)
            }
            val shares = SpryShareStore(app)
            return SpryWithdrawals(SpryWithdrawalStore(app), node, allowsNostr, onSettled = { record ->
                if (!record.share) withContext(Dispatchers.IO) { shares.save(record.participant, record.room, false) }
            }, isCurrent = { record ->
                withContext(Dispatchers.IO) {
                    // Unreadable counts as current: the gates stay.
                    val hand = runCatching { SpryPairingStore(app).readId() == record.pairing }.getOrDefault(true)
                    hand || record.secret != null && runCatching { RelayIdentityStore(app).read()?.pairingSecret == record.secret }.getOrDefault(true)
                }
            })
        }
    }
}
