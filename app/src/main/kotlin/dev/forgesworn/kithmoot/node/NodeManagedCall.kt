package dev.forgesworn.kithmoot.node

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import dev.forgesworn.kithmoot.account.ParticipantSigner
import dev.forgesworn.kithmoot.media.NodeCallLease
import dev.forgesworn.kithmoot.media.WebRtcEngine
import dev.forgesworn.kithmoot.session.RoomSession
import kotlinx.coroutines.*
import java.util.concurrent.atomic.AtomicBoolean

/** Own-node TURN with fresh allocations on renewal and network change.
 * Refusal/expiry stops media; temporary failure keeps only the unexpired lease. */
internal class NodeManagedCall private constructor(val engine: WebRtcEngine, private val lease: NodeCallLease) {
    private var renewal: Job? = null
    private var deadline: Job? = null
    private var unregisterNetwork: (() -> Unit)? = null
    private var requestRecovery: ((String?) -> Unit)? = null
    internal fun recoverNetwork() { requestRecovery?.invoke(null) }
    private val closed = AtomicBoolean(false)
    // After sleep the UI can return before the deadline coroutine runs.
    // Check the actual capability before letting Join use this engine.
    val ended: Boolean get() = closed.get() || !lease.permitted()
    private val shutdown = NodeCallShutdown(stop = {
        closed.set(true)
        unregisterNetwork?.invoke(); unregisterNetwork = null; requestRecovery = null
        renewal?.cancel(); deadline?.cancel(); lease.close(); engine.onNodeRecovery = null; engine.stop()
    }, release = engine::dispose)
    fun close() = shutdown.close()
    fun dispose() = shutdown.dispose()
    companion object {
        suspend fun create(context: Context, session: RoomSession, device: ParticipantSigner, access: NodeDeviceAccess, client: NodeClient,
            scope: CoroutineScope, onUnavailable: () -> Unit, now: () -> Long = { System.currentTimeMillis() / 1000 },
            reconnectSignalling: () -> Unit = {}, awaitSignalling: suspend () -> Boolean = { true }): NodeManagedCall {
            val node = requireNotNull(session.nodeRoom)
            require(device.pubkey == session.identity.devicePubkey && access.node.event.id == node.event.id)
            val active = retryNodeRead { access.refresh() as? NodeAccess.Active ?: throw NodeRequestException(403) }
            val login = retryNodeRead { client.turn(node, active, device) }
            val lease = NodeCallLease(node, device.pubkey, access::permitted, now)
            lease.install(login)
            // Register before building WebRTC. Only a managed relay-only
            // call with a working Android watcher can forgo the second,
            // native observer. A change during construction waits for the
            // recovery owner instead of being lost.
            val ready = CompletableDeferred<() -> Unit>()
            val unwatch = watchNodeRoute(context) { scope.launch { ready.await().invoke() } }
            val engine = try {
                WebRtcEngine(context, session, scope, lease.servers(), relayOnly = true, nodeLease = lease,
                    nodeRouteWatched = unwatch != null)
            } catch (error: Throwable) {
                ready.cancel()
                unwatch?.invoke()
                lease.close()
                throw error
            }
            val result = NodeManagedCall(engine, lease)
            result.unregisterNetwork = unwatch
            val recovery = NodeCallRecovery(lease::permitted, lease::remainingMillis,
                refresh = {
                    val permission = readNodeForRoute(lease) { access.refresh() as? NodeAccess.Active ?: throw NodeRequestException(403) }
                    lease.install(readNodeForRoute(lease) { client.turn(node, permission, device) })
                    if (!awaitSignalling()) throw NodeRequestException()
                }, replace = { peers, grace, scheduled, stillCurrent ->
                    engine.replaceNodePeers(lease.servers(), peers, grace, scheduled, stillCurrent)
                }, terminate = { result.close(); onUnavailable() })
            fun request(peer: String? = null) {
                if (result.closed.get()) return
                if (peer == null) {
                    lease.resetRoutes()
                    runCatching(reconnectSignalling)
                }
                recovery.request(peer)
            }
            engine.onNodeRecovery = { request(it) }
            result.requestRecovery = { request(it) }
            ready.complete { request() }
            // Independent of a slow HTTP/signing operation: no request can keep
            // media running beyond the wall/monotonic credential deadline.
            result.deadline = scope.launch {
                while (isActive && !result.closed.get()) {
                    delay(250)
                    if (!lease.permitted()) { result.close(); onUnavailable(); break }
                }
            }
            result.renewal = scope.launch {
                try {
                    while (isActive && !result.closed.get()) {
                        delay(1000)
                        recovery.tick()
                    }
                } catch (cancelled: CancellationException) { result.close(); throw cancelled }
                catch (_: Exception) { result.close(); onUnavailable() }
            }
            return result
        }
    }
}

private fun watchNodeRoute(context: Context, changed: () -> Unit): (() -> Unit)? {
    val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return null
    try {
        val callback = object : ConnectivityManager.NetworkCallback() {
            private var route: Network? = connectivity.activeNetwork
            override fun onAvailable(network: Network) {
                val previous = route
                route = network
                if (previous != network) changed()
            }
            // Wait for a usable default before reopening the room relay.
            override fun onLost(network: Network) { if (route == network) route = null }
        }
        connectivity.registerDefaultNetworkCallback(callback)
        return { runCatching { connectivity.unregisterNetworkCallback(callback) }; Unit }
    } catch (_: Exception) {
        return null
    }
}
