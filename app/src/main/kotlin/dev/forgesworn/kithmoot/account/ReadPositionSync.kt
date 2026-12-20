package dev.forgesworn.kithmoot.account

import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.relay.Filter
import dev.forgesworn.kithmoot.relay.RoomTransport
import dev.forgesworn.kithmoot.session.READ_POSITION_KIND
import dev.forgesworn.kithmoot.session.READ_POSITION_LABEL
import dev.forgesworn.kithmoot.session.ReadPosition
import dev.forgesworn.kithmoot.session.decodeReadPositions
import dev.forgesworn.kithmoot.session.encodeReadPositions
import dev.forgesworn.kithmoot.session.mergeReadPositions
import dev.forgesworn.kithmoot.session.readPositionId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Cross-device read-position synchronisation backed by [ParticipantSigner].
 *
 * Works identically for local keys, NIP-55 signers (Amber, Cambium), NIP-46
 * bunkers and Signet without ever exporting raw secret keys. Follows every
 * account room in a single batched subscription (up to 100 `#d` tags per
 * filter), merges remote records with local state so devices converge on the
 * furthest position, and publishes only when this device is ahead.
 */
internal class ReadPositionSync(
    private val signer: ParticipantSigner,
    private val transport: RoomTransport,
    private val scope: CoroutineScope,
    private val onRemoteAhead: suspend (roomId: String, positions: Map<String, ReadPosition>) -> Unit,
    private val beforePublish: suspend () -> Unit = {},
    private val now: () -> Long = { System.currentTimeMillis() / 1000 },
    private val publishDelayMs: Long = PUBLISH_DELAY_MS,
) {
    companion object {
        const val PUBLISH_DELAY_MS: Long = 4_000L
        const val IDS_PER_FILTER: Int = 100
    }

    private class Followed(
        val roomId: String,
        val roomKey: ByteArray,
        val d: String,
        var positions: Map<String, ReadPosition>,
        val roomEnds: Long?,
        var timer: Job? = null,
        var publishJob: Job? = null,
        var busy: Boolean = false,
        var again: Boolean = false,
        @Volatile var dropped: Boolean = false,
        var publishedAt: Long? = null,
    )

    private val gate = Mutex()
    private val rooms = LinkedHashMap<String, Followed>()
    private val byD = LinkedHashMap<String, String>()
    private var subscriptionJob: Job? = null
    private var resubscribeJob: Job? = null
    @Volatile private var closed = false

    suspend fun follow(
        roomId: String,
        roomKey: ByteArray,
        local: Map<String, ReadPosition>,
        roomEnds: Long? = null,
    ) {
        if (closed || !signer.canEncrypt) return
        val copy = roomKey.copyOf()
        val d = readPositionId(copy)
        val added = gate.withLock {
            if (closed || roomId in rooms) {
                copy.fill(0)
                false
            } else {
                rooms[roomId] = Followed(roomId, copy, d, LinkedHashMap(local), roomEnds)
                byD[d] = roomId
                true
            }
        }
        if (added) scheduleResubscribe()
    }

    suspend fun note(roomId: String, positions: Map<String, ReadPosition>) {
        if (closed || !signer.canEncrypt) return
        gate.withLock {
            val followed = rooms[roomId] ?: return@withLock
            if (followed.dropped) return@withLock
            val merged = mergeReadPositions(positions, followed.positions)
            if (!merged.localAhead) return@withLock
            followed.positions = merged.merged
            schedulePublishLocked(followed)
        }
    }

    suspend fun positions(roomId: String): Map<String, ReadPosition>? = gate.withLock {
        rooms[roomId]?.positions?.toMap()
    }

    suspend fun forget(roomId: String) {
        val removed = gate.withLock {
            val followed = rooms.remove(roomId) ?: return@withLock null
            followed.dropped = true
            followed.again = false
            followed.timer?.cancel()
            followed.timer = null
            followed.publishJob?.cancel()
            followed.publishJob = null
            if (byD[followed.d] == roomId) byD.remove(followed.d)
            followed
        }
        if (removed != null) {
            removed.roomKey.fill(0)
            if (!closed) scheduleResubscribe()
        }
    }

    suspend fun close() {
        closed = true
        val toStop = gate.withLock {
            resubscribeJob?.cancel()
            resubscribeJob = null
            subscriptionJob?.cancel()
            subscriptionJob = null
            val list = rooms.values.toList()
            for (followed in list) {
                followed.dropped = true
                followed.again = false
                followed.timer?.cancel()
                followed.timer = null
                followed.publishJob?.cancel()
                followed.publishJob = null
            }
            rooms.clear()
            byD.clear()
            list
        }
        for (followed in toStop) followed.roomKey.fill(0)
    }

    suspend fun receive(event: NostrEvent) {
        if (closed || !signer.canEncrypt) return
        val d = event.tagValue("d") ?: return
        val target = gate.withLock {
            val roomId = byD[d] ?: return@withLock null
            val followed = rooms[roomId] ?: return@withLock null
            if (followed.dropped) null else roomId to followed.roomKey.copyOf()
        } ?: return
        val (roomId, roomKey) = target
        val record = try {
            decodeReadPositions(event, roomId, roomKey, signer)
        } finally {
            roomKey.fill(0)
        } ?: return

        val remoteUpdate = gate.withLock {
            val followed = rooms[roomId] ?: return@withLock null
            if (closed || followed.dropped) return@withLock null
            val result = mergeReadPositions(followed.positions, record.read)
            followed.positions = result.merged
            if (result.localAhead && (followed.publishedAt == null || event.createdAt > followed.publishedAt!!)) {
                schedulePublishLocked(followed)
            }
            if (result.remoteAhead) result.merged.toMap() else null
        }
        if (remoteUpdate != null && !closed) {
            onRemoteAhead(roomId, remoteUpdate)
        }
    }

    private fun scheduleResubscribe() {
        if (closed) return
        resubscribeJob?.cancel()
        resubscribeJob = scope.launch {
            val filters = gate.withLock {
                if (closed || byD.isEmpty()) emptyList()
                else byD.keys.toList().chunked(IDS_PER_FILTER).map { chunk ->
                    Filter(
                        kinds = listOf(READ_POSITION_KIND),
                        authors = listOf(signer.pubkey),
                        tags = mapOf("#d" to chunk, "#l" to listOf(READ_POSITION_LABEL)),
                    )
                }
            }
            val old = subscriptionJob
            subscriptionJob = if (closed || filters.isEmpty()) null else scope.launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    transport.subscribe(filters).collect { event ->
                        try {
                            receive(event)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            // One unreadable record never stops read sync for other rooms.
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Transport errors keep local read positions intact.
                }
            }
            old?.cancel()
            if (!closed && filters.isNotEmpty()) {
                val stored = try {
                    transport.queryAvailable(filters)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    emptyList()
                }
                for (event in stored.sortedWith(compareByDescending<NostrEvent> { it.createdAt }.thenBy { it.id })) {
                    if (closed) break
                    try {
                        receive(event)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Continue merging remaining records.
                    }
                }
            }
        }
    }

    private fun schedulePublishLocked(followed: Followed) {
        if (closed || followed.dropped || followed.timer?.isActive == true) return
        followed.timer = scope.launch {
            if (publishDelayMs > 0) delay(publishDelayMs)
            publish(followed)
        }
    }

    private suspend fun publish(followed: Followed) {
        val snapshot = gate.withLock {
            followed.timer = null
            if (closed || followed.dropped) return
            if (followed.busy) {
                followed.again = true
                return
            }
            followed.busy = true
            Triple(followed.roomId, followed.roomKey.copyOf(), followed.positions.toMap())
        }
        val (roomId, roomKey, positions) = snapshot
        try {
            val event = encodeReadPositions(
                read = positions,
                roomId = roomId,
                roomKey = roomKey,
                signer = signer,
                createdAt = now(),
                roomEnds = followed.roomEnds,
            )
            if (closed || followed.dropped) return
            beforePublish()
            if (closed || followed.dropped) return
            if (transport.publishConfirmed(event)) {
                gate.withLock {
                    if (!closed && !followed.dropped && rooms[roomId] === followed) {
                        followed.publishedAt = event.createdAt
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A declined signer or offline relay keeps local state intact until the next read.
        } finally {
            roomKey.fill(0)
            gate.withLock {
                followed.busy = false
                if (followed.again && !closed && !followed.dropped && rooms[roomId] === followed) {
                    followed.again = false
                    schedulePublishLocked(followed)
                }
            }
        }
    }
}
