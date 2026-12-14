package dev.forgesworn.kithmoot.media

import android.Manifest
import androidx.test.platform.app.InstrumentationRegistry
import dev.forgesworn.kithmoot.protocol.*
import dev.forgesworn.kithmoot.relay.*
import dev.forgesworn.kithmoot.session.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Test
import org.webrtc.AudioTrack

/** A replacement transport may decode while the previous one is still playing.
 * Delay the room's mix collector so we can inspect the receiver before its first decision. */
class RemoteAudioHandoverTest {
    @Test fun aNewReceiverWaitsForItsFirstPlaybackDecision() = runBlocking {
        check(android.os.Build.HARDWARE in setOf("ranchu", "goldfish"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.RECORD_AUDIO)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val events = MutableSharedFlow<NostrEvent>(extraBufferCapacity = 256)
        val transport = object : RoomTransport {
            override fun publish(event: NostrEvent) { check(events.tryEmit(event)) }
            override fun subscribe(filters: List<Filter>): Flow<NostrEvent> = events.filter { event ->
                filters.any { it.kinds == null || event.kind in it.kinds!! }
            }
        }
        val room = deriveRoom(ByteArray(32) { 27 })
        val now = System.currentTimeMillis() / 1000
        fun session(n: Byte) = RoomSession(room, PrimaryIdentity.create(room.roomId, now + 3600, now,
            ByteArray(32) { n }, ByteArray(32) { (n + 10).toByte() }), transport, scope)
        val first = session(1)
        val second = session(2)
        val third = session(3)
        val sender = WebRtcEngine(context, first, scope, emptyList())
        val listener = WebRtcEngine(context, second, scope, emptyList())
        val other = WebRtcEngine(context, third, scope, emptyList())
        try {
            first.join()
            first.claim(Roles.MIC)
            sender.start()
            assertNotNull(sender.localMedia.startMicrophone())
            second.join()
            listener.start()
            val track = withTimeout(20_000) {
                listener.connections.first { it.values.contains("connected") }
                listener.remoteTracks.first { tracks -> tracks.any { it.receiving && it.track is AudioTrack } }
                    .first { it.receiving && it.track is AudioTrack }.track as AudioTrack
            }
            assertFalse("A receiver must stay silent until the room selects it", track.enabled())
            val playback = remoteAudioPlayback()
            playback.apply(listOf(track to 0.2))
            assertTrue(track.enabled())
            // Keep the first connection live while a second real receiver
            // becomes available. Select only one, just as during renewal.
            third.join()
            third.claim(Roles.MIC)
            other.start()
            assertNotNull(other.localMedia.startMicrophone())
            val replacement = withTimeout(20_000) {
                listener.connections.first { it[third.identity.devicePubkey] == "connected" }
                listener.remoteTracks.map { tracks ->
                    tracks.firstOrNull { it.device == third.identity.devicePubkey && it.receiving && it.track is AudioTrack }
                }.filterNotNull().first().track as AudioTrack
            }
            assertTrue(track.enabled())
            assertFalse(replacement.enabled())
            playback.apply(listOf(replacement to 0.3))
            assertFalse("An omitted receiver may still be connected", track.enabled())
            assertTrue(replacement.enabled())
            playback.apply(emptyList())
            assertFalse(replacement.enabled())
            playback.apply(listOf(track to null))
            assertFalse(track.enabled())
            playback.apply(listOf(track to 0.3))
            assertTrue(track.enabled())
        } finally {
            sender.stop()
            listener.stop()
            other.stop()
            first.leave()
            second.leave()
            third.leave()
            scope.cancel()
            sender.dispose()
            listener.dispose()
            other.dispose()
        }
    }
}
