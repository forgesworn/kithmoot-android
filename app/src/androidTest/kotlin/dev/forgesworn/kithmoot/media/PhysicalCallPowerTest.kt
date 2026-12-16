package dev.forgesworn.kithmoot.media

import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.view.WindowManager
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dev.forgesworn.kithmoot.MainActivity
import dev.forgesworn.kithmoot.protocol.*
import dev.forgesworn.kithmoot.relay.*
import dev.forgesworn.kithmoot.service.CallMicrophoneService
import dev.forgesworn.kithmoot.session.*
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.webrtc.AudioTrack
import org.webrtc.VideoSink
import org.webrtc.VideoTrack

/** Two local WebRTC endpoints. Only counters leave the test, never the media. */
class PhysicalCallPowerTest {
    @Test fun localCall() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("localCallPower") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val baseline = context.packageName == "dev.forgesworn.kithmoot.callprobebase"
        check(baseline || context.packageName == "dev.forgesworn.kithmoot.callprobe")
        check(Process.myUid() / 100_000 != 0)
        check(Build.HARDWARE !in setOf("ranchu", "goldfish"))
        val batteryPhase = args.getString("batteryPhase")
        require(batteryPhase == null || batteryPhase == "audio" || batteryPhase == "video")
        val screenOff = batteryPhase == "audio" || args.getString("screenOffAudio") == "true"
        require(!screenOff || batteryPhase != "video")
        val maxSeconds = if (batteryPhase == null) 120 else 600
        val seconds = (args.getString("phaseSeconds")?.toIntOrNull() ?: 30).coerceIn(5, maxSeconds)
        val battery = context.getSystemService(BatteryManager::class.java)
        fun batteryStatus() = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        fun checkUnplugged(status: Intent?) {
            check(status?.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1) == 0) { "External power detected" }
            check(battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) >= 20)
            check(battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER) > 0)
        }
        if (batteryPhase != null) checkUnplugged(batteryStatus())
        val power = context.getSystemService(PowerManager::class.java)
        val audio = context.getSystemService(AudioManager::class.java)
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            // Keep screen conditions identical even as we exercise the hidden meter path.
            activity.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            runBlocking {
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
                fun endpoint(seed: Int): RoomSession {
                    val identity = PrimaryIdentity.create(room.roomId, now + 3600, now,
                        ByteArray(32) { seed.toByte() }, ByteArray(32) { (seed + 1).toByte() })
                    return RoomSession(room, identity, transport, scope)
                }
                val session = endpoint(7)
                val other = endpoint(9)
                val sender = WebRtcEngine(context, session, scope, emptyList())
                val receiver = WebRtcEngine(context, other, scope, emptyList())
                val frames = AtomicLong()
                val sink = VideoSink { frames.incrementAndGet() }
                suspend fun sample(phase: String, edge: String): Pair<Long, Long> {
                    check(sender.connections.value.values.any { it == "connected" })
                    val tracks = receiver.remoteTracks.value.associateBy { it.mid }
                    val inbound = withTimeout(5_000) { receiver.receivedMediaProgress() }.values.flatten()
                        .filter { it.flow == RtpFlow.INBOUND }
                    val packets = inbound.filter { tracks[it.mid]?.track is AudioTrack }.sumOf { it.counter }
                    val decoded = inbound.filter { tracks[it.mid]?.track is VideoTrack }.sumOf { it.counter }
                    val status = batteryStatus()
                    val recordings = audio.activeRecordingConfigurations
                    val row = JSONObject().put("phase", phase).put("edge", edge)
                        .put("elapsedMs", SystemClock.elapsedRealtime()).put("cpuMs", Process.getElapsedCpuTime())
                        .put("recorders", recordings.size)
                        .put("silenced", recordings.count { it.isClientSilenced })
                        .put("route", audio.communicationDevice?.type).put("interactive", power.isInteractive)
                        .put("powerSave", power.isPowerSaveMode).put("thermal", power.currentThermalStatus)
                        .put("plugged", status?.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1))
                        .put("chargeMicroAh", battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER))
                        .put("batteryPercent", battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY))
                        .put("voltageMv", status?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1))
                        .put("deciC", status?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1))
                        .put("packets", packets).put("decoded", decoded).put("cameraFrames", frames.get())
                        .put("meter", sender.audioActivity.value.sample).put("peerMeter", receiver.audioActivity.value.sample)
                    instrumentation.sendStatus(0, Bundle().apply { putString("stream", "LOCAL_POWER $row\n") })
                    if (batteryPhase != null) {
                        checkUnplugged(status)
                        check(power.isInteractive != screenOff)
                        check(recordings.any { !it.isClientSilenced })
                    }
                    if (screenOff) {
                        check(!power.isInteractive && activity.state == Lifecycle.State.CREATED)
                        if (!baseline) {
                            check(recordings.size == 1 && !recordings.single().isClientSilenced)
                            check(sender.audioActivity.value == DeviceAudioActivity())
                            check(receiver.audioActivity.value == DeviceAudioActivity())
                        }
                    }
                    return packets to decoded
                }
                suspend fun phase(name: String) {
                    delay(5_000)
                    val before = sample(name, "start")
                    val start = SystemClock.elapsedRealtime()
                    for (second in 1..seconds) {
                        check(power.currentThermalStatus < PowerManager.THERMAL_STATUS_SEVERE)
                        if (screenOff) check(!power.isInteractive)
                        delay(start + second * 1_000L - SystemClock.elapsedRealtime())
                        if (batteryPhase != null && second % 15 == 0 && second < seconds) sample(name, "interval")
                    }
                    val after = sample(name, "end")
                    if (name != "listeners") check(after.first > before.first) { "No incoming audio in $name" }
                    if (name == "video") check(after.second > before.second) { "No video decoded" }
                }
                try {
                    session.join()
                    session.claim(Roles.MIC)
                    sender.start()
                    sender.audioRouting.setActive(true)
                    if (screenOff) check(CallMicrophoneService.start(context))
                    checkNotNull(sender.localMedia.startMicrophone())
                    other.join()
                    receiver.start()
                    withTimeout(20_000) { sender.connections.first { "connected" in it.values } }
                    if (screenOff) {
                        // Let the disposable profile's display timeout stop MainActivity.
                        // The two test engines live outside its normal RoomViewModel.
                        activity.onActivity { it.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
                        withTimeout(60_000) {
                            while (power.isInteractive || activity.state != Lifecycle.State.CREATED) delay(200)
                        }
                        sender.localMedia.setAppVisible(false)
                        receiver.localMedia.setAppVisible(false)
                        phase("screenOff")
                        return@runBlocking
                    }
                    if (batteryPhase == null) {
                        phase("audio")
                        sender.localMedia.setAppVisible(false)
                        receiver.localMedia.setAppVisible(false)
                        phase("hidden")
                        sender.localMedia.stopMicrophone()
                        phase("listeners")
                        sender.localMedia.setAppVisible(true)
                        receiver.localMedia.setAppVisible(true)
                        checkNotNull(sender.localMedia.startMicrophone())
                    }
                    session.claim(Roles.CAMERA)
                    val camera = checkNotNull(sender.localMedia.startCamera())
                    camera.addSink(sink)
                    try { phase("video") } finally { camera.removeSink(sink) }
                } finally {
                    if (screenOff) CallMicrophoneService.stop(context)
                    sender.stop()
                    receiver.stop()
                    session.leave()
                    other.leave()
                    scope.cancel()
                    sender.dispose()
                    receiver.dispose()
                }
            }
        }
    }
}
