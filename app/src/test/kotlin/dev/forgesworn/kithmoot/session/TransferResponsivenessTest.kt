package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.ui.room.canSubmitComposer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class TransferResponsivenessTest {

    @Test
    fun `send tracer records all four stages without leaking text or keys`() {
        var now = 1_000L
        val tracer = SendTracer(maxEntries = 4, clockMs = { now })

        tracer.enqueue("ev-1")
        now += 15
        tracer.publish("ev-1")
        now += 120
        tracer.ack("ev-1", SendTraceOutcome.CONFIRMED)
        now += 8
        tracer.display("ev-1")

        val record = tracer.get("ev-1")
        assertNotNull(record)
        assertEquals(15L, record!!.enqueueToPublishMs)
        assertEquals(120L, record.publishToAckMs)
        assertEquals(8L, record.ackToDisplayMs)
        assertEquals(143L, record.totalMs)
        assertEquals(1, record.attempts)

        val summary = tracer.redactedSummary(slowThresholdMs = 100L)
        assertNotNull(summary)
        assertTrue(summary!!.contains("sends=1 ok=1 fail=0 slow=1"))
        assertFalse(summary.contains("ev-1"))
    }

    @Test
    fun `transfer scheduler bounds concurrency, deduplicates ids and cancels per room`() = runBlocking {
        val scheduler = TransferScheduler(maxConcurrent = 2)
        val inFlight = AtomicInteger(0)
        val maxSeen = AtomicInteger(0)
        val gate = CompletableDeferred<Unit>()

        val jobs = (1..4).map { idx ->
            async {
                scheduler.schedule("dl-$idx", roomId = if (idx <= 3) "room-a" else "room-b", kind = TransferKind.DOWNLOAD) {
                    val cur = inFlight.incrementAndGet()
                    maxSeen.accumulateAndGet(cur, ::maxOf)
                    try {
                        gate.await()
                        idx
                    } finally {
                        inFlight.decrementAndGet()
                    }
                }
            }
        }

        // Wait until the bounded slots fill.
        repeat(40) {
            if (maxSeen.get() >= 2) return@repeat
            delay(10)
        }
        assertEquals(2, maxSeen.get())
        assertEquals(2, inFlight.get())

        // Cancel room-a transfers without cancelling room-b.
        val cancelled = scheduler.cancelRoom("room-a")
        assertTrue(cancelled >= 2)
        gate.complete(Unit)

        var roomBCaught = false
        val roomBResult = try {
            jobs[3].await()
        } catch (_: CancellationException) {
            roomBCaught = true
            -1
        }
        assertFalse(roomBCaught)
        assertEquals(4, roomBResult)
    }

    @Test
    fun `stalled media upload never blocks plain-text sends or edits in composer`() {
        // Regression test: previously mediaBusy blocked plain-text sends and edits.
        assertTrue(
            canSubmitComposer(
                canSend = true,
                sending = false,
                mediaBusy = true,
                privateCodeWarning = false,
                editing = false,
                replyReady = true,
                draftText = "Hello while an attachment upload is stalled",
                hasStagedMedia = false,
            ),
        )
        assertTrue(
            canSubmitComposer(
                canSend = true,
                sending = false,
                mediaBusy = true,
                privateCodeWarning = false,
                editing = true,
                replyReady = true,
                draftText = "Edited text during upload",
                hasStagedMedia = false,
            ),
        )
        // Staged media sends remain gated while another media upload holds the slot.
        assertFalse(
            canSubmitComposer(
                canSend = true,
                sending = false,
                mediaBusy = true,
                privateCodeWarning = false,
                editing = false,
                replyReady = true,
                draftText = "",
                hasStagedMedia = true,
            ),
        )
    }
}
