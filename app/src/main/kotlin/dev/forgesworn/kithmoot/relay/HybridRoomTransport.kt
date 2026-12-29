package dev.forgesworn.kithmoot.relay

import dev.forgesworn.kithmoot.protocol.NostrEvent
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import java.util.concurrent.atomic.AtomicLong

/** Participant-owned fanout over two explicitly authorised lanes. Receiving
 * somebody else's event never forwards it. The caller owns lane lifecycles. */
class HybridRoomTransport(private val nearby: RoomTransport, private val internet: RoomTransport,
    private val nowSeconds: () -> Long = { System.currentTimeMillis() / 1000 }) : BoundedRoomTransport, MonitoredCatchUpTransport {
    private val lock = Any()
    private val generation = AtomicLong()
    @Volatile private var blocked = false
    @Volatile private var resetReady = true
    private val relayObserved = linkedSetOf<String>()
    /** Events a confirmed send handed to a phone nearby, which may hold them whatever the relays say. */
    private val handedNearby = linkedSetOf<String>()
    private data class Seen(val offers: Int, val at: Long)

    private fun observed(event: NostrEvent, expected: Long = generation.get()) = synchronized(lock) {
        if (blocked || generation.get() != expected) return@synchronized
        relayObserved.add(event.id)
        while (relayObserved.size > 2048) relayObserved.remove(relayObserved.first())
    }

    override fun publish(event: NostrEvent) = synchronized(lock) {
        check(!blocked) { "Room paths are awaiting rekey" }
        offerBoth(event, recovery = false)
    }

    private fun offerBoth(event: NostrEvent, recovery: Boolean) {
        var accepted = false
        var failure: Exception? = null
        for (lane in listOf(nearby, internet)) try {
            if (recovery) lane.publishRecovery(event) else lane.publish(event)
            accepted = true
        } catch (error: Exception) { failure = error }
        if (!accepted) throw checkNotNull(failure)
    }

    override suspend fun publishConfirmed(event: NostrEvent, timeoutMs: Long): Boolean =
        publishConfirmedGuarded(event, generation.get(), { true }, timeoutMs)

    override suspend fun publishConfirmedGuarded(event: NostrEvent, generation: Long,
        stillAllowed: () -> Boolean, timeoutMs: Long): Boolean =
        publishGuarded(event, generation, stillAllowed, timeoutMs, null)

    override suspend fun publishConfirmedBounded(event: NostrEvent, generation: Long, publishBefore: Long,
        stillAllowed: () -> Boolean, timeoutMs: Long, retryRestricted: Boolean): Boolean =
        publishGuarded(event, generation, { stillAllowed() && nowSeconds() < publishBefore }, timeoutMs, publishBefore, retryRestricted)

    private suspend fun publishGuarded(event: NostrEvent, generation: Long,
        stillAllowed: () -> Boolean, timeoutMs: Long, publishBefore: Long?, retryRestricted: Boolean = false): Boolean {
        val offered = synchronized(lock) {
            if (blocked || this.generation.get() != generation || !stillAllowed()) return false
            try { nearby.publish(event); true }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: PublicationNotOfferedException) { false }
            catch (_: Exception) { true } // A failed handoff may still have offered on Nearby.
        }
        if (offered) synchronized(lock) {
            handedNearby.add(event.id)
            while (handedNearby.size > 2048) handedNearby.remove(handedNearby.first())
        }
        val accepted = try {
            val allowed = { !blocked && this.generation.get() == generation && stillAllowed() }
            if (publishBefore == null) internet.publishConfirmedGuarded(event, internet.publicationGeneration(), allowed, timeoutMs)
            else internet.publishConfirmedBounded(event, internet.publicationGeneration(), publishBefore, allowed, timeoutMs, retryRestricted)
        } catch (cancel: CancellationException) { throw cancel
        } catch (error: Exception) {
            if (offered) throw PublicationUnconfirmedException()
            throw error
        }
        if (!accepted && offered) throw PublicationUnconfirmedException()
        return accepted
    }

    override fun receivedEventConfirmsPublication(eventId: String): Boolean =
        synchronized(lock) { eventId in relayObserved } && internet.receivedEventConfirmsPublication(eventId)
    override fun receivedViaRelays(eventId: String): List<String> =
        if (synchronized(lock) { eventId in relayObserved }) internet.receivedViaRelays(eventId) else emptyList()
    override fun guardedConfirmationTimeoutMs(kind: Int): Long = internet.guardedConfirmationTimeoutMs(kind)
    override fun publicationGeneration(): Long = generation.get()
    override fun reachable(): Boolean = !blocked && (nearby.reachable() || internet.reachable())
    override fun recoveryReachable(): Boolean = resetReady && (nearby.recoveryReachable() || internet.recoveryReachable())
    override fun relayAccepted(eventId: String): Boolean = internet.relayAccepted(eventId)
    override fun refusedOutright(eventId: String): Boolean =
        synchronized(lock) { eventId !in handedNearby } && internet.refusedOutright(eventId)
    override fun describe(): List<String> = internet.describe()
    override fun circleRelays(): Set<String> = internet.circleRelays()

    // Complete-history authority remains the explicitly selected relay lane.
    // A nearby cache or timeout can never supply EOSE on its behalf.
    override suspend fun queryStored(filters: List<Filter>, timeoutMs: Long): List<NostrEvent> {
        val expected = generation.get()
        return internet.queryStored(filters, timeoutMs).also { events -> events.forEach { observed(it, expected) } }
    }

    override suspend fun queryAvailable(filters: List<Filter>, timeoutMs: Long): List<NostrEvent> = supervisorScope {
        val expected = generation.get()
        val local = async { nearby.queryAvailable(filters, timeoutMs) }
        val remote = async { internet.queryAvailable(filters, timeoutMs).also { events -> events.forEach { observed(it, expected) } } }
        suspend fun available(job: Deferred<List<NostrEvent>>) = try { job.await() }
            catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                if (error is CancellationException && error !is TimeoutCancellationException) throw error
                emptyList()
            }
        (available(remote) + available(local)).distinctBy { it.id }.take(128)
    }

    override fun subscribe(filters: List<Filter>): Flow<NostrEvent> = combined(filters) { internet.subscribe(filters) }
    override fun subscribeReplayed(filters: List<Filter>, onReplayComplete: () -> Unit): Flow<NostrEvent> =
        combined(filters) { internet.subscribeReplayed(filters, onReplayComplete) }
    // Only the relays narrow on reconnect; the nearby lane takes the full filters.
    override fun subscribeCatchingUp(filters: () -> List<Filter>, skewSeconds: Long, onComplete: () -> Unit): Flow<NostrEvent> =
        combined(filters()) { internet.subscribeCatchingUp(filters, skewSeconds, onComplete) }
    override fun subscribeCatchingUpMonitored(
        filters: () -> List<Filter>,
        skewSeconds: Long,
        onRelay: (RelayCatchUpUpdate) -> Unit,
        onControl: (CatchUpSubscriptionControl) -> Unit,
        onComplete: () -> Unit,
    ): Flow<NostrEvent> = combined(filters()) {
        val monitored = internet as? MonitoredCatchUpTransport
        monitored?.subscribeCatchingUpMonitored(filters, skewSeconds, onRelay, onControl, onComplete)
            ?: internet.subscribeCatchingUp(filters, skewSeconds, onComplete)
    }

    private fun combined(filters: List<Filter>, internetSource: () -> Flow<NostrEvent>): Flow<NostrEvent> = channelFlow {
        val seen = linkedMapOf<String, Seen>()
        val seenLock = Any()
        suspend fun receive(event: NostrEvent, relay: Boolean) {
            // Record provenance even if another lane supplied this ID first.
            if (relay) observed(event)
            val first = synchronized(seenLock) {
                val at = nowSeconds()
                val previous = seen[event.id]
                // A lost answer needs an identical signed request retry. Keep
                // immediate cross-lane copies and ordinary chat deduplicated.
                if (previous != null && (event.kind !in setOf(20466, 20467, 20468, 20469) ||
                        previous.offers >= 3 || at <= previous.at)) return@synchronized false
                seen[event.id] = Seen((previous?.offers ?: 0) + 1, at)
                while (seen.size > 2048) seen.remove(seen.keys.first())
                true
            }
            if (first) send(event)
        }
        supervisorScope {
            launch {
                try { nearby.subscribe(filters).collect { receive(it, false) } }
                catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { /* Other selected lane remains live. */ }
            }
            launch {
                try {
                    internetSource().collect { receive(it, true) }
                } catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { /* Other selected lane remains live. */ }
            }
        }
    }

    override suspend fun beginRekey() {
        val resetGeneration = synchronized(lock) {
            blocked = true; resetReady = false; relayObserved.clear(); generation.incrementAndGet()
        }
        // Both lanes must be stopped, even if one fails. Do not hold the room
        // lock while the native lane awaits Android's main thread.
        withContext(NonCancellable) {
            try { internet.beginRekey() } finally { nearby.beginRekey() }
        }
        synchronized(lock) { if (generation.get() == resetGeneration) resetReady = true }
    }
    override suspend fun rekey(roomKey: ByteArray) {
        val resetGeneration = synchronized(lock) {
            check(blocked && resetReady)
            resetReady = false
            generation.get()
        }
        withContext(NonCancellable) {
            try { internet.rekey(roomKey) } finally { nearby.rekey(roomKey) }
        }
        synchronized(lock) {
            if (generation.get() == resetGeneration) { relayObserved.clear(); resetReady = true }
        }
    }
    override fun completeRekey() = synchronized(lock) {
        check(blocked && resetReady)
        internet.completeRekey(); nearby.completeRekey(); blocked = false
    }
    override fun keepPast(roomKeys: List<ByteArray>) { internet.keepPast(roomKeys); nearby.keepPast(roomKeys) }
    override fun publishRecovery(event: NostrEvent) = synchronized(lock) {
        check(resetReady)
        require(event.kind in setOf(20468, 20469, 20471, 20472)) { "Not an epoch recovery event" }
        offerBoth(event, recovery = true)
    }
}
