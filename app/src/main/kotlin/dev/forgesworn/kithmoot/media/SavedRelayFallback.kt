package dev.forgesworn.kithmoot.media

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.takeWhile
import org.webrtc.PeerConnection

/**
 * One saved server per device, one room login for this visit. Each pair that
 * negotiated an answer but didn't connect can switch independently. Never
 * rotate a working primary connection when another pair needs the room relay.
 */
internal class SavedRelayFallback(
    private val primary: List<PeerConnection.IceServer>,
    private val servers: (CallRelayConfig) -> List<PeerConnection.IceServer>,
) {
    class Login(val revision: Long, val servers: List<PeerConnection.IceServer>)
    private val login = MutableStateFlow<Login?>(null)
    private val switched = mutableSetOf<String>()
    private val stalled = mutableSetOf<String>()
    private var previous: CallRelayConfig? = null
    private var revision = 0L
    @Volatile var request: () -> Unit = {}
    @Volatile var requested = false
        private set

    @Synchronized private fun prepare(device: String) {
        stalled.add(device)
        if (requested) return
        requested = true
        request()
    }

    @Synchronized fun hasStalled(device: String): Boolean = device in stalled

    @Synchronized fun clearStalled(device: String) { stalled.remove(device) }

    @Synchronized fun callEnded() {
        requested = false
        switched.clear()
        stalled.clear()
        update(null)
    }

    @Synchronized fun update(relay: CallRelayConfig?) {
        if (previous == relay) return
        previous = relay
        login.value = relay?.let { Login(++revision, servers(it)) }
    }

    /** A new host may pair well after the first attempt. Return once for
     * a stalled pair, or stop waiting if this call ends or gets a login. */
    suspend fun awaitNamedOffer(host: Flow<String?>, onCall: Flow<Boolean>, stalled: Flow<Boolean>): Boolean =
        combine(host, onCall, stalled, login) { name, active, waiting, ready ->
            when {
                !active || !requested || ready != null -> false
                name != null && waiting -> true
                else -> null
            }
        }.filterNotNull().first()

    /** An offer that replaces a stalled transport can cross the first restart. */
    @Synchronized fun replacement(device: String): Login? = login.value?.takeIf { device in switched }

    /** Runs on the media dispatcher, cancelled when this link closes. */
    suspend fun follow(
        device: String,
        current: () -> Boolean,
        connected: () -> Boolean,
        initialLogin: Login? = null,
        install: (servers: List<PeerConnection.IceServer>, wakeResting: Boolean, withdrawn: Boolean) -> Unit,
    ) {
        if (initialLogin == null && !hasStalled(device)) {
            delay(3_000)
            if (!current() || connected()) return
            prepare(device)
        }
        var usingRelay = initialLogin != null
        var installed = initialLogin?.revision
        var liveRelayUrls = if (initialLogin != null) CallIceServers.relayUrls(initialLogin.servers) else emptySet()
        login.takeWhile { current() && (usingRelay || !connected()) }.collect { next ->
            if (installed == next?.revision) return@collect
            installed = next?.revision
            if (next != null) {
                val wakeResting = CallIceServers.gainsRelay(liveRelayUrls, next.servers)
                val withdrawn = CallIceServers.dropsRelay(liveRelayUrls, next.servers)
                liveRelayUrls = CallIceServers.relayUrls(next.servers)
                synchronized(this) { if (requested) switched.add(device) }
                usingRelay = true
                install(next.servers, wakeResting, withdrawn)
            } else if (usingRelay) {
                liveRelayUrls = emptySet()
                install(primary, false, true)
            }
        }
        if (!usingRelay && connected()) clearStalled(device)
    }
}
