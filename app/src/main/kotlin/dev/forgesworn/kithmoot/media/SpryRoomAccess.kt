package dev.forgesworn.kithmoot.media

import android.content.Context
import dev.forgesworn.kithmoot.callrelay.BuiltInRelayPairing
import dev.forgesworn.kithmoot.callrelay.LocalTurn
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.protocol.SpryControlEndpoint
import dev.forgesworn.kithmoot.protocol.SpryKey
import dev.forgesworn.kithmoot.protocol.SpryLink
import dev.forgesworn.kithmoot.protocol.SpryOffer
import dev.forgesworn.kithmoot.protocol.standard
import dev.forgesworn.kithmoot.session.RoomSession
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The engine can keep a working allocation through a temporary lapse.
 * Remember which grant supplied it, even after its login left the cache,
 * until that grant is refused or a replacement takes over.
 * Called under the room's credentials lock.
 */
internal class SpryLoginSelection(private val publish: (CallRelayConfig?, Boolean) -> Unit) {
    @Volatile var current: CallRelayConfig? = null
        private set
    private var installed: String? = null

    fun choose(id: String?, relay: CallRelayConfig?, revoked: (String) -> Boolean) {
        val discard = relay == null && installed?.let(revoked) == true
        if (relay != null || discard) installed = id
        if (relay == current && !discard) return
        current = relay
        publish(relay, discard)
    }
}

/**
 * One room owns its Spry grant, credentials and timers. Closing a room cancels
 * every pending request. The web's `app/src/spry-room.ts`, request for request.
 *
 * A paired device always holds its own grant in the room and registers its
 * own key. A saved relay server still goes first on this device. It shares that
 * relay (publishes the offer and registers the other members' keys) only in
 * a room it made ([madeHere]) or where the person chose to on this device
 * ([SpryShareStore]). Every device redeems the offer another member shared,
 * and vouches for devices admitted after it while its redemption is fresh.
 *
 * Another member's `spry:` offer is redeemed only from a standard node (a
 * built-in relay). Any other member's offer, `spry:` or `https:`, is
 * republished only as a marked copy (`relayed`), and only while this device
 * may use it; with Hide my IP address on ([relayOnly]), neither redeemed
 * nor applied until the person chose to use that member's relay
 * ([allowHost]). Own relays are never asked about.
 *
 * It also answers a host who asks this device to test that host's built-in
 * relay from outside ([RelayOutsideTests]): this phone is a tester only.
 */
internal class SpryRoomAccess(context: Context, private val session: RoomSession, private val parent: CoroutineScope, private val account: String?,
    /** This device made the room: it holds the root inviter key itself, with no delegation. */
    madeHere: Boolean,
    /** Whether calls here are relay-only (Hide my IP address), read each time it matters. */
    private val relayOnly: () -> Boolean = { false },
    private val useMemberRelay: () -> Boolean = { true },
    /**
     * This device's own built-in relay for an account, while it runs: used as
     * this device's pairing when no pairing was claimed by hand, exactly as a
     * claimed one is, but never saved or synced. Read when the room opens; the
     * app rebuilds this object when it starts or stops.
     */
    private val builtIn: (String?) -> BuiltInRelayPairing? = { null },
    /** The app-wide worker that settles requests to stop sharing. */
    private val withdrawals: SpryWithdrawals = (context.applicationContext as dev.forgesworn.kithmoot.KithMootApplication).spryWithdrawals,
    private val redeem: suspend (SpryOffer, ByteArray, SpryPairing?, LocalTurn?) -> SpryCallCredential = SpryClient::credentials,
    private val apply: (relay: CallRelayConfig?, revoked: Boolean) -> Unit) {
    private val job = SupervisorJob(parent.coroutineContext[Job])
    private val scope = CoroutineScope(parent.coroutineContext + job)
    private val lock = Mutex()
    private val key = SpryKey.secret(session.identity.deviceSecretKey)
    private val spryPublic = session.spryPublicKey
    private val participant = session.identity.participant
    private val roomId = session.room.roomId
    private val store = SpryPairingStore(context)
    private val offers = SpryOfferStore(context)
    private val shares = SpryShareStore(context)
    private val consents = SpryConsentStore(context)
    private val saved = scope.async(Dispatchers.IO) { offers.read(participant, roomId) }
    /** A pairing claimed by hand wins; otherwise this device's own running relay. */
    private val pairing = scope.async(Dispatchers.IO) { store.read(account) ?: builtIn(account)?.pairing }
    private val chosen = scope.async(Dispatchers.IO) { runCatching { shares.read(participant, roomId) }.getOrDefault(false) }
    /** Hosts whose own call relay (built-in or shared over https) this person chose to use with Hide my IP address on, read once. */
    private val consented = scope.async(Dispatchers.IO) { runCatching { consents.hosts(participant) }.getOrDefault(emptySet()).toMutableSet() }
    private val peerRevision = java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis())
    private val registrar = SpryRegistrar(spryPublic, participant)
    private val voucher = SpryVoucher(session.identity.devicePubkey, spryPublic)
    /** Whether this device shares its relay here; null until the choice is read. */
    private var share: Boolean? = null
    private val _shareChoice = MutableStateFlow<Boolean?>(null)
    /** The "Share my call relay here" switch: null where it is not offered
     *  (unpaired, or a room this device made), else whether it is on. */
    val shareChoice: StateFlow<Boolean?> = _shareChoice.asStateFlow()
    /** Tokens this device withdrew; never republished or redeemed again. */
    private val withdrawn = mutableSetOf<String>()
    /** Bumped when the grant this device holds is dropped, so a request in flight cannot bring it back. */
    private var generation = 0
    private var own: SpryOffer? = null
    /** The offer this device republishes and redeems: its own grant, or the one another member shared. */
    private var retained: SpryOffer? = null
    /** The newest offer the room's descriptors carry. */
    private val sharedOffer = MutableStateFlow<SpryOffer?>(null)
    private var shared: SpryOffer?
        get() = sharedOffer.value
        set(value) { sharedOffer.value = value }

    // The original publisher can appear after a relayed copy. Wait for both
    // the accepted offer and the descriptor which names the host.
    val blockedHost = combine(sharedOffer, session.spryPeers) { _, _ -> blocked()?.host }.distinctUntilChanged()
    /**
     * The room's requests to stop sharing, read before any collector starts.
     * While it has any: no `/v1/grants`, and nothing on a recorded token (or,
     * for a record with none, the own endpoint) is published, registered,
     * vouched or taken from a descriptor.
     */
    private var gate = SpryRoomGate(emptyList())
    /** A stop's record between its first step and its write, held so a re-read cannot lift the block. */
    private var stopping: SpryWithdrawal? = null
    /** The token a stop or leave moved out of [own]: still redeemed for this device's own calls, never shared. */
    private var recorded: SpryOffer? = null
    /** The last Settled outcome handled per record id, so an old one is never applied twice. */
    private val seen = HashMap<String, SpryWithdrawalOutcome>()
    private val _withdrawal = MutableStateFlow<SpryWithdrawalState?>(null)
    /** The share row's note: a request to stop sharing here is pending, withheld or expired. */
    val withdrawal: StateFlow<SpryWithdrawalState?> = _withdrawal.asStateFlow()
    private val credentials = LinkedHashMap<String, SpryCallCredential>()
    private val selection = SpryLoginSelection(apply)
    private val applied get() = selection.current
    private var credentialUntil = 0L
    private var lastPublication = 0L
    private var publication: Job? = null
    private var retryJob: Job? = null
    private var windowStart = 0L
    @Volatile private var joiningUntil = 0L
    private var retryStep = 0
    /** Status of the last refused redemption of another member's relay. */
    private var sharedRefusal = 0
    private val appContext = context.applicationContext
    @Volatile private var madeHere: Boolean = madeHere
    @Volatile private var publishAfterRegistration = false
    @Volatile private var forcePublish = false
    @Volatile private var stoppedInVisit = false
    /** Answers a host's relay outside test; cancelled with this room's job. */
    private val outsideTests = RelayOutsideTests(
        session = object : RelayTestSession {
            override val device = session.identity.devicePubkey
            override val relayTests = session.relayTests
            override fun sendRelayTest(toDevice: String, type: String, relayTest: kotlinx.serialization.json.JsonObject) =
                session.sendRelayTest(toDevice, type, relayTest)
        },
        relay = object : RelayTestRelay {
            override suspend fun testOffer(endpoint: String) = this@SpryRoomAccess.testOffer(endpoint)
            override suspend fun testCredential(endpoint: String) = this@SpryRoomAccess.testCredential(endpoint)
        },
        parent = scope,
        run = { login -> RelayOutsideTestRun.run(appContext, login) },
    )
    /** Reads the room's records before anything else runs; see [gate]. */
    private val seed: Deferred<Unit> = scope.async(start = CoroutineStart.LAZY) {
        // Outcomes from before this visit are history, not news for this room.
        synchronized(seen) { seen.putAll(withdrawals.outcomes.value.outcomes) }
        applyGate(readGate())
        recorded = gate.recorded()
        withdrawals.attach(participant, roomId, registrar::nextRevision)
        // Room open is one of the moments its requests are asked again.
        if (gate.records.isNotEmpty()) withdrawals.wake()
        // A record marked share:false is a stop or leave whose choice save may have failed, or been cut off by
        // process death: save it off again first, so the stored choice can never re-share what it withdrew.
        if (spryChoiceMustBeOff(gate.records)) {
            try { withContext(Dispatchers.IO) { shares.save(participant, roomId, false) } }
            catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { /* Off for this visit; asked again next open. */ }
            share = madeHere
            if (!madeHere && pairing.await() != null) _shareChoice.value = false
        }
        // Reopening a room whose share resolves on while it holds a `leave` record turns share on again.
        try { if (gate.records.any { it.reason == SpryWithdrawalReason.LEAVE } && shares()) shareOn() }
        catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { /* Asked again when the switch is used. */ }
    }

    private suspend fun readGate(): SpryRoomGate {
        val current = runCatching { pairing.await() }.getOrNull()
        val read = try {
            val (records, damaged) = withContext(Dispatchers.IO) { withdrawals.store.room(participant, roomId) }
            // A damaged entry that may be this room's gates it as an unreadable store would.
            SpryRoomGate(records, unreadable = damaged, ownEndpoint = current?.endpoint, currentPairing = current?.id)
        } catch (cancelled: CancellationException) { throw cancelled }
            // Unreadable: gate as if a tokenless record covered the own endpoint, so nothing withdrawn is re-shared.
            catch (_: Exception) { SpryRoomGate(emptyList(), unreadable = true, ownEndpoint = current?.endpoint, currentPairing = current?.id) }
        val held = stopping ?: return read
        return read + held
    }

    private fun applyGate(next: SpryRoomGate) {
        gate = next
        _withdrawal.value = next.state()
    }

    init {
        seed.start()
        scope.launch {
            try {
                seed.await()
                val pair = pairing.await()
                retained = retained ?: saved.await()?.also { windowStart = System.currentTimeMillis() }
                shares()
                if (pair != null) refresh() else publish()
            } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { /* Call controls show a missing relay if needed. */ }
        }
        scope.launch {
            seed.await()
            // The key can arrive after the device. An epoch can also remove
            // an offline participant without changing the visible roster.
            combine(session.participants, session.epochState) { people, _ ->
                people.flatMap { person ->
                    person.devices.map { entry ->
                        "${entry.device}:${entry.sid}:${entry.participant}:${entry.spryKey}:${entry.agent}"
                    }
                }.sorted() to session.removedParticipants()
            }.distinctUntilChanged().onEach {
                scheduleVouches()
                val paired = runCatching { if (pairing.isCompleted) pairing.getCompleted() else null }.getOrNull() != null
                val deferPublish = shares() && !gate.active && paired && own != null
                if (deferPublish) {
                    publishAfterRegistration = true
                } else if (publishable() != null && publication?.isActive != true) {
                    publication = scope.launch {
                        delay(maxOf(0, 1000 - (System.currentTimeMillis() - lastPublication)))
                        publish()
                    }
                }
            }.conflate().collect {
                // Coalesce arrivals during the request into one more pass.
                if (pairing.await() != null && own != null) {
                    delay(SPRY_REGISTRATION_COALESCE_MS)
                    refreshQuietly()
                }
            }
        }
        scope.launch { seed.await(); session.spryOffer.collect { next ->
            if (next == null) return@collect
            val kept = acceptOffer(next, pairing.await()) ?: return@collect
            withContext(Dispatchers.IO) { offers.save(participant, roomId, kept) }
            if (session.currentCall() != null || System.currentTimeMillis() < joiningUntil) refreshQuietly()
        } }
        scope.launch { seed.await(); session.spryPeers.collect {
            if (pairing.await()?.endpoint?.startsWith("spry:") == true) refreshQuietly()
        } }
        scope.launch { seed.await(); withdrawals.outcomes.collect { tick -> settled(tick) } }
        scope.launch {
            seed.await()
            while (isActive) {
                delay(30_000)
                applyCredentials()
                if (pairing.await() != null || session.currentCall() != null) refreshQuietly()
            }
        }
    }
    /** A press on Join can see the new descriptor before its collector
     * resumes. Both paths use exactly the same admission checks. */
    private fun acceptOffer(next: SpryOffer, pair: SpryPairing?): SpryOffer? {
        // Private adverts travel to our paired node; they never open foreign
        // sockets. Another member's standard node (a built-in relay) is the
        // one foreign `spry:` offer a device redeems.
        if (spryForeignControl(next, pair?.endpoint) && !next.standard) return null
        // A descriptor carrying a token this device is withdrawing, its own copy included, is ignored.
        if (next.token in withdrawn || gate.blocks(next, own?.token)) return null
        val fresh = shared?.token != next.token
        shared = next
        val id = next.endpoint + ":" + next.token
        val nowMs = System.currentTimeMillis()
        val hasLiveCredential = (synchronized(credentials) { credentials[id]?.expiresAt } ?: 0L) > nowMs / 1000
        if (shouldResetSpryRetryWindow(fresh, hasLiveCredential, retryJob?.isActive == true, nowMs - windowStart)) {
            windowStart = nowMs
            retryStep = 0
        }
        if (pair != null && own != null) return null
        val old = retained
        val kept = if (old?.token == next.token && old.endpoint == next.endpoint) next.copy(expiresAt = maxOf(next.expiresAt, old.expiresAt)) else next
        retained = kept
        return kept
    }

    /** This device's own built-in relay's local listener, read at each
     *  credential request, when [pair] is that relay's pairing. */
    private fun localTurn(pair: SpryPairing?): dev.forgesworn.kithmoot.callrelay.LocalTurn? =
        builtIn(account)?.takeIf { pair != null && it.pairing.endpoint == pair.endpoint && it.pairing.id == pair.id }?.local

    /** The pairing is one the person made by hand, not this phone's own relay. */
    private fun handPaired(pair: SpryPairing?): Boolean = pair != null && builtIn(account)?.pairing != pair

    /** Whether this account has a Spry pairing; with one, no public call relay is looked up or logged in to. */
    suspend fun paired(): Boolean = pairing.await() != null

    /** Whether this device shares its own relay in this room. */
    private suspend fun shares(): Boolean = share ?: (madeHere || chosen.await()).also { on ->
        share = on
        if (pairing.await() != null && !madeHere) _shareChoice.value = on
    }

    private suspend fun ownNode(offer: SpryOffer): Boolean = pairing.await()?.endpoint == offer.endpoint

    /** The participant running this offer's relay, as the room's descriptors show
     *  it: the one unmarked publisher, never a copy. */
    private fun hostOf(offer: SpryOffer): String? = runCatching { spryOfferHost(session.currentSpryPeers(), offer.endpoint, offer.token) }.getOrNull()

    /** Whether this device may use the member relay [host] offers now. */
    private suspend fun mayUse(host: String?): Boolean {
        val chosen = consented.await()
        return memberRelayAllowed(relayOnly(), participant, host, synchronized(chosen) { chosen.toSet() })
    }

    /** Another member's offer is used only while this device may use that
     *  member's relay, and a `spry:` one only from a standard node. */
    private suspend fun usable(offer: SpryOffer, ownEndpoint: String?): Boolean {
        val allowed = !spryMemberOffer(offer, ownEndpoint) || mayUse(hostOf(offer))
        return spryOfferUsable(offer, ownEndpoint) { allowed }
    }

    /**
     * Another member's own relay (built-in or shared over https) this device
     * holds an offer for but may not use yet, and who offers it (null when no single participant does):
     * what a one-time choice would name. The web's `SpryRoom.blocked()`.
     */
    suspend fun blocked(): BlockedMemberRelay? {
        val own = pairing.await()?.endpoint
        val now = System.currentTimeMillis() / 1000
        for (offer in listOfNotNull(retained, shared)) {
            if (offer.expiresAt <= now || offer.token in withdrawn) continue
            if (spryMemberOffer(offer, own) && (!spryForeignControl(offer, own) || offer.standard) && !usable(offer, own)) return BlockedMemberRelay(offer.endpoint, hostOf(offer))
        }
        return null
    }

    /** The standard offer this device holds for [endpoint], unwithdrawn and unexpired. */
    private fun heldStandard(endpoint: String): SpryOffer? {
        val now = System.currentTimeMillis() / 1000
        return listOfNotNull(shared, retained, own).firstOrNull { offer ->
            offer.endpoint == endpoint && offer.expiresAt > now && offer.token !in withdrawn && offer.standard
        }
    }

    /**
     * For a relay outside test: who offers the built-in relay at [endpoint] in
     * this room (null when no single participant does) and whether this
     * device may use it now. Hide my IP address is read from the stored
     * choice, never asked here. Null when this device holds no unexpired
     * standard offer for it. The web's `SpryRoom.testOffer`.
     */
    suspend fun testOffer(endpoint: String): RelayTestOffer? {
        if (!job.isActive) return null
        val offer = heldStandard(endpoint) ?: return null
        return RelayTestOffer(hostOf(offer), usable(offer, pairing.await()?.endpoint))
    }

    /**
     * A relay login for a relay outside test of the built-in relay at
     * [endpoint]: one this device already holds while it has a minute left,
     * or a fresh redemption. Never kept, applied to this room's calls or
     * counted as a redemption for vouching. Throws when there is no usable
     * offer or the node refuses. The web's `SpryRoom.testCredential`.
     */
    suspend fun testCredential(endpoint: String): CallRelayConfig {
        val pair = pairing.await()
        val offer = heldStandard(endpoint)
        if (!job.isActive || offer == null || !usable(offer, pair?.endpoint)) throw SpryRequestException(403, SHARED_RELAY_UNAVAILABLE)
        val held = synchronized(credentials) { credentials[offer.endpoint + ":" + offer.token] }
        if (held != null && held.expiresAt - System.currentTimeMillis() / 1000 > 60) return held.relay
        return SpryClient.credentials(offer, key, pair).relay
    }

    /** The person chose, on this device, to use [host]'s relay with Hide my IP
     *  address on. Kept on this device; throws when it could not be kept. */
    suspend fun allowHost(host: String) {
        withContext(Dispatchers.IO) { consents.save(participant, host) }
        val chosen = consented.await()
        synchronized(chosen) { chosen += host }
    }

    /** The offer this device republishes: its own grant when it shares, or the
     *  one another member shared (as a marked copy), never a grant it withdrew
     *  or keeps to itself. */
    private suspend fun publishable(): SpryOffer? {
        val sharing = shares()
        val offer = (if (sharing) own ?: retained else retained) ?: return null
        if (offer.token in withdrawn || gate.blocks(offer, own?.token)) return null
        val pair = pairing.await()?.endpoint
        // Another member's offer, over `spry:` or `https:`, is kept in the room
        // as a marked copy, so its host stays the only unmarked publisher and
        // consent can name them. Only an offer this device may use is copied.
        if (spryMemberOffer(offer, pair)) return spryRepublication(offer, pair, usable(offer, pair))
        if (!sharing && ownNode(offer) && offer.token != shared?.token) return null
        return spryRepublication(offer, pair, true)
    }

    private suspend fun publish() {
        val offer = publishable() ?: return
        if (offer.expiresAt <= System.currentTimeMillis() / 1000) return
        lastPublication = System.currentTimeMillis()
        try { session.publishSpryOffer(offer) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { /* Republished on the next roster change. */ }
    }

    private suspend fun refreshQuietly() {
        try { refresh() } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { /* Retried at the bounded renewal interval. */ }
    }

    /**
     * Ready the room's relay before a call. [patient] is for a call that may
     * not go direct (Hide my IP address): a refusal of another member's relay
     * is retried at 3 and 10 seconds first, since the owner's app registers a
     * newcomer's key only once it has seen it join.
     */
    suspend fun prepare(patient: Boolean = false): CallRelayConfig? {
        seed.await()
        if (!job.isActive) return null
        // A pending request to stop sharing goes first, ignoring its backoff; a withheld one is not waited for.
        // Bounded: the removal attempt gets three seconds; the rest (a seal-out, a retry) is the worker's.
        if (gate.records.any { it.state == SpryWithdrawalState.PENDING }) {
            withTimeoutOrNull(PREPARE_SETTLE_MS) { withdrawals.settleNow(participant, roomId) }
            settled(withdrawals.outcomes.value)
        }
        windowStart = System.currentTimeMillis(); retryStep = 0
        // An ordinary call can start immediately. The descriptor collector
        // still accepts an offer between this point and call publication.
        if (!patient) joiningUntil = windowStart + 2500
        if (pairing.await() == null && session.spryOffer.value == null && retained == null && saved.await() == null) {
            if (!patient) { applyCredentials(); return applied }
            withTimeoutOrNull(2500) { session.spryOffer.filterNotNull().first() }
        }
        val pair = pairing.await()
        session.spryOffer.value?.takeIf { it != shared }?.let { acceptOffer(it, pair) }
        var step = 0
        while (true) {
            try { refresh(); break } catch (cancelled: CancellationException) { throw cancelled } catch (error: Exception) {
                if (credentialUntil > System.currentTimeMillis() / 1000) break
                if (!patient || sharedRefusal != 403 || step >= 2) throw error
                retryJob?.cancel(); retryJob = null
                retryStep = step + 1
                delay(SPRY_RETRY_MS[step])
                step++
            }
        }
        if (!job.isActive) return null
        applyCredentials()
        return applied
    }

    /** The relay a call uses: this device's own grant first, then the one it
     *  holds, then the one shared; any other still valid carries a call over a gap. */
    private fun applyCredentials(revoked: (String) -> Boolean = { false }) = synchronized(credentials) {
        if (!job.isActive) return@synchronized
        val now = System.currentTimeMillis() / 1000
        credentials.entries.removeAll { it.value.expiresAt <= now || revoked(it.key) }
        credentialUntil = credentials.values.maxOfOrNull { it.expiresAt } ?: 0
        val order = listOfNotNull(own, recorded, retained, shared).map { it.endpoint + ":" + it.token }
        val best = order.firstOrNull { it in credentials } ?: credentials.keys.firstOrNull()
        selection.choose(best, best?.let { credentials.getValue(it).relay }, revoked)
    }

    /** The registrar's pass for this device's own grant: its own key always,
     *  members' keys where it shares, removals and the seal each on their own. */
    private suspend fun registerDevices(): Boolean {
        val pair = pairing.await() ?: return false
        val offer = own ?: return false
        if (gate.blocks(offer, own?.token)) return false
        return registrar.register(offer.token, session.spryRoster(), session.removedParticipants(), shares()) { change, revision ->
            SpryClient.registerDevices(pair, offer, change, revision)
        }
    }

    private fun scheduleVouches() {
        if (registrar.unsupported()) return
        fun blocked(offer: SpryOffer) = offer.token in withdrawn || gate.blocks(offer, own?.token)
        for (due in voucher.due(listOf(shared, retained), own?.token, session.spryRoster(), ::blocked)) scope.launch {
            delay(due.delayMs)
            if (registrar.unsupported() || !useMemberRelay() || !usable(due.offer, pairing.await()?.endpoint)) return@launch
            val current = voucher.current(due, listOf(shared, retained), own?.token, session.spryRoster(), ::blocked) ?: return@launch
            try { SpryClient.vouch(current, key, listOf(due.key)) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: SpryRequestException) { if (error.status == 404) registrar.markUnsupported() }
            catch (_: Exception) { /* Each newcomer is vouched for once; the owner's app registers them anyway. */ }
        }
    }

    /** After a refusal in the first minute of an offer or a call: 3, 10 and 30
     *  seconds, then the ordinary 30-second timer. */
    private fun scheduleRetry() {
        if (retryJob?.isActive == true || retryStep >= SPRY_RETRY_MS.size) return
        if (System.currentTimeMillis() - windowStart > SPRY_RETRY_WINDOW_MS) return
        val wait = SPRY_RETRY_MS[retryStep++]
        retryJob = scope.launch { delay(wait); refreshQuietly() }
    }

    private suspend fun refresh() = lock.withLock {
        currentCoroutineContext().ensureActive()
        if (!job.isActive) return@withLock
        val revision = generation
        val now = System.currentTimeMillis() / 1000
        val pair = pairing.await()
        var failure: Exception? = null
        var ownFailure: Exception? = null
        var shouldPublish = false
        sharedRefusal = 0
        // While the room has a request to stop sharing, no /v1/grants: it would renew the token being withdrawn.
        if (pair != null && gate.mayRequestGrant() && (own?.expiresAt ?: 0) - now < 360) {
            try {
                val fresh = SpryClient.grant(pair, roomId)
                currentCoroutineContext().ensureActive()
                if (revision != generation || !gate.mayRequestGrant()) return@withLock
                own = fresh
                retained = fresh
                withContext(Dispatchers.IO) { offers.save(participant, roomId, fresh, pair.id) }
                if (shares()) shouldPublish = true
            } catch (cancelled: CancellationException) { throw cancelled } catch (error: Exception) { failure = error; ownFailure = error }
        }
        if (revision != generation) return@withLock
        val deferredPublish = publishAfterRegistration
        val immediatePublish = forcePublish
        publishAfterRegistration = false
        forcePublish = false
        // Registered before the first redemption and before publishing the room
        // offer, so a node that seals every grant serves this device and present
        // guests from their first request.
        val registeredNew = try { registerDevices() } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { false }
        if (revision != generation) return@withLock
        val elapsed = System.currentTimeMillis() - lastPublication
        when (nextSpryPublishAction(shares(), shouldPublish, registeredNew, immediatePublish, deferredPublish, elapsed, publication?.isActive == true)) {
            DeferredPublishAction.PUBLISH_NOW -> publish()
            DeferredPublishAction.SCHEDULE -> publication = scope.launch {
                delay(maxOf(0L, 1000L - elapsed))
                if (job.isActive && shares()) publish()
            }
            DeferredPublishAction.NONE -> Unit
        }
        if (revision != generation) return@withLock
        val seen = mutableSetOf<String>()
        for (offer in listOfNotNull(own, recorded, retained, shared)) {
            if (spryMemberOffer(offer, pair?.endpoint) && !useMemberRelay()) continue
            if (offer.expiresAt <= now || !usable(offer, pair?.endpoint)) continue
            if (offer.token in withdrawn) continue
            val id = offer.endpoint + ":" + offer.token
            if (!seen.add(id)) continue
            if ((synchronized(credentials) { credentials[id] }?.expiresAt ?: 0) - now > 90) continue
            val mine = own?.token == offer.token && own?.endpoint == offer.endpoint
            // The token a stop moved aside: redeemed for this device's own calls while its record waits.
            val kept = recorded?.let { it.token == offer.token && it.endpoint == offer.endpoint } == true
            try {
                val fresh = redeem(offer, key, pair, localTurn(pair))
                currentCoroutineContext().ensureActive()
                if (revision != generation) return@withLock
                // Leaving or withdrawing consent can race a slow credential response.
                if (spryMemberOffer(offer, pair?.endpoint) && (!useMemberRelay() || !usable(offer, pair?.endpoint))) continue
                synchronized(credentials) { credentials[id] = fresh }
                voucher.redeemed(offer)
                val renewed = offer.copy(expiresAt = fresh.accessExpiresAt, node = fresh.node ?: offer.node)
                if (mine) {
                    if (handPaired(pair)) _ownFailedAt.value = null
                    val changed = own?.node?.id != renewed.node?.id
                    own = renewed
                    if (changed) publish()
                }
                if (kept) {
                    recorded = renewed
                    withContext(Dispatchers.IO) { runCatching { withdrawals.renewed(renewed) } }
                }
                if (own == null || mine) retained = renewed
                val renewedPairing = when {
                    mine -> pair?.id
                    kept -> gate.records.firstOrNull { it.offer?.token == renewed.token }?.pairing
                    else -> null
                }
                withContext(Dispatchers.IO) { offers.save(participant, roomId, renewed, renewedPairing) }
            } catch (cancelled: CancellationException) { throw cancelled } catch (error: Exception) {
                if (revision != generation) return@withLock
                failure = error
                if (error is SpryRequestException && error.status == 403) {
                    voucher.refused(offer)
                    applyCredentials { it == id }
                }
                if (mine || kept) {
                    ownFailure = error
                    // Only a call that had no relay is a real failure to report; never probed, never stored.
                    if (handPaired(pair) && session.currentCall() != null) _ownFailedAt.value = System.currentTimeMillis()
                    // The grant was removed or lapsed on the node: ask again next time (never while a record gates the room).
                    if (mine && error is SpryRequestException && error.status == 403) own = null
                } else if (error is SpryRequestException && error.status == 403) {
                    sharedRefusal = 403
                    scheduleRetry()
                }
            }
        }
        applyCredentials()
        scheduleVouches()
        // A standard node (the built-in relay) has no private mesh to tell.
        if (pair?.endpoint?.startsWith("spry:") == true && own?.standard != true) {
            val ownKey = SpryControlEndpoint.parse(pair.endpoint).publicKey
            val peers = session.currentSpryPeers().mapNotNull { SpryLink.card(it.offer.node?.toJson(), now) }
                .filter { it.pubkey != ownKey }.groupBy { it.pubkey }.mapValues { (_, cards) -> cards.maxWith(compareBy({ it.createdAt }, { it.id })) }
                .toSortedMap().values.take(8)
            try { SpryClient.peers(pair, roomId, key.toHex(), peers, peerRevision.incrementAndGet()) }
            catch (cancelled: CancellationException) { throw cancelled } catch (error: Exception) { failure = error }
        }
        // This device's own pairing speaks first: its hint is the useful one.
        val error = ownFailure ?: failure
        if (error != null && credentialUntil <= now) throw error
    }

    /** Which pairing a withdrawal message's remedy names. */
    suspend fun pairingKind(): SpryPairingKind {
        val pair = pairing.await()
        return if (pair != null && builtIn(account)?.pairing?.id == pair.id) SpryPairingKind.BUILT_IN else SpryPairingKind.HAND
    }

    /**
     * Start or stop sharing this device's relay in this room, saving the
     * choice. Starting with no request to stop sharing pending publishes the
     * grant this device holds and registers members; with one, see
     * [shareOn]. Stopping follows the stop ordering ([spryStop]): the token is
     * blocked, the record written, the choice saved off, the grant moved to
     * [recorded], then the worker settles it, and this waits for that first
     * pass only.
     */
    /** Another of this account's devices shared the room's root owner key after
     *  this room opened: share the paired relay unless a stop/leave latched off
     *  or a withdrawal record still gates this pairing. */
    suspend fun adoptOwnership(): Boolean {
        seed.await()
        if (!job.isActive || stoppedInVisit || gate.active) return false
        if (shares()) {
            madeHere = true
            _shareChoice.value = null
            return true
        }
        madeHere = true
        share = true
        _shareChoice.value = null
        forcePublish = true
        scope.launch { refreshQuietly() }
        return true
    }

    suspend fun setShare(on: Boolean): SpryShareChange {
        seed.await()
        if (on == shares()) return SpryShareChange.Unchanged
        if (on) {
            stoppedInVisit = false
            try { withContext(Dispatchers.IO) { shares.save(participant, roomId, true) } }
            catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { /* Kept for this visit only. */ }
            share = true
            if (pairing.await() != null && !madeHere) _shareChoice.value = true
            if (gate.active) shareOn() else {
                forcePublish = true
                scope.launch { refreshQuietly() }
            }
            return SpryShareChange.On
        }
        stoppedInVisit = true
        if (pairing.await() == null) {
            saveChoiceOff()
            return SpryShareChange.Off(SpryWithdrawalOutcome.Settled(emptySet()))
        }
        return when (val stop = withdraw(SpryWithdrawalReason.STOP)) {
            is SpryWithdraw.Recorded -> SpryShareChange.Off(withdrawals.settle(stop.id))
            SpryWithdraw.Full -> SpryShareChange.Full
            SpryWithdraw.Unsaved -> SpryShareChange.Unsaved
            SpryWithdraw.NotShared -> SpryShareChange.Off(SpryWithdrawalOutcome.Settled(emptySet()))
        }
    }

    /**
     * The person left this room, or forgot it, from this device: where it
     * shared its relay here, queue a `leave` record and save the choice off.
     * Back navigation and room switches never call this.
     */
    suspend fun leave(): SpryWithdraw {
        seed.await()
        if (pairing.await() == null || !shares()) return SpryWithdraw.NotShared
        return withdraw(SpryWithdrawalReason.LEAVE)
    }

    private suspend fun saveChoiceOff() {
        // Off in memory first: a failed save must not leave this visit sharing.
        share = false
        if (pairing.await() != null && !madeHere) _shareChoice.value = false
        withContext(Dispatchers.IO) { shares.save(participant, roomId, false) }
    }

    /** A stop or leave, never cut short between its steps. */
    private suspend fun withdraw(reason: SpryWithdrawalReason): SpryWithdraw = withContext(NonCancellable) {
        val pair = pairing.await() ?: return@withContext SpryWithdraw.NotShared
        // Already recorded for this pairing (share was turned on again while pending): mark it off once more.
        gate.records.firstOrNull { it.pairing == pair.id && it.live }?.let { existing ->
            try {
                withContext(Dispatchers.IO) {
                    withdrawals.change(existing.id) { it.copy(share = false, reason = if (reason == SpryWithdrawalReason.LEAVE) reason else it.reason) }
                    for (other in spryStopMarks(gate.records)) withdrawals.change(other.id) { it.copy(share = false) }
                }
                runCatching { saveChoiceOff() }
                applyGate(readGate())
                withdrawals.wake()
                return@withContext SpryWithdraw.Recorded(existing.id)
            } catch (_: Exception) { return@withContext SpryWithdraw.Unsaved }
        }
        val entry = try { withContext(Dispatchers.IO) { offers.readEntry(participant, roomId) } } catch (_: Exception) { null }
        val now = System.currentTimeMillis()
        val record = requireNotNull(spryLeaveRecord(participant, roomId, pair.endpoint, pair.id, pair.secretKey, sharedHere = true,
            own = own, saved = entry?.offer, savedPairing = entry?.pairing,
            keys = spryWithdrawalKeys(pair.endpoint, registrar.registered(), session.spryRoster().mapNotNull { it.spryKey }, spryPublic),
            revision = registrar.lastRevision(), now = now)).copy(reason = reason)
        val before = gate
        val result = spryStop(object : SpryStopSteps {
            override fun block() { stopping = record; applyGate(before + record) }
            override suspend fun write() = withContext(Dispatchers.IO) {
                // Other pairings' records here go share:false first, so none of them re-shares once settled.
                for (other in spryStopMarks(gate.records)) withdrawals.change(other.id) { it.copy(share = false) }
                withdrawals.add(record)
            }
            override fun unblock() { stopping = null; applyGate(before) }
            override suspend fun saveChoiceOff() = this@SpryRoomAccess.saveChoiceOff()
            override fun moveOwn() {
                generation++
                recorded = record.offer ?: recorded
                own = null
                registrar.reset()
                retained = retained?.takeIf { !gate.blocks(it, own?.token) } ?: shared?.takeIf { it.token !in withdrawn && !gate.blocks(it, own?.token) }
                shared = shared?.takeIf { !gate.blocks(it, own?.token) }
                stopping = null
            }
            override fun wake() = withdrawals.wake()
        })
        when (result) {
            SpryStopResult.Recorded -> {
                applyGate(readGate())
                scope.launch { refreshQuietly() }
                SpryWithdraw.Recorded(record.id)
            }
            SpryStopResult.Full -> SpryWithdraw.Full
            SpryStopResult.Unsaved -> SpryWithdraw.Unsaved
        }
    }

    /**
     * Share turned on while the room has records: pending ones are marked to
     * share a fresh grant once they settle; withheld and expired ones are
     * deleted and the recorded token is shared again.
     */
    private suspend fun shareOn() {
        val pair = pairing.await()
        val plan = spryShareOn(gate.records, pair?.id)
        withContext(Dispatchers.IO) {
            for (record in plan.marked) withdrawals.change(record.id) { it.copy(share = true) }
            for (record in plan.deleted) withdrawals.remove(record.id)
            // Damaged entries known to be this room's go like expired ones.
            runCatching { withdrawals.forgetDamaged(participant, roomId) }
        }
        applyGate(readGate())
        val again = plan.reshare
        if (again != null && gate.mayRequestGrant() && !gate.tokenBlocked(again.token) && again.token !in withdrawn && pair != null && again.endpoint == pair.endpoint) {
            generation++
            own = again
            retained = again
            recorded = null
            forcePublish = true
            scope.launch { refreshQuietly() }
        }
    }

    /**
     * The worker changed the store: re-read this room's records. A token the
     * node confirmed removed is withdrawn for good and the generation bumps;
     * the next refresh takes a fresh grant, published only if the share
     * choice, read again from storage, is on. A record deleted for any other
     * reason (share turned on, its pairing gone) withdraws nothing: its grant
     * may still be the one `/v1/grants` answers with.
     */
    private suspend fun settled(tick: SpryWithdrawals.Tick) {
        val before = gate
        val next = readGate()
        val prefix = "$participant:$roomId:"
        // Only outcomes not seen before: the tick keeps every record's last one.
        val fresh = synchronized(seen) {
            tick.outcomes.filter { (id, outcome) -> id.startsWith(prefix) && outcome is SpryWithdrawalOutcome.Settled && seen.put(id, outcome) !== outcome }
                .values.filterIsInstance<SpryWithdrawalOutcome.Settled>()
        }
        val gone = fresh.flatMap { it.tokens }
            .filter { token -> token !in withdrawn && !next.tokenBlocked(token) }
        applyGate(next)
        // Another pairing's records do not hold this pairing back: what matters is whether it may ask for a grant.
        if (gone.isEmpty() && fresh.isEmpty() && before.mayRequestGrant() == next.mayRequestGrant()) return
        lock.withLock {
            withdrawn += gone
            generation++
            if (gone.isNotEmpty()) applyCredentials { it.substringAfterLast(':') in gone }
            if (own?.token in withdrawn) own = null
            if (retained?.token in withdrawn) retained = null
            if (shared?.token in withdrawn) shared = null
            recorded = next.recorded() ?: recorded?.takeIf { it.token !in withdrawn }
            if (recorded != null && next.mayRequestGrant()) recorded = null
            // The settled records' own share flags decide, never the stored choice: a stop whose choice save
            // failed must not re-share once the node confirms it.
            if (fresh.isNotEmpty()) share = madeHere || spryReshareAfterSettle(fresh)
            if (pairing.await() != null && !madeHere) _shareChoice.value = share
        }
        if (next.mayRequestGrant()) refreshQuietly()
    }

    fun close() {
        // prepare() can be running in the caller's scope when the account
        // pairing changes. Its replies belong to this instance alone.
        generation++
        registrar.reset(pairingChanged = true)
        withdrawals.detach(participant, roomId)
        outsideTests.close()
        job.cancel()
        val device = key.toHex()
        key.fill(0)
        // A standard node (the built-in relay) was never told of peers.
        val standardNode = own?.standard == true
        parent.launch(Dispatchers.IO) {
            try {
                pairing.await()?.takeIf { it.endpoint.startsWith("spry:") && !standardNode }?.let { SpryClient.peers(it, roomId, device, emptyList(), peerRevision.incrementAndGet()) }
            } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { /* Expiring peer cards bound an offline withdrawal. */ }
        }
    }

    companion object {
        private const val SPRY_REGISTRATION_COALESCE_MS = 150L
        /** How long [prepare] waits for a pending removal before the call goes on. */
        const val PREPARE_SETTLE_MS = 3_000L
        private val _ownFailedAt = MutableStateFlow<Long?>(null)
        /**
         * When this device's own hand-paired Spry node last refused it a credential during a call,
         * epoch milliseconds; cleared by the next one it grants. Memory only, so a restart forgets it:
         * Settings, Calls says "no answer at" from this and never probes the node.
         */
        val ownFailedAt: StateFlow<Long?> = _ownFailedAt.asStateFlow()
    }
}

/** What [SpryRoomAccess.setShare] did. */
internal sealed interface SpryShareChange {
    data object Unchanged : SpryShareChange
    data object On : SpryShareChange
    /** Stopped; [outcome] is the first settle pass's, null when it could not run. */
    data class Off(val outcome: SpryWithdrawalOutcome?) : SpryShareChange
    /** The store is full: still shared. */
    data object Full : SpryShareChange
    /** The record could not be written: still shared. */
    data object Unsaved : SpryShareChange
}

/** What a stop or leave recorded. */
internal sealed interface SpryWithdraw {
    data class Recorded(val id: String) : SpryWithdraw
    data object Full : SpryWithdraw
    data object Unsaved : SpryWithdraw
    /** Nothing was shared here, so nothing to stop. */
    data object NotShared : SpryWithdraw
}

internal enum class DeferredPublishAction { PUBLISH_NOW, SCHEDULE, NONE }

internal fun shouldResetSpryRetryWindow(
    fresh: Boolean,
    hasLiveCredential: Boolean,
    retryActive: Boolean,
    elapsedMs: Long,
): Boolean = fresh || (!hasLiveCredential && !retryActive && elapsedMs > SPRY_RETRY_WINDOW_MS)

internal fun nextSpryPublishAction(
    shares: Boolean,
    shouldPublish: Boolean,
    registeredNew: Boolean,
    immediatePublish: Boolean,
    deferredPublish: Boolean,
    elapsedMs: Long,
    hasScheduled: Boolean,
): DeferredPublishAction = when {
    !shares -> DeferredPublishAction.NONE
    shouldPublish || registeredNew || immediatePublish || (deferredPublish && elapsedMs >= 1000L) -> DeferredPublishAction.PUBLISH_NOW
    deferredPublish && !hasScheduled -> DeferredPublishAction.SCHEDULE
    else -> DeferredPublishAction.NONE
}
