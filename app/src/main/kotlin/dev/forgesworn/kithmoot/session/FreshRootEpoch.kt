package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.protocol.*
import dev.forgesworn.kithmoot.relay.Filter
import dev.forgesworn.kithmoot.relay.RoomTransport
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import java.util.concurrent.atomic.AtomicReference

/** How long a person joining through the phone that keeps the room waits for
 * somebody to let them in. The phone keeps its screen on meanwhile. */
internal const val LET_IN_WAIT_MS = 180_000L
/** The keeper can approve a question only while it is current (90 s), so a new
 * one goes well before that. Each refusal costs the keeper 2 KB of the 48 KB
 * it may send nearby in an hour, so not much sooner. */
private const val LET_IN_RENEW_SECONDS = 60L
/** Longer than a question and its answer take to cross a slow Bluetooth link. */
private const val LET_IN_REPEAT_SECONDS = 15L

internal data class FreshRootAnswer(val event: NostrEvent, val grant: EpochGrant.Current)

/** Initial entry only. Member catch-up and EOSE cannot release this gate. */
internal suspend fun requestFreshRootEpoch(
    room: Room,
    authority: String,
    identity: RoomIdentity,
    transport: RoomTransport,
    floor: () -> Int,
    now: () -> Long,
    timeoutMs: Long,
    proof: KindredProof? = null,
    ends: Long? = null,
    awaitLetIn: Boolean = false,
): FreshRootAnswer = requestFreshRootEpoch(room, authority, identity.deviceSecretKey, identity.credential, transport,
    floor, now, timeoutMs, proof, ends, identity.sealKeys, identity.pqSealKeys, identity.activePqSealEk, awaitLetIn)

/** Device-only callers cannot enrol another device or open an account signer.
 * [awaitLetIn]: a person is expected to decide, so "unknown" means wait. The
 * question then goes only when there is a link to carry it, again when a lost
 * link returns, and is renewed before it lapses. */
internal suspend fun requestFreshRootEpoch(
    room: Room,
    authority: String,
    deviceSecretKey: ByteArray,
    credential: NostrEvent,
    transport: RoomTransport,
    floor: () -> Int,
    now: () -> Long,
    timeoutMs: Long,
    proof: KindredProof? = null,
    ends: Long? = null,
    sealKeys: List<ByteArray> = emptyList(),
    pqSealKeys: List<PqSealDecryptKey> = emptyList(),
    pqSeal: String? = null,
    awaitLetIn: Boolean = false,
): FreshRootAnswer {
    require(timeoutMs in 1..(if (awaitLetIn) LET_IN_WAIT_MS else 90_000L))
    val device = requireNotNull(verifyDeviceCredential(credential, room.roomId, now()) as? CredentialCheck.Valid)
    require(device.device == dev.forgesworn.kithmoot.crypto.Schnorr.publicKeyHex(deviceSecretKey))
    val clockLock = Any()
    var wall = now()
    fun checkLive() = synchronized(clockLock) {
        val at = now()
        check(at >= wall && (ends == null || at < ends)) { "Epoch admission expired or clock moved backwards" }
        wall = at
    }
    /** The question the keeper last refused as unknown: heard, and waiting for a person. */
    val heard = AtomicReference<String?>()
    suspend fun ask(): FreshRootAnswer = withTimeout(timeoutMs) {
        coroutineScope {
            val answer = CompletableDeferred<FreshRootAnswer>()
            val currentRequest = AtomicReference<String?>()
            var checked = 0
            val listener = launch(start = CoroutineStart.UNDISPATCHED) {
                transport.subscribe(listOf(Filter(kinds = listOf(KIND_EPOCH_GRANT), authors = listOf(authority),
                    tags = mapOf("#d" to listOf(room.roomId), "#p" to listOf(device.device))))).collect { event ->
                    if (answer.isCompleted || checked >= 64) return@collect
                    checkLive()
                    val request = currentRequest.get() ?: return@collect
                    if (!boundedAdmissionEvent(event, 262_144) || event.toJson().toString().length > 263_168) return@collect
                    checked++
                    val grant = decodeEpochGrant(event, room.roomId, authority, deviceSecretKey, request, now(),
                        sealSks = sealKeys, pqSealKeys = pqSealKeys) ?: return@collect
                    synchronized(answer) {
                        // Offer rotation may run on another dispatcher while decoding.
                        if (currentRequest.get() != request || answer.isCompleted) return@synchronized
                        when (grant) {
                            is EpochGrant.Refused -> if (grant.reason == "unknown") heard.set(request)
                                else error("Epoch admission refused: ${grant.reason}")
                            is EpochGrant.Current -> {
                                val minimum = floor()
                                if (minimum >= 0 && grant.epoch >= minimum) {
                                    check(device.participant !in grant.removed) { "Epoch admission refused: removed" }
                                    answer.complete(FreshRootAnswer(event, grant))
                                }
                            }
                        }
                    }
                }
            }
            val monitor = launch { while (isActive) { delay(1000); checkLive() } }
            // A new question has a new ID, and only the latest one's answer
            // counts. Null once answered.
            fun renewed(): NostrEvent? {
                val request = encodeEpochRequest(room.roomId, authority, room.roomKey, deviceSecretKey,
                    credential, now(), proof, roomEnds = ends, pqSeal = pqSeal)
                return synchronized(answer) {
                    if (answer.isCompleted) null else request.also { currentRequest.set(it.id) }
                }
            }
            fun offer(request: NostrEvent) {
                try { transport.publishRecovery(request) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { /* Bounded retry; no different route. */ }
            }
            val offers = launch {
                if (!awaitLetIn) repeat(3) { attempt ->
                    if (attempt > 0) delay(maxOf(1, timeoutMs / 3))
                    if (answer.isCompleted) return@launch
                    checkLive()
                    offer(renewed() ?: return@launch)
                } else {
                    var asked: NostrEvent? = null
                    var offeredAt = 0L
                    var linked = false
                    while (!answer.isCompleted) {
                        val up = transport.recoveryReachable()
                        val at = now(); val last = asked
                        val due = when {
                            !up -> null
                            last == null || at - last.createdAt >= LET_IN_RENEW_SECONDS -> renewed() ?: return@launch
                            // A question or its answer may have gone down with the link.
                            !linked || heard.get() != last.id && at - offeredAt >= LET_IN_REPEAT_SECONDS -> last
                            else -> null
                        }
                        if (due != null) { checkLive(); asked = due; offeredAt = at; offer(due) }
                        linked = up
                        delay(250)
                    }
                }
            }
            try { answer.await().also { checkLive() } }
            finally { listener.cancel(); monitor.cancel(); offers.cancel() }
        }
    }
    return try { ask() } catch (timeout: TimeoutCancellationException) {
        if (!awaitLetIn) throw timeout
        currentCoroutineContext().ensureActive()
        throw LiveEntryUnansweredException(if (heard.get() == null) LiveEntryUnansweredException.Reason.NO_ANSWER
            else LiveEntryUnansweredException.Reason.NOT_LET_IN)
    }
}
