package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.protocol.KIND_SIGNAL_WRAP
import dev.forgesworn.kithmoot.protocol.NostrEvent
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.withTimeout

/** Publish exactly one sealed grant per approved remote device. Keep at
 * most 96 writes in flight across a group, as on the web, leaving room
 * in the node's 128-event queue for roster and other control traffic.
 * Only the confirmed event IDs are needed by the caller. */
internal suspend fun publishRtpGrantBatch(
    recipients: Set<String>,
    grants: Map<String, NostrEvent>,
    current: () -> Boolean,
    send: suspend (NostrEvent, () -> Boolean) -> Boolean,
): Map<String, String> = withTimeout(12_000) {
    require(recipients.size in 1..31 && grants.keys == recipients)
    val events = grants.map { (recipient, event) ->
        require(event.kind == KIND_SIGNAL_WRAP &&
            event.tags.filter { it.firstOrNull() == "p" }.singleOrNull() == listOf("p", recipient))
        event
    }
    require(events.map { it.id }.distinct().size == events.size)
    val active = AtomicBoolean(true)
    val batch = currentCoroutineContext().job
    val allowed = { active.get() && batch.isActive && current() }
    val index = AtomicInteger()
    val width = minOf(events.size, 96 / (events.size + 1))
    try {
        List(width) {
            async {
                try {
                    while (true) {
                        val event = events.getOrNull(index.getAndIncrement()) ?: break
                        check(allowed() && send(event, allowed) && allowed()) { "Unconfirmed RTP grant" }
                    }
                } catch (failure: Throwable) {
                    active.set(false)
                    throw failure
                }
            }
        }.awaitAll()
        check(allowed())
        grants.mapValues { it.value.id }
    } finally {
        active.set(false)
    }
}
