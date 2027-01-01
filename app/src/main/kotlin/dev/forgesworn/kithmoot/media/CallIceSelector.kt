package dev.forgesworn.kithmoot.media

import org.webrtc.PeerConnection

/** Where a call's relay comes from, in the order the selector prefers them. */
internal enum class CallRelaySource { HAND_ENTERED, SPRY, DISCOVERED, DEFAULT, NONE }

/** What the selector would give the engine: [servers] is null when nothing may be applied (relay-only with no relay). */
internal class CallIceSelection(val source: CallRelaySource, val servers: List<PeerConnection.IceServer>?) {
    val hasRelay: Boolean get() = servers?.let(CallIceServers::hasRelay) == true
}

/**
 * One room engine's choice of ICE servers, and the only caller of
 * [WebRtcEngine.updateIceServers]. Each change, including each login
 * renewal, is one call there, which restarts ICE once on every link.
 * Order: the hand-entered relay, then Spry
 * (the pairing's own offer, then the room's), then a discovered public relay,
 * then ForgeSworn's default relay ([DefaultTurn], when a login was had), then
 * STUN only. A discovered relay is used only when the first two give
 * nothing, and stands down for the rest of the call once Spry supplies one.
 *
 * Relay-only never gets STUN. When a Spry credential lapses the links keep
 * what they had; when a discovered relay goes they get an empty list. With
 * [PeerConnection.IceTransportsType.RELAY] neither reveals this phone's address.
 */
internal class CallIceSelector(
    private val handEntered: CallRelayConfig?,
    val relayOnly: Boolean,
    private val ownStun: CallStunConfig?,
    private val defaults: List<String> = CallIceServers.DEFAULT_STUN_URLS,
) {
    // A device's saved relay stays primary. The temporary alternative is
    // scoped to this engine and never enters settings or a new room.
    val savedFallback = handEntered?.let { SavedRelayFallback(servers(it), ::servers) }
    private var spry: CallRelayConfig? = null
    private var discovered: PinnedPublicRelay? = null
    private var defaultTurn: CallRelayConfig? = null
    /** Spry has supplied a relay during this call, so a discovered one may not start or return. */
    private var spryTookOver = false
    // A refusal can arrive after initial() but before the engine attaches.
    private var discardSpry = false
    private var sink: ((servers: List<PeerConnection.IceServer>, wakeResting: Boolean, withdrawn: Boolean) -> Unit)? = null
    /** The source and config object the engine last received, compared by identity. */
    private var appliedKey: Pair<CallRelaySource, Any?>? = null
    /** Live TURN relay URLs currently held by the engine, used to detect genuinely new relays. */
    private var liveRelayUrls: Set<String> = emptySet()
    /** TURN relay URLs last installed on the engine, retained across transient relayOnly expiry. */
    private var installedRelayUrls: Set<String> = emptySet()

    /** Told whether the engine now has a relay. */
    @Volatile var onRelayChanged: (Boolean) -> Unit = {}
    /** Told when Spry takes over from a discovered relay, so its login can be dropped. */
    @Volatile var onDiscoveredSuperseded: () -> Unit = {}

    @get:Synchronized val source: CallRelaySource get() = choose().source

    /** Keep other members' hosts out of a working hand-entered call. */
    fun mayUseMemberRelay(): Boolean = savedFallback?.requested != false

    /** Whether the default relay may be asked for: the person has no relay of their own and no Spry node. */
    @Synchronized fun defaultTurnMayStart(): Boolean = handEntered == null && spry == null && !spryTookOver

    /** The default relay's login arrived or was renewed, or (null) was lost. Ignored once something higher has taken over. */
    fun updateDefaultTurn(login: CallRelayConfig?): Boolean {
        synchronized(this) {
            if (login != null && !defaultTurnMayStart()) return false
            defaultTurn = login
        }
        publish()
        return true
    }

    /** Whether a discovered relay may be looked up or logged in to now. */
    @Synchronized fun discoveredMayStart(): Boolean = handEntered == null && spry == null && !spryTookOver

    /**
     * The servers to build the engine with. Null refuses the build: relay-only
     * and no relay. With [discoveredChosen] (relay-only, nothing else, a
     * discovered relay to log in to at join), an empty list instead: no
     * candidates at all until the call starts.
     */
    @Synchronized fun initial(discoveredChosen: Boolean): List<PeerConnection.IceServer>? {
        val choice = choose()
        // What the engine is built with counts as applied, so a later change is pushed on attach.
        appliedKey = key(choice)
        liveRelayUrls = CallIceServers.relayUrls(choice.servers)
        installedRelayUrls = liveRelayUrls
        if (choice.servers == null && relayOnly && discoveredChosen && discoveredMayStart()) return emptyList()
        return choice.servers
    }

    /** The engine now exists and was built with [initial]; anything that changed since is pushed. */
    fun attach(update: (servers: List<PeerConnection.IceServer>, wakeResting: Boolean, withdrawn: Boolean) -> Unit) {
        synchronized(this) {
            sink = update
        }
        publish()
    }

    /** The engine is gone: nothing more is pushed to it. */
    @Synchronized fun detach() { sink = null }

    /** A Spry credential arrived, or (null) the last one lapsed. */
    fun updateSpry(relay: CallRelayConfig?, revoked: Boolean = false) {
        var superseded = false
        synchronized(this) {
            spry = relay
            if (relay != null || revoked) discardSpry = relay == null
            savedFallback?.update(relay)
            if (relay != null && handEntered == null) {
                spryTookOver = true
                if (discovered != null) { discovered = null; superseded = true }
            }
        }
        if (superseded) onDiscoveredSuperseded()
        publish()
    }

    /** A discovered relay's pinned login, or (null) it was lost. Ignored once something higher has taken over. */
    fun updateDiscovered(relay: PinnedPublicRelay?): Boolean {
        synchronized(this) {
            if (relay != null && !discoveredMayStart()) return false
            discovered = relay
        }
        publish()
        return true
    }

    /** The call ended: the discovered relay goes, and Spry may stand aside again for the next call if it has nothing. */
    fun callEnded() {
        synchronized(this) {
            discovered = null
            savedFallback?.callEnded()
            if (spry == null) spryTookOver = false
        }
        publish()
    }

    @Synchronized fun current(): CallIceSelection = choose()

    private fun publish() {
        val relay: Boolean
        synchronized(this) {
            val choice = choose()
            relay = choice.hasRelay
            val next = key(choice)
            val nextRelayUrls = CallIceServers.relayUrls(choice.servers)
            val target = sink
            val push = when {
                target == null || next == appliedKey -> null
                choice.servers != null -> choice.servers
                // A discovered relay gone from a relay-only engine: an empty list, so the engine holds no
                // stranger's pinned server or login after the call. No candidates, so nothing leaks either.
                appliedKey?.first == CallRelaySource.DISCOVERED -> emptyList()
                // An explicit refusal removes the old login, even in a relay-only call.
                // A transient renewal failure leaves the existing allocation alone.
                discardSpry && appliedKey?.first == CallRelaySource.SPRY -> emptyList()
                else -> null
            }
            // Keep the actual key on transient expiry. A later revocation
            // must still be able to remove the login the engine kept.
            if (push != null) {
                val wakeResting = CallIceServers.gainsRelay(liveRelayUrls, push)
                val withdrawn = CallIceServers.dropsRelay(installedRelayUrls, push)
                appliedKey = next
                val pushedUrls = CallIceServers.relayUrls(push)
                liveRelayUrls = pushedUrls
                installedRelayUrls = pushedUrls
                // Apply in the same order as the choices. A leave or detach cannot overtake this push.
                target?.invoke(push, wakeResting, withdrawn)
            } else {
                // In relayOnly mode a transient expiry pushes nothing, yet the held login
                // lapsed so its eventual return must wake resting pairs. Keep installedRelayUrls
                // so a subsequent explicit refusal still reports withdrawn = true.
                liveRelayUrls = liveRelayUrls intersect nextRelayUrls
            }
        }
        onRelayChanged(relay)
    }

    private fun key(choice: CallIceSelection): Pair<CallRelaySource, Any?> = choice.source to when (choice.source) {
        CallRelaySource.HAND_ENTERED -> handEntered
        CallRelaySource.SPRY -> spry
        CallRelaySource.DISCOVERED -> discovered
        CallRelaySource.DEFAULT -> defaultTurn
        CallRelaySource.NONE -> null
    }

    private fun choose(): CallIceSelection {
        handEntered?.let { return CallIceSelection(CallRelaySource.HAND_ENTERED, servers(it)) }
        spry?.let { return CallIceSelection(CallRelaySource.SPRY, servers(it)) }
        discovered?.let { relay ->
            if (!spryTookOver) return CallIceSelection(CallRelaySource.DISCOVERED, CallIceServers.resolveDiscovered(relay, ownStun, relayOnly))
        }
        defaultTurn?.let { login ->
            return CallIceSelection(CallRelaySource.DEFAULT, CallIceServers.resolveDefaultTurn(login, ownStun, relayOnly, defaults))
        }
        return CallIceSelection(CallRelaySource.NONE, if (relayOnly) null else CallIceServers.resolve(null, ownStun, defaults))
    }

    private fun servers(relay: CallRelayConfig): List<PeerConnection.IceServer> =
        if (relayOnly) requireNotNull(CallIceServers.resolveRelayOnly(relay)) else CallIceServers.resolve(relay, ownStun, defaults)
}
