package dev.forgesworn.kithmoot.media

import android.Manifest
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dev.forgesworn.kithmoot.KithMootApplication
import dev.forgesworn.kithmoot.node.fixtureNodeHttp
import dev.forgesworn.kithmoot.protocol.*
import dev.forgesworn.kithmoot.relay.*
import dev.forgesworn.kithmoot.session.*
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.*
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Opt in from test/spry-room-relay.spec.ts with a disposable AOSP emulator
 * and synthetic cameras. The only input from the host is a room invitation,
 * the fixture's local addresses and its test certificate. The app receives
 * the grant from the encrypted room and signs its own credential request.
 */
class InvitedSpryCallTest {
    private val probe = InstrumentationRegistry.getInstrumentation()
    private fun report(stage: String) = probe.sendStatus(0, Bundle().apply { putString("stream", "Invited call $stage\n") })

    @Test fun invitedDeviceJoinsFromTheOriginalLink() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("invitedSpry") == "true")
        check(Build.HARDWARE in setOf("ranchu", "goldfish"))
        val app = probe.targetContext.applicationContext as KithMootApplication
        val config = File(app.filesDir, "invited-spry.json").let {
            try { JSONObject(it.readText()) } finally { it.delete() }
        }
        for (permission in listOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA))
            probe.uiAutomation.grantRuntimePermission(app.packageName, permission)
        ActivityScenario.launch(ComponentActivity::class.java).use { activity ->
            activity.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            runBlocking { answer(app, config) }
        }
    }

    private suspend fun answer(app: KithMootApplication, config: JSONObject) {
        val relayPort = config.getInt("relayPort").also { require(it in 1024..65535) }
        val urls = listOf("ws://127.0.0.1:$relayPort")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = RelayPool(urls, OkHttpRelaySockets(), scope, pinnedUrls = urls.toSet())
        val savedFirst = config.getBoolean("savedFirst")
        val peers = config.optInt("peerCount", 1).also { require(it in 1..2) }
        val http = fixtureNodeHttp(config.getString("certificate"), config.getInt("httpsPort")).build()
        try {
            val invitation = checkNotNull(decodeInvitationUrl(config.getString("link"))).invitation
            pool.start()
            val admission = if (invitation.persistent) requestPersistentAdmission(invitation) {
                pool.queryStored(it, 15_000)
            } else checkNotNull(requestTemporaryRoomAdmission(pool, invitation, "Android", timeoutMs = 30_000))
            val room = deriveRoom(admission.secret)
            val now = System.currentTimeMillis() / 1000
            val identity = PrimaryIdentity.create(room.roomId, now + 600, now)
            val session = RoomSession(room, identity, pool, scope)
            val saved = if (savedFirst) checkNotNull(CallRelayConfig.parse("turn:127.0.0.1:9?transport=tcp", "saved", "unavailable")) else null
            val selector = CallIceSelector(saved, relayOnly = true, ownStun = null)
            val approved = AtomicBoolean(false)
            val redeemed = AtomicBoolean(false)
            val access = SpryRoomAccess(app, session, scope, account = null, madeHere = false, relayOnly = { true },
                useMemberRelay = selector::mayUseMemberRelay, redeem = { offer, key, pair, local ->
                    check(approved.get() && pair == null && local == null)
                    check(offer.endpoint == "https://node.example")
                    val bytes = buildJsonObject { put("grant", offer.token) }.toString().encodeToByteArray()
                    val request = SpryClient.httpsRequest(offer.endpoint + "/v1/credentials", bytes, key)
                    withContext(Dispatchers.IO) {
                        http.newCall(request).execute().use { response ->
                            if (!response.isSuccessful) throw SpryRequestException(response.code)
                            val json = Json.parseToJsonElement(checkNotNull(response.body).string()).jsonObject
                            SpryClient.parseCredentialAnswer(offer, json, System.currentTimeMillis() / 1000, shared = true)
                                .also { redeemed.set(true) }
                        }
                    }
                }, apply = selector::updateSpry)
            try {
                session.join()
                report("admitted")
                val call = withTimeout(30_000) {
                    session.participants.first { session.calls().isNotEmpty() }
                    session.calls().first()
                }
                suspend fun accept() {
                    val host = withTimeout(15_000) {
                        var host: String? = null
                        while (host == null) {
                            host = access.blocked()?.host
                            if (host == null) delay(100)
                        }
                        host
                    }
                    check(session.participants.value.any { it.participant == host })
                    check(!redeemed.get())
                    approved.set(true)
                    access.allowHost(host)
                    checkNotNull(access.prepare(patient = true))
                    check(redeemed.get())
                    report("room login")
                }
                if (!savedFirst) accept()
                val servers = checkNotNull(selector.initial(discoveredChosen = false))
                val engine = WebRtcEngine(app, session, scope, servers, relayOnly = true)
                try {
                    val fallback = selector.savedFallback
                    engine.savedRelayFallback = fallback
                    val asked = CompletableDeferred<Unit>()
                    fallback?.request = { asked.complete(Unit) }
                    selector.attach { servers, wakeResting, withdrawn -> engine.updateIceServers(servers, wakeResting, withdrawn) }
                    engine.setCallActive(true, soundOff = true)
                    engine.start()
                    session.setCall(CallMembership(call.id, call.since))
                    if (savedFirst) {
                        withTimeout(20_000) { asked.await() }
                        check(fallback?.requested == true)
                        if (config.optBoolean("late")) {
                            check(access.blocked()?.host == null)
                            session.sendChat("Android waiting for the host")
                            check(withTimeout(35_000) {
                                checkNotNull(fallback).awaitNamedOffer(access.blockedHost, flowOf(true),
                                    engine.connections.map { links -> links.values.any { it != "connected" } })
                            })
                        }
                        accept()
                    }
                    withTimeout(30_000) { engine.connections.first { it.values.count { state -> state == "connected" } == peers } }
                    session.claim(Roles.MIC)
                    session.claim(Roles.CAMERA)
                    checkNotNull(engine.localMedia.startMicrophone())
                    engine.localMedia.setBackground(dev.forgesworn.kithmoot.media.effects.BackgroundChoice())
                    checkNotNull(engine.localMedia.startCamera())
                    session.sendChat("Android joined through the room relay")
                    if (config.optBoolean("longChat")) {
                        val prompt = "  ".padEnd(479, 'x') + "🦊\n" + "let café = \"π\"\n".repeat(1_200) + "END  \n"
                        withTimeout(30_000) {
                            session.chat.first { rows -> rows.any { it.body == prompt && it.attachments.isEmpty() } }
                        }
                        session.sendChat("Android read the full prompt\n" + prompt)
                        report("exchanged long prompts")
                    }
                    withTimeout(35_000) { session.chat.first { rows -> rows.any { it.body == "Sharing now" } } }
                    // These are signed fixed-slot connections. Keep counters
                    // per peer so a healthy camera cannot mask a frozen one.
                    suspend fun progress(): Map<Any, Map<String, Long>> {
                        val slots = engine.remoteTracks.value.filter { it.receiving }.groupBy { it.mid }
                            .mapValues { (_, tracks) -> tracks.mapNotNull { it.role }.distinct().singleOrNull() }
                        return engine.receivedMediaProgress(includeRetiring = false).mapValues { (_, counts) ->
                            listOf(Roles.MIC, Roles.CAMERA, Roles.SCREEN).associateWith { role ->
                                counts.filter { it.flow == RtpFlow.INBOUND && slots[it.mid] == role }.sumOf { it.counter }
                            }
                        }
                    }
                    val before = progress()
                    withTimeout(25_000) {
                        while (true) {
                            val current = progress()
                            fun moving(peer: Any, role: String) =
                                current.getValue(peer).getValue(role) > (before[peer]?.get(role) ?: 0L) + 5
                            if (current.size == peers &&
                                current.keys.all { moving(it, Roles.MIC) && moving(it, Roles.CAMERA) } &&
                                current.keys.any { moving(it, Roles.SCREEN) }) {
                                // A stats sample may be unavailable on a busy
                                // emulator. Require positive proof for all
                                // peers within the same media deadline.
                                val connections = engine.callConnections()
                                if (connections.size == peers && connections.values.all {
                                    it.state == "connected" && "TURN relay" in it.route && "other end also uses a relay" in it.route
                                }) break
                            }
                            delay(300)
                        }
                    }
                    check(session.mediaRoster.value.signed.size == peers)
                    session.sendChat("Android receives voice, camera and screen")
                    report("verified media")
                    withTimeout(25_000) { session.chat.first { rows -> rows.any { it.body == "Browser received" } } }
                } finally {
                    selector.detach()
                    engine.stop()
                    engine.dispose()
                }
            } finally {
                access.close()
                session.leave()
            }
        } finally {
            pool.stop()
            scope.cancel()
            http.connectionPool.evictAll()
        }
    }
}
