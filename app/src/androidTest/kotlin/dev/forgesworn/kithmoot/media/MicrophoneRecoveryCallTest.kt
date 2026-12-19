package dev.forgesworn.kithmoot.media

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dev.forgesworn.kithmoot.protocol.*
import dev.forgesworn.kithmoot.relay.*
import dev.forgesworn.kithmoot.session.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Test
import org.webrtc.AudioTrack

/** Start with RECORD_AUDIO denied on a disposable emulator. Exercise native
 * WebRTC init, grant the permission and prove delivery on the same engines. */
class MicrophoneRecoveryCallTest {
    @Test fun failedOpenCanRecoverWithoutRestartingTheApp() = runBlocking {
        check(Build.HARDWARE in setOf("ranchu", "goldfish"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        assertEquals("Revoke RECORD_AUDIO before running this test",
            PackageManager.PERMISSION_DENIED, context.checkSelfPermission(Manifest.permission.RECORD_AUDIO))
        val activity = ActivityScenario.launch(ComponentActivity::class.java)
        activity.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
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
        fun session(seed: Int) = RoomSession(room, PrimaryIdentity.create(room.roomId, now + 3600, now,
            ByteArray(32) { seed.toByte() }, ByteArray(32) { (seed + 1).toByte() }), transport, scope)
        val first = session(7)
        val second = session(9)
        val sender = WebRtcEngine(context, first, scope, emptyList())
        val receiver = WebRtcEngine(context, second, scope, emptyList())
        suspend fun received(): Long {
            val mids = receiver.remoteTracks.value.filter { it.track is AudioTrack }.map { it.mid }
            return receiver.receivedMediaProgress().values.flatten()
                .filter { it.flow == RtpFlow.INBOUND && it.mid in mids }.sumOf { it.counter }
        }
        try {
            first.join()
            first.claim(Roles.MIC)
            sender.start()
            sender.audioRouting.setActive(true)
            second.join()
            receiver.start()
            withTimeout(20_000) { sender.connections.first { "connected" in it.values } }
            checkNotNull(sender.localMedia.startMicrophone())
            withTimeout(10_000) { while (!sender.microphoneOpenFailed) delay(50) }
            assertNull(sender.audioActivity.value.microphone)
            sender.localMedia.stopMicrophone()
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.RECORD_AUDIO)
            checkNotNull(sender.localMedia.startMicrophone())
            withTimeout(15_000) {
                sender.audioActivity.first { it.microphoneWaveform.isNotEmpty() }
                receiver.audioActivity.first { it.microphones[first.identity.devicePubkey]?.waveform?.isNotEmpty() == true }
            }
            assertFalse(sender.microphoneOpenFailed)
            val before = received()
            sender.localMedia.setAppVisible(false)
            withTimeout(5_000) { while (received() < before + 50) delay(100) }
            sender.localMedia.setAppVisible(true)
            withTimeout(5_000) { sender.audioActivity.first { it.microphoneWaveform.isNotEmpty() } }
            val after = received()
            instrumentation.sendStatus(0, android.os.Bundle().apply {
                putString("stream", "Recorder recovered after permission grant. Background audio packets $before -> $after\n")
            })
        } finally {
            sender.stop(); receiver.stop(); first.leave(); second.leave(); scope.cancel()
            sender.dispose(); receiver.dispose()
            activity.close()
        }
    }
}
