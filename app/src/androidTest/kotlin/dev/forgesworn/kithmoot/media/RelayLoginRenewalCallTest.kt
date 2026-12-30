package dev.forgesworn.kithmoot.media

import android.Manifest
import android.os.Build
import android.os.Bundle
import android.util.Base64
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
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.webrtc.PeerConnection
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Opt-in, on a disposable emulator: a relay-only call whose relay logins are
 * renewed while it runs, as Spry's are. The relay is a throwaway `spry-turn serve`:
 *
 *   am instrument -e relayUrl turn:HOST:PORT?transport=udp -e relaySecret SECRET ...
 */
class RelayLoginRenewalCallTest {
    private class Side(val session: RoomSession, val engine: WebRtcEngine) {
        suspend fun heard() = withTimeout(5_000) { engine.receivedMediaProgress() }.values.flatten()
            .filter { it.flow == RtpFlow.INBOUND }.maxOfOrNull { it.counter } ?: 0L
    }

    @Test fun aCallCarriesOnPastTheEndOfItsFirstRelayLogin() = call(null)
    @Test fun signedMediaSurvivesRenewalWhenTheFirstDeviceRequiresIt() = call(0)
    @Test fun signedMediaSurvivesRenewalWhenTheSecondDeviceRequiresIt() = call(1)

    private fun call(requiredBy: Int?) = runBlocking<Unit> {
        val arguments = InstrumentationRegistry.getArguments()
        val url = arguments.getString("relayUrl")
        val secret = arguments.getString("relaySecret")
        assumeTrue("needs a throwaway relay", url != null && secret != null)
        check(Build.HARDWARE in setOf("ranchu", "goldfish"))
        fun login(who: String, seconds: Long): List<PeerConnection.IceServer> {
            val username = "${System.currentTimeMillis() / 1000 + seconds}:$who"
            val mac = Mac.getInstance("HmacSHA1").apply { init(SecretKeySpec(secret!!.toByteArray(), "HmacSHA1")) }
            return listOf(PeerConnection.IceServer.builder(url!!).setUsername(username)
                .setPassword(Base64.encodeToString(mac.doFinal(username.toByteArray()), Base64.NO_WRAP)).createIceServer())
        }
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
        val room = deriveRoom(ByteArray(32) { 29 })
        val now = System.currentTimeMillis() / 1000
        val started = System.nanoTime()
        fun seconds() = (System.nanoTime() - started) / 1_000_000_000
        val membership = CallMembership("ab".repeat(16), now)
        val sides = List(2) {
            val session = RoomSession(room, PrimaryIdentity.create(room.roomId, now + 3600, now,
                ByteArray(32) { _ -> (7 + 2 * it).toByte() }, ByteArray(32) { _ -> (8 + 2 * it).toByte() }),
                transport, scope, requireFleetwing = it == requiredBy)
            Side(session, WebRtcEngine(context, session, scope, login("side$it", FIRST_SECONDS), relayOnly = true))
        }
        try {
            for (side in sides) {
                side.session.join()
                side.engine.setCallActive(true, soundOff = true)
                side.engine.start()
                side.session.setCall(membership)
                side.session.claim(Roles.MIC)
                side.engine.audioRouting.setActive(true)
                checkNotNull(side.engine.localMedia.startMicrophone())
            }
            withTimeout(20_000) { while (sides.any { it.heard() < 100 }) delay(200) }
            while (seconds() < RENEWALS.first().at - 2) delay(200)
            // Voice in every second, through each renewal and well past the end of every login but the last.
            suspend fun progress() = sides.flatMap { side ->
                val packets = side.heard()
                if (requiredBy == null) listOf(packets) else {
                    check(side.session.mediaRoster.value.signed.size == 1)
                    // The first slot carries the microphone. Both its outgoing
                    // and verified incoming frames must keep moving on each device.
                    listOf(packets, side.engine.fleetwingCounts(true).single().first(),
                        side.engine.fleetwingCounts(false).single().first())
                }
            }
            val start = progress()
            var before = start
            val gaps = mutableListOf<String>()
            val due = RENEWALS.toMutableList()
            while (seconds() < END_SECONDS) {
                while (due.isNotEmpty() && seconds() >= due.first().at) due.removeAt(0).let { next ->
                    sides[next.side].engine.updateIceServers(login("side${next.side}", next.lasts))
                }
                delay(1_000)
                val after = progress()
                val got = after.zip(before) { a, b -> a - b }
                if (got.any { it < 25 }) gaps += "${seconds()}s:$got"
                before = after
            }
            instrumentation.sendStatus(0, Bundle().apply { putString("stream", "Media counters $start to $before. Seconds with sound missing: $gaps, states ${sides.map { it.engine.connections.value.values }}\n") })
            assertTrue("Sound was missing at $gaps", gaps.isEmpty())
        } finally {
            for (side in sides) { side.engine.stop(); side.session.leave() }
            scope.cancel()
            for (side in sides) side.engine.dispose()
            activity.close()
        }
    }

    private class Renewal(val at: Long, val side: Int, val lasts: Long)

    private companion object {
        const val FIRST_SECONDS = 35L
        /** Two phones never renew together, and a call outlives many logins. */
        val RENEWALS = listOf(Renewal(14, 0, 40), Renewal(22, 1, 40), Renewal(40, 0, 90), Renewal(48, 1, 90))
        const val END_SECONDS = 75L
    }
}
