package dev.forgesworn.kithmoot.media

import android.Manifest
import android.media.AudioManager
import androidx.test.platform.app.InstrumentationRegistry
import dev.forgesworn.kithmoot.protocol.*
import dev.forgesworn.kithmoot.relay.*
import dev.forgesworn.kithmoot.session.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Test

/** Real ADM callbacks on a disposable emulator; no phone or public relay. */
class SoloMicrophoneActivityTest {
    @Test fun microphone_has_samples_before_a_peer_joins_and_stops_on_mute_off_and_leave() = runBlocking {
        check(android.os.Build.HARDWARE in setOf("ranchu", "goldfish"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val audio = context.getSystemService(AudioManager::class.java)
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.RECORD_AUDIO)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val events = MutableSharedFlow<NostrEvent>(extraBufferCapacity = 256)
        val transport = object : RoomTransport {
            override fun publish(event: NostrEvent) { check(events.tryEmit(event)) }
            override fun subscribe(filters: List<Filter>): Flow<NostrEvent> = events.filter { event ->
                filters.any { it.kinds == null || event.kind in it.kinds!! }
            }
        }
        val room = deriveRoom(ByteArray(32) { 23 })
        val now = System.currentTimeMillis() / 1000
        val identity = PrimaryIdentity.create(room.roomId, now + 3600, now, ByteArray(32) { 7 }, ByteArray(32) { 8 })
        val session = RoomSession(room, identity, transport, scope)
        val engine = WebRtcEngine(context, session, scope, emptyList())
        val peerIdentity = PrimaryIdentity.create(room.roomId, now + 3600, now, ByteArray(32) { 9 }, ByteArray(32) { 10 })
        val peerSession = RoomSession(room, peerIdentity, transport, scope)
        val peerEngine = WebRtcEngine(context, peerSession, scope, emptyList())
        suspend fun samples(phase: String) = checkNotNull(withTimeoutOrNull(5_000) {
            engine.audioActivity.first { it.microphone != null && it.microphoneWaveform.isNotEmpty() }
        }) { "No microphone PCM $phase" }
        suspend fun noSamples() = withTimeout(5_000) { engine.audioActivity.first { it.microphone == null && it.microphoneWaveform.isEmpty() } }
        try {
            session.join(); session.claim(Roles.MIC); engine.start(); engine.audioRouting.setActive(true)
            assertNotNull(engine.localMedia.startMicrophone())
            assertTrue(engine.connections.value.isEmpty())
            assertNotNull("A solo call must receive actual microphone PCM", samples("before the peer joined").microphone)
            engine.localMedia.setMicrophoneMuted(true)
            noSamples()
            delay(200)
            assertNull(engine.audioActivity.value.microphone)
            engine.localMedia.setMicrophoneMuted(false)
            samples("after solo unmute")
            // A native sender takes over the same ADM, then releases it.
            // Neither transition may strand the solo preview or mic packets.
            peerSession.join(); peerEngine.start()
            withTimeout(15_000) { engine.connections.first { it.values.any { state -> state == "connected" } } }
            withTimeout(10_000) { peerEngine.audioActivity.first { it.microphones[identity.devicePubkey]?.waveform?.isNotEmpty() == true } }
            assertNull("A listener must not open its own microphone", peerEngine.audioActivity.value.privateMicrophone)
            assertEquals("Only the sender needs a recorder", 1, audio.activeRecordingConfigurations.size)
            // Backgrounding this end should stop its UI samples only. Check for
            // fresh PCM on the far end while this phone's meters are asleep.
            engine.localMedia.setAppVisible(false)
            withTimeout(2_000) { engine.audioActivity.first { it == DeviceAudioActivity() } }
            suspend fun receivedPackets() = peerEngine.receivedMediaProgress().values.flatten()
                .filter { it.flow == RtpFlow.INBOUND }.sumOf { it.counter }
            val before = withTimeout(5_000) { receivedPackets() }
            val previous = peerEngine.audioActivity.value.sample
            withTimeout(5_000) {
                peerEngine.audioActivity.first {
                    it.sample > previous + 500 && it.microphones[identity.devicePubkey]?.waveform?.isNotEmpty() == true
                }
            }
            // Check actual transport progress as well as playout callbacks,
            // which can continue with concealed samples during a dropout.
            withTimeout(5_000) { while (receivedPackets() <= before) delay(100) }
            assertEquals(DeviceAudioActivity(), engine.audioActivity.value)
            engine.localMedia.setAppVisible(true)
            samples("after returning to the connected call")
            engine.localMedia.setMicrophoneMuted(true)
            val muted = checkNotNull(withTimeoutOrNull(5_000) {
                engine.audioActivity.first {
                    it.microphone == null && (it.privateMicrophone?.peak != null ||
                        it.privateMicrophone == null && audio.activeRecordingConfigurations.isEmpty())
                }
            }) { "Muting left an active recorder without a private meter" }
            assertNull("The call meter stays muted during private readings", muted.microphone)
            assertTrue(muted.microphoneWaveform.isEmpty())
            assertTrue(engine.localMedia.micMuted)
            engine.localMedia.setMicrophoneMuted(false)
            assertNull(samples("after unmuting with a connected peer").privateMicrophone)
            engine.localMedia.stopMicrophone()
            noSamples()
            withTimeout(5_000) { while (audio.activeRecordingConfigurations.isNotEmpty()) delay(100) }
            assertTrue("Both ends stay connected as listeners", engine.connections.value.values.any { it == "connected" })
            assertNotNull(engine.localMedia.startMicrophone())
            samples("after enabling the microphone while listening")
            withTimeout(5_000) {
                peerEngine.audioActivity.first { it.microphones[identity.devicePubkey]?.waveform?.isNotEmpty() == true }
            }
            peerEngine.stop(); peerSession.leave()
            withTimeout(10_000) { engine.connections.first { it.isEmpty() } }
            val afterPeerLeft = engine.audioActivity.value.sample
            withTimeout(5_000) { engine.audioActivity.first { it.sample > afterPeerLeft && it.microphoneWaveform.isNotEmpty() } }
            engine.localMedia.stopMicrophone()
            noSamples()
            engine.localMedia.startMicrophone()
            samples("after stopping and restarting the solo microphone")
            engine.stop()
            noSamples()
            assertTrue(engine.localMedia.tracks.value.isEmpty())
            assertEquals(AudioManager.MODE_NORMAL, audio.mode)
            assertTrue("Leaving must release the microphone recorder",
                audio.activeRecordingConfigurations.isEmpty())
        } finally {
            engine.stop(); peerEngine.stop(); session.leave(); peerSession.leave(); scope.cancel(); engine.dispose(); peerEngine.dispose()
        }
    }
}
