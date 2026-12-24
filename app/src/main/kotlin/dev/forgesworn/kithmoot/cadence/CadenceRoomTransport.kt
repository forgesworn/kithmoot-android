package dev.forgesworn.kithmoot.cadence

import dev.forgesworn.kithmoot.protocol.DeadDrop
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.relay.Filter
import dev.forgesworn.kithmoot.relay.RoomTransport
import dev.forgesworn.kithmoot.relay.BoundedRoomTransport
import dev.forgesworn.kithmoot.relay.publishConfirmedBounded
import dev.forgesworn.kithmoot.relay.PublicationNotOfferedException
import dev.forgesworn.kithmoot.relay.PublicationUnconfirmedException
import dev.forgesworn.kithmoot.session.KIND_CHAT
import java.util.concurrent.CompletableFuture
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

/** Routes quiet chat to a box only during an acknowledged delegated epoch. */
class CadenceRoomTransport(
    private val inner: RoomTransport,
    private val scope: CoroutineScope,
    private val leaseAt: (Long) -> StoredCadenceLease?,
    private val retain: suspend (NostrEvent) -> Unit,
    private val queue: (StoredCadenceLease, NostrEvent) -> CompletableFuture<Boolean>,
    private val release: (String) -> Unit,
    /** In-memory lease revision; dispatch must not read the encrypted vault. */
    private val ownershipGeneration: () -> Long,
    private val now: () -> Long = { System.currentTimeMillis() / 1000 },
    private val onFailure: (String) -> Unit = {},
    /** Absent until the original node's guarded recording handoff is qualified. */
    private val guardedHandoff: GuardedCadenceHandoff? = null,
) : BoundedRoomTransport, dev.forgesworn.kithmoot.relay.MonitoredCatchUpTransport {
    override fun receivedEventConfirmsPublication(eventId: String): Boolean =
        inner.receivedEventConfirmsPublication(eventId)
    override fun receivedViaRelays(eventId: String): List<String> = inner.receivedViaRelays(eventId)
    override fun guardedConfirmationTimeoutMs(kind: Int): Long = inner.guardedConfirmationTimeoutMs(kind)
    override fun publicationGeneration(): Long = inner.publicationGeneration()

    override fun publish(event: NostrEvent) {
        val lease = delegated(event) ?: return inner.publish(event)
        scope.launch {
            runCatching { handoff(lease, event) }.onFailure {
                onFailure(it.message ?: "Bothy could not queue the quiet message.")
            }
        }
    }

    override suspend fun publishConfirmed(event: NostrEvent, timeoutMs: Long): Boolean {
        val lease = delegated(event) ?: return inner.publishConfirmed(event, timeoutMs)
        return try {
            handoff(lease, event)
        } catch (error: Exception) {
            onFailure(error.message ?: "Bothy could not queue the quiet message.")
            throw error
        }
    }

    override suspend fun publishConfirmedGuarded(event: NostrEvent, generation: Long,
        stillAllowed: () -> Boolean, timeoutMs: Long): Boolean {
        if (event.kind != KIND_CHAT)
            return inner.publishConfirmedGuarded(event, generation, stillAllowed, timeoutMs)
        val ownership = ownershipGeneration()
        val epoch = DeadDrop.epochIndexAt(now())
        if (leaseAt(epoch) != null) throw PublicationNotOfferedException(
            "Recording delivery cannot be confirmed while a node owns or is taking this phone's quiet schedule. Resolve that schedule before Retry Send.")
        // A box queue receipt is not proof that a relay delivered the notice.
        // Forward only phone-owned dispatch, fenced across lease changes and
        // epoch boundaries; never borrow delegated counters or fall back.
        return inner.publishConfirmedGuarded(event, generation, {
            ownershipGeneration() == ownership && DeadDrop.epochIndexAt(now()) == epoch && stillAllowed()
        }, timeoutMs)
    }

    override suspend fun publishConfirmedBounded(event: NostrEvent, generation: Long, publishBefore: Long,
        stillAllowed: () -> Boolean, timeoutMs: Long, retryRestricted: Boolean): Boolean {
        val ownership = ownershipGeneration()
        val epoch = DeadDrop.epochIndexAt(now())
        if (!stillAllowed() || now() >= publishBefore || publicationGeneration() != generation)
            throw PublicationNotOfferedException()
        val allowed = {
            stillAllowed() && now() < publishBefore && ownershipGeneration() == ownership &&
                publicationGeneration() == generation && DeadDrop.epochIndexAt(now()) == epoch
        }
        val lease = if (event.kind == KIND_CHAT) leaseAt(epoch) else null
        if (lease == null) return inner.publishConfirmedBounded(event, generation, publishBefore, allowed, timeoutMs, retryRestricted)
        if (lease.ownership != CadenceOwnership.BOX_OWNED) throw PublicationNotOfferedException(
            "The recording's quiet schedule is unresolved. Resolve it before Retry Send.")
        val handoff = guardedHandoff ?: throw PublicationNotOfferedException(
            "Recording delivery cannot be confirmed while a node owns or is taking this phone's quiet schedule. Resolve that schedule before Retry Send.")
        // Receiving this exact authenticated inner event is the only success
        // gate. A node ACK, ordinary quiet queue or mesh echo cannot finish it.
        if (allowed() && inner.receivedEventConfirmsPublication(event.id)) {
            handoff.confirmed(event)
            return true
        }
        try {
            val confirmed = withTimeoutOrNull(timeoutMs) {
                if (!allowed()) throw PublicationNotOfferedException()
                handoff.queue(lease, event, publishBefore, allowed).await()
                while (allowed()) {
                    if (inner.receivedEventConfirmsPublication(event.id)) {
                        handoff.confirmed(event)
                        return@withTimeoutOrNull true
                    }
                    delay(50)
                }
                false
            } ?: false
            if (!confirmed) throw PublicationUnconfirmedException()
            return true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (notOffered: PublicationNotOfferedException) {
            throw notOffered
        } catch (failure: Exception) {
            throw PublicationUnconfirmedException()
        } finally {
            if (!allowed()) handoff.revoked(event)
        }
    }

    override fun reachable(): Boolean = inner.reachable()
    override fun relayAccepted(eventId: String): Boolean = inner.relayAccepted(eventId)
    override fun refusedOutright(eventId: String): Boolean = inner.refusedOutright(eventId)

    override suspend fun queryStored(filters: List<Filter>, timeoutMs: Long) = inner.queryStored(filters, timeoutMs)
    override suspend fun queryAvailable(filters: List<Filter>, timeoutMs: Long) = inner.queryAvailable(filters, timeoutMs)
    override fun subscribe(filters: List<Filter>): Flow<NostrEvent> = inner.subscribe(filters)
    override fun subscribeCatchingUp(filters: () -> List<Filter>, skewSeconds: Long, onComplete: () -> Unit): Flow<NostrEvent> =
        inner.subscribeCatchingUp(filters, skewSeconds, onComplete)
    override fun subscribeCatchingUpMonitored(
        filters: () -> List<Filter>,
        skewSeconds: Long,
        onRelay: (dev.forgesworn.kithmoot.relay.RelayCatchUpUpdate) -> Unit,
        onControl: (dev.forgesworn.kithmoot.relay.CatchUpSubscriptionControl) -> Unit,
        onComplete: () -> Unit,
    ): Flow<NostrEvent> {
        val monitored = inner as? dev.forgesworn.kithmoot.relay.MonitoredCatchUpTransport
        return monitored?.subscribeCatchingUpMonitored(filters, skewSeconds, onRelay, onControl, onComplete)
            ?: inner.subscribeCatchingUp(filters, skewSeconds, onComplete)
    }
    override fun subscribeReplayed(filters: List<Filter>, onReplayComplete: () -> Unit): Flow<NostrEvent> =
        inner.subscribeReplayed(filters, onReplayComplete)
    override fun describe(): List<String> = inner.describe()
    override fun circleRelays(): Set<String> = inner.circleRelays()
    override suspend fun beginRekey() = inner.beginRekey()
    override suspend fun rekey(roomKey: ByteArray) = inner.rekey(roomKey)
    override fun completeRekey() = inner.completeRekey()
    override fun keepPast(roomKeys: List<ByteArray>) = inner.keepPast(roomKeys)
    override fun publishRecovery(event: NostrEvent) = inner.publishRecovery(event)

    private fun delegated(event: NostrEvent): StoredCadenceLease? {
        if (event.kind != KIND_CHAT) return null
        val epoch = DeadDrop.epochIndexAt(now())
        return leaseAt(epoch)?.also {
            check(it.ownership == CadenceOwnership.BOX_OWNED) { "Bothy's cadence lease outcome is unresolved. Retry it before sending." }
        }
    }

    private suspend fun handoff(lease: StoredCadenceLease, event: NostrEvent): Boolean {
        retain(event)
        val accepted = queue(lease, event).await()
        if (accepted) release(event.id)
        return accepted
    }
}

private suspend fun <T> CompletableFuture<T>.await(): T = suspendCancellableCoroutine { continuation ->
    whenComplete { value, error ->
        if (error == null) continuation.resume(value)
        else continuation.resumeWithException(error.cause ?: error)
    }
    continuation.invokeOnCancellation { cancel(true) }
}
