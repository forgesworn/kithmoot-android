package dev.forgesworn.kithmoot.media

import dev.forgesworn.kithmoot.account.LocalSigner
import dev.forgesworn.kithmoot.crypto.hexToBytes
import dev.forgesworn.kithmoot.node.NodeAccess
import dev.forgesworn.kithmoot.node.NodeClient
import dev.forgesworn.kithmoot.node.NodeRequestException
import dev.forgesworn.kithmoot.node.NodeTurnLogin
import dev.forgesworn.kithmoot.node.nodeFixtureHttp
import dev.forgesworn.kithmoot.node.NodeDoor
import dev.forgesworn.kithmoot.node.NodeRoomTransport
import dev.forgesworn.kithmoot.protocol.*
import dev.forgesworn.kithmoot.relay.Filter
import dev.forgesworn.kithmoot.relay.OkHttpRelaySockets
import dev.forgesworn.kithmoot.relay.RelaySocketFactory
import dev.forgesworn.kithmoot.session.EpochGateResult
import dev.forgesworn.kithmoot.session.PrimaryIdentity
import dev.forgesworn.kithmoot.session.RoomSession
import dev.forgesworn.kithmoot.session.SessionTiming
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collect
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject

/** Each peer owns an independent node socket, room session and device key.
 * The only substituted address is the emulator's loopback host. */
internal class RtpProbeRooms(
    private val node: NodeRoomRecord, private val config: JSONObject, private val now: Long,
) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val presenceWindowMs = if (config.optBoolean("localPresenceTiming")) 8_000L else 0L
    private val room = deriveRoom(config.getString("invitation").hexToBytes())
    private val call = config.getString("call")
    private val identities = List(if (config.optBoolean("mixed")) 1 else 3) { PrimaryIdentity.create(room.roomId, now + 600, now) }
    val keys = identities.map { it.deviceSecretKey }
    var pairedLogin: NodeTurnLogin? = null
        private set
    private var refresh: (suspend () -> NodeTurnLogin)? = null
    // Elapsed time only. No event, track, device or credential identifiers.
    @Volatile private var committedAt = 0L
    private var pairedHttp: OkHttpClient? = null
    private val stages = JSONObject()
    private val accessStages = JSONObject()
    @Volatile private var measuringAccess = false
    private val trace = object : EventListener() {
        private fun mark(step: String) {
            if (measuringAccess) synchronized(accessStages) {
                accessStages.put(step, android.os.SystemClock.elapsedRealtime() - removingAt)
            }
        }
        override fun callStart(call: Call) = mark("start")
        override fun secureConnectStart(call: Call) = mark("tls")
        override fun requestHeadersStart(call: Call) = mark("headers")
        override fun responseHeadersStart(call: Call) = mark("response")
    }
    private var removingAt = 0L
    fun withdrawing() { removingAt = android.os.SystemClock.elapsedRealtime() }
    fun milestone(name: String) {
        check(removingAt > 0L)
        stages.put(name, android.os.SystemClock.elapsedRealtime() - removingAt)
    }
    fun removalTimings(): JSONObject {
        check(committedAt >= removingAt)
        return synchronized(accessStages) {
            stages.put("committed", committedAt - removingAt).put("request", JSONObject(accessStages.toString()))
        }
    }
    private var verifyWithdrawal: (suspend () -> Int)? = null
    private val links = mutableListOf<NodeRoomTransport>()
    val sessions = mutableListOf<RoomSession>()
    private val inboxes = List(identities.size) { Channel<NostrEvent>(16) }

    suspend fun join(exchange: (String) -> JSONObject): RtpPresence {
        check(room.roomId == node.room)
        val devices = identities.map { it.devicePubkey }
        val admission = exchange(JSONObject().put("devices", JSONArray(devices)).toString())
        if (config.optBoolean("paired")) {
            check(config.optBoolean("mixed") && node.origin == "https://node.example" && !config.has("logins"))
            val tlsPort = admission.getInt("tlsPort").also { check(it in 1024..65535) }
            val certificate = admission.getString("certificate")
            val grantId = admission.getString("grantId")
            val signer = LocalSigner(keys.single())
            // Follow NodeLiveRoom's client lifetime while retaining the
            // fixture certificate, host and exact loopback mapping.
            check(pairedHttp == null)
            val http = nodeFixtureHttp(certificate, tlsPort).newBuilder().eventListener(trace).build()
            pairedHttp = http
            val client = NodeClient(http)
            val access = client.access(node, grantId, signer)
            check(access is NodeAccess.Active)
            pairedLogin = client.turn(node, access, signer).also { check(it.accessExpiresAt == node.endsAt) }
            refresh = {
                measuringAccess = true
                val active = try { client.access(node, grantId, signer) } finally { measuringAccess = false }
                check(active is NodeAccess.Active)
                milestone("access")
                client.turn(node, active, signer).also {
                    check(it.accessExpiresAt == node.endsAt && it.username != pairedLogin?.username)
                }
            }
            verifyWithdrawal = {
                check(client.access(node, grantId, signer) is NodeAccess.Removed)
                // Exercise the old still-timed grant against the real issuer.
                try {
                    client.turn(node, access, signer)
                    error("Withdrawn device obtained a new relay login")
                } catch (e: NodeRequestException) {
                    check(e.status == 401 || e.status == 403)
                    e.status
                }
            }
        }
        val port = admission.getInt("signalPort")
        check(port in 1024..65535)
        val web = OkHttpRelaySockets()
        val sockets = RelaySocketFactory { url, listener ->
            check(url == node.relay)
            web.open("ws://10.0.2.2:$port", listener)
        }
        val listening = identities.map { CompletableDeferred<Unit>() }
        for ((i, identity) in identities.withIndex()) {
            val link = NodeRoomTransport.create(node, LocalSigner(keys[i]), NodeDoor.ROOM, sockets, scope)
            links.add(link)
            // Disposable identities have no saved-room vault. Commit only
            // the one live successor verified and decrypted by RoomSession.
            var committed: String? = null
            val session = RoomSession(room, identity, link, scope,
                timing = SessionTiming(announceJitterMs = 0,
                    heartbeatAdvanceMs = kotlin.random.Random.nextLong(presenceWindowMs + 1)),
                nodeRoom = node, authority = node.authority, ends = node.endsAt,
                requireFleetwing = true, epochSettleMs = 0,
                epochGate = if (!config.optBoolean("remain")) null else { event, notice ->
                    check(committed == null && notice.epoch == 1 && !notice.closed && !notice.catchUp)
                    check(notice.secret != null && notice.removed.size == 1 && identity.participant !in notice.removed)
                    check(peekRekeyEpoch(event, room.roomId, node.authority) == notice.epoch)
                    committedAt = android.os.SystemClock.elapsedRealtime()
                    committed = event.id
                    EpochGateResult.COMMITTED
                })
            sessions.add(session)
            link.start()
        }
        withTimeout(20_000) {
            for ((i, link) in links.withIndex()) {
                check(link.awaitReady())
                val filters = listOf(Filter(kinds = listOf(KIND_SIGNAL_WRAP), tags = mapOf("#p" to listOf(devices[i]))))
                scope.launch {
                    link.subscribeReplayed(filters) { listening[i].complete(Unit) }.collect { inboxes[i].send(it) }
                }
                sessions[i].join()
            }
            listening.awaitAll()
            sessions.forEach { it.setCall(CallMembership(call, now)) }
        }
        return roster(if (config.optBoolean("remain")) 4 else 3)
    }

    suspend fun afterRemoval(): RtpPresence {
        check(config.optBoolean("remain") && config.optBoolean("paired"))
        val remaining = roster(3)
        check(remaining.epoch == 1L)
        milestone("roster")
        pairedLogin = checkNotNull(refresh).invoke()
        milestone("login")
        check(remaining == sessions.single().signedRtpPresence())
        return remaining
    }

    private suspend fun roster(count: Int): RtpPresence = withTimeout(15_000) {
        var result: RtpPresence? = null
        while (result == null) {
            val views = sessions.take(count).map { it.signedRtpPresence() }
            val first = views.first()
            if (first?.call == call && first.devices.size == count && views.all { it == first }) result = first
            else delay(50)
        }
        checkNotNull(result)
    }

    suspend fun next(): NostrEvent = withTimeout(15_000L) { inboxes.single().receive() }

    suspend fun publish(events: Collection<NostrEvent>) {
        for (event in events) check(links.single().publishConfirmed(event, 4000))
    }

    suspend fun approvals(wraps: List<NostrEvent>): List<NostrEvent> = withTimeout(10_000) {
        for (event in wraps) check(links.first().publishConfirmed(event, 4000))
        inboxes.map { it.receive() }.also { actual -> check(actual.map { it.id } == wraps.map { it.id }) }
    }

    suspend fun grants(events: List<Map<String, NostrEvent>>, slots: List<ForwardedRtpSlots>) = withTimeout(12_000) {
        for ((i, sent) in events.withIndex()) {
            for ((recipient, event) in sent) {
                val target = identities.indexOfFirst { it.devicePubkey == recipient }
                check(target >= 0 && target != i)
                check(links[i].publishConfirmed(event, 4000))
                val received = inboxes[target].receive()
                check(received.id == event.id && slots[target].receive(received, keys[target], identities[i].devicePubkey))
            }
        }
    }

    suspend fun depart() {
        sessions.last().setCall(null)
        check(sessions.last().signedRtpPresence() == null)
        roster(2)
    }

    suspend fun checkWithdrawal(): Int = checkNotNull(verifyWithdrawal).invoke()

    override fun close() {
        verifyWithdrawal = null
        refresh = null
        pairedLogin = null
        pairedHttp?.let {
            it.connectionPool.evictAll()
            it.dispatcher.executorService.shutdown()
        }
        pairedHttp = null
        sessions.forEach { it.leave() }
        links.forEach { it.close() }
        scope.cancel()
        inboxes.forEach { it.cancel() }
        keys.forEach { it.fill(0) }
    }
}
