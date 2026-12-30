package dev.forgesworn.kithmoot.media

import android.Manifest
import android.os.Build
import android.os.Bundle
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

/** Real calls on a disposable emulator. Android's one microphone feeds every audio
 * stream libwebrtc has started, so only packet counts can show a slot with no track
 * sending it. Both sides send, which covers the offering and the answering side. */
class IdleAudioSlotCallTest {
    private class Side(val session: RoomSession, val engine: WebRtcEngine) {
        /** Audio packets that have arrived: in the microphone's slot, and in any other. */
        suspend fun heard(): Pair<Long, Long> {
            val mic = engine.remoteTracks.value.filter { it.role == Roles.MIC }.mapNotNull { it.mid }.toSet()
            val inbound = withTimeout(5_000) { engine.receivedMediaProgress() }.values.flatten().filter { it.flow == RtpFlow.INBOUND }
            return inbound.filter { it.mid in mic }.sumOf { it.counter } to inbound.filter { it.mid !in mic }.sumOf { it.counter }
        }
        suspend fun hears(what: String, more: Long = 50) {
            val before = heard().first
            check(withTimeoutOrNull(20_000) { while (heard().first < before + more) delay(200); true } == true) { "$what: ${heard()}" }
        }
    }

    private fun call(body: suspend (List<Side>) -> Unit) = runBlocking<Unit> {
        check(Build.HARDWARE in setOf("ranchu", "goldfish"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.RECORD_AUDIO)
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
        fun side(seed: Int): Side {
            val session = RoomSession(room, PrimaryIdentity.create(room.roomId, now + 3600, now,
                ByteArray(32) { seed.toByte() }, ByteArray(32) { (seed + 1).toByte() }), transport, scope)
            return Side(session, WebRtcEngine(context, session, scope, emptyList()))
        }
        val sides = List(2) { side(7 + 2 * it) }
        try {
            body(sides)
        } finally {
            for (side in sides) { side.engine.stop(); side.session.leave() }
            scope.cancel()
            for (side in sides) side.engine.dispose()
            activity.close()
        }
    }

    private suspend fun Side.join() {
        session.join()
        session.claim(Roles.MIC)
        engine.start()
        engine.audioRouting.setActive(true)
        checkNotNull(engine.localMedia.startMicrophone())
    }

    private fun report(text: String) = InstrumentationRegistry.getInstrumentation()
        .sendStatus(0, Bundle().apply { putString("stream", "$text\n") })

    @Test fun aVoiceIsSentOnceWhenNothingIsShared() = call { (first, second) ->
        first.join(); second.join()
        first.hears("the first phone hears the second"); second.hears("the second phone hears the first")
        delay(3_000)
        report("microphone slot to other audio: first ${first.heard()}, second ${second.heard()}")
        assertEquals("The first phone gets the voice once", 0L, first.heard().second)
        assertEquals("The second phone gets the voice once", 0L, second.heard().second)
    }

    @Test fun aMicrophoneThatIsTurnedOffStopsAndComesBack() = call { (first, second) ->
        first.join(); second.join()
        second.hears("the second phone hears the first")
        first.engine.localMedia.stopMicrophone()
        delay(2_000)
        val off = second.heard()
        delay(3_000)
        report("microphone off: $off then ${second.heard()}")
        assertEquals("Nothing is sent while the microphone is off", off, second.heard())
        checkNotNull(first.engine.localMedia.startMicrophone())
        second.hears("the microphone comes back")
        assertEquals(0L, second.heard().second)
    }
}
