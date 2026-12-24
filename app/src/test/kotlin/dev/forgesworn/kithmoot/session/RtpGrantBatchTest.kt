package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.protocol.KIND_SIGNAL_WRAP
import dev.forgesworn.kithmoot.protocol.NostrEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class RtpGrantBatchTest {
    private fun events(count: Int) = (1..count).associate { index ->
        val to = index.toString(16).padStart(64, '0')
        to to NostrEvent(KIND_SIGNAL_WRAP, 1, listOf(listOf("p", to)), "sealed", "sender", "event-$index", "sig")
    }

    @Test fun `31 recipients keep at most three writes outstanding and require the last receipt`() = runTest {
        val grants = events(31)
        val pending = Channel<CompletableDeferred<Boolean>>(Channel.UNLIMITED)
        val ids = mutableSetOf<String>()
        var active = 0
        var peak = 0
        val result = async {
            publishRtpGrantBatch(grants.keys, grants, { true }) { event, allowed ->
                assertTrue(allowed())
                assertTrue(ids.add(event.id))
                val receipt = CompletableDeferred<Boolean>()
                pending.send(receipt)
                active++
                peak = maxOf(peak, active)
                try { receipt.await() } finally { active-- }
            }
        }
        val first = pending.receive()
        val second = pending.receive()
        val third = pending.receive()
        second.complete(true)
        repeat(28) { pending.receive().complete(true) }
        third.complete(true)
        assertFalse(result.isCompleted)
        first.complete(true)
        assertEquals(grants.mapValues { it.value.id }, result.await())
        assertEquals(31, ids.size)
        assertEquals(3, peak)
    }

    @Test fun `invalid recipients, duplicate events and unaddressed traffic fail before dispatch`() = runTest {
        val grants = events(3)
        val key = grants.keys.first()
        val event = grants.getValue(key)
        val malformed = listOf(grants - key, events(4),
            grants + (key to event.copy(kind = 1)),
            grants + (key to event.copy(tags = emptyList())),
            grants + (key to event.copy(tags = event.tags + event.tags)),
            grants + (key to event.copy(tags = listOf(listOf("p", grants.keys.last())))),
            grants + (key to event.copy(id = grants.values.last().id)))
        for (batch in malformed) assertFailsWith<IllegalArgumentException> {
            publishRtpGrantBatch(grants.keys, batch, { true }) { _, _ -> fail("Unexpected offer") }
        }
        for (count in listOf(0, 32)) assertFailsWith<IllegalArgumentException> {
            val batch = events(count)
            publishRtpGrantBatch(batch.keys, batch, { true }) { _, _ -> fail("Unexpected offer") }
        }
    }

    @Test fun `withdrawal at dispatch and refusal stop remaining writes`() = runTest {
        val grants = events(31)
        for (withdraw in listOf(true, false)) {
            var active = true
            var writes = 0
            lateinit var permit: () -> Boolean
            assertFailsWith<IllegalStateException> {
                publishRtpGrantBatch(grants.keys, grants, { active }) { _, allowed ->
                    permit = allowed
                    writes++
                    active = !withdraw
                    assertEquals(!withdraw, allowed())
                    withdraw
                }
            }
            assertEquals(1, writes)
            assertFalse(permit())
        }
    }

    @Test fun `a stalled batch cannot remain eligible after its timeout or caller cancellation`() = runTest {
        val grants = events(31)
        for (cancel in listOf(true, false)) {
            val started = CompletableDeferred<Unit>()
            val pending = mutableListOf<() -> Boolean>()
            val result = async {
                publishRtpGrantBatch(grants.keys, grants, { true }) { _, allowed ->
                    pending.add(allowed)
                    if (pending.size == 3) started.complete(Unit)
                    awaitCancellation()
                }
            }
            started.await()
            assertTrue(pending.all { it() })
            if (cancel) result.cancelAndJoin()
            else assertFailsWith<TimeoutCancellationException> { result.await() }
            assertEquals(3, pending.size)
            assertTrue(pending.none { it() })
        }
    }
}
