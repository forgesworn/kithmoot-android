package dev.forgesworn.kithmoot.support

import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.relay.RoomMeshLink
import dev.forgesworn.kithmoot.relay.RoomMeshWire
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.serialization.json.jsonObject

/**
 * Two phones on one Bluetooth link, as it behaved between a Galaxy A32 and a
 * Pixel 10 Pro XL on 29 December 2026: it takes [connectMs] to come up, loses
 * whatever is offered before then, carries one frame at a time at about
 * [bytesPerSecond], and starts again from nothing when either end resets it.
 * A stand-in that delivers at once hid a join no real phone could finish.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class SlowMeshPair(private val test: TestScope, private val connectMs: Long, private val bytesPerSecond: Int) {
    data class Frame(val from: String, val at: Long, val wire: Int, val event: NostrEvent?, val lost: Boolean)

    val frames = mutableListOf<Frame>()
    private var up = false
    private var generation = 0
    private var busyUntil = 0L

    inner class End(private val name: String) : RoomMeshLink {
        internal val receivers = linkedSetOf<(ByteArray, String) -> Unit>()
        internal lateinit var other: End
        override fun subscribe(receive: (ByteArray, String) -> Unit): AutoCloseable {
            receivers += receive
            return AutoCloseable { receivers -= receive }
        }
        override fun offer(bytes: ByteArray, to: String?) {
            // The radio wraps each frame in base64 and a small envelope.
            val wire = bytes.size * 4 / 3 + 250
            val event = RoomMeshWire.decode(bytes)?.second?.get("event")?.jsonObject?.let(NostrEvent::fromJson)
            frames += Frame(name, test.currentTime, wire, event, lost = !up)
            if (!up) return
            val arrives = maxOf(test.currentTime, busyUntil) + wire * 1000L / bytesPerSecond
            busyUntil = arrives
            val sentOn = generation; val copy = bytes.clone()
            test.backgroundScope.launch {
                delay(arrives - test.currentTime)
                if (up && generation == sentOn) other.receivers.toList().forEach { it(copy.clone(), name) }
            }
        }
        override suspend fun resetQueued() { drop(); connect() }
        override fun reachable() = up
        override fun close() { drop() }
    }

    val keeper = End("keeper")
    val joiner = End("joiner").also { it.other = keeper; keeper.other = it }

    fun connect() {
        val from = generation
        test.backgroundScope.launch { delay(connectMs); if (generation == from) { up = true; busyUntil = test.currentTime } }
    }
    fun drop() { up = false; generation++ }
}
