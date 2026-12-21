package dev.forgesworn.kithmoot.mls

import dev.forgesworn.kithmoot.vmls.InvitationPackageRegistration
import dev.forgesworn.kithmoot.account.VaultContext
import dev.forgesworn.kithmoot.account.KeeperInboxConsent
import dev.forgesworn.kithmoot.account.KeeperInboxConsentPrompt
import dev.forgesworn.kithmoot.account.keeperOperationCurrent
import dev.forgesworn.kithmoot.account.ConsentDecision
import dev.forgesworn.kithmoot.account.ConsentPrompt
import dev.forgesworn.kithmoot.account.ConsentScope
import dev.forgesworn.kithmoot.account.CoordinationStatus
import dev.forgesworn.kithmoot.account.EngineCapabilities
import dev.forgesworn.kithmoot.account.EngineJoin
import dev.forgesworn.kithmoot.account.EngineSession
import dev.forgesworn.kithmoot.account.EngineSessions
import dev.forgesworn.kithmoot.account.EngineStep
import dev.forgesworn.kithmoot.account.EnrolledDevice
import dev.forgesworn.kithmoot.account.Hosted
import dev.forgesworn.kithmoot.account.JoinRefusedException
import dev.forgesworn.kithmoot.account.MlsVault
import dev.forgesworn.kithmoot.account.MlsVaultUnavailableException
import dev.forgesworn.kithmoot.account.Nip55Signer
import dev.forgesworn.kithmoot.account.ParticipantSigner
import dev.forgesworn.kithmoot.account.SessionHost
import dev.forgesworn.kithmoot.account.StoredRendezvousChild
import dev.forgesworn.kithmoot.account.VaultRefusal
import dev.forgesworn.kithmoot.account.VaultResult
import dev.forgesworn.kithmoot.account.VaultSession
import dev.forgesworn.kithmoot.account.sessionContext
import dev.forgesworn.kithmoot.account.hostedStep
import dev.forgesworn.kithmoot.account.sessionCall
import dev.forgesworn.kithmoot.crypto.hexToBytes
import dev.forgesworn.kithmoot.account.admissible
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.protocol.JoinUrlException
import dev.forgesworn.kithmoot.protocol.VmlsRevocationRequest
import dev.forgesworn.kithmoot.protocol.VMLS_REQUEST_SECONDS
import dev.forgesworn.kithmoot.protocol.KIND_INVITATION_GRANT
import dev.forgesworn.kithmoot.protocol.KIND_INVITATION_REQUEST
import dev.forgesworn.kithmoot.protocol.RoomInvitation
import dev.forgesworn.kithmoot.protocol.VMLS_JOIN_WAIT_SECONDS
import dev.forgesworn.kithmoot.protocol.VmlsJoinAnswer
import dev.forgesworn.kithmoot.protocol.VmlsJoinRequest
import dev.forgesworn.kithmoot.protocol.createRoomInvitation
import dev.forgesworn.kithmoot.protocol.decodeVmlsInvitationUrl
import dev.forgesworn.kithmoot.protocol.decodeVmlsJoinAnswer
import dev.forgesworn.kithmoot.protocol.decodeVmlsJoinRequest
import dev.forgesworn.kithmoot.protocol.deriveInvitationId
import dev.forgesworn.kithmoot.protocol.encodeVmlsInvitationUrl
import dev.forgesworn.kithmoot.protocol.encodeVmlsJoinAnswer
import dev.forgesworn.kithmoot.protocol.encodeVmlsJoinRequest
import dev.forgesworn.kithmoot.relay.Filter
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.mapNotNull
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.protocol.BothyPairing
import dev.forgesworn.kithmoot.protocol.KIND_CIRCLE_EVENT_GRANT
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.relay.ActiveLinkRoute
import dev.forgesworn.kithmoot.relay.HybridRelaySockets
import dev.forgesworn.kithmoot.relay.LinkRelayAddress
import dev.forgesworn.kithmoot.relay.LinkTransportManager
import dev.forgesworn.kithmoot.relay.OkHttpRelaySockets
import dev.forgesworn.kithmoot.relay.RelayAuthenticator
import dev.forgesworn.kithmoot.relay.RelayAuthenticatorProvider
import dev.forgesworn.kithmoot.relay.RelayPool
import dev.forgesworn.kithmoot.storage.RoomStorageException
import dev.forgesworn.kithmoot.storage.RoomStorage
import dev.forgesworn.kithmoot.vmls.LeafBinding
import dev.forgesworn.vmls.ffi.VmlsBindingRequest
import dev.forgesworn.vmls.ffi.VmlsCredential
import dev.forgesworn.vmls.ffi.VmlsCredentialState
import dev.forgesworn.vmls.ffi.VmlsGrantRef
import dev.forgesworn.vmls.ffi.VmlsGrantState as JournalGrant
import dev.forgesworn.vmls.ffi.VmlsMlsState
import dev.forgesworn.vmls.ffi.VmlsNextRemoval
import dev.forgesworn.vmls.ffi.VmlsRemoval
import dev.forgesworn.vmls.ffi.removalDecode
import dev.forgesworn.vmls.ffi.removalDevice
import dev.forgesworn.vmls.ffi.removalPerson
import dev.forgesworn.vmls.ffi.VmlsException
import dev.forgesworn.vmls.ffi.VmlsStep
import dev.forgesworn.vmls.ffi.prepareCreateAdminInvitationProfile
import dev.forgesworn.vmls.ffi.inspectAdminInvitation
import dev.forgesworn.kithmoot.account.checkAdminInvitationInspection
import dev.forgesworn.kithmoot.account.AdminInvitationConsent
import dev.forgesworn.kithmoot.account.AdminInvitationConsentPrompt
import dev.forgesworn.vmls.ffi.prepareCreateInvitationProfile
import dev.forgesworn.vmls.ffi.inspectInvitation
import dev.forgesworn.vmls.ffi.VmlsGroupProfile
import dev.forgesworn.vmls.ffi.VmlsInvitationTarget
import dev.forgesworn.vmls.ffi.VmlsReturnRoute
import dev.forgesworn.kithmoot.account.InvitationConsent
import dev.forgesworn.kithmoot.account.InvitationConsentPrompt
import java.util.Base64
import dev.forgesworn.vmls.ffi.prepareCreate
import java.security.SecureRandom
import java.util.concurrent.ExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * VMLS rooms' runtime (P3-03b-3): the persona's engine
 * under the shared coordinated vault, its box routes (decision 16), the
 * grants it issues there, and the foreground loop that drives each room
 * through [SessionDriver] and maps its events to the room (decision 22).
 *
 * No screen holds a room yet: [create] is the keeper's, for the room screens
 * and the lab. Rounds are paused while [quiet] holds (a Tor-only room is
 * open, C7), as witness traffic is. One runtime per process: its locks are
 * the instance's.
 */
class VmlsRuntime(
    private val vault: MlsVault,
    private val link: LinkTransportManager,
    val store: VmlsRoomStore,
    private val ledger: VmlsGrantLedger,
    /** The keepers' links, with their keys. */
    private val invites: VmlsInviteStore,
    /** Where invitations travel: Nostr relays in the app, memory in the lab. */
    private val carriers: (List<String>) -> VmlsCarrier,
    /** The persona's rendezvous child, read afresh for each use; null when it has none. The caller's copy is wiped here. */
    private val rendezvous: suspend (String) -> StoredRendezvousChild?,
    private val quiet: AtomicBoolean,
    private val scope: CoroutineScope,
    /** Answers the vault's consent asks; null puts each ask on [consent] for the dialog. */
    prompt: ConsentPrompt? = null,
    private val now: () -> Long = { System.currentTimeMillis() / 1000 },
    /** How far ahead of its expiry the device credential is renewed (P3-03b-3d); a lab widens it to renew at once. */
    private val credentialRenewSeconds: Long = VmlsRenewal.CREDENTIAL_RENEW_SECONDS,
    /** How far ahead a grant in use is renewed (P3-03b-3d). */
    private val grantRenewSeconds: Long = GRANT_RENEW_SECONDS,
    /** How long a removed device keeps its grant, to fetch its own removal (D1 R2). */
    private val removedGraceSeconds: Long = REMOVED_GRACE_SECONDS,
    private val random: SecureRandom = SecureRandom(),
    private val requestCarriers: ((List<String>, ParticipantSigner?) -> VmlsCarrier)? = null,
    private val invitationAccess: InvitationAccessPolicy = InvitationAccessPolicy.current(),
    private val historyStorage: ((String, String) -> RoomStorage)? = null,
) : VmlsBoxes {
    private val words = InvitationWordGate(store, now)
    @Volatile private var requestRelays: List<String> = emptyList()
    private val requests = VmlsRevocationChannel(vault,
        { relays, signer -> requestCarriers?.invoke(relays, signer) ?: carriers(relays) },
        { requestRelays }, { !quiet.get() }, now)
    private val _revocationAsks = MutableStateFlow<List<VmlsRevocationAsk>>(emptyList())
    override val revocationAsks = _revocationAsks.asStateFlow()
    private val requestBooks = HashMap<String, RevocationBook>()
    override fun requestDirectory(relays: List<String>) {
        if (!invitationAccess.privateGroups) requestRelays = relays.distinct().take(12)
    }

    private val _state = MutableStateFlow(VmlsBoxesState())
    override val state: StateFlow<VmlsBoxesState> = _state.asStateFlow()

    private val _consent = MutableStateFlow<ConsentScope?>(null)
    override val consent: StateFlow<ConsentScope?> = _consent.asStateFlow()
    private var waiting: CompletableDeferred<ConsentDecision>? = null
    private val asking = Mutex()

    /** One page action at a time, and one pass of rounds at a time (the host's persona lock is not reentrant). */
    private val acting = Mutex()
    private val rounding = Mutex()

    /** Scopes the person denied, and until when they are not asked again: the vault keeps no box-request denial. */
    private val denied = HashMap<ConsentScope, Long>()

    /**
     * The ask waits for the person, however long the dialog is held back (over
     * a call, say): no answer is ever made for them. Leaving the foreground
     * cancels it, which the vault records as nothing. A denial holds for
     * [DENIED_SECONDS], so the rounds do not ask again at once.
     */
    private val prompt: ConsentPrompt = prompt ?: ConsentPrompt { scope ->
        if (cooling(scope)) return@ConsentPrompt ConsentDecision.Deny
        asking.withLock {
            // Another ask may have been denied while this one queued.
            if (cooling(scope)) return@withLock ConsentDecision.Deny
            val answer = CompletableDeferred<ConsentDecision>()
            synchronized(this) { waiting = answer; _consent.value = scope }
            try {
                answer.await().also { decision ->
                    if (decision != ConsentDecision.Approve) synchronized(this) { denied[scope] = now() + DENIED_SECONDS }
                }
            } finally {
                synchronized(this) { waiting = null; _consent.value = null }
            }
        }
    }

    private val _keeperConsent = MutableStateFlow<KeeperInboxConsent?>(null)
    override val keeperConsent = _keeperConsent.asStateFlow()
    private var keeperWaiting: CompletableDeferred<ConsentDecision>? = null
    private val keeperAsking = Mutex()
    private val keeperPrompt = KeeperInboxConsentPrompt { operation ->
        keeperAsking.withLock {
            check(operation.isCurrent())
            val answer = CompletableDeferred<ConsentDecision>()
            synchronized(this) { keeperWaiting = answer; _keeperConsent.value = operation }
            try { answer.await() }
            finally { synchronized(this) { if (_keeperConsent.value === operation) { keeperWaiting = null; _keeperConsent.value = null } } }
        }
    }
    override fun answerKeeperConsent(scope: KeeperInboxConsent, decision: ConsentDecision) {
        synchronized(this) { if (_keeperConsent.value === scope) keeperWaiting?.complete(if (decision == ConsentDecision.Approve && runCatching { scope.isCurrent() }.getOrDefault(false)) ConsentDecision.Approve else ConsentDecision.Deny) }
    }

    /** The persona's engine, rebuilt when its device or rendezvous key changes. */
    private class Engine(val device: EnrolledDevice, val revoked: Set<String>, val rz: String, val sessions: EngineSessions, val host: SessionHost<EngineSession>, val join: EngineJoin)
    private val engines = HashMap<String, Engine>()

    /** One driver per persona and box, its events gathered for the round that raised them. */
    private class Driven(val routeId: String, val driver: SessionDriver<EngineSession>, val events: ReleasedRoomEvents)
    private val drivers = HashMap<String, Driven>()

    /** Each room as driven, seeded from its engine at first: members, epoch and commit flags are never stored. */
    private val live = HashMap<String, VmlsRoom>()

    /** What the vault's coordination last said for each persona: its rooms show it ([roomUnder]). */
    private val coordination = HashMap<String, CoordinationStatus>()

    /** Personas whose coordination was Active and has not since been refused or fenced (M1). */
    private val confirmed = HashSet<String>()

    /** When each persona's held coordination was last read again by the rounds (M1). */
    private val rechecked = HashMap<String, Long>()

    /** What each box last answered, by persona and box. */
    private val answered = HashMap<String, Boolean>()

    /** Live engine events used by the lab. Only display messages may enter local history. */
    private val received = HashMap<String, ArrayDeque<RoomSignal.Message>>()

    private fun cooling(scope: ConsentScope): Boolean = synchronized(this) { (denied[scope] ?: 0) > now() }

    /** The person asked for something again (pair, check): their earlier denials are asked about afresh. */
    private fun forgiven(persona: String) = synchronized(this) { denied.keys.removeAll { it.persona == persona } }

    override fun answer(scope: ConsentScope, decision: ConsentDecision) {
        synchronized(this) { if (_consent.value == scope) waiting?.complete(decision) }
    }

    /** The account changed (§6.2): an ask still showing is withdrawn, not answered, so it is never shown to the next account. */
    override fun sessionEnded() {
        words.clear()
        _revocationAsks.value = emptyList()
        synchronized(this) {
            requestBooks.clear()
            viewer = null
            _rooms.value = emptyList()
            chat.clear()
            received.clear()
            live.clear()
        }
        synchronized(this) { waiting?.cancel(); keeperWaiting?.cancel(); invitationWaiting?.cancel(); adminInvitationWaiting?.cancel() }
    }

    override fun open(persona: String?) { startOpen(persona) }

    /** Let a caller taking an immediate snapshot await this particular open. */
    internal fun startOpen(persona: String?): Job = launchAction(persona) { current ->
        synchronized(this) {
            if (viewer != current) _rooms.value = emptyList()
            viewer = current
        }
        // Refresh reads the vault's current witness status. Publishing first
        // left the room and its transcript one open behind a hold or recovery.
        refresh(current)
        publishRooms()
    }

    override suspend fun publicInvitationDetails(
        persona: String, home: String, routeId: String, current: () -> Boolean,
    ): VmlsInvitationDetails = acting.withLock {
        invitationAccess.requirePrivateCeremony()
        val caller = currentCoroutineContext()
        caller.ensureActive()
        check(!quiet.get() && current()) { "The account, foreground operation or privacy mode changed." }
        val context = vault.sessionContext(PRINCIPAL, persona)
        fun requireCurrent() {
            caller.ensureActive()
            check(!quiet.get() && current() && vault.isCurrent(context)) {
                "The account, selected home or privacy mode changed. Check again."
            }
        }
        fun pairedHome() = store.route(persona, home)?.routeId == routeId && routeId in link.routeIds()
        requireCurrent()
        check(ROOM_HEX64.matches(persona) && ROOM_HEX64.matches(home) && pairedHome()) {
            "Select a currently paired home first."
        }
        check(vault.coordinationStatus(persona, check = true) == CoordinationStatus.Active) {
            "The restore witness has not confirmed this account."
        }
        requireCurrent()
        val device = (vault.device(context) as? VaultResult.Ok)?.value?.device
            ?: error("This phone has no enrolled MLS device.")
        check(ROOM_HEX64.matches(device)) { "The enrolled MLS device is unavailable." }
        val rendezvous = rendezvousKey(persona) ?: error("This account has no protected rendezvous key.")
        check(ROOM_HEX64.matches(rendezvous)) { "The rendezvous public key is unavailable." }
        requireCurrent()
        check((vault.device(context) as? VaultResult.Ok)?.value?.device == device &&
            rendezvousKey(persona) == rendezvous && pairedHome()) {
            "The device, rendezvous key or selected home changed. Check again."
        }
        requireCurrent()
        VmlsInvitationDetails(persona, device, rendezvous, home, routeId)
    }

    override fun pair(signer: ParticipantSigner, code: String) = act(signer.pubkey) { pairing(signer, code) }

    /** [pair], awaited: throws what the page shows. */
    internal suspend fun pairing(signer: ParticipantSigner, code: String) {
        val persona = signer.pubkey
        check(!quiet.get()) { "Close the Tor-only room first: box traffic is paused while it is open." }
        need(persona)?.let { throw IllegalStateException(it) }
        forgiven(persona)
        pairingWith(signer, code, persona)
    }

    /** Pairings under way: the app's route sweep keeps every route while any is. */
    private val pairingNow = AtomicInteger(0)

    /** [persona]'s route to [pairing]'s box: the one kept, or a new ordinary pairing by its code (decision 15). */
    private suspend fun pairedRoute(persona: String, pairing: BothyPairing, current: () -> Boolean = { true }): VmlsBoxRoute {
        check(current()) { "The account or pairing changed." }
        val box = pairing.linkNodeId
        store.route(persona, box)?.takeIf { it.routeId in link.routeIds() }?.let { return it }
        // Mid-pairing, the route exists before the store names it: the app's route sweep keeps every route meanwhile.
        pairingNow.incrementAndGet()
        try {
            val paired = withTimeoutOrNull(PAIR_TIMEOUT_MILLIS) {
                try { link.pair(pairing.card, pairing.pairingSecret, pairing.expiresAt).await() } catch (error: ExecutionException) { throw error.cause ?: error }
            } ?: throw IllegalStateException("Your box did not answer. Show a fresh pairing code and try again.")
            if (!current()) {
                runCatching { link.remove(paired.routeId) }
                error("The account or pairing changed.")
            }
            val route = VmlsBoxRoute(persona, box, paired.routeId, boxName(pairing.name))
            try { store.putRoute(route) } catch (error: Exception) { runCatching { link.remove(route.routeId) }; throw error }
            return route
        } finally {
            pairingNow.decrementAndGet()
        }
    }

    private suspend fun pairingWith(signer: ParticipantSigner, code: String, persona: String) {
        val pairing = try { BothyPairing.parse(code.trim(), now()) } catch (error: IllegalArgumentException) {
            throw IllegalStateException(error.message ?: "The pairing code is not valid.")
        }
        try {
            (signer as? Nip55Signer)?.requestPermissions(listOf(AUTH_KIND, KIND_CIRCLE_EVENT_GRANT, LeafBinding.DEVICE_CREDENTIAL_KIND))
            val device = enrolled(persona, signer)
            val route = pairedRoute(persona, pairing)
            grant(signer, route, device.device)
            // The box takes a grant once its witness confirms it: ask until it answers with VMLS.
            var vmls: Boolean? = null
            repeat(GRANT_CHECKS) { attempt ->
                vmls = ask(route)
                if (vmls == true) return@repeat
                if (attempt < GRANT_CHECKS - 1) delay(GRANT_CHECK_MILLIS)
            }
            refresh(persona)
            if (vmls == true) _state.update { it.copy(notice = "${route.boxName} hosts VMLS rooms for this account.") }
            else throw IllegalStateException("${route.boxName} did not take this account's grant. Only the box's owner can host VMLS rooms on it.")
        } finally {
            pairing.pairingSecret.fill(0)
        }
    }

    override fun check(persona: String, box: String) = act(persona) { p ->
        forgiven(p)
        val route = store.route(p, box) ?: throw IllegalStateException("This box is not paired.")
        ask(route)
        refresh(p)
    }

    override fun forget(signer: ParticipantSigner, box: String) = act(signer.pubkey) { forgetting(signer, box) }

    /** [forget], awaited: throws what the page shows. */
    internal suspend fun forgetting(signer: ParticipantSigner, box: String): Unit = rounding.withLock {
        val persona = signer.pubkey
        val route = store.route(persona, box) ?: throw IllegalStateException("This box is not paired.")
        check(store.rooms().none { it.persona == persona && it.box == box }) { "A VMLS room still uses this box." }
        val device = (vault.device(vault.sessionContext(PRINCIPAL, persona)) as? VaultResult.Ok)?.value?.device
        // The grant is withdrawn first: the route is the only way to reach the box with its revocation.
        if (device != null) ledger.revoke(box, device)?.let { revocation ->
            publish(route, signer, listOf(revocation))
            ledger.revoked(box, device, revocation)
        }
        // The vault's approvals for this box go with it, so a box paired again later asks again (D1 K3). A vault that
        // will not record the withdrawal keeps the route: forgetting is tried again, and the revocation above is a no-op.
        if (device != null) withdrawn(persona, box, device)
        store.forgetRoute(persona, box)
        runCatching { link.remove(route.routeId) }
        synchronized(this) { drivers.remove(key(persona, box)); answered.remove(key(persona, box)) }
        refresh(persona)
    }

    /** Withdraws the vault's approved consent scopes for [box] and this phone's [device]: the box's requests and its room signatures. */
    private suspend fun withdrawn(persona: String, box: String, device: String) {
        val ctx = vault.sessionContext(PRINCIPAL, persona)
        for (method in listOf(MlsVault.BOX_METHOD, MlsVault.SIGN_METHOD)) {
            val result = vault.withdraw(ctx, ConsentScope(PRINCIPAL, persona, device, box, method))
            check(result is VaultResult.Ok) { "This account's vault would not withdraw its approvals for the box. Try again shortly." }
        }
        // A denial's cool-off belongs to the box that is gone: a box paired again is asked afresh.
        synchronized(this) { denied.keys.removeAll { it.persona == persona && it.homeBox == box } }
    }

    override suspend fun boxName(persona: String, box: String): String? =
        // Cleaned again as it is read: a route stored under an older, narrower filter is shown safely too.
        try { store.route(persona, box)?.boxName?.let(::boxName) } catch (_: RoomStorageException) { null }

    /** The Link routes VMLS boxes use, which the app's sweep of unconsented routes must keep. */
    override fun routeIds(): Set<String> =
        // Mid-pairing, a route exists before the store names it: keep every route until it does.
        if (pairingNow.get() > 0) link.routeIds()
        else try { store.routes().mapTo(HashSet()) { it.routeId } } catch (_: RoomStorageException) { link.routeIds() }

    /** Under the session the rounds began in, as every action is: a sign-out while one runs leaves it nothing to sign. */
    override suspend fun foregroundRounds(persona: String?, signer: ParticipantSigner?) =
        withContext(persona?.let(::begun) ?: EmptyCoroutineContext) {
            val keeper = signer?.takeIf { persona != null && it.pubkey == persona }
            // Before the rounds, so they run on the engine the new credential makes (see renewCredential).
            if (keeper != null) renewCredential(keeper)
            if (persona != null) ownDevice(persona)
            roundsNow(persona)
            if (keeper != null) {
                revokeCompromised(keeper)
                revokeRemoved(keeper)
                renewGrants(keeper)
                requestRound(keeper)
            }
        }

    /** A credential renewal the vault refused, by persona, and when it is asked again: not on every pass. */
    private val credentialRetry = HashMap<String, Long>()

    /**
     * Renews the persona's device credential, under the same device key, once
     * it has [VmlsRenewal.CREDENTIAL_RENEW_SECONDS] or less left: the engine's
     * next Update then binds under it (`UpdateDue` and the vault already do
     * that), and no extra Update is forced. A refusal or denial is not asked
     * again for a day.
     *
     * The renewed device differs from the engine's, so the next [engine] call
     * rebuilds it and closes its sessions (`closeAll`). That is accepted:
     * sessions are decrypted copies of the witnessed snapshots and reopen
     * from them, nothing is lost, and the renewal runs ahead of the rounds
     * under the same lock so no round is cut short by it.
     */
    private suspend fun renewCredential(signer: ParticipantSigner) = rounding.withLock {
        // A Tor-only room is open (C7): the signer's relays and the witness are paused with the rest.
        if (quiet.get()) return@withLock
        val persona = signer.pubkey
        val at = now()
        if (synchronized(this) { (credentialRetry[persona] ?: 0) > at }) return@withLock
        val ctx = vault.sessionContext(PRINCIPAL, persona)
        val device = (vault.device(ctx) as? VaultResult.Ok)?.value ?: return@withLock
        if (!VmlsRenewal.credentialDue(device.credentialExpiresAt, at, credentialRenewSeconds)) return@withLock
        val renewed = try {
            vault.renewCredential(ctx, signer, at + LeafBinding.MAX_PERSON_CREDENTIAL_SECONDS - CLOCK_MARGIN_SECONDS)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (renewed is VaultResult.Ok) {
            synchronized(this) { credentialRetry.remove(persona); ownDevices.remove(persona) }
        } else {
            synchronized(this) { credentialRetry[persona] = at + VmlsRenewal.CREDENTIAL_RETRY_SECONDS }
        }
    }

    /** A grant renewal the box did not confirm, by box and device, and when it is tried again: not on every pass. */
    private val grantRetry = HashMap<Pair<String, String>, Long>()

    /**
     * Renews the grants of the devices [signer]'s rooms still use, before
     * they lapse at the box: the persona's own device and each member's and
     * pending join's, at each box where it keeps a room that is not ended.
     * Only ACTIVE grants this keeper issued and has not marked removed, with
     * [GRANT_RENEW_SECONDS] or less left by the box's clock, are renewed
     * (same grant id, a later expiration); a device not in use is left to
     * lapse (D1 R2). One relay session a box carries the renewals. One the
     * box does not confirm is tried again after ten minutes, from the stored
     * grant, which is already the later one.
     */
    private suspend fun renewGrants(signer: ParticipantSigner) = rounding.withLock {
        if (quiet.get()) return@withLock
        val persona = signer.pubkey
        val boxes = store.rooms().filter { it.persona == persona && it.closing == null && !it.ended }.map { it.box }.distinct()
        if (boxes.isEmpty()) return@withLock
        val engine = engine(persona) ?: return@withLock
        val own = ownDevice(persona)
        for (box in boxes) {
            if (quiet.get()) return@withLock
            val route = store.route(persona, box) ?: continue
            try {
                val inUse = devicesOn(engine, persona, box, except = null) + setOfNotNull(own)
                val at = now()
                // The phone's clock first, with a day to spare for the box's: the box is asked only when something may be due.
                val waiting = synchronized(this) { grantRetry.filter { it.key.first == box && it.value > at }.keys.map { it.second }.toSet() }
                val records = ledger.all()
                // Renewals stored but not taken by the box (kept in the ledger, so across restarts) are published again.
                val pending = VmlsRenewal.unconfirmed(records, persona, box, inUse - waiting)
                if (pending.isEmpty() && VmlsRenewal.grantsDue(records, persona, box, inUse - waiting, at, grantRenewSeconds + CLOCK_SLACK_SECONDS).isEmpty()) continue
                // The publish needs the box anyway, and a renewal dated by the phone's clock could run past the 120 s the
                // box allows and be refused for good: without the box's clock this box waits for the next pass.
                val boxNow = boxClock(route) ?: continue
                val due = VmlsRenewal.grantsDue(records, persona, box, inUse - waiting, boxNow, grantRenewSeconds) - pending.toSet()
                val events = ArrayList<NostrEvent>()
                val devices = ArrayList<String>()
                for (record in due) {
                    try {
                        val plan = ledger.plan(signer, record.persona, box, record.device, boxNow, now())
                        // Stored before it is published, marked until the box takes it.
                        ledger.record(VmlsGrantRecord(box, plan, unconfirmed = true), now())
                        events += plan.active; devices += record.device
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        synchronized(this) { grantRetry[box to record.device] = now() + REVOKE_RETRY_SECONDS }
                    }
                }
                for (record in pending) { events += record.plan.active; devices += record.device }
                if (events.isEmpty()) continue
                try {
                    publish(route, signer, events)
                    devices.forEach { ledger.confirmed(box, it) }
                    synchronized(this) { devices.forEach { grantRetry.remove(box to it) } }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    synchronized(this) { devices.forEach { grantRetry[box to it] = now() + REVOKE_RETRY_SECONDS } }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // An unreadable room or a ledger fault leaves this box to the next pass.
            }
        }
    }

    /** A revocation the box did not confirm, by box and device, and when it is tried again: not on every pass. */
    private val revokeRetry = HashMap<Pair<String, String>, Long>()

    /**
     * Revokes the grant of each device removed from [signer]'s rooms once
     * [removedGraceSeconds] have passed (D1 R2): a removed member otherwise
     * keeps its grant, and up to 64 MiB at the box, until the room closes.
     * The grace lets the removed device fetch its own removal first, so it
     * learns it was removed rather than finding the box shut. A device that
     * still has a place in another of the persona's rooms on that box, or a
     * join pending there, keeps its grant (decision 24's rule, as at a close).
     * One the box does not confirm is tried again later.
     */
    private suspend fun revokeRemoved(signer: ParticipantSigner) = rounding.withLock {
        val persona = signer.pubkey
        val at = now()
        // Only guest grants this keeper issued, as at a close: the persona's own devices keep theirs.
        val due = ledger.removals().filter {
            it.issuer == persona && it.persona != persona && it.removedAt!! + removedGraceSeconds <= at &&
                synchronized(this) { (revokeRetry[it.box to it.device] ?: 0) <= at }
        }
        if (due.isEmpty() || quiet.get()) return@withLock
        val engine = engine(persona) ?: return@withLock
        val own = ownDevice(persona)
        for ((box, records) in due.groupBy { it.box }) {
            val route = store.route(persona, box) ?: continue
            // A room unreadable now leaves the revocations for the next pass, rather than revoke a member's grant.
            val placed = try { devicesOn(engine, persona, box, except = null) } catch (_: IllegalStateException) { continue }
            // As at a close: grants lapsed by both clocks are dropped first, so none is revoked that holds nothing.
            ledger.prune(boxClock(route) ?: now(), now())
            for (device in records.map { it.device }) {
                if (device in placed || device == own) { ledger.kept(box, device); continue }
                val revocation = ledger.revoke(box, device) ?: continue
                try {
                    publish(route, signer, listOf(revocation))
                    ledger.revoked(box, device, revocation)
                    synchronized(this) { revokeRetry.remove(box to device) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Not confirmed: tried again later, not on every pass (each try may ask the signer for relay AUTH).
                    synchronized(this) { revokeRetry[box to device] = now() + REVOKE_RETRY_SECONDS }
                }
            }
        }
    }

    /**
     * The devices [persona]'s rooms on [box] still need, other than [except]:
     * their members' and pending joins'. Throws when a room's members cannot
     * be read now, rather than have a guest revoked.
     */
    private suspend fun devicesOn(engine: Engine, persona: String, box: String, except: String?): Set<String> {
        val placed = HashSet<String>()
        for (other in store.rooms().filter { it.persona == persona && it.box == box && it.session != except && it.closing == null && !it.ended }) {
            val read = synchronized(this) { live[key(persona, other.session)] } ?: seed(engine, other)
                ?: throw IllegalStateException("${other.name} on the same box cannot be read just now. Try closing again shortly.")
            read.members.values.forEach { placed += it.device }
            // A join past its deadline no longer holds a place: it is not renewed, and not kept from revocation.
            invites.link(persona, other.session)?.joins?.filter { it.deadline > now() }?.forEach { placed += it.device }
        }
        return placed
    }

    private suspend fun roundsNow(persona: String?) {
        rounding.withLock {
            // Signed out, or another account: the other personas' sessions are closed (SessionHost.closeAll).
            retain(persona)
            viewer = persona
            publishRooms()
            if (persona == null) return
            // A durable closing marker is also a local erasure request. Retry it
            // even if network traffic is paused or the account has no engine.
            val mine = store.rooms().filter { it.persona == persona }
            val erased = mutableSetOf<String>()
            for (room in mine.filter { it.closing != null }) {
                try {
                    eraseHistory(persona, room.session)
                    erased += room.session
                } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { }
            }
            if (quiet.get()) return
            var engine = engine(persona)
            // A keeper that was confirmed and whose witness did not answer a check reads again, at most once a minute,
            // so its rooms resume on the next round once the witness answers (M1). Here, never inside a step.
            if (engine == null && recheckHeld(persona)) engine = engine(persona)
            // What the vault's gate said just now decides what the rooms may show (D1 R3).
            publishRooms()
            if (engine == null) return
            // Do not drop the retry marker while local erasure is incomplete.
            for (room in mine.filter { it.closing == Closing.DROPPING && it.session in erased }) {
                try { dropped(engine, room) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { }
            }
            try { sweep(engine, persona) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { }
            // A room stopped by a key compromise or an event this build does not know sends nothing, its outbox included
            // (decisions 22 and 23); one removed or lapsed is read-only for good.
            for (room in mine.filter { it.closing == null && !it.ended && it.stop !is RoomStop.KeyCompromise && it.stop !is RoomStop.Unknown }) {
                if (quiet.get()) return
                val route = store.route(persona, room.box) ?: continue
                try {
                    drive(engine, route, room)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // One room's failure leaves the others driven; the next pass tries it again.
                }
            }
        }
    }

    /**
     * A fresh witness read for [persona] when it was confirmed and is now held only because a check went unanswered
     * (Pending, not refused), at most once a minute. True when it read. Called under [rounding], outside any step;
     * the vault takes its own per-persona lock for the read.
     */
    private suspend fun recheckHeld(persona: String): Boolean {
        val at = now()
        val due = synchronized(this) {
            val held = coordination[persona]
            if (persona !in confirmed || held !is CoordinationStatus.Pending || held.refused) return false
            if (at - (rechecked[persona] ?: 0L) < RECHECK_SECONDS) return false
            rechecked[persona] = at
            true
        }
        if (!due || quiet.get()) return false
        val status = try { vault.coordinationStatus(persona, check = true) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { return false }
        remember(persona, status)
        return true
    }

    /**
     * The keeper's new room [name] at [box], a lone-member group whose first
     * snapshot the host witnesses (decision 21: stored in the VMLS room
     * store). The box must answer with VMLS for this phone's device.
     */
    suspend fun create(persona: String, box: String, name: String, invitationProfile: Boolean = false, adminProfile: Boolean = false): VmlsRoom = rounding.withLock {
        val profile = invitationAccess.creationProfile(invitationProfile, adminProfile)
        check(!quiet.get()) { "Close the Tor-only room first: box traffic is paused while it is open." }
        val engine = engine(persona) ?: throw IllegalStateException("This account cannot hold a VMLS room yet.")
        val route = store.route(persona, box) ?: throw IllegalStateException("Pair with this box first.")
        val installation = (client(engine, route).capabilities() as? BoxAnswer.Ok)?.value?.let(EngineCapabilities::installation)
            ?: throw IllegalStateException("${route.boxName} did not answer with VMLS.")
        val at = now()
        val request = binding(engine.device, box, at)
        var session: String? = null
        val pending = sessionCall {
            when (profile) {
                VmlsGroupProfile.INVITATION_ADMINS2 -> prepareCreateAdminInvitationProfile(engine.sessions.platform, at.toULong(), request, installation)
                VmlsGroupProfile.INVITATION1 -> prepareCreateInvitationProfile(engine.sessions.platform, at.toULong(), request, installation)
                VmlsGroupProfile.FULL_VMLS1 -> prepareCreate(engine.sessions.platform, at.toULong(), request, installation)
            }
        }
        val created = pending.use {
            val sign = pending.request()
            val signature = engine.join.sign(persona, sign)
            engine.host.create(persona) {
                val made = sessionCall { pending.complete(at.toULong(), sign.operation, signature) }
                val opened = EngineSession(made.session)
                // A step the host cannot take closes the session it never received.
                val step = try { session = made.session.id().toHex(); hostedStep(made.step) } catch (fault: Throwable) { opened.close(); throw fault }
                opened to step
            }
        }
        // Only a witnessed group is a room. Held may have staged it: a later call to the host finishes it, as a
        // session no room names, which closing rooms (P3-03b-3 PR 4) sweeps.
        if (created !is Hosted.Released) throw IllegalStateException(
            if (created is Hosted.Held) "Your box has not confirmed this account's vault yet. Try again shortly." else "This account's vault refused the new room.",
        )
        val id = session ?: throw IllegalStateException("The engine made no session.")
        profile.createdRoom(persona, id, name, box).also { store.put(it) }
    }

    private val _invitationConsent = MutableStateFlow<InvitationConsent?>(null)
    override val invitationConsent: StateFlow<InvitationConsent?> = _invitationConsent.asStateFlow()
    private var invitationWaiting: CompletableDeferred<ConsentDecision>? = null
    override fun answerInvitationConsent(consent: InvitationConsent, approve: Boolean) {
        synchronized(this) { if (_invitationConsent.value === consent) invitationWaiting?.complete(if (approve) ConsentDecision.Approve else ConsentDecision.Deny) }
    }
    private val invitationPrompt = InvitationConsentPrompt { scope ->
        val reply = CompletableDeferred<ConsentDecision>()
        synchronized(this) { check(invitationWaiting == null); invitationWaiting = reply; _invitationConsent.value = scope }
        try { reply.await() } finally { synchronized(this) { invitationWaiting = null; _invitationConsent.value = null } }
    }
    override suspend fun pairPrivateInvitationHome(signer: ParticipantSigner, code: String, current: () -> Boolean): String = acting.withLock {
        invitationAccess.requirePrivateCeremony()
        val caller = currentCoroutineContext()
        fun live() = caller.isActive && !quiet.get() && current()
        fun requireCurrent() { caller.ensureActive(); check(live()) { "The account, foreground operation or privacy mode changed." } }
        requireCurrent()
        val persona = signer.pubkey
        need(persona)?.let { error(it) }
        requireCurrent()
        val pairing = BothyPairing.parse(code.trim(), now())
        try {
            (signer as? Nip55Signer)?.requestPermissions(listOf(AUTH_KIND, LeafBinding.DEVICE_CREDENTIAL_KIND))
            requireCurrent()
            val device = enrolled(persona, signer)
            requireCurrent()
            pairedRoute(persona, pairing, ::live)
            requireCurrent()
            // Pairing confers no storage rights. In particular, never publish a
            // self-signed keeper grant for a guest. The real keeper grants it.
            refresh(persona)
            requireCurrent()
            device.device
        } finally { pairing.pairingSecret.fill(0) }
    }

    override suspend fun createInvitationRoom(persona: String, box: String, name: String): String = create(persona, box, name.trim(), invitationProfile = true).also { publishRooms() }.session

    override suspend fun issuePrivateInvitation(persona: String, session: String, target: ExperimentalInvitationTarget): String = rounding.withLock {
        requireInvitationPreview()
        val engine = engine(persona) ?: error("Vault unavailable.")
        val pending = engine.host.step(persona, session.hexToBytes()) { s ->
            check(s.inner.profile() == VmlsGroupProfile.INVITATION1)
            InvitationDevelopmentPolicy.requireSingleHome(s.inner.homeBox(), target.leafHome.hexToBytes())
            EngineStep(null, s.inner.prepareInvitation(now().toULong(), VmlsInvitationTarget(target.persona.hexToBytes(), target.device.hexToBytes(), target.rendezvous.hexToBytes(), target.leafHome.hexToBytes(), VmlsReturnRoute.PrivateOob, target.expiresAt.toULong())))
        }.released()
        pending.use {
            val request = pending.request()
            val signature = engine.join.signInvitation(persona, request, invitationPrompt)
            engine.host.step(persona, session.hexToBytes()) { s -> hostedStep(s.inner.completeInvitation(now().toULong(), pending, request.operation, signature)) }.released()
            val auth = engine.host.step(persona, session.hexToBytes()) { s -> EngineStep(null, s.inner.issuedInvitation(request.context.invitationId, now().toULong())) }.released()
            Base64.getEncoder().encodeToString(auth)
        }
    }
    override suspend fun reviewPrivateInvitation(persona: String, trustedInviter: String, authorization: String): String = rounding.withLock {
        requireInvitationPreview()
        require(MlsVault.HEX64.matches(trustedInviter))
        val c = inspectInvitation(now().toULong(), decodePrivate(authorization), revokedCredentials(persona)).context
        require(c.inviterPersona.contentEquals(trustedInviter.hexToBytes())) { "The invitation does not match the independently selected inviter." }
        val engine = engine(persona) ?: error("Vault unavailable.")
        InvitationDevelopmentPolicy.requireSingleHome(c.groupHome, c.joinerHome)
        val returnNode = (c.returnRoute as? VmlsReturnRoute.LinkMailbox)?.node
        if (returnNode != null) {
            InvitationDevelopmentPolicy.requireSingleHome(c.groupHome, returnNode)
            check(store.route(persona, returnNode.toHex()) != null) { "The return node requires its own existing authorized route." }
        }
        require(c.joinerPersona.contentEquals(persona.hexToBytes()) && c.joinerDevice.contentEquals(engine.device.device.hexToBytes()) && c.joinerRz.contentEquals(engine.rz.hexToBytes())) { "The invitation targets a different persona, device or rendezvous key." }
        check(store.route(persona, c.joinerHome.toHex()) != null) { "The intended leaf home is not independently paired." }
        "Inviter: ${c.inviterPersona.toHex()}\nInviter device: ${c.inviterDevice.toHex()}\nInviter rendezvous: ${c.inviterRz.toHex()}\nGroup: ${c.groupId.toHex()}\nGroup home: ${c.groupHome.toHex()}\nInstallation: ${c.groupInstallation.toHex()}\nTarget persona: ${c.joinerPersona.toHex()}\nTarget device: ${c.joinerDevice.toHex()}\nTarget rendezvous: ${c.joinerRz.toHex()}\nTarget leaf home: ${c.joinerHome.toHex()}\nReturn: ${when (val route = c.returnRoute) { VmlsReturnRoute.PrivateOob -> "authenticated private OOB"; is VmlsReturnRoute.LinkMailbox -> route.node.toHex() }}\nExpires: ${c.expiresAt}\nAll current members may Add/Remove. This grants no node storage rights."
    }

    override suspend fun acceptPrivateInvitation(persona: String, trustedInviter: String, authorization: String, name: String): String = rounding.withLock {
        requireInvitationPreview()
        val bytes = decodePrivate(authorization)
        require(MlsVault.HEX64.matches(trustedInviter))
        // Pin before engine/leaf preparation. This value comes from the
        // independently authenticated ceremony, never from the invitation blob.
        val inspected = inspectInvitation(now().toULong(), bytes, revokedCredentials(persona))
        require(inspected.context.inviterPersona.contentEquals(trustedInviter.hexToBytes()))
        val engine = engine(persona) ?: error("Vault unavailable.")
        val c = inspected.context
        InvitationDevelopmentPolicy.requireSingleHome(c.groupHome, c.joinerHome)
        val returnNode = (c.returnRoute as? VmlsReturnRoute.LinkMailbox)?.node
        if (returnNode != null) {
            InvitationDevelopmentPolicy.requireSingleHome(c.groupHome, returnNode)
            check(store.route(persona, returnNode.toHex()) != null) { "The return node requires its own existing authorized route." }
        }
        require(c.joinerPersona.contentEquals(persona.hexToBytes()) && c.joinerDevice.contentEquals(engine.device.device.hexToBytes()) && c.joinerRz.contentEquals(engine.rz.hexToBytes()))
        check(store.route(persona, c.joinerHome.toHex()) != null) { "Pair and authorize this device at its leaf home first." }
        val id = engine.join.acceptInvitation(engine.host, persona, binding(engine.device, c.joinerHome.toHex(), now()), bytes, trustedInviter.hexToBytes(), now()).released().toHex()
        if (store.room(persona, id) == null) store.put(VmlsRoom(persona, id, name.trim(), c.groupHome.toHex(), VmlsRole.GUEST, joined = false, keeperIdentity = null))
        publishRooms(); id
    }
    override suspend fun exportPrivateInvitationResponse(persona: String, session: String): String = rounding.withLock {
        requireInvitationPreview()
        val engine = engine(persona) ?: error("Vault unavailable.")
        val out = engine.host.step(persona, session.hexToBytes()) { s ->
            check(s.inner.profile() == VmlsGroupProfile.INVITATION1)
            EngineStep(null, s.inner.invitationResponse(now().toULong())) }.released()
        Base64.getEncoder().encodeToString(out.envelope)
    }
    override suspend fun importPrivateInvitationResponse(persona: String, session: String, authorization: String, response: String): String = rounding.withLock {
        invitationCapability(persona, authorization, response) { engine, cap ->
            engine.host.step(persona, session.hexToBytes()) { s -> hostedStep(s.inner.recordInvitationResponse(now().toULong(), cap)) }.released()
            "Response accepted durably. Separately authorize package registration before member Add."
        }
    }
    override suspend fun exportInvitationRegistrationRequest(persona: String, session: String, authorization: String, response: String): String = rounding.withLock {
        invitationCapability(persona, authorization, response) { engine, cap ->
            engine.host.step(persona, session.hexToBytes()) { s -> hostedStep(s.inner.recordInvitationResponse(now().toULong(), cap)) }.released()
            val c = inspectInvitation(now().toULong(), decodePrivate(authorization), revokedCredentials(persona)).context
            val info = cap.info()
            val request = InvitationPackageRegistration.request(c.joinerHome, c.groupInstallation, info.packageId, info.welcomeMailbox, info.expiresAt.toLong())
            Base64.getEncoder().encodeToString(request)
        }
    }
    override suspend fun reviewInvitationRegistrationRequest(request: String): String {
        invitationAccess.requirePrivateCeremony()
        val facts = InvitationPackageRegistration.readRequest(decodePrivateFixed(request, InvitationPackageRegistration.REQUEST_BYTES))
        return "Node: ${facts.node.toHex()}\nInstallation: ${facts.installation.toHex()}\nPackage: ${facts.packageId.toHex()}\nWelcome mailbox: ${facts.mailbox.toHex()}\nExpires: ${facts.expiry}\nAuthorizes only this storage registration; no group membership."
    }
    override suspend fun registerInvitationRequest(persona: String, request: String): String = rounding.withLock {
        invitationAccess.requirePrivateCeremony()
        check(!quiet.get())
        val raw = decodePrivateFixed(request, InvitationPackageRegistration.REQUEST_BYTES)
        val facts = InvitationPackageRegistration.readRequest(raw)
        val route = store.route(persona, facts.node.toHex()) ?: error("Independently pair an authorized keeper route to this node first.")
        val client = client(persona, route)
        val installation = (client.capabilities() as? BoxAnswer.Ok)?.value?.let(EngineCapabilities::installation) ?: error("The paired node did not confirm its installation.")
        require(installation.contentEquals(facts.installation)) { "The node installation differs from the request." }
        val ciphertext = VmlsBoxClient.packageCiphertext(facts.packageId, facts.mailbox)
        require(VmlsBoxClient.packageAcceptable(now(), facts.expiry, ciphertext)) { "The package expiry is unacceptable." }
        val registered = (client.registerPackage(facts.packageId, facts.mailbox, facts.expiry, ciphertext, requestReceipt = true) as? BoxAnswer.Ok)?.value ?: error("The node keeper refused package registration.")
        val receipt = registered.registrationReceipt ?: error("This node returned no signed registration receipt. Member Add remains held.")
        check(InvitationPackageRegistration.verifyReceipt(receipt, raw)) { "The node registration receipt is invalid." }
        Base64.getEncoder().encodeToString(receipt)
    }
    override suspend fun addPrivateInvitationMember(persona: String, session: String, authorization: String, response: String, registrationReceipt: String): String = rounding.withLock {
        invitationCapability(persona, authorization, response) { engine, cap ->
            val c = inspectInvitation(now().toULong(), decodePrivate(authorization), revokedCredentials(persona)).context
            val info = cap.info()
            val expected = InvitationPackageRegistration.request(c.joinerHome, c.groupInstallation, info.packageId, info.welcomeMailbox, info.expiresAt.toLong())
            val receipt = decodePrivateFixed(registrationReceipt, InvitationPackageRegistration.RECEIPT_BYTES)
            check(InvitationPackageRegistration.verifyReceipt(receipt, expected)) { "Import the exact node-signed registration receipt before MLS Add." }
            engine.host.step(persona, session.hexToBytes()) { s -> hostedStep(s.inner.add(now().toULong(), listOf(cap))) }.released()
            synchronized(this) { live.remove(key(persona, session)) }
            publishRooms()
            "Member Add recorded; the driver must confirm its slot before Welcome. Receipt proves observed registration, not current retention or admission."
        }
    }
    override suspend fun removeInvitationMember(persona: String, session: String, leaf: String): String = rounding.withLock {
        requireInvitationPreview()
        require(MlsVault.HEX64.matches(leaf))
        val engine = engine(persona) ?: error("Vault unavailable.")
        engine.host.step(persona, session.hexToBytes()) { s ->
            check(s.inner.profile() == VmlsGroupProfile.INVITATION1)
            hostedStep(s.inner.remove(now().toULong(), listOf(leaf.hexToBytes())))
        }.released()
        synchronized(this) { live.remove(key(persona, session)) }
        publishRooms()
        "Current-member Remove recorded. Node storage rights are unchanged."
    }
    private suspend fun <R> invitationCapability(persona: String, authorization: String, response: String, call: suspend (Engine, dev.forgesworn.vmls.ffi.VmlsCapability) -> R): R {
        requireInvitationPreview()
        check(!quiet.get())
        val engine = engine(persona) ?: error("Vault unavailable.")
        return engine.join.invitationIntroduction(persona, decodePrivate(authorization), now()).use { introduction ->
            introduction.openInvitationCapability(engine.sessions.platform, now().toULong(), decodePrivate(response)).use { cap -> call(engine, cap) }
        }
    }
    private val _adminInvitationConsent = MutableStateFlow<AdminInvitationConsent?>(null)
    override val adminInvitationConsent: StateFlow<AdminInvitationConsent?> = _adminInvitationConsent.asStateFlow()
    private var adminInvitationWaiting: CompletableDeferred<ConsentDecision>? = null
    override fun answerAdminInvitationConsent(consent: AdminInvitationConsent, approve: Boolean) {
        synchronized(this) { if (_adminInvitationConsent.value === consent) adminInvitationWaiting?.complete(if (approve) ConsentDecision.Approve else ConsentDecision.Deny) }
    }
    private val adminInvitationPrompt = AdminInvitationConsentPrompt { scope ->
        val reply = CompletableDeferred<ConsentDecision>()
        synchronized(this) { check(adminInvitationWaiting == null); adminInvitationWaiting = reply; _adminInvitationConsent.value = scope }
        try { reply.await() } finally { synchronized(this) { adminInvitationWaiting = null; _adminInvitationConsent.value = null } }
    }
    override suspend fun createAdminInvitationRoom(persona: String, box: String, name: String): String = create(persona, box, name.trim(), adminProfile = true).also { publishRooms() }.session

    override suspend fun beginAdminJoin(persona: String, home: String, routeId: String, current: () -> Boolean): String {
        check(invitationAccess.privateGroups)
        val details = publicInvitationDetails(persona, home, routeId, current)
        check(current())
        return words.begin(details, random)
    }

    override fun adminWordPrompt(persona: String, session: String) = words.prompt(persona, session)
    override fun clearAdminWords() = words.clear()

    override suspend fun answerAdminWords(persona: String, session: String, prompt: InvitationWordPrompt, heard: String?) = rounding.withLock {
        check(invitationAccess.privateGroups && !quiet.get())
        check(words.prompt(persona, session) === prompt)
        val engine = engine(persona) ?: error("Vault unavailable.")
        engine.host.step(persona, session.hexToBytes()) { s ->
            check(s.inner.profile() == VmlsGroupProfile.INVITATION_ADMINS2)
            if (prompt.snapshot.joining) check(s.phase() == Phase.PendingJoin)
            else check(s.phase() == Phase.Active && s.inner.getCurrentAdminRolesV1().ownIsAdmin)
            EngineStep(null, Unit)
        }.released()
        words.decide(persona, session, prompt, heard)
    }

    override suspend fun issuePrivateAdminInvitation(persona: String, session: String, target: ExperimentalInvitationTarget): String = rounding.withLock {
        requireAdminInvitationPreview()
        val code = if (invitationAccess.privateGroups) {
            ManualJoinCode.parse(requireNotNull(target.joinCode) { "Ask the other device for its join code first." }).also {
                require(it.target(target.expiresAt) == target) { "The device details changed." }
                words.checkCapacity(persona, session)
            }
        } else null
        val engine = engine(persona) ?: error("Vault unavailable.")
        val pending = engine.host.step(persona, session.hexToBytes()) { s ->
            check(s.inner.profile() == VmlsGroupProfile.INVITATION_ADMINS2)
            check(s.inner.getCurrentAdminRolesV1().ownIsAdmin) { "This device is not a current group admin." }
            InvitationDevelopmentPolicy.requireSingleHome(s.inner.homeBox(), target.leafHome.hexToBytes())
            EngineStep(null, s.inner.prepareAdminInvitation(now().toULong(), VmlsInvitationTarget(target.persona.hexToBytes(), target.device.hexToBytes(), target.rendezvous.hexToBytes(), target.leafHome.hexToBytes(), VmlsReturnRoute.PrivateOob, target.expiresAt.toULong())))
        }.released()
        pending.use {
            val request = pending.request()
            val signature = engine.join.signAdminInvitation(persona, request, adminInvitationPrompt)
            engine.host.step(persona, session.hexToBytes()) { s -> hostedStep(s.inner.completeAdminInvitation(now().toULong(), pending, request.operation, signature)) }.released()
            val auth = engine.host.step(persona, session.hexToBytes()) { s -> EngineStep(null, s.inner.issuedInvitation(request.context.invitationId, now().toULong())) }.released()
            if (code != null) words.remember(persona, session, InvitationWords.hash(auth), code, false, target.expiresAt)
            Base64.getEncoder().encodeToString(auth)
        }
    }
    override suspend fun reviewPrivateAdminInvitation(persona: String, trustedInviter: String, authorization: String): String = rounding.withLock {
        requireAdminInvitationPreview()
        require(MlsVault.HEX64.matches(trustedInviter))
        val c = inspectAdminInvitation(now().toULong(), decodePrivate(authorization), revokedCredentials(persona)).also(::checkAdminInvitationInspection).context
        require(c.inviterPersona.contentEquals(trustedInviter.hexToBytes())) { "The invitation does not match the independently selected inviter." }
        val engine = engine(persona) ?: error("Vault unavailable.")
        InvitationDevelopmentPolicy.requirePrivateReturn(c.returnRoute)
        InvitationDevelopmentPolicy.requireSingleHome(c.groupHome, c.joinerHome)
        require(c.joinerPersona.contentEquals(persona.hexToBytes()) && c.joinerDevice.contentEquals(engine.device.device.hexToBytes()) && c.joinerRz.contentEquals(engine.rz.hexToBytes())) { "The invitation targets a different persona, device or rendezvous key." }
        check(store.route(persona, c.joinerHome.toHex()) != null) { "The intended leaf home is not independently paired." }
        "Profile: ${c.profile}\nPolicy: ${c.policy}\nAdmin set: ${c.adminSetCommitment.toHex()}\nInviter: ${c.inviterPersona.toHex()}\nInviter device: ${c.inviterDevice.toHex()}\nInviter rendezvous: ${c.inviterRz.toHex()}\nGroup: ${c.groupId.toHex()}\nGroup home: ${c.groupHome.toHex()}\nInstallation: ${c.groupInstallation.toHex()}\nTarget persona: ${c.joinerPersona.toHex()}\nTarget device: ${c.joinerDevice.toHex()}\nTarget rendezvous: ${c.joinerRz.toHex()}\nTarget leaf home: ${c.joinerHome.toHex()}\nReturn: ${when (val route = c.returnRoute) { VmlsReturnRoute.PrivateOob -> "authenticated private OOB"; is VmlsReturnRoute.LinkMailbox -> route.node.toHex() }}\nExpires: ${c.expiresAt}\nOnly current designated device admins may Add/Remove. This grants no node storage rights."
    }

    override suspend fun acceptPrivateAdminInvitation(persona: String, trustedInviter: String, authorization: String, name: String): String = rounding.withLock {
        requireAdminInvitationPreview()
        val bytes = decodePrivate(authorization)
        require(MlsVault.HEX64.matches(trustedInviter))
        // Pin before engine/leaf preparation. This value comes from the
        // independently authenticated ceremony, never from the invitation blob.
        val inspected = inspectAdminInvitation(now().toULong(), bytes, revokedCredentials(persona)).also(::checkAdminInvitationInspection)
        require(inspected.context.inviterPersona.contentEquals(trustedInviter.hexToBytes()))
        val engine = engine(persona) ?: error("Vault unavailable.")
        val c = inspected.context
        InvitationDevelopmentPolicy.requirePrivateReturn(c.returnRoute)
        InvitationDevelopmentPolicy.requireSingleHome(c.groupHome, c.joinerHome)
        require(c.joinerPersona.contentEquals(persona.hexToBytes()) && c.joinerDevice.contentEquals(engine.device.device.hexToBytes()) && c.joinerRz.contentEquals(engine.rz.hexToBytes()))
        check(store.route(persona, c.joinerHome.toHex()) != null) { "Pair and authorize this device at its leaf home first." }
        val invitation = InvitationWords.hash(bytes)
        val code = if (invitationAccess.privateGroups) words.bind(invitation, persona, c.joinerDevice.toHex(),
            c.joinerRz.toHex(), c.joinerHome.toHex()) else null
        val id = engine.join.acceptAdminInvitation(engine.host, persona, binding(engine.device, c.joinerHome.toHex(), now()), bytes, trustedInviter.hexToBytes(), now()).released().toHex()
        val pending = VmlsRoom(persona, id, name.trim(), c.groupHome.toHex(), VmlsRole.GUEST, joined = false, keeperIdentity = null)
        if (code != null) words.rememberJoin(pending, invitation, code, c.expiresAt.toLong())
        else if (store.room(persona, id) == null) store.put(pending)
        publishRooms(); id
    }
    override suspend fun exportPrivateAdminInvitationResponse(persona: String, session: String, authorization: String?): String = rounding.withLock {
        requireAdminInvitationPreview()
        val engine = engine(persona) ?: error("Vault unavailable.")
        val out = engine.host.step(persona, session.hexToBytes()) { s ->
            check(s.inner.profile() == VmlsGroupProfile.INVITATION_ADMINS2)
            EngineStep(null, s.inner.invitationResponse(now().toULong())) }.released()
        InvitationDevelopmentPolicy.requirePrivateExport(out.destination)
        if (words.requiresComparison(invitationAccess.privateGroups, persona, session)) {
            val raw = decodePrivate(requireNotNull(authorization))
            val c = inspectAdminInvitation(now().toULong(), raw, revokedCredentials(persona)).also(::checkAdminInvitationInspection).context
            check(c.joinerPersona.toHex() == persona)
            val invitation = InvitationWords.hash(raw)
            val reply = InvitationWords.hash(out.envelope)
            if (!words.confirmedRetry(persona, session, invitation, reply, joining = true)) {
                words.afterReply(persona, session, invitation, c.inviterPersona.toHex(), reply, joining = true, reveal = null)
            }
        }
        Base64.getEncoder().encodeToString(out.envelope)
    }
    override suspend fun importPrivateAdminInvitationResponse(persona: String, session: String, authorization: String, response: String, reveal: String?): String = rounding.withLock {
        adminInvitationCapability(persona, authorization, response) { engine, cap ->
            engine.host.step(persona, session.hexToBytes()) { s ->
                check(s.inner.profile() == VmlsGroupProfile.INVITATION_ADMINS2)
                hostedStep(s.inner.recordInvitationResponse(now().toULong(), cap)) }.released()
            if (words.requiresComparison(invitationAccess.privateGroups, persona, session)) {
                val raw = decodePrivate(authorization)
                val c = inspectAdminInvitation(now().toULong(), raw, revokedCredentials(persona)).also(::checkAdminInvitationInspection).context
                check(c.inviterPersona.toHex() == persona)
                val invitation = InvitationWords.hash(raw)
                val reply = InvitationWords.hash(decodePrivate(response))
                if (words.confirmedRetry(persona, session, invitation, reply, joining = false)) {
                    "These words were already confirmed. You can request registration."
                } else {
                    words.afterReply(persona, session, invitation, c.joinerPersona.toHex(),
                        reply, joining = false, reveal = reveal)
                    "Reply recorded. Compare safety words before requesting registration."
                }
            } else "Response accepted durably. Separately authorize package registration before member Add."
        }
    }
    private fun requireAdminWords(persona: String, session: String, authorization: String, response: String) {
        requireAdminInvitationPreview()
        if (words.requiresComparison(invitationAccess.privateGroups, persona, session)) words.requireConfirmed(persona, session,
            InvitationWords.hash(decodePrivate(authorization)), InvitationWords.hash(decodePrivate(response)))
    }
    override suspend fun exportAdminInvitationRegistrationRequest(persona: String, session: String, authorization: String, response: String): String = rounding.withLock {
        requireAdminWords(persona, session, authorization, response)
        adminInvitationCapability(persona, authorization, response) { engine, cap ->
            engine.host.step(persona, session.hexToBytes()) { s ->
                check(s.inner.profile() == VmlsGroupProfile.INVITATION_ADMINS2)
                hostedStep(s.inner.recordInvitationResponse(now().toULong(), cap)) }.released()
            val c = inspectAdminInvitation(now().toULong(), decodePrivate(authorization), revokedCredentials(persona)).also(::checkAdminInvitationInspection).context
            val info = cap.info()
            val request = InvitationPackageRegistration.request(c.joinerHome, c.groupInstallation, info.packageId, info.welcomeMailbox, info.expiresAt.toLong())
            Base64.getEncoder().encodeToString(request)
        }
    }
    override suspend fun addPrivateAdminInvitationMember(persona: String, session: String, authorization: String, response: String, registrationReceipt: String): String = rounding.withLock {
        requireAdminWords(persona, session, authorization, response)
        adminInvitationCapability(persona, authorization, response) { engine, cap ->
            val c = inspectAdminInvitation(now().toULong(), decodePrivate(authorization), revokedCredentials(persona)).also(::checkAdminInvitationInspection).context
            val info = cap.info()
            val expected = InvitationPackageRegistration.request(c.joinerHome, c.groupInstallation, info.packageId, info.welcomeMailbox, info.expiresAt.toLong())
            val receipt = decodePrivateFixed(registrationReceipt, InvitationPackageRegistration.RECEIPT_BYTES)
            check(InvitationPackageRegistration.verifyReceipt(receipt, expected)) { "Import the exact node-signed registration receipt before MLS Add." }
            engine.host.step(persona, session.hexToBytes()) { s ->
                check(s.inner.profile() == VmlsGroupProfile.INVITATION_ADMINS2)
                check(s.inner.getCurrentAdminRolesV1().ownIsAdmin) { "This device is not a current group admin." }
                hostedStep(s.inner.add(now().toULong(), listOf(cap))) }.released()
            synchronized(this) { live.remove(key(persona, session)) }
            publishRooms()
            "Member Add recorded; the driver must confirm its slot before Welcome. Receipt proves observed registration, not current retention or admission."
        }
    }
    override suspend fun removeAdminInvitationMember(persona: String, session: String, leaf: String): String = rounding.withLock {
        requireAdminInvitationPreview()
        require(MlsVault.HEX64.matches(leaf))
        val engine = engine(persona) ?: error("Vault unavailable.")
        engine.host.step(persona, session.hexToBytes()) { s ->
            check(s.inner.profile() == VmlsGroupProfile.INVITATION_ADMINS2)
            check(s.inner.getCurrentAdminRolesV1().ownIsAdmin) { "This device is not a current group admin." }
            hostedStep(s.inner.remove(now().toULong(), listOf(leaf.hexToBytes())))
        }.released()
        synchronized(this) { live.remove(key(persona, session)) }
        publishRooms()
        "Designated-admin Remove recorded. Node storage rights are unchanged."
    }
    private suspend fun <R> adminInvitationCapability(persona: String, authorization: String, response: String, call: suspend (Engine, dev.forgesworn.vmls.ffi.VmlsCapability) -> R): R {
        requireAdminInvitationPreview()
        check(!quiet.get())
        val engine = engine(persona) ?: error("Vault unavailable.")
        val raw = decodePrivate(authorization)
        val inspected = inspectAdminInvitation(now().toULong(), raw, revokedCredentials(persona)).also(::checkAdminInvitationInspection)
        InvitationDevelopmentPolicy.requirePrivateReturn(inspected.context.returnRoute)
        return engine.join.adminInvitationIntroduction(persona, raw, now()).use { introduction ->
            introduction.openAdminInvitationCapability(engine.sessions.platform, now().toULong(), decodePrivate(response)).use { cap -> call(engine, cap) }
        }
    }
    override suspend fun currentAdminRoles(persona: String, session: String): ExperimentalAdminRoles = rounding.withLock {
        requireAdminInvitationPreview()
        val engine = engine(persona) ?: error("Vault unavailable.")
        engine.host.step(persona, session.hexToBytes()) { s ->
            val roles = s.inner.getCurrentAdminRolesV1()
            check(roles.version == 1U && roles.profile == VmlsGroupProfile.INVITATION_ADMINS2 && roles.policy == "designated-leaf-admins/1")
            val members = s.inner.members()
            EngineStep(null, ExperimentalAdminRoles(roles.epoch.toString(), roles.adminSetCommitment.toHex(), roles.ownLeafId.toHex(), roles.ownIsAdmin,
                members.map { it.member }.map { member -> ExperimentalAdminDevice(member.leafId.toHex(), member.identity.toHex(), member.device.toHex(), roles.adminLeafIds.any { it.contentEquals(member.leafId) }) }))
        }.released()
    }
    override suspend fun changeAdminRole(persona: String, session: String, leaf: String, admin: Boolean, expectedCommitment: String): String = rounding.withLock {
        requireAdminInvitationPreview()
        require(MlsVault.HEX64.matches(leaf) && MlsVault.HEX64.matches(expectedCommitment))
        val engine = engine(persona) ?: error("Vault unavailable.")
        engine.host.step(persona, session.hexToBytes()) { s ->
            val roles = s.inner.getCurrentAdminRolesV1()
            check(roles.version == 1U && roles.profile == VmlsGroupProfile.INVITATION_ADMINS2 && roles.policy == "designated-leaf-admins/1")
            val devices = s.inner.members().map { it.member }.map { member ->
                ExperimentalAdminDevice(member.leafId.toHex(), member.identity.toHex(), member.device.toHex(), roles.adminLeafIds.any { it.contentEquals(member.leafId) })
            }
            val view = ExperimentalAdminRoles(roles.epoch.toString(), roles.adminSetCommitment.toHex(), roles.ownLeafId.toHex(), roles.ownIsAdmin, devices)
            val next = AdminRoleIntent.targetLeafIds(view, leaf, admin, expectedCommitment)
            hostedStep(s.inner.setAdminRolesV1(now().toULong(), expectedCommitment.hexToBytes(), next.map { it.hexToBytes() }))
        }.released()
        synchronized(this) { live.remove(key(persona, session)) }
        publishRooms()
        "Role change recorded. Refresh after its MLS commit is applied to see current roles. Node storage rights are unchanged."
    }
    private fun decodePrivateFixed(value: String, size: Int): ByteArray = PrivateInvitationEncoding.fixed(value, size)
    private fun requireAdminInvitationPreview() = invitationAccess.requireAdmin2()
    private fun requireInvitationPreview() = invitationAccess.requireLegacy()
    private fun decodePrivate(value: String): ByteArray = PrivateInvitationEncoding.decode(value)
    private fun <R> Hosted<R>.released(): R = (this as? Hosted.Released)?.value ?: error("The protected vault held or refused this operation; retry the original ceremony.")

    /** What [persona]'s room [session] received while the app ran, oldest first. */
    fun messages(persona: String, session: String): List<RoomSignal.Message> = synchronized(this) { received[key(persona, session)]?.toList().orEmpty() }

    /** [persona]'s room [session] as last driven, or as stored before its first round. */
    fun room(persona: String, session: String): VmlsRoom? = synchronized(this) { live[key(persona, session)] } ?: store.room(persona, session)

    override suspend fun chatMoveReview(persona: String, session: String): ChatMoveReview? = rounding.withLock {
        suspend fun ready() = viewer == persona && coordination[persona] == CoordinationStatus.Active &&
            !held(persona, session) && rooms.value.any { it.session == session && it.ownIdentity == persona &&
                it.privateGroup && it.canSend && !it.held && it.state == VmlsRoomState.READY }
        if (!ready()) return@withLock null
        val engine = engine(persona) ?: return@withLock null
        val stored = store.room(persona, session)?.takeIf { it.closing == null } ?: return@withLock null
        val read = engine.host.step(persona, session.hexToBytes()) { s ->
            check(s.phase() == Phase.Active && s.inner.profile() == VmlsGroupProfile.INVITATION_ADMINS2 && !s.inner.updateRequired())
            val roster = s.inner.members()
            val own = roster.single { it.own }
            check(own.member.identity.toHex() == persona && own.member.device.toHex() == engine.device.device)
            check(roster.none { it.pending || it.bindingExpiresAt <= now().toULong() })
            val target = dev.forgesworn.kithmoot.protocol.mlsDestination(checkNotNull(s.inner.groupId()).toHex(), stored.box)
            EngineStep(null, ChatMoveReview(session, target, roster.map { row ->
                VmlsMemberView(row.member.leafId.toHex(), row.member.identity.toHex(), row.member.device.toHex(), row.pending)
            }.sortedBy { it.leaf }))
        }
        (read as? Hosted.Released)?.value?.takeIf { ready() }
    }

    /** Sends [text] to [persona]'s room [session]; it leaves at the next round. */
    suspend fun send(persona: String, session: String, text: String): Unit = rounding.withLock {
        val engine = engine(persona) ?: throw IllegalStateException("This account cannot hold a VMLS room yet.")
        val stored = store.room(persona, session) ?: throw IllegalStateException("This room is no longer kept on this phone.")
        check(stored.closing == null) { "This room is closing." }
        val room = synchronized(this) { live[key(persona, session)] } ?: seed(engine, stored) ?: throw IllegalStateException("This room waits for this account's vault.")
        check(room.canSend) { "This room cannot send now." }
        check(!held(persona, session)) { HELD }
        var ran = false
        val sent = engine.host.step(persona, session.hexToBytes()) { s ->
            ran = true
            val step = sessionCall { s.inner.send(text.toByteArray()) }
            hostedStep(step).let { EngineStep(it.snapshot, step.events) }
        }
        // Held after the engine took it: staged, and released with a later step once the witness confirms it,
        // so sending again would send it twice. Held before that: nothing was sent.
        if (sent is Hosted.Held && !ran) throw IllegalStateException("This room waits for your box to confirm this account's vault. Send it again shortly.")
        if (sent !is Hosted.Released && sent !is Hosted.Held) throw IllegalStateException("This account's vault refused the message.")
        history(room, listOf(VmlsMessageView(true, persona, text, now())))
        if (sent is Hosted.Released) apply(room, sent.value)
        publishRooms()
    }

    // ---- P3-08: a member's identity-sealed request to the keeper ----

    override fun requestOwnDevice(persona: String, signer: ParticipantSigner?, session: String, device: String) = act(persona) { p ->
        val actor = checkNotNull(signer?.takeIf { it.pubkey == p }) { NO_SIGNER }
        val (ctx, request) = prepareDeviceRequest(actor, session, device)
        requests.retain(ctx, request)
        val book = requests.entries(ctx)
        synchronized(this) { requestBooks[p] = book }
        publishRooms()
        val notice = if (invitationAccess.privateGroups) "Request retained. Choose private delivery on Private groups and home."
            else "Request retained. Choose private Bothy delivery or a separate public relay action on VMLS boxes."
        _state.update { it.copy(notice = notice) }
    }

    private suspend fun prepareDeviceRequest(signer: ParticipantSigner, session: String, device: String): Pair<VaultContext, VmlsRevocationRequest> {
        val persona = signer.pubkey
        val ctx = vault.sessionContext(PRINCIPAL, persona)
        check(!quiet.get() && vault.isCurrent(ctx)) { "Close the Tor-only room first." }
        val observed = rounding.withLock {
            val stored = store.room(persona, session) ?: error("This room is no longer kept.")
            check(stored.role == VmlsRole.GUEST) { "A keeper revokes its grants directly." }
            val keeper = checkNotNull(stored.keeperIdentity) { "This older room has no verified keeper identity. Ask its keeper directly." }
            check(device != checkNotNull(ownDevice(persona)) { "This phone must confirm its own device before reporting another one." }) { "Use another device to request removal of this phone." }
            val engine = engine(persona)
            val room = synchronized(this) { live[key(persona, session)] } ?: engine?.let { seed(it, stored) } ?: stored
            val member = room.members.values.singleOrNull { it.device == device && it.identity == persona }
            check(member != null || device in room.knownOwnDevices) { "This phone has never seen that device as yours in this room." }
            Triple(keeper, room.box, member?.leaf?.takeIf { room.canSend })
        }
        // Intent and send hold are witnessed before attempting either network path.
        observed.third?.let { leaf ->
            val existing = journal(persona)?.get(VmlsMembership.key(session, leaf))
            if (existing == null) try { removing(persona, session, leaf, memberRequest = true) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { if (journal(persona)?.containsKey(VmlsMembership.key(session, leaf)) != true) throw error }
        }
        val at = now()
        val request = VmlsRevocationRequest(persona, observed.first, device, listOf(session), listOf(observed.second), at, at + VMLS_REQUEST_SECONDS)
        return ctx to request
    }

    internal suspend fun requestDevice(signer: ParticipantSigner, session: String, device: String) {
        invitationAccess.requirePublicRelay()
        val (ctx, request) = prepareDeviceRequest(signer, session, device)
        val persona = signer.pubkey
        val sent = requests.send(ctx, signer, request, resend = true)
        if (sent) markRequested(persona, request)
        val book = requests.entries(ctx)
        synchronized(this) { requestBooks[persona] = book }
        publishRooms()
        check(sent) { "No keeper relay accepted the revocation request. Try again; the Remove continues separately." }
        _state.update { it.copy(notice = "Revocation request sent to a relay; not confirmed by the keeper.") }
    }

    private suspend fun revokedCredentials(persona: String): List<ByteArray> =
        when (val result = vault.revokedCredentialIds(requestContext(persona))) {
            is VaultResult.Ok -> result.value
            is VaultResult.Refused -> throw JoinRefusedException("invitation", result.refusal)
        }

    private suspend fun requestContext(persona: String) = vault.sessionContext(PRINCIPAL, persona)
    override suspend fun requestOutbox(persona: String): List<Pair<String, RevocationEntry>> = withContext(begun(persona)) {
        requests.entries(requestContext(persona)).outbox.entries.map { it.key to it.value }
    }
    override suspend fun permissionRecords(persona: String): List<KeeperPermissionRecord> = withContext(begun(persona)) {
        requests.entries(requestContext(persona)).keeperPermissions.values.filter { it.route.persona == persona }
    }
    private fun workflowCurrent(ctx: VaultContext, external: () -> Boolean, job: kotlin.coroutines.CoroutineContext,
        route: VmlsBoxRoute? = null): () -> Boolean = {
        job.ensureActive()
        keeperOperationCurrent(external) && !quiet.get() && vault.isCurrent(ctx) &&
            (route == null || (store.route(ctx.persona, route.box) == route && link.privateInboxRouteCurrent(LinkRelayAddress.canonicalForNode(route.box), route.routeId)))
    }
    /** A previously sealed deletion stays bound to the original permission,
     * route and transmitting device. A true result only confirms deposit. */
    internal suspend fun depositPrivateCredential(signer: ParticipantSigner, destination: VmlsPrivateRequestDestination,
        permissionJson: String, retained: dev.forgesworn.kithmoot.protocol.NostrEvent, current: () -> Boolean): Boolean {
        requireAdminInvitationPreview()
        val persona = signer.pubkey
        val event = retained.copy(tags = retained.tags.map { it.toList() })
        return withContext(begun(persona)) {
            val route = store.route(persona, destination.node) ?: return@withContext false
            if (route.routeId != destination.routeId || route.persona != persona) return@withContext false
            val ctx = requestContext(persona)
            val live = workflowCurrent(ctx, { current() && signer.pubkey == persona }, currentCoroutineContext(), route)
            if (!live()) return@withContext false
            val permission = KeeperInboxPermissionJson.preview(permissionJson, route, destination.keeper,
                destination.transmittingDevice, now())
            if (permission.id != destination.permissionId || !live()) return@withContext false
            val device = (vault.device(ctx) as? VaultResult.Ok)?.value ?: return@withContext false
            if (device.device != destination.transmittingDevice || !live()) return@withContext false
            VmlsCredentialSync.deposit(ctx, vault, destination, permission, keeperPrompt, event, VmlsPrivateInboxPublisher(link, now), live)
        }
    }

    // Caller holds rounding through the protected write or deposit. Never derive
    // storage authority from the inviter, the admin list or an untrusted permission.
    private suspend fun verifyStorageMembers(persona: String, session: String, leaf: String, device: String,
        destination: VmlsPrivateRequestDestination): ULong {
        requireAdminInvitationPreview()
        require(listOf(persona, session, leaf, device).all { MlsVault.HEX64.matches(it) } && persona != destination.keeper)
        val room = store.room(persona, session) ?: error("Open the original private group first.")
        check(room.box == destination.node && room.keeperIdentity == null)
        val engine = engine(persona) ?: error("Vault unavailable.")
        check(engine.device.device == destination.transmittingDevice)
        return engine.host.step(persona, session.hexToBytes()) { s ->
            check(s.phase() == Phase.Active && s.inner.profile() == VmlsGroupProfile.INVITATION_ADMINS2)
            val roles = s.inner.getCurrentAdminRolesV1()
            check(roles.version == 1U && roles.policy == "designated-leaf-admins/1" && roles.profile == VmlsGroupProfile.INVITATION_ADMINS2)
            val expires = storageMemberExpiry(s.inner.members(), roles.ownLeafId.toHex(), persona, leaf, device, destination, now())
            EngineStep(null, expires)
        }.released()
    }

    override suspend fun prepareAdminStorageRequest(signer: ParticipantSigner, session: String, leaf: String, device: String,
        box: String, routeId: String, expectedKeeper: String, permissionJson: String,
        current: () -> Boolean): String {
        requireAdminInvitationPreview()
        val persona = signer.pubkey
        return withContext(begun(persona)) {
            val ctx = requestContext(persona)
            val route = store.route(persona, box) ?: error("Select a saved Bothy route.")
            require(route.routeId == routeId && expectedKeeper != persona)
            val live = workflowCurrent(ctx, { current() && signer.pubkey == persona }, currentCoroutineContext(), route)
            check(live())
            val transmitter = (vault.device(ctx) as? VaultResult.Ok)?.value?.device ?: error("Confirm this phone first.")
            val permit = KeeperInboxPermissionJson.preview(permissionJson, route, expectedKeeper, transmitter, now())
            val destination = VmlsPrivateRequestDestination(routeId, LinkRelayAddress.canonicalForNode(box), box, expectedKeeper, permit.id, transmitter)
            rounding.withLock {
                check(live())
                val expires = verifyStorageMembers(persona, session, leaf, device, destination)
                val at = now()
                val request = VmlsRevocationRequest(persona, expectedKeeper, device, listOf(session), listOf(box), at, at + VMLS_REQUEST_SECONDS)
                requests.retainAdminStorage(ctx, request, leaf, destination) { live() && now().toULong() < expires }
            }
        }
    }

    override suspend fun sendPrivateRequest(persona: String, signer: ParticipantSigner, key: String, box: String, permissionJson: String,
        revision: Long, current: () -> Boolean): String = withContext(begun(persona)) {
        require(signer.pubkey == persona)
        val ctx = requestContext(persona); val route = store.route(persona, box) ?: error("Select a saved Bothy route.")
        val live = workflowCurrent(ctx, current, currentCoroutineContext(), route)
        check(live())
        val entry = requests.entries(ctx).outbox[key] ?: error("Request no longer retained.")
        val transmitter = (vault.device(ctx) as? VaultResult.Ok)?.value?.device ?: error("Confirm this phone's MLS device first.")
        val permit = KeeperInboxPermissionJson.preview(permissionJson, route, entry.request.keeper, transmitter, now())
        check(live()); require(entry.revision == revision)
        // Retrying an unconfirmed private deposit must keep the original
        // timestamp, destination, permission and exact encrypted bytes. A
        // separate explicit switch from a public attempt starts a new send.
        val retry = entry.privateDestination != null && entry.attempted
        val at = now()
        val request = if (retry || entry.adminStorageLeaf != null) entry.request else entry.request.copy(createdAt = at, expiration = at + VMLS_REQUEST_SECONDS)
        if (retry) {
            require(entry.privateDestination == VmlsPrivateRequestDestination(route.routeId,
                LinkRelayAddress.canonicalForNode(route.box), route.box, entry.request.keeper, permit.id, transmitter)) {
                "Select the original private route and permission to retry."
            }
            check(entry.sent || entry.privateWrap != null) { "No encrypted copy was retained. Start a new request." }
        }
        suspend fun deposit(valid: () -> Boolean) = requests.sendPrivately(ctx, signer, request,
            VmlsPrivateInboxTarget(route, entry.request.keeper, permit), keeperPrompt,
            VmlsPrivateInboxPublisher(link, now), valid, resend = entry.attempted && !retry,
            expectedRevision = revision, verifiedStorageLeaf = entry.adminStorageLeaf)
        val sent = if (entry.adminStorageLeaf == null) deposit(live) else rounding.withLock {
            val destination = requireNotNull(entry.privateDestination)
            require(destination.permissionId == permit.id && destination.node == route.box &&
                destination.routeId == route.routeId && destination.transmittingDevice == transmitter)
            check(live())
            val expires = verifyStorageMembers(persona, request.sessions.single(), entry.adminStorageLeaf, request.device, destination)
            deposit { live() && signer.pubkey == persona && now().toULong() < expires }
        }
        check(live())
        if (sent && entry.adminStorageLeaf == null) markRequested(persona, request)
        val book = requests.entries(ctx)
        synchronized(this) { requestBooks[persona] = book }; publishRooms()
        if (sent) "Selected Bothy ACKed the private request; keeper receipt or action is not confirmed."
        else "Private attempt is unconfirmed. Retry with the same encrypted request and permission. No public fallback was used."
    }
    override suspend fun sendPublicRequest(persona: String, signer: ParticipantSigner, key: String, revision: Long, current: () -> Boolean): String = withContext(begun(persona)) {
        invitationAccess.requirePublicRelay()
        require(signer.pubkey == persona)
        val ctx = requestContext(persona); val live = workflowCurrent(ctx, current, currentCoroutineContext())
        check(live()); val entry = requests.entries(ctx).outbox[key] ?: error("Request no longer retained.")
        require(entry.revision == revision && entry.adminStorageLeaf == null) { "Private group storage requests cannot use public relays." }
        val at = now(); val request = entry.request.copy(createdAt = at, expiration = at + VMLS_REQUEST_SECONDS)
        val guarded = object : ParticipantSigner by signer {
            override suspend fun nip44Encrypt(peer: String, plaintext: String): String { check(live()); return signer.nip44Encrypt(peer, plaintext).also { check(live()) } }
            override suspend fun sign(kind: Int, createdAt: Long, tags: List<List<String>>, content: String): NostrEvent { check(live()); return signer.sign(kind, createdAt, tags, content).also { check(live()) } }
        }
        val sent = requests.send(ctx, guarded, request, resend = entry.attempted, expectedRevision = revision, current = live)
        check(live()); if (sent) markRequested(persona, request)
        val book = requests.entries(ctx)
        synchronized(this) { requestBooks[persona] = book }; publishRooms()
        if (sent) "Public relay ACKed the request; keeper action is not confirmed." else "Public send is unconfirmed."
    }
    override suspend fun prepareKeeperPermission(signer: ParticipantSigner, box: String, transmitter: String, days: Int,
        current: () -> Boolean): KeeperPermissionRecord = withContext(begun(signer.pubkey)) {
        require(days in 1..30)
        val ctx = requestContext(signer.pubkey); val route = store.route(signer.pubkey, box) ?: error("Select a saved Bothy route.")
        val live = workflowCurrent(ctx, current, currentCoroutineContext(), route)
        requests.preparePermission(ctx, route, signer, transmitter, days * 86400L, live)
    }
    override suspend fun publishKeeperPermission(signer: ParticipantSigner, id: String, revision: Long, revoke: Boolean,
        current: () -> Boolean): KeeperPermissionRecord = withContext(begun(signer.pubkey)) {
        val ctx = requestContext(signer.pubkey)
        val record = requests.entries(ctx).keeperPermissions[id] ?: error("Permission no longer retained.")
        val live = workflowCurrent(ctx, current, currentCoroutineContext(), record.route)
        requests.publishPermission(ctx, id, revision, revoke, signer, VmlsKeeperPermissionPublisher(link, now), live)
    }
    override suspend fun exportKeeperPermission(persona: String, id: String, current: () -> Boolean): String = withContext(begun(persona)) {
        val ctx = requestContext(persona)
        requests.exportPermission(ctx, id, workflowCurrent(ctx, current, currentCoroutineContext()))
    }

    /** Only relay-confirmed sends may set NotAuthorised.requested; never Revoked. Also repairs an interrupted local write. */
    private suspend fun markRequested(persona: String, request: VmlsRevocationRequest) = rounding.withLock {
        for ((key, stored) in journal(persona).orEmpty().filterKeys { VmlsMembership.session(it) in request.sessions }) {
            val next = removalDecode(stored).use { removal ->
                for (grant in removal.grants()) {
                    val ref = VmlsMembership.memberGrant(grant.grant.node.toHex(), request.device).ref
                    if (!grant.grant.keeper && grant.grant.grant.toHex() == ref && grant.state == JournalGrant.NotAuthorised(false))
                        removal.setGrant(grant.grant.grant, JournalGrant.NotAuthorised(true))
                }
                removal.encode()
            }
            if (!next.contentEquals(stored)) check(keepRemoval(persona, key, next)) { "The request was sent; its removal journal is waiting for the witness." }
        }
    }

    private suspend fun requestMembers(persona: String): List<VmlsRoomMember> = rounding.withLock {
        val engine = engine(persona)
        store.rooms().filter { it.persona == persona && it.role == VmlsRole.KEEPER }.flatMap { room ->
            (synchronized(this) { live[key(persona, room.session)] } ?: engine?.let { seed(it, room) } ?: room).members.values
        }
    }

    internal suspend fun requestRound(signer: ParticipantSigner) {
        if (quiet.get()) return
        val persona = signer.pubkey
        val ctx = vault.sessionContext(PRINCIPAL, persona)
        // Network inbox checks are explicit. A private check must not race an
        // unsolicited public directory/recipient read from foreground rounds.
        val book = requests.entries(ctx)
        for (entry in book.outbox.values.filter { it.sent }) markRequested(persona, entry.request)
        // Only a previously persisted, explicit acceptance is resumed automatically.
        for ((key, entry) in book.inbox.filterValues { it.decision == RevocationDecision.APPROVED }) {
            val outcome = performRequest(signer, entry.request)
            if (outcome != RevocationDecision.APPROVED) { requests.decide(ctx, key, outcome); requestOutcome(outcome) }
        }
        showRequests(persona, requests.entries(ctx))
    }

    private suspend fun requestAuthorised(persona: String, request: VmlsRevocationRequest): Boolean =
        ledger.all().any { it.issuer == persona && it.persona == request.sender && it.device == request.device && it.state != VmlsGrantState.REVOKED } &&
            authorisedRevocation(request, persona, ledger.all(), requestMembers(persona))

    override suspend fun checkPrivateInbox(consent: VmlsPrivateInboxConsent, signer: ParticipantSigner, mode: VmlsInboxMode): String =
        withContext(begun(signer.pubkey)) {
            acting.withLock {
                val persona = signer.pubkey
                val ctx = vault.sessionContext(PRINCIPAL, persona)
                val selected = consent.route
                val current = {
                    consent.allowed() && !quiet.get() && vault.isCurrent(ctx) &&
                        selected.persona == persona && store.route(persona, selected.box) == selected && selected.routeId in link.routeIds()
                }
                check(current()) { "The private inbox permission or saved route changed." }
                val bound = VmlsPrivateInboxConsent(selected, current)
                val reader = VmlsPrivateInboxReader(link::openGuarded, now)
                val result = requests.pollPrivate(ctx, signer, bound, mode, reader) { requestAuthorised(persona, it) }
                check(current()) { "The private inbox check ended." }
                showRequests(persona, result.book)
                when {
                    result.limited -> "Wait a minute before another inbox check. Public and private checks share this limit."
                    result.complete -> "Private page processed. Older history remains unconfirmed; member sending is separate."
                    else -> "Private check incomplete; older progress is retained. No public fallback was used."
                }
            }
        }

    override suspend fun checkPublicInbox(persona: String, signer: ParticipantSigner, mode: VmlsInboxMode, current: () -> Boolean): String =
        withContext(begun(persona)) {
            invitationAccess.requirePublicRelay()
            acting.withLock {
                check(signer.pubkey == persona && !quiet.get())
                val ctx = vault.sessionContext(PRINCIPAL, persona)
                val result = requests.pollPublic(ctx, signer, mode, authorise = { requestAuthorised(persona, it) }, current = current)
                showRequests(persona, result.book)
                when {
                    result.limited -> "Wait a minute before another inbox check."
                    result.complete -> "Public page processed; older history remains unconfirmed."
                    else -> "Public check incomplete; its older progress is retained."
                }
            }
        }

    private fun showRequests(persona: String, book: RevocationBook) {
        synchronized(this) { requestBooks[persona] = book }
        _revocationAsks.value = book.inbox.filterValues { (it.decision == RevocationDecision.PENDING || it.decision == RevocationDecision.APPROVED) && it.deferredUntil <= now() && (it.request.expiration > now() || it.decision == RevocationDecision.APPROVED) }.map { (key, entry) ->
            val request = entry.request
            val grants = ledger.all().filter { it.issuer == persona && it.persona == request.sender && it.device == request.device && it.state != VmlsGrantState.REVOKED }
            val rooms = store.rooms().filter { it.persona == persona && it.role == VmlsRole.KEEPER && grants.any { g -> g.box == it.box } }
            VmlsRevocationAsk(persona, key, request.sender, request.device,
                grants.map { "Revoke its grant now at ${store.route(persona, it.box)?.boxName ?: shortHex(it.box)}; this ends its access for every room on that box." } +
                    rooms.map { "${it.name}: remove the device if it is still a member and the room can change; otherwise revoke box access only." },
                book.inbox.values.any { it.request.sender == request.sender && it.request.device != request.device && it.request.expiration > now() },
                entry.decision == RevocationDecision.APPROVED,
                book.inbox.values.filter { it.request.sender == request.sender && it.request.expiration > now() }.map { it.request.device }.distinct())
        }
        publishRooms()
    }

    private fun requestOutcome(outcome: RevocationDecision) {
        if (outcome == RevocationDecision.UNAVAILABLE) _state.update { it.copy(notice =
            "This revocation could not finish: a box route is unavailable or the device identity no longer agrees with the roster. Unconfirmed grants may remain live until expiry; contact the box's keeper.") }
    }

    override fun deferRevocation(persona: String, key: String) = act(persona) { p ->
        val ctx = vault.sessionContext(PRINCIPAL, p)
        requests.defer(ctx, key)
        showRequests(p, requests.entries(ctx))
    }

    override fun answerRevocation(persona: String, signer: ParticipantSigner?, key: String, approve: Boolean) = act(persona) { p ->
        acceptRequest(checkNotNull(signer?.takeIf { it.pubkey == p }) { NO_SIGNER }, key, approve)
    }

    internal suspend fun acceptRequest(signer: ParticipantSigner, key: String, approve: Boolean) {
        val persona = signer.pubkey
        val ctx = vault.sessionContext(PRINCIPAL, persona)
        val entry = requests.entries(ctx).inbox[key] ?: error("This request is no longer kept.")
        check(entry.decision == RevocationDecision.APPROVED || authorisedRevocation(entry.request, persona, ledger.all(), requestMembers(persona))) { "This request no longer matches your grant ledger." }
        requests.decide(ctx, key, if (approve) RevocationDecision.APPROVED else RevocationDecision.DENIED)
        if (approve) {
            val outcome = performRequest(signer, entry.request)
            if (outcome != RevocationDecision.APPROVED) { requests.decide(ctx, key, outcome); requestOutcome(outcome) }
            if (outcome == RevocationDecision.DONE) _state.update { it.copy(notice = "No live grants remain in this keeper's ledger for the device. MLS removal is separate; a stopped or already-ended room was not changed by this phone.") }
        }
        showRequests(persona, requests.entries(ctx))
    }

    /** Ledger-only path deliberately has no 24-hour grace and needs no active MLS room. */
    private suspend fun performRequest(signer: ParticipantSigner, request: VmlsRevocationRequest): RevocationDecision {
        val persona = signer.pubkey
        val ctx = vault.sessionContext(PRINCIPAL, persona)
        check(!quiet.get() && vault.isCurrent(ctx))
        val records = ledger.all().filter { it.issuer == persona && it.persona == request.sender && it.device == request.device && it.state != VmlsGrantState.REVOKED }
        // Approval is durable. Pruning completed/lapsed grants must not resurrect a permanently pending prompt.
        if (records.isEmpty()) return RevocationDecision.DONE
        if (!authorisedRevocation(request, persona, records, requestMembers(persona))) return RevocationDecision.UNAVAILABLE
        var complete = true
        var unavailable = false
        for (stored in store.rooms().filter { it.persona == persona && it.role == VmlsRole.KEEPER && records.any { r -> r.box == it.box } }) {
            val room = room(persona, stored.session) ?: continue
            val member = room.members.values.singleOrNull { it.device == request.device && it.identity == request.sender }
            if (member != null && room.canSend) {
                // Upgrade a normal removal already under way too: acceptance must establish the send hold.
                try {
                    removing(persona, room.session, member.leaf, compromised = signer)
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { complete = false }
            }
        }
        rounding.withLock {
            for (record in records) {
                check(!quiet.get() && vault.isCurrent(ctx))
                if (ledger.get(record.box, record.device)?.state == VmlsGrantState.REVOKED) continue
                val route = store.route(persona, record.box)
                if (route == null) { unavailable = true; continue }
                val revocation = ledger.revoke(record.box, record.device) ?: continue
                try {
                    publish(route, signer, listOf(revocation))
                    ledger.revoked(record.box, record.device, revocation)
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { complete = false }
            }
        }
        return if (unavailable) RevocationDecision.UNAVAILABLE else if (complete) RevocationDecision.DONE else RevocationDecision.APPROVED
    }

    // ---- the room screens (P3-03b-3 PR 4) ----

    private val _rooms = MutableStateFlow<List<VmlsRoomView>>(emptyList())
    override val rooms: StateFlow<List<VmlsRoomView>> = _rooms.asStateFlow()

    /** Whose rooms [rooms] shows: the signed-in persona. */
    @Volatile private var viewer: String? = null

    private val chat = HashMap<String, VmlsRoomHistory>()

    /** Under rounding, after a released session read or an accepted message. */
    private fun history(room: VmlsRoom, messages: List<VmlsMessageView> = emptyList()) {
        val k = key(room.persona, room.session)
        val current = synchronized(this) { chat[k] }
        if (messages.isEmpty() && (current != null || historyStorage == null || !room.admin2)) return
        val transcript = current ?: VmlsRoomHistory.forRoom(room, historyStorage)
        transcript.append(messages)
        synchronized(this) { if (viewer == room.persona || historyStorage == null || !room.admin2) chat[k] = transcript }
    }

    private fun publishRooms() {
        val persona = viewer ?: run { _rooms.value = emptyList(); return }
        val stored = try { store.rooms().filter { it.persona == persona } } catch (_: RoomStorageException) { return }
        val routes = try { store.routes().filter { it.persona == persona }.associateBy { it.box } } catch (_: RoomStorageException) { emptyMap() }
        synchronized(this) {
            if (viewer != persona) return
            _rooms.value = stored.map { kept ->
                val room = live[key(persona, kept.session)]?.copy(closing = kept.closing) ?: kept
                val history = chat[key(persona, kept.session)]?.snapshot?.takeIf {
                    kept.closing == null && (historyStorage == null ||
                        (coordination[persona] == CoordinationStatus.Active && live.containsKey(key(persona, kept.session))))
                }
                val under = roomUnder(coordination[persona], stateOf(room))
                val thisDevice = engines[persona]?.device?.device ?: ownDevices[persona]
                VmlsRoomView(
                    session = room.session, name = room.name, box = room.box, boxName = routes[room.box]?.boxName ?: "Bothy box",
                    keeper = room.role == VmlsRole.KEEPER, state = under?.state ?: stateOf(room), reason = under?.reason ?: reasonOf(room),
                    members = room.members.values.sortedBy { it.leaf }.map { VmlsMemberView(it.leaf, it.identity, it.device, it.pending) },
                    invite = room.invite != null, canSend = room.canSend && under == null,
                    messages = history?.messages.orEmpty(),
                    historyMode = history?.mode ?: if (historyStorage != null && room.admin2) VmlsHistoryMode.LOCAL else VmlsHistoryMode.MEMORY,
                    privateGroup = room.admin2,
                    removals = removalViews(persona, room),
                    held = heldNow(persona, room.session),
                    ownIdentity = persona, ownDevice = thisDevice,
                    requestDevices = if (room.role == VmlsRole.GUEST && room.keeperIdentity != null && thisDevice != null)
                        (room.knownOwnDevices.keys + room.members.values.filter { it.identity == persona }.map { it.device }).distinct().filter { it != thisDevice } else emptyList(),
                    requestUnavailable = if (room.role == VmlsRole.GUEST && room.keeperIdentity == null) "This older room has no verified keeper identity. Ask its keeper directly." else null,
                    requests = requestBooks[persona]?.outbox?.values.orEmpty().filter { room.session in it.request.sessions }.map {
                        "Device ${shortHex(it.request.device)}: " + if (!it.attempted) "request retained; choose delivery on VMLS boxes." else if (it.sent) "${if (it.privateDestination != null) "Bothy" else "public relay"} ACKed; keeper action unconfirmed." else "attempt unconfirmed; review before explicit retry."
                    },
                )
            }
        }
    }

    private fun stateOf(room: VmlsRoom): VmlsRoomState = when (val status = room.status) {
        RoomStatus.Closing -> VmlsRoomState.CLOSING
        is RoomStatus.Stopped -> when (status.stop) {
            RoomStop.Removed -> VmlsRoomState.REMOVED
            RoomStop.JoinLapsed -> VmlsRoomState.LAPSED
            else -> VmlsRoomState.STOPPED
        }
        RoomStatus.Checking -> VmlsRoomState.CHECKING
        RoomStatus.Limited -> VmlsRoomState.LIMITED
        RoomStatus.Retrying -> VmlsRoomState.RETRYING
        RoomStatus.Sending -> VmlsRoomState.SENDING
        RoomStatus.Joining -> VmlsRoomState.JOINING
        RoomStatus.Ready -> VmlsRoomState.READY
    }

    /** Decision 22's words for why a room stopped; the exits are decision 23's. */
    private fun reasonOf(room: VmlsRoom): String? = when (val stop = room.stop) {
        null -> if (room.status == RoomStatus.Limited) LIMITED_WORDS + if (room.role == VmlsRole.KEEPER && heldNow(room.persona, room.session)) LIMITED_HELD else "" else null
        is RoomStop.Recovery -> "This room stopped sending: it needs a recovery this app cannot make yet (${stop.reason})."
        is RoomStop.Unknown -> "This room stopped sending on an event this app does not know (${stop.event})."
        RoomStop.KeyCompromise -> "This room stopped sending: this phone's MLS device may be compromised (${engines[room.persona]?.device?.device?.let(::shortHex) ?: "this device"})."
        RoomStop.Removed -> "You were removed. The room is read-only."
        RoomStop.JoinLapsed -> "The invitation lapsed. Ask the keeper for a new link."
    }

    override fun createRoom(persona: String, box: String, name: String) = act(persona) { p ->
        val room = create(p, box, name.trim())
        _state.update { it.copy(notice = "${room.name} is ready on ${store.route(p, box)?.boxName ?: "your box"}.") }
        publishRooms()
    }

    override fun say(persona: String, session: String, text: String) {
        if (text.isBlank()) return
        scope.launch(begun(persona)) {
            try { send(persona, session, text) } catch (cancelled: CancellationException) { throw cancelled } catch (error: Exception) {
                _state.update { it.copy(error = describe(error)) }
            }
        }
    }

    override suspend fun inviteLink(persona: String, session: String, base: String, relays: List<String>): String = try {
        check(store.room(persona, session)?.closing == null) { "This room is closing." }
        invite(persona, session, base, relays).also { publishRooms() }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        _state.update { it.copy(error = describe(error)) }
        throw error
    }

    override fun retireInvite(persona: String, session: String) = act(persona) { p -> retire(p, session); publishRooms() }

    override fun removeMember(persona: String, session: String, leaf: String) = act(persona) { p -> removing(p, session, leaf) }

    override fun removePerson(persona: String, session: String, identity: String) = act(persona) { p -> removing(p, session, identity, person = true) }

    override fun removeCompromised(persona: String, signer: ParticipantSigner?, session: String, target: String, person: Boolean) =
        act(persona) { p -> removing(p, session, target, person, compromised = checkNotNull(signer?.takeIf { it.pubkey == p }) { NO_SIGNER }) }

    override fun retryRemoval(persona: String, key: String) = act(persona) { p -> retrying(p, key) }

    /**
     * [retryRemoval], awaited: a Remove the engine refused for good ([VmlsMlsState.FAILED])
     * is made pending again, and the rounds propose it afresh.
     */
    internal suspend fun retrying(persona: String, key: String): Unit = rounding.withLock {
        val stored = journal(persona)?.get(key) ?: throw IllegalStateException("That removal is no longer kept on this phone.")
        val next = try {
            removalDecode(stored).use {
                check(it.mls() == VmlsMlsState.FAILED) { "That Remove has not stopped." }
                it.setMls(VmlsMlsState.PENDING)
                it.encode()
            }
        } catch (refused: VmlsException) {
            throw IllegalStateException("The engine refused that removal (${refused.message}).")
        }
        check(keepRemoval(persona, key, next)) { "The removal could not be recorded. Try again shortly." }
        publishRooms()
    }

    /**
     * [removeMember] or [removePerson], awaited: the removal is opened by the
     * engine from the live session, journalled and witnessed in the vault,
     * and then driven by the rounds until every component is done (P3-05b).
     *
     * With [compromised], the keeper's signer, the device is taken as
     * compromised ([removeCompromised]): the intent is recorded with the
     * removal in one witnessed write, which holds the room's sends and joins
     * here; the grants are revoked at once by that signer, without the grace
     * and whatever other room holds them; and the Remove is proposed, with
     * neither waiting on the other. [propose] false leaves the Remove to the
     * next round (a lab hook, so the revocation is seen alone: M05).
     */
    internal suspend fun removing(
        persona: String, session: String, target: String, person: Boolean = false,
        compromised: ParticipantSigner? = null, propose: Boolean = true, memberRequest: Boolean = false,
    ): Unit = rounding.withLock {
        check(compromised == null || compromised.pubkey == persona) { "Only the room's keeper removes members." }
        val engine = engine(persona) ?: throw IllegalStateException("This account cannot hold a VMLS room yet.")
        val stored = store.room(persona, session) ?: throw IllegalStateException("This room is no longer kept on this phone.")
        check(stored.closing == null) { "This room is closing." }
        val room = synchronized(this) { live[key(persona, session)] } ?: seed(engine, stored) ?: throw IllegalStateException("This room waits for this account's vault.")
        val member = room.role == VmlsRole.GUEST
        check(!member || (memberRequest && !person && room.members[target]?.identity == persona && room.members[target]?.device != ownDevice(persona))) {
            "A member can request removal only of another of their own devices."
        }
        check(room.canSend) { "This room cannot change now. Try again shortly." }
        val devices = if (person) room.members.values.filter { it.identity == target }.map { it.device } else listOfNotNull(room.members[target]?.device)
        check(devices.isNotEmpty()) { "That member is not in the room." }
        val key = VmlsMembership.key(session, target)
        // Removals of rooms no longer kept here, whose drop could not forget them, are forgotten first: they hold places.
        journal(persona)?.keys?.map(VmlsMembership::session)?.distinct()?.filter { store.room(persona, it) == null }?.forEach { gone ->
            vault.forgetRemovals(vault.sessionContext(PRINCIPAL, persona), gone)
            synchronized(this) { journals.remove(persona); this@VmlsRuntime.compromised.remove(persona) }
        }
        val journal = journal(persona) ?: throw IllegalStateException("This room waits for this account's vault.")
        // A removal whose Remove is committed is done with as a journal entry: a person let in again is removed
        // afresh, and when the journal is full the oldest such entry makes room. Its grant's revocation goes on
        // regardless, in the ledger (D1 R2).
        val committed = journal.filterValues(::mlsCommitted).keys
        val stopped = journal[key]?.let(::mlsFailed) == true
        if ((compromised != null || stopped) && key in journal && key !in committed) {
            // A removal under way, now taken as compromised: marked so, and its grants revoked at once. One the engine
            // refused for good and asked for again is made pending, as its retry would be.
            val bytes = if (stopped) pending(journal.getValue(key)) else journal.getValue(key)
            check(keepRemoval(persona, key, bytes, compromised = if (compromised != null) true else null)) { "The removal could not be recorded. Try again shortly." }
            removeThenRevoke(compromised, persona, key) { save(advanceRemovals(engine, room)) }
            return@withLock
        }
        check(key !in journal || key in committed) { "That removal is already under way." }
        if (key !in journal && journal.size >= MlsVault.MAX_REMOVALS) {
            val oldest = committed.firstOrNull() ?: throw IllegalStateException("Too many removals are under way. Try again once one finishes.")
            check(vault.forgetRemoval(vault.sessionContext(PRINCIPAL, persona), oldest) is VaultResult.Ok) { "The removal could not be recorded. Try again shortly." }
            synchronized(this) { journals.remove(persona); this@VmlsRuntime.compromised.remove(persona) }
        }
        val grants = if (member) devices.map { VmlsMembership.memberGrant(room.box, it) } else VmlsMembership.grants(persona, room.box, devices, ledger.all())
        val opened = try {
            engine.host.readback(persona, session.hexToBytes()) { s, _ ->
                val refs = grants.map { VmlsGrantRef(it.box.hexToBytes(), it.ref.hexToBytes(), it.keeper) }
                val removal = if (person) removalPerson(s.inner, target.hexToBytes(), refs) else removalDevice(s.inner, target.hexToBytes(), refs)
                removal.use { it.encode() }
            }
        } catch (refused: VmlsException) {
            throw IllegalStateException("The engine refused that removal (${refused.message}).")
        }
        val bytes = (opened as? Hosted.Released)?.value ?: throw IllegalStateException("This room cannot change now. Try again shortly.")
        check(keepRemoval(persona, key, bytes, compromised = compromised != null || memberRequest)) { "The removal could not be recorded. Try again shortly." }
        // The Remove first, so it never waits on the box's answers to the revocations (decision 6).
        removeThenRevoke(compromised, persona, key) { if (propose) save(advanceRemovals(engine, room)) else publishRooms() }
    }

    /**
     * [remove], then [revokeNow] by [compromised] if it is set: also when
     * [remove] fails, so a Remove that cannot be proposed now does not hold
     * the revocations back (re-check L2). Not when cancelled.
     */
    private suspend fun removeThenRevoke(compromised: ParticipantSigner?, persona: String, key: String, remove: suspend () -> Unit) {
        try {
            remove()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failed: Exception) {
            if (compromised != null) revokeNow(compromised, persona, key)
            throw failed
        }
        if (compromised != null) revokeNow(compromised, persona, key)
    }

    override suspend fun removalPlan(persona: String, session: String, target: String, person: Boolean, compromised: Boolean): VmlsRemovalPlan? = try {
        rounding.withLock {
            val engine = engine(persona) ?: return@withLock null
            val stored = store.room(persona, session) ?: return@withLock null
            val room = synchronized(this) { live[key(persona, session)] } ?: seed(engine, stored) ?: return@withLock null
            val devices = if (person) room.members.values.filter { it.identity == target }.map { it.device } else listOfNotNull(room.members[target]?.device)
            val records = ledger.all()
            val listed = VmlsMembership.grants(persona, room.box, devices, records).associateBy { it.device }
            val others = store.rooms().filter { it.persona == persona && it.box == room.box && it.session != session && it.closing == null && !it.ended }
            VmlsRemovalPlan(devices.distinct().map { device ->
                val keeping = others.filter { other ->
                    val read = synchronized(this) { live[key(persona, other.session)] } ?: seed(engine, other) ?: return@withLock null
                    read.members.values.any { it.device == device }
                }.map { it.name }
                val grant = listed[device]
                VmlsPlannedDevice(shortHex(device), when {
                    grant == null -> "No grant of yours at this box."
                    !grant.keeper -> "Its grant at this box is not yours to revoke."
                    compromised && quiet.get() -> "Its grant at this box is revoked once the Tor-only room is closed."
                    compromised && keeping.isNotEmpty() -> "Its grant at this box is revoked now, which also ends its box access for ${keeping.joinToString()}."
                    compromised -> "Its grant at this box is revoked now."
                    keeping.isNotEmpty() -> "Its grant at this box stays live: it is also in ${keeping.joinToString()}."
                    else -> "Its grant at this box is revoked after the grace, unless another room here takes it first."
                })
            })
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    /**
     * An Update before it is due, deposited by the next round: the
     * two-device lab's racing commit (P3-03b-3). The app updates only on
     * `UpdateDue`. Lab hook: only androidTest calls it.
     */
    internal suspend fun updating(persona: String, session: String): Unit = rounding.withLock {
        val engine = engine(persona) ?: throw IllegalStateException("This account cannot hold a VMLS room yet.")
        val stored = store.room(persona, session) ?: throw IllegalStateException("This room is no longer kept on this phone.")
        val room = synchronized(this) { live[key(persona, session)] } ?: seed(engine, stored) ?: throw IllegalStateException("This room waits for this account's vault.")
        check(room.canSend && !room.sending) { "This room cannot change now. Try again shortly." }
        check(save(update(room)).sending) { "The engine made no Update." }
    }

    override fun leave(persona: String, session: String) = act(persona) { p -> leaving(p, session) }

    /** [leave], awaited: the session is dropped now if the vault's witness confirms it, otherwise by the rounds. */
    internal suspend fun leaving(persona: String, session: String): Unit = rounding.withLock {
        val stored = store.room(persona, session) ?: return@withLock
        check(stored.role == VmlsRole.GUEST) { "The keeper closes the room instead." }
        store.update(persona, session) { it.copy(closing = Closing.DROPPING) }
        eraseHistory(persona, session)
        engine(persona)?.let { dropped(it, store.room(persona, session) ?: return@withLock) }
        publishRooms()
    }

    override fun forgetRoom(persona: String, session: String) = act(persona) { p ->
        rounding.withLock {
            val stored = store.room(p, session) ?: return@withLock
            check(stored.ended || synchronized(this) { live[key(p, session)]?.ended } == true) { "Only a room that ended is forgotten; leave or close it instead." }
            // Forgetting revokes nothing: a keeper's guests would keep their grants at the box (D1 R1).
            check(stored.role != VmlsRole.KEEPER) { "A keeper closes its room, which revokes its guests' grants." }
            store.update(p, session) { it.copy(closing = Closing.DROPPING) }
            eraseHistory(p, session)
            engine(p)?.let { dropped(it, store.room(p, session) ?: return@withLock) }
            publishRooms()
        }
    }

    override fun close(persona: String, signer: ParticipantSigner?, session: String, force: Boolean) =
        act(persona) { p -> closing(checkNotNull(signer?.takeIf { it.pubkey == p }) { NO_SIGNER }, session, force) }

    /**
     * [close], awaited (decision 24): the link is retired and its pending
     * joins forgotten; each guest grant the keeper holds at this box, for a
     * device in none of the keeper's other rooms there, is revoked, the box
     * confirming each; then the session is dropped and the room forgotten.
     * A revocation the box does not confirm leaves the room closing: closing
     * again retries it, and [force] finishes without it: later foreground
     * passes keep trying it ([revokeCompromised]) until the box takes it or
     * the grant lapses.
     */
    internal suspend fun closing(signer: ParticipantSigner, session: String, force: Boolean = false): Unit = rounding.withLock {
        val persona = signer.pubkey
        val stored = store.room(persona, session) ?: return@withLock
        check(stored.role == VmlsRole.KEEPER) { "A guest leaves instead." }
        val engine = engine(persona) ?: throw IllegalStateException("This account cannot hold a VMLS room yet.")
        if (stored.closing != Closing.DROPPING) {
            check(!quiet.get()) { "Close the Tor-only room first: box traffic is paused while it is open." }
            val route = store.route(persona, stored.box) ?: throw IllegalStateException("This room's box is not paired.")
            // The devices the persona's other rooms on this box still need, read before anything changes: a room whose
            // members cannot be read now stops the close, rather than have its guests revoked.
            val elsewhere = devicesOn(engine, persona, stored.box, except = session)
            if (stored.closing == null) {
                store.update(persona, session) { it.invited(null).copy(closing = Closing.REVOKING) }
                synchronized(this) { live.remove(key(persona, session)) }
                closePrompts(session)
                invites.forget(persona, session)
                linksChanged.update { it + 1 }
                publishRooms()
            }
            // A failed local reset must not postpone the remote revocations.
            // The dropping marker survives until a reset succeeds.
            try { eraseHistory(persona, session) }
            catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { }
            // Every guest grant this keeper issued at the box that has not lapsed by both the box's clock and the phone's: its members', its
            // pending joins' and any it removed earlier (a removed member's grant outlives its leaf).
            val boxNow = boxClock(route) ?: now()
            ledger.prune(boxNow, now())
            val revoke = ledger.all()
                .filter { it.box == stored.box && it.state != VmlsGrantState.REVOKED && it.issuer == persona && it.persona != persona }
                .map { it.device }.toSet() - elsewhere - setOfNotNull(ownDevice(persona))
            var unconfirmed = 0
            for (device in revoke) {
                val revocation = ledger.revoke(stored.box, device) ?: continue
                try {
                    publish(route, signer, listOf(revocation))
                    ledger.revoked(stored.box, device, revocation)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    unconfirmed++
                }
            }
            if (unconfirmed > 0 && !force) throw IllegalStateException(
                "${route.boxName} did not confirm $unconfirmed revocation${if (unconfirmed == 1) "" else "s"}. Close again to retry, or finish without them.",
            )
            store.update(persona, session) { it.copy(closing = Closing.DROPPING) }
        }
        eraseHistory(persona, session)
        dropped(engine, store.room(persona, session) ?: return@withLock)
        publishRooms()
    }

    /**
     * Drops [room]'s session from the vault's witnessed manifest, then
     * forgets the room. Held, it is dropped by a later pass.
     */
    private suspend fun dropped(engine: Engine, room: VmlsRoom) {
        when (engine.host.drop(room.persona, room.session.hexToBytes())) {
            // Fenced: this installation's vault is superseded, and the session with it.
            is Hosted.Released, Hosted.Unknown, is Hosted.Fenced -> {
                // Its removals go with it; one that cannot be forgotten now waits for the room's next drop or a later close.
                if (journal(room.persona)?.keys?.any { VmlsMembership.session(it) == room.session } == true) {
                    vault.forgetRemovals(vault.sessionContext(PRINCIPAL, room.persona), room.session)
                    synchronized(this) { journals.remove(room.persona); compromised.remove(room.persona) }
                }
                forgotten(room.persona, room.session)
            }
            Hosted.Held -> Unit
        }
    }

    /** Called under rounding, after the closing marker is durable. */
    private fun eraseHistory(persona: String, session: String) {
        synchronized(this) {
            live.remove(key(persona, session))
            received.remove(key(persona, session))
            chat.remove(key(persona, session))
        }
        publishRooms()
        historyStorage?.invoke(persona, session)?.reset()
    }

    private fun forgotten(persona: String, session: String) {
        store.forget(persona, session)
        invites.link(persona, session)?.let { invites.forget(persona, session) }
        publishRooms()
    }

    /** The sessions the vault witnesses for [persona], or null while it cannot say: the lab's view of the sweep. Lab hook: only androidTest calls it. */
    internal suspend fun witnessed(persona: String): Set<String>? = rounding.withLock {
        val engine = engine(persona) ?: return@withLock null
        (engine.host.sessions(persona) as? Hosted.Released)?.value?.keys
    }

    /**
     * Sessions the vault witnesses for [persona] that no room names: a create
     * or join the witness held after its session was staged. Dropped.
     */
    private suspend fun sweep(engine: Engine, persona: String) {
        val held = (engine.host.sessions(persona) as? Hosted.Released)?.value?.keys ?: return
        val named = store.rooms().filter { it.persona == persona }.mapTo(HashSet()) { it.session }
        for (orphan in held - named) {
            val profile = engine.host.step(persona, orphan.hexToBytes()) { s -> EngineStep(null, s.inner.profile()) }
            // An invitation adoption may have been witnessed with its ACK
            // lost before the room-store write. Retain its original session
            // so re-import follows the protected context association.
            if ((profile as? Hosted.Released)?.value in setOf(VmlsGroupProfile.INVITATION1, VmlsGroupProfile.INVITATION_ADMINS2)) continue
            engine.host.drop(persona, orphan.hexToBytes())
        }
    }

    // ---- invitations (decisions 17 and 18) ----

    private val gate = VmlsConsentGate()
    private val _joinAsk = MutableStateFlow<VmlsJoinAsk?>(null)
    override val joinAsk: StateFlow<VmlsJoinAsk?> = _joinAsk.asStateFlow()

    /** Requests waiting on the keeper, oldest first, by request id, with when each was asked. */
    /** [at] is when the guest began waiting; [invite] the link it asked over. */
    private class Asked(val ask: VmlsJoinAsk, val request: VmlsJoinRequest, val at: Long, val invite: String)

    /** Requests opened per link in the current window: a flood is turned away before each is decrypted. */
    private val opened = HashMap<String, Pair<Long, Int>>()

    private fun admitted(session: String): Boolean = synchronized(this) {
        val (start, count) = opened[session]?.takeIf { now() - it.first < OPEN_WINDOW_SECONDS } ?: (now() to 0)
        (count < MAX_OPENED).also { opened[session] = start to count + 1 }
    }

    /** When each pending join, by its request id, was last answered again. */
    private val reanswered = HashMap<String, Long>()

    /** Each persona's own MLS device, read once: a request from it is never asked about. */
    private val ownDevices = HashMap<String, String>()

    /** Closes [session]'s prompts: its link was replaced or retired (decision 18). */
    private fun closePrompts(session: String) {
        val closed = synchronized(this) {
            asks.values.filter { it.ask.session == session }.also { gone ->
                gone.forEach { asks.remove(it.ask.requestId) }
                _joinAsk.value = asks.values.firstOrNull()?.ask
            }
        }
        closed.forEach { gate.answered(session, it.ask.requestId) }
    }
    private val asks = LinkedHashMap<String, Asked>()
    private val linksChanged = MutableStateFlow(0)

    /**
     * The keeper's new link for [persona]'s room [session], answered over
     * [relays]: the URL to share, at [base]. An earlier link is retired by it
     * (a new link asks every device afresh).
     */
    suspend fun invite(persona: String, session: String, base: String, relays: List<String>): String = rounding.withLock {
        invitationAccess.requirePublicRelay()
        // A held or fenced keeper offers no link: its guest would wait for a Welcome that cannot come (D1 R3).
        need(persona)?.let { throw IllegalStateException(it) }
        val room = room(persona, session) ?: throw IllegalStateException("This room is no longer kept on this phone.")
        check(room.role == VmlsRole.KEEPER && room.canSend) { "Only the room's keeper invites, while the room is working." }
        val host = createRoomInvitation()
        try {
            val id = deriveInvitationId(host.invitation)
            val earlier = invites.link(persona, session)
            // Joins admitted over the earlier link are still awaited.
            invites.put(VmlsLink(persona, session, host.invitation.bearer.toHex(), host.inviterSecretKey.toHex(), relays, earlier?.joins.orEmpty()))
            store.update(persona, session) { it.invited(id) } ?: throw IllegalStateException("This room is no longer kept on this phone.")
            synchronized(this) { live[key(persona, session)]?.let { live[key(persona, session)] = it.invited(id) } }
            closePrompts(session)
            linksChanged.update { it + 1 }
            encodeVmlsInvitationUrl(base, host.invitation, room.box, relays)
        } finally {
            host.inviterSecretKey.fill(0)
        }
    }

    /** Retires [persona]'s room [session]'s link: no more prompts. Joins it admitted are still added. */
    suspend fun retire(persona: String, session: String): Unit = rounding.withLock {
        store.update(persona, session) { it.invited(null) }
        synchronized(this) { live[key(persona, session)]?.let { live[key(persona, session)] = it.invited(null) } }
        invites.link(persona, session)?.takeIf { it.joins.isEmpty() }?.let { invites.forget(persona, session) }
        closePrompts(session)
        linksChanged.update { it + 1 }
    }

    override suspend fun serveInvites(persona: String?) {
        if (persona == null || invitationAccess.privateGroups) return
        // No relay is kept open while a Tor-only room is (C7): the subscriptions close and reopen after it.
        val quietNow = flow { while (true) { emit(quiet.get()); delay(QUIET_CHECK_MILLIS) } }.distinctUntilChanged()
        combine(linksChanged, quietNow) { _, isQuiet -> isQuiet }.collectLatest { isQuiet ->
            if (isQuiet) return@collectLatest
            val serving = invites.links().filter { link ->
                link.persona == persona && store.room(persona, link.session)?.invite == idOf(link)
            }
            if (serving.isEmpty()) return@collectLatest
            coroutineScope {
                for (link in serving) launch {
                    val invitation = invitationOf(link)
                    carriers(link.relays).use { carrier ->
                        carrier.subscribe(listOf(Filter(
                            kinds = listOf(KIND_INVITATION_REQUEST),
                            tags = mapOf("#d" to listOf(deriveInvitationId(invitation)), "#p" to listOf(invitation.canonicalInviter)),
                        ))).collect { event ->
                            try { asked(link, invitation, event, carrier) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { }
                        }
                    }
                }
                // A prompt left unanswered lapses with the guest's wait.
                launch { while (true) { delay(LAPSE_CHECK_MILLIS); lapse() } }
            }
        }
    }

    /** A request over [link]: asked of the keeper only if the gate lets it through (decision 18). */
    private suspend fun asked(link: VmlsLink, invitation: RoomInvitation, event: NostrEvent, carrier: VmlsCarrier) {
        if (quiet.get()) return
        // A request already seen, or one over a link asked too often of late, is turned away before it is opened.
        if (gate.spent(event.id.lowercase()) || !admitted(link.session)) return
        // A held or fenced keeper neither asks nor answers (D1 R3): the request is left unspent, so the guest's next ask is heard.
        // After the cheap flood checks, as this one reads the vault.
        if (need(link.persona) != null) return
        val key = link.key.hexToBytes()
        val request = try { decodeVmlsJoinRequest(event, invitation, key, now()) } finally { key.fill(0) } ?: return
        if (request.device == ownDevice(link.persona)) return
        // Admitted over this link and not added yet, the device asks again when its answer was lost: answered again,
        // unasked, at most once a minute, and only once the box took its grant. Whoever holds the link, a copy of the
        // guest's credential and its rendezvous public key learns the room's name, the keeper's rendezvous key and the
        // counter this way, as the guest did; the introduction still needs the guest's rendezvous secret.
        val current = invites.link(link.persona, link.session) ?: return
        current.joins.firstOrNull { it.device == request.device && it.deadline > now() }?.let { join ->
            gate.spend(request.requestId)
            if (join.guest != request.persona || join.rendezvous != request.rendezvous) return
            val room = store.room(link.persona, link.session)?.takeIf { it.invite == deriveInvitationId(invitation) } ?: return
            val granted = ledger.get(room.box, join.device)?.takeIf { it.state == VmlsGrantState.ACTIVE && it.persona == join.guest && it.expiration > now() }
            if (granted == null) return
            val due = synchronized(this) {
                reanswered.values.removeAll { now() - it > JOIN_DEADLINE_SECONDS }
                val last = reanswered[join.requestId] ?: 0
                (now() - last >= REANSWER_SECONDS).also { if (it) reanswered[join.requestId] = now() }
            }
            if (!due) return
            val rz = rendezvousKey(link.persona) ?: return
            val again = VmlsJoinAnswer.Admitted(request.requestId, link.persona, rz, join.counter, room.box, room.name)
            val linkKey = current.key.hexToBytes()
            try { carrier.publish(encodeVmlsJoinAnswer(invitation, linkKey, request.requester, again, now())) } finally { linkKey.fill(0) }
            return
        }
        // The guest stopped waiting: no prompt for a request no one awaits.
        if (now() - request.since >= VMLS_JOIN_WAIT_SECONDS) return
        val id = deriveInvitationId(invitation)
        val verdict = gate.offer(store, link.persona, link.session, id, request.requestId, request.device, now())
        if (verdict != VmlsConsentGate.Verdict.Ask) return
        try {
            val room = store.room(link.persona, link.session) ?: return gate.answered(link.session, request.requestId)
            val boxName = store.route(link.persona, room.box)?.boxName ?: "your box"
            val ask = VmlsJoinAsk(link.persona, link.session, room.name, room.box, boxName, request.persona, request.device, request.requestId)
            synchronized(this) { asks[request.requestId] = Asked(ask, request, request.since, id); _joinAsk.value = asks.values.first().ask }
        } catch (error: Exception) {
            // Not shown, so the room's prompt is not held open, and the device may be asked about again.
            gate.answered(link.session, request.requestId)
            runCatching { store.update(link.persona, link.session) { it.copy(asked = it.asked - request.device) } }
            throw error
        }
    }

    private suspend fun ownDevice(persona: String): String? = synchronized(this) { ownDevices[persona] }
        ?: (vault.device(vault.sessionContext(PRINCIPAL, persona)) as? VaultResult.Ok)?.value?.device?.also { synchronized(this) { ownDevices[persona] = it } }

    private fun lapse() {
        val lapsed = synchronized(this) {
            val gone = asks.values.filter { now() - it.at >= VMLS_JOIN_WAIT_SECONDS }
            gone.forEach { asks.remove(it.ask.requestId) }
            _joinAsk.value = asks.values.firstOrNull()?.ask
            gone
        }
        lapsed.forEach { gate.answered(it.ask.session, it.ask.requestId) }
    }

    override fun admit(signer: ParticipantSigner, ask: VmlsJoinAsk, approve: Boolean) = act(ask.persona) { admitting(signer, ask, approve) }

    /**
     * [admit], awaited. Approved: the guest's device is granted at the box,
     * dated by its clock, before the guest is answered with the keeper's
     * rendezvous key and a fresh counter; its capability is then awaited by
     * the rounds, which add it.
     */
    internal suspend fun admitting(signer: ParticipantSigner, ask: VmlsJoinAsk, approve: Boolean) {
        invitationAccess.requirePublicRelay()
        val asked = synchronized(this) { asks.remove(ask.requestId).also { _joinAsk.value = asks.values.firstOrNull()?.ask } }
            ?: throw IllegalStateException("This request has lapsed.")
        try {
            check(now() - asked.at < VMLS_JOIN_WAIT_SECONDS) { "This request has lapsed." }
            check(signer.pubkey == ask.persona) { "Sign in as the room's keeper to answer." }
            check(!quiet.get()) { "Close the Tor-only room first: box traffic is paused while it is open." }
            val link = invites.link(ask.persona, ask.session) ?: throw IllegalStateException("This room's link was retired.")
            val invitation = invitationOf(link)
            // Answered over the link it was asked over, or not at all: a replaced link's guest listens on the old one.
            check(deriveInvitationId(invitation) == asked.invite) { "This request came over a link since replaced." }
            val room = store.room(ask.persona, ask.session)?.takeIf { it.invite == asked.invite }
                ?: throw IllegalStateException("This room's link was retired.")
            val request = asked.request
            val key = link.key.hexToBytes()
            try {
                carriers(link.relays).use { carrier ->
                    if (!approve) {
                        carrier.publish(encodeVmlsJoinAnswer(invitation, key, request.requester, VmlsJoinAnswer.Declined(request.requestId), now()))
                        return
                    }
                    check(room.canSend) { "This room cannot add anyone now." }
                    // No grant is signed while the vault is held or fenced (D1 R3); the device may be asked about again.
                    need(ask.persona)?.let { why ->
                        runCatching { store.update(ask.persona, ask.session) { it.copy(asked = it.asked - request.device) } }
                        throw IllegalStateException(why)
                    }
                    val route = store.route(ask.persona, room.box) ?: throw IllegalStateException("This room's box is not paired.")
                    val rz = rendezvousKey(ask.persona) ?: throw IllegalStateException("This account has no rendezvous key.")
                    val counter = random.nextLong() ushr 11
                    val answer = VmlsJoinAnswer.Admitted(request.requestId, ask.persona, rz, counter, room.box, room.name)
                    // The pending join is kept first, so a guest granted is always one the rounds wait for, and one
                    // whose answer is lost is answered again when it asks again (the gate asks no device twice).
                    val at = now()
                    val pending = VmlsPendingJoin(request.requestId, request.persona, request.device, request.rendezvous, counter, at + JOIN_DEADLINE_SECONDS)
                    var earlier: VmlsPendingJoin? = null
                    invites.update(ask.persona, ask.session) { stored ->
                        earlier = stored.joins.firstOrNull { it.device == request.device }
                        val kept = stored.joins.filter { it.deadline > at && it.device != request.device }
                        check(kept.size < VmlsLink.MAX_JOINS) { "Too many guests are still joining this room. Try again once they have." }
                        stored.with(kept + pending)
                    } ?: throw IllegalStateException("This room's link was retired.")
                    // The guest's device is granted before it is answered: its capability goes to the box at once.
                    try {
                        val boxNow = boxClock(route) ?: now()
                        ledger.prune(boxNow, now())
                        val plan = ledger.plan(signer, request.persona, room.box, request.device, boxNow, now())
                        // Admitted again: the record just stored carries no removal, so the keeper keeps this device. It is
                        // marked until the box takes it, so a failed publish is sent again by the rounds (P3-03b-3d).
                        ledger.record(VmlsGrantRecord(room.box, plan, unconfirmed = true), now())
                        publish(route, signer, listOf(plan.active))
                        ledger.confirmed(room.box, request.device)
                    } catch (failure: Exception) {
                        // Not granted: no join is awaited (an earlier one is kept), and the device may be asked about again.
                        runCatching {
                            invites.update(ask.persona, ask.session) { stored ->
                                stored.with(stored.joins.filterNot { it.requestId == pending.requestId } + listOfNotNull(earlier))
                            }
                        }
                        runCatching { store.update(ask.persona, ask.session) { it.copy(asked = it.asked - request.device) } }
                        throw failure
                    }
                    check(carrier.publish(encodeVmlsJoinAnswer(invitation, key, request.requester, answer, now()))) {
                        "The guest could not be answered: no relay took the answer. It is answered again when it asks again."
                    }
                }
            } finally {
                key.fill(0)
            }
        } finally {
            gate.answered(ask.session, ask.requestId)
        }
    }

    /**
     * The keeper's rounds: each admitted guest's capability, fetched from its
     * introduction mailbox, checked, its package registered, and added
     * (decisions 12 and 13). One commit at a time; the Welcome follows.
     */
    private suspend fun addJoins(engine: Engine, route: VmlsBoxRoute, room: VmlsRoom): VmlsRoom {
        val link = invites.link(room.persona, room.session) ?: return room
        val at = now()
        if (link.joins.any { it.deadline <= at }) invites.update(room.persona, room.session) { it.with(it.joins.filter { j -> j.deadline > at }) }
        forgetSpent(room)
        var current = room
        for (join in link.joins.filter { it.deadline > at }) {
            if (!current.canSend || current.sending) break
            val introduction = try {
                engine.join.introduction(room.persona, join.rendezvous.hexToBytes(), join.counter, at)
            } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { continue }
            introduction.use { intro ->
                val client = client(engine, route)
                val page = (client.fetch(listOf(intro.mailbox())) as? BoxAnswer.Ok) ?: return@use
                val boxNow = page.serverTime ?: at
                for (record in page.value.records) {
                    val item = AckItem(record.mailbox, record.receipt)
                    // One that does not open, or another device's: dropped. One the box would not keep by its clock
                    // (or the phone's, when the box gave none) is left there: the clocks may agree later, and it lapses.
                    val opened = try { intro.openCapability(engine.sessions.platform, now().toULong(), record.envelope) } catch (_: VmlsException) { null }
                    if (opened == null || !opened.info().device.contentEquals(join.device.hexToBytes())) {
                        opened?.close(); client.ack(listOf(item)); continue
                    }
                    opened.close()
                    val capability = admissible(intro, engine.sessions.platform, record.envelope, join.device.hexToBytes(), boxNow, now()) ?: continue
                    capability.use { cap ->
                        val info = cap.info()
                        val registered = client.registerPackage(info.packageId, info.welcomeMailbox, info.expiresAt.toLong(), VmlsBoxClient.packageCiphertext(info.packageId, info.welcomeMailbox))
                        if (registered !is BoxAnswer.Ok) return@use
                        val added = engine.host.step(room.persona, room.session.hexToBytes()) { s ->
                            try {
                                val step = s.inner.add(now().toULong(), listOf(cap))
                                hostedStep(step).let { EngineStep(it.snapshot, Removal(step.events, null)) }
                            } catch (refused: VmlsException.Engine) {
                                EngineStep(null, Removal(emptyList(), refused.code))
                            }
                        }
                        val outcome = (added as? Hosted.Released)?.value ?: return@use
                        if (outcome.refused in DEFERRED) return@use
                        // Added, or refused for good: the capability is spent either way.
                        client.ack(listOf(item))
                        invites.update(room.persona, room.session) { it.with(it.joins.filterNot { j -> j.requestId == join.requestId }) }
                        forgetSpent(room)
                        if (outcome.refused == null) current = apply(current.committing(), outcome.events)
                    }
                    break
                }
            }
        }
        return current
    }

    /** One join at a time, apart from the page's actions: its wait of up to ten minutes holds none of them. */
    private val joiningLock = Mutex()

    override fun join(signer: ParticipantSigner, url: String, code: String) {
        if (!joiningLock.tryLock()) { _state.update { it.copy(error = "Already asking to join a room.") }; return }
        // Started even on a scope being cancelled, so the lock is always released.
        scope.launch(begun(signer.pubkey), start = CoroutineStart.ATOMIC) {
            try { joinNow(signer, url, code) } finally { joiningLock.unlock() }
        }
    }

    private suspend fun joinNow(signer: ParticipantSigner, url: String, code: String) {
        _state.update { it.copy(error = null, notice = "Asked to join. Waiting up to ten minutes for the keeper…") }
        try {
            val room = joining(signer, url, code)
            _state.update { it.copy(notice = "${room.name}'s keeper let you in: the room joins at the next rounds.") }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            _state.update { it.copy(error = describe(error), notice = null) }
        }
    }

    /** The route to [box], paired by [code] when none is kept, under the page's actions' lock (pairing and forgetting take it too). */
    private suspend fun guestRoute(persona: String, box: String, code: String): VmlsBoxRoute = acting.withLock {
        store.route(persona, box)?.takeIf { it.routeId in link.routeIds() } ?: run {
            val pairing = try { BothyPairing.parse(code.trim(), now()) } catch (error: IllegalArgumentException) {
                throw IllegalStateException("Pair with the room's box first: ask its keeper's box for a pairing code.")
            }
            try {
                // Decision 15: the invite names the box, and the pairing must reach that box.
                check(pairing.linkNodeId == box) { "This pairing code is from another box than the room's." }
                pairedRoute(persona, pairing)
            } finally {
                pairing.pairingSecret.fill(0)
            }
        }
    }

    /**
     * The guest's side of a VMLS link (decisions 15 and 17): this phone's
     * route to the link's box (by the [code] the box shows, unless one is
     * kept), the request, the keeper's answer within ten minutes, and the
     * pending join, whose capability the rounds deposit. The room is stored
     * as joining.
     */
    internal suspend fun joining(signer: ParticipantSigner, url: String, code: String): VmlsRoom {
        invitationAccess.requirePublicRelay()
        val persona = signer.pubkey
        check(!quiet.get()) { "Close the Tor-only room first: box traffic is paused while it is open." }
        need(persona)?.let { throw IllegalStateException(it) }
        val payload = try { decodeVmlsInvitationUrl(url.trim()) } catch (error: JoinUrlException) {
            throw IllegalStateException(error.message ?: "The link is not valid.")
        } ?: throw IllegalStateException("This is not a VMLS room's link.")
        (signer as? Nip55Signer)?.requestPermissions(listOf(AUTH_KIND, LeafBinding.DEVICE_CREDENTIAL_KIND))
        val device = enrolled(persona, signer)
        val credential = device.credential ?: throw IllegalStateException("This phone's MLS device has no credential.")
        val route = guestRoute(persona, payload.box, code)
        val rz = rendezvousKey(persona) ?: throw IllegalStateException("This account has no rendezvous key.")
        val requester = secretKey()
        val sent = HashSet<String>()
        val since = now()
        val answer = try {
            carriers(payload.relays).use { carrier ->
                withTimeoutOrNull(VMLS_JOIN_WAIT_SECONDS * 1000) {
                    coroutineScope {
                        // Listening before the first request: the answer is ephemeral.
                        val answered = async(start = CoroutineStart.UNDISPATCHED) {
                            carrier.subscribe(listOf(Filter(
                                kinds = listOf(KIND_INVITATION_GRANT),
                                tags = mapOf("#d" to listOf(deriveInvitationId(payload.invitation)), "#p" to listOf(Schnorr.publicKeyHex(requester))),
                            ))).mapNotNull { event ->
                                decodeVmlsJoinAnswer(event, payload.invitation, requester, synchronized(sent) { sent.toSet() }, now())
                            }.first()
                        }
                        // Asked again until answered: a request is fresh for 90 s, and both phones must be online.
                        val asking = launch {
                            while (true) {
                                check(!quiet.get()) { "Close the Tor-only room first: box traffic is paused while it is open." }
                                val request = encodeVmlsJoinRequest(payload.invitation, requester, credential, rz, now(), since = minOf(since, now()))
                                synchronized(sent) { sent += request.id }
                                carrier.publish(request)
                                delay(REQUEST_REPEAT_MILLIS)
                            }
                        }
                        answered.await().also { asking.cancel() }
                    }
                }
            }
        } finally {
            requester.fill(0)
        } ?: throw IllegalStateException("The keeper did not answer within ten minutes. Ask them to look, then try again.")
        val admitted = answer as? VmlsJoinAnswer.Admitted ?: throw IllegalStateException("The keeper did not let this device in.")
        check(admitted.box == payload.box) { "The keeper's answer names another box than the link." }
        return rounding.withLock {
            // Forgotten while the keeper answered: the join would reach no box.
            check(store.route(persona, payload.box)?.routeId == route.routeId) { "This phone's pairing with the room's box was removed. Pair again and ask again." }
            val engine = engine(persona) ?: throw IllegalStateException("This account cannot hold a VMLS room yet.")
            val at = now()
            val binding = binding(engine.device, payload.box, at)
            // Bothy keeps a package at most seven days by its own clock, and the keeper opens it only inside its binding.
            val boxNow = boxClock(route) ?: at
            val expiresAt = minOf(boxNow + CAPABILITY_SECONDS, binding.expiresAt.toLong() - CAPABILITY_MARGIN_SECONDS)
            val hosted = engine.join.requestJoin(engine.host, persona, binding, admitted.rendezvous.hexToBytes(), admitted.counter, expiresAt, at)
            if (hosted !is Hosted.Released) throw IllegalStateException(
                if (hosted is Hosted.Held) "Your box has not confirmed this account's vault yet. Ask to join again shortly." else "This account's vault refused the join.",
            )
            val session = hosted.value.snapshot?.session ?: throw IllegalStateException("The engine made no session.")
            VmlsRoom(persona, session.toHex(), admitted.name, payload.box, VmlsRole.GUEST, joined = false, keeperIdentity = admitted.keeper).also { store.put(it) }
        }
    }

    private fun idOf(link: VmlsLink) = deriveInvitationId(invitationOf(link))

    /** A retired link with no join left to add: its keys are kept no longer. */
    private fun forgetSpent(room: VmlsRoom) {
        val link = invites.link(room.persona, room.session) ?: return
        if (link.joins.isEmpty() && store.room(room.persona, room.session)?.invite != idOf(link)) invites.forget(room.persona, room.session)
    }

    private fun invitationOf(link: VmlsLink): RoomInvitation {
        val key = link.key.hexToBytes()
        try { return RoomInvitation(link.bearer.hexToBytes(), Schnorr.publicKeyHex(key)) } finally { key.fill(0) }
    }

    private fun secretKey(): ByteArray {
        while (true) { val k = ByteArray(32).also(random::nextBytes); if (runCatching { Schnorr.publicKey(k) }.isSuccess) return k; k.fill(0) }
    }

    // ---- driving ----

    private suspend fun drive(engine: Engine, route: VmlsBoxRoute, stored: VmlsRoom) {
        val persona = stored.persona
        val session = stored.session.hexToBytes()
        val driven = driver(engine, route)
        var room = synchronized(this) { live[key(persona, stored.session)] } ?: seed(engine, stored) ?: return
        val round = try {
            var due = false
            val result = driven.events.collectRound(
                run = { driven.driver.round(persona, session, now()) },
                persist = { events ->
                    val (saved, updateDue) = persistEvents(room, events)
                    room = saved
                    due = updateDue
                },
            )
            if (due) room = update(room)
            result
        } catch (fault: Exception) {
            // Reread the authoritative phase on the next pass.
            synchronized(this) { live.remove(key(persona, stored.session)) }
            throw fault
        }
        when (round) {
            is Round.Done -> {
                // Welcome reports Joined and UpdateDue, but not MemberAdded for
                // peers already in the group. Reconcile only the live roster;
                // a full seed would clear in-flight removal and commit state.
                val peers = try {
                    (engine.host.step(persona, session) { s ->
                        EngineStep(null, roomMembers(s.inner.members()))
                    } as? Hosted.Released)?.value
                } catch (_: VmlsException) { null }
                if (peers != null) room = room.withNativeMembers(peers)
                room = room.settled(round.limited)
            }
            // The phase moved under the round: the engine's word is taken again.
            is Round.Stopped, is Round.Fenced -> room = seed(engine, room) ?: room
            else -> Unit
        }
        if (room.canSend && round is Round.Done) {
            if (room.role == VmlsRole.KEEPER) room = removeDue(engine, room)
            room = advanceRemovals(engine, room)
            // No one is let in while a compromised device may still read the epoch that admits them.
            if (room.role == VmlsRole.KEEPER && !held(persona, stored.session)) room = addJoins(engine, route, room)
        }
        save(room)
    }

    /** Applies a step's events to [room], keeps its messages and runs its actions; saves it. */
    private suspend fun apply(room: VmlsRoom, events: List<Any>): VmlsRoom {
        val (saved, due) = persistEvents(room, events)
        return if (due) update(saved) else saved
    }

    private fun persistEvents(room: VmlsRoom, events: List<Any>): Pair<VmlsRoom, Boolean> {
        if (events.isEmpty()) return room to false
        val applied = room.apply(events.map(::roomSignal), now())
        if (applied.messages.isNotEmpty()) {
            synchronized(this) {
                val kept = received.getOrPut(key(room.persona, room.session)) { ArrayDeque() }
                applied.messages.forEach { kept.addLast(it); if (kept.size > MAX_MESSAGES) kept.removeFirst() }
            }
            history(room, applied.messages.map {
                VmlsMessageView(false, it.senderIdentity, String(it.body, Charsets.UTF_8), now())
            })
        }
        val next = save(applied.room)
        // A keeper's members removed (by its Remove or another member's): their grants are revoked after the grace
        // (D1 R2). Noted once the room is saved; a mark that cannot be written is left to the room's close.
        if (room.role == VmlsRole.KEEPER) room.devicesGone(applied.room).forEach { runCatching { ledger.removed(room.box, it, now()) } }
        return next to (RoomAction.StartUpdate in applied.actions)
    }

    /** The engine's own Update, its binding renewed (decision 22: `UpdateDue`). */
    private suspend fun update(room: VmlsRoom): VmlsRoom {
        val engine = engine(room.persona) ?: return room
        val session = room.session.hexToBytes()
        val at = now()
        // Denied lately: not asked again (each Update is a new operation, and a denial is journalled by the vault).
        if (cooling(ConsentScope(PRINCIPAL, room.persona, engine.device.device, room.box, MlsVault.SIGN_METHOD))) return room
        val request = try { binding(engine.device, room.box, at) } catch (_: IllegalStateException) { return room }
        val sign = (engine.host.step(room.persona, session) { s ->
            EngineStep(null, try { s.inner.prepareUpdate(at.toULong(), request) } catch (_: VmlsException.Engine) { null })
        } as? Hosted.Released)?.value ?: return room
        val signature = try { engine.join.sign(room.persona, sign) } catch (_: JoinRefusedException) { return room }
        val done = engine.host.step(room.persona, session) { s ->
            try {
                val step = s.inner.completeUpdate(at.toULong(), sign.operation, signature)
                hostedStep(step).let { EngineStep(it.snapshot, step.events) }
            } catch (_: VmlsException.Engine) {
                EngineStep(null, null)
            }
        }
        val events = (done as? Hosted.Released)?.value ?: return room
        return apply(room.committing(), events)
    }

    /** The keeper's Remove of every leaf whose grace has run (decision 19). */
    private suspend fun removeDue(engine: Engine, room: VmlsRoom): VmlsRoom {
        val (marked, due) = room.dueRemovals(now())
        if (due.isEmpty()) return room
        return removeLeaves(engine, marked, due)
    }

    /**
     * One Remove for [due], already marked as removing on [marked]: a lost one is offered again, as decision 19's are.
     * One the engine refuses for good is [abandoned].
     */
    private suspend fun removeLeaves(engine: Engine, marked: VmlsRoom, due: List<String>, abandoned: suspend () -> Unit = {}): VmlsRoom {
        val room = marked
        val at = now()
        val outcome = engine.host.step(room.persona, room.session.hexToBytes()) { s ->
            try {
                val step = s.inner.remove(at.toULong(), due.map { it.hexToBytes() })
                hostedStep(step).let { EngineStep(it.snapshot, Removal(step.events, null)) }
            } catch (refused: VmlsException.Engine) {
                EngineStep(null, Removal(emptyList(), refused.code))
            }
        }
        val removal = (outcome as? Hosted.Released)?.value ?: return marked.removalDeferred(due)
        return when (removal.refused) {
            null -> apply(marked.committing(), removal.events)
            in DEFERRED -> marked.removalDeferred(due)
            else -> marked.removalAbandoned(due).also { abandoned() }
        }
    }

    private class Removal(val events: List<Any>, val refused: String?)

    // ---- the membership journal (contract §7, P3-05b) ----

    /** Each persona's removals as last read or written: the engine's records, by key. */
    private val journals = HashMap<String, Map<String, ByteArray>>()

    /** The keys of each persona's removals of a compromised device, read and written with [journals]. */
    private val compromised = HashMap<String, Set<String>>()

    /** [persona]'s removals, read once from the vault; null while the vault cannot say. */
    private suspend fun journal(persona: String): Map<String, ByteArray>? {
        synchronized(this) { journals[persona]?.takeIf { persona in compromised } }?.let { return it }
        val ctx = vault.sessionContext(PRINCIPAL, persona)
        val read = (vault.removals(ctx) as? VaultResult.Ok)?.value ?: return null
        val marked = (vault.compromisedRemovals(ctx) as? VaultResult.Ok)?.value ?: return null
        synchronized(this) { journals[persona] = read; compromised[persona] = marked }
        publishRooms()
        return read
    }

    /**
     * Writes a removal through the vault, marking it compromised or not when
     * [compromised] says; on a refusal the journal is read again next time.
     */
    private suspend fun keepRemoval(persona: String, key: String, removal: ByteArray, compromised: Boolean? = null): Boolean {
        val kept = vault.keepRemoval(vault.sessionContext(PRINCIPAL, persona), key, removal, compromised) is VaultResult.Ok
        synchronized(this) {
            val cached = if (kept) VmlsMembership.cached(journals[persona], this.compromised[persona], key, removal, compromised) else null
            // Not read whole yet (or refused): read again from the vault, never taken from this one write (review H1).
            if (cached == null) { journals.remove(persona); this.compromised.remove(persona) }
            else { journals[persona] = cached.first; this.compromised[persona] = cached.second }
        }
        publishRooms()
        return kept
    }

    /**
     * Whether [persona]'s sends and joins at [session] are held (P3-05b part
     * 3): a compromised device's removal there is not yet committed, so the
     * device may still read the current epoch. Held too while the vault
     * cannot say. Released only once the Remove is applied and witnessed, in
     * the epoch after it.
     */
    private suspend fun held(persona: String, session: String): Boolean {
        journal(persona) ?: return true
        return synchronized(this) { heldNow(persona, session) }
    }

    /** [held] from the journal as last read: for the screens, which the send itself checks again. */
    private fun heldNow(persona: String, session: String): Boolean {
        val read = journals[persona] ?: return false
        return VmlsMembership.held(read, compromised[persona].orEmpty(), session, ::mlsCommitted)
    }

    /**
     * Revokes now, by [signer], each grant a compromised device's removal
     * under [key] lists as this keeper's and not yet revoked: no grace, and
     * whatever other room on the box holds it (a compromised device keeps no
     * box access). The journal marks each one the box confirmed `Revoked`, and
     * each it did not `Failed`, tried again on a later pass. A grant the
     * ledger no longer holds (pruned once lapsed) is left `Pending`: its
     * removal claims less, never more.
     */
    private suspend fun revokeNow(signer: ParticipantSigner, persona: String, key: String) {
        if (quiet.get()) return
        val stored = journal(persona)?.get(key) ?: return
        val open = try {
            removalDecode(stored).use { removal ->
                removal.grants().filter { it.grant.keeper && (it.state == JournalGrant.Pending || it.state == JournalGrant.Failed) }
                    .map { Triple(it.grant.node.toHex(), it.grant.grant.toHex(), it.state) }
            }
        } catch (_: VmlsException) {
            return
        }
        if (open.isEmpty()) return
        val outcomes = HashMap<String, JournalGrant>()
        for ((box, ref, state) in open) {
            val at = now()
            val record = ledger.all().firstOrNull { it.box == box && VmlsMembership.grantRef(box, it.grantId) == ref } ?: continue
            if (record.state == VmlsGrantState.REVOKED) { outcomes[ref] = JournalGrant.Revoked; continue }
            if (synchronized(this) { (revokeRetry[box to record.device] ?: 0) > at }) continue
            val route = store.route(persona, box) ?: continue
            // Lapsed by the phone's clock alone, it is revoked all the same: the box's may still honour it.
            if (lapsed(route, record)) continue
            val revocation = ledger.revoke(box, record.device) ?: continue
            try {
                publish(route, signer, listOf(revocation))
                ledger.revoked(box, record.device, revocation)
                synchronized(this) { revokeRetry.remove(box to record.device) }
                outcomes[ref] = JournalGrant.Revoked
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                synchronized(this) { revokeRetry[box to record.device] = now() + REVOKE_RETRY_SECONDS }
                if (state == JournalGrant.Pending) outcomes[ref] = JournalGrant.Failed
            }
        }
        if (outcomes.isEmpty()) return
        val next = try {
            removalDecode(stored).use { removal -> outcomes.forEach { (ref, to) -> removal.setGrant(ref.hexToBytes(), to) }; removal.encode() }
        } catch (_: VmlsException) {
            return
        }
        keepRemoval(persona, key, next)
    }

    /**
     * Whether [record] has lapsed by both the phone's clock and the box's, so
     * the box would refuse its revocation as expired: it is pruned from the
     * ledger instead of tried for ever (re-check M1). The box is asked only
     * when the phone's clock says so; unreachable, it is not lapsed.
     */
    private suspend fun lapsed(route: VmlsBoxRoute, record: VmlsGrantRecord): Boolean {
        if (record.expiration > now()) return false
        val boxNow = boxClock(route) ?: return false
        if (record.expiration > boxNow) return false
        ledger.prune(boxNow, now())
        return true
    }

    /**
     * [revokeNow] for each of [signer]'s compromised devices' removals with a
     * grant still open: one the box refused is tried again. Then every
     * revocation of [signer]'s the ledger holds as begun and unconfirmed, so
     * one is not lost with its journal entry (evicted once committed, or
     * forgotten with its room) or by a close finished without the box: a
     * grant once meant to end is ended (review M1).
     */
    private suspend fun revokeCompromised(signer: ParticipantSigner): Unit = rounding.withLock {
        val persona = signer.pubkey
        if (quiet.get()) return@withLock
        if (journal(persona) != null) synchronized(this) { compromised[persona].orEmpty().toList() }.forEach { revokeNow(signer, persona, it) }
        val at = now()
        val begun = ledger.all().filter {
            it.state == VmlsGrantState.REVOKING && it.issuer == persona && it.persona != persona &&
                synchronized(this) { (revokeRetry[it.box to it.device] ?: 0) <= at }
        }
        for (record in begun) {
            if (quiet.get()) return@withLock
            val route = store.route(persona, record.box) ?: continue
            if (lapsed(route, record)) continue
            val revocation = ledger.revoke(record.box, record.device) ?: continue
            try {
                publish(route, signer, listOf(revocation))
                ledger.revoked(record.box, record.device, revocation)
                synchronized(this) { revokeRetry.remove(record.box to record.device) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                synchronized(this) { revokeRetry[record.box to record.device] = now() + REVOKE_RETRY_SECONDS }
            }
        }
    }

    /**
     * One step of each of [start]'s removals that is not finished: the Remove
     * loop (`next`), the readback once its leaves are gone (`mlsCommitted`,
     * against the witnessed state itself) and the grants the ledger shows
     * revoked. A changed record is written through the vault; one that
     * cannot be is worked out again next round, from the session.
     */
    private suspend fun advanceRemovals(engine: Engine, start: VmlsRoom): VmlsRoom {
        var room = start
        val journal = journal(room.persona) ?: return room
        val session = room.session.hexToBytes()
        for ((key, stored) in journal.filterKeys { VmlsMembership.session(it) == room.session }) {
            val records = ledger.all()
            val read = try {
                engine.host.readback(room.persona, session) { s, coordinator ->
                    removalDecode(stored).use { removal ->
                        var propose: List<String>? = null
                        if (removal.mls() != VmlsMlsState.COMMITTED) when (val next = removal.next(s.inner)) {
                            // Not once the engine refused it for good: it waits for the keeper's retry.
                            is VmlsNextRemoval.Propose -> if (removal.mls() == VmlsMlsState.PENDING) propose = next.leafIds.map { it.toHex() }
                            // Gone, by this keeper's Remove or another's (a stopped one's too): committed once the witness holds that state.
                            VmlsNextRemoval.Done -> if (coordinator != null) {
                                // Only a pending one commits: a stopped one is made pending again first, as a retry would.
                                if (removal.mls() == VmlsMlsState.FAILED) removal.setMls(VmlsMlsState.PENDING)
                                // Not applied or not witnessed yet, or busy: asked again next round.
                                try { removal.mlsCommitted(s.inner, coordinator) } catch (_: VmlsException) { }
                            }
                            VmlsNextRemoval.Wait, VmlsNextRemoval.UpdateFirst -> Unit
                        }
                        val open = removal.grants().filter { it.grant.keeper && (it.state == JournalGrant.Pending || it.state == JournalGrant.Failed) }
                        val revoked = VmlsMembership.revoked(open.map { it.grant.node.toHex() to it.grant.grant.toHex() }, records)
                        open.filter { (it.grant.node.toHex() to it.grant.grant.toHex()) in revoked }.forEach { removal.setGrant(it.grant.grant, JournalGrant.Revoked) }
                        removal.encode() to propose
                    }
                }
            } catch (_: VmlsException) {
                // The session is not active (removed, stopped) or the record is not one the engine takes: left as it is.
                continue
            }
            val (next, propose) = (read as? Hosted.Released)?.value ?: continue
            if (!next.contentEquals(stored)) keepRemoval(room.persona, key, next)
            if (propose != null && room.canSend && !room.sending) room = removeLeaves(engine, room, propose) { failed(room.persona, key) }
        }
        return room
    }

    /**
     * A journalled Remove the engine refused for good, set [VmlsMlsState.FAILED]: no longer proposed each round, and
     * shown so, with a retry. A compromised device's hold stays (fails closed): the device is still in the epoch.
     */
    private suspend fun failed(persona: String, key: String) {
        val stored = journal(persona)?.get(key) ?: return
        val next = try {
            removalDecode(stored).use { if (it.mls() != VmlsMlsState.PENDING) return; it.setMls(VmlsMlsState.FAILED); it.encode() }
        } catch (_: VmlsException) {
            return
        }
        keepRemoval(persona, key, next)
    }

    /** [session]'s removals read afresh from the vault, as its screen shows them. Lab hook: only androidTest calls it. */
    internal suspend fun removals(persona: String, session: String): List<VmlsRemovalView> = rounding.withLock {
        synchronized(this) { journals.remove(persona); compromised.remove(persona) }
        journal(persona)
        val room = synchronized(this) { live[key(persona, session)] } ?: store.room(persona, session) ?: return@withLock emptyList()
        synchronized(this) { removalViews(persona, room) }
    }

    /** Whether a journalled removal's Remove was refused for good ([VmlsMlsState.FAILED]); a record the engine does not take counts as not. */
    private fun mlsFailed(removal: ByteArray): Boolean =
        try { removalDecode(removal).use { it.mls() == VmlsMlsState.FAILED } } catch (_: VmlsException) { false }

    /** [removal] with its stopped Remove made pending again. */
    private fun pending(removal: ByteArray): ByteArray = try {
        removalDecode(removal).use { it.setMls(VmlsMlsState.PENDING); it.encode() }
    } catch (refused: VmlsException) {
        throw IllegalStateException("The engine refused that removal (${refused.message}).")
    }

    /** Whether a journalled removal's Remove is committed; a record the engine does not take counts as not. */
    private fun mlsCommitted(removal: ByteArray): Boolean =
        try { removalDecode(removal).use { it.mls() == VmlsMlsState.COMMITTED } } catch (_: VmlsException) { false }

    /** [room]'s removals as its screen shows them, from the journal as last read. */
    private fun removalViews(persona: String, room: VmlsRoom): List<VmlsRemovalView> =
        journals[persona].orEmpty().filterKeys { VmlsMembership.session(it) == room.session }.mapNotNull { (key, bytes) ->
            try { removalDecode(bytes).use { removalView(it, room, key, key in compromised[persona].orEmpty()) } } catch (_: VmlsException) { null }
        }

    private fun removalView(removal: VmlsRemoval, room: VmlsRoom, key: String, compromised: Boolean): VmlsRemovalView {
        val leaves = removal.leafIds().map { it.toHex() }
        val person = removal.personIdentity()?.toHex()
        val target = person?.let { "Person ${shortHex(it)} (${leaves.size} device${if (leaves.size == 1) "" else "s"})" }
            ?: "Device ${shortHex(room.members[leaves.single()]?.device ?: leaves.single())}"
        val mls = when (removal.mls()) {
            VmlsMlsState.PENDING -> if (room.limited) "MLS Remove: waiting on the box's hourly limit for changes; it goes out by itself." else "MLS Remove: not yet applied and witnessed."
            VmlsMlsState.COMMITTED -> "MLS Remove: applied at this phone and witnessed."
            VmlsMlsState.FAILED -> "MLS Remove: refused by the engine and stopped. Try it again, or close the room."
        }
        val credential = person?.let {
            when (removal.credential()) {
                VmlsCredentialState.UNCHANGED -> "Credential: not revoked."
                VmlsCredentialState.PENDING -> "Credential: revocation asked, not yet seen."
                VmlsCredentialState.REVOKED -> "Credential: a tombstone is seen."
                VmlsCredentialState.FAILED -> "Credential: revocation failed."
            }
        }
        val grants = removal.grants().map { grant ->
            val at = "Grant at box ${shortHex(grant.grant.node.toHex())}: "
            at + when (val state = grant.state) {
                JournalGrant.Pending -> "not yet revoked at the box."
                JournalGrant.Revoked -> "revoked at the box."
                JournalGrant.Failed -> "revocation failed; tried again."
                is JournalGrant.NotAuthorised -> if (state.requested) "revocation requested from its keeper; not performed." else "not yours to revoke."
            }
        }
        val hold = if (!compromised) null else if (removal.mls() == VmlsMlsState.COMMITTED) {
            "Taken as compromised: this phone's sends resumed in the epoch after the Remove."
        } else {
            "Taken as compromised: this phone's new sends and joins here are held until the Remove is applied and witnessed; any already on their way go first."
        }
        return VmlsRemovalView(target, mls, credential, grants, removal.claimCopy(), hold, retry = key.takeIf { removal.mls() == VmlsMlsState.FAILED })
    }

    /** The engine's state, authoritative over what was stored. Null when the host does not hold the session. */
    private suspend fun seed(engine: Engine, room: VmlsRoom): VmlsRoom? {
        val read = engine.host.step(room.persona, room.session.hexToBytes()) { s ->
            val phase = s.phase()
            val members = if (phase == Phase.PendingJoin) emptyList() else try { roomMembers(s.inner.members()) } catch (_: VmlsException) { emptyList() }
            val admin2 = invitationAccess.privateGroups && s.inner.profile() == VmlsGroupProfile.INVITATION_ADMINS2
            EngineStep(null, room.seed(phase, s.epoch(), members).copy(admin2 = admin2))
        }
        val opened = (read as? Hosted.Released)?.value ?: return null
        if (opened.joined && opened.closing == null) history(opened)
        return save(opened)
    }

    /** Stores the driven [room], keeping what the consent gate wrote meanwhile; a room forgotten stays forgotten. */
    private fun save(room: VmlsRoom): VmlsRoom {
        val k = key(room.persona, room.session)
        val saved = store.saveDriven(room)
        synchronized(this) { if (saved == null) live.remove(k) else live[k] = saved }
        publishRooms()
        return saved ?: room
    }

    // ---- the persona's engine, routes and grants ----

    /** Null while the persona lacks a witness-confirmed vault, an enrolled device or a rendezvous key. */
    private suspend fun engine(persona: String): Engine? {
        if (need(persona) != null) return null
        val ctx = vault.sessionContext(PRINCIPAL, persona)
        val rz = rendezvousKey(persona) ?: return null
        val (device, revoked) = (vault.engineIdentity(ctx) as? VaultResult.Ok)?.value ?: return null
        synchronized(this) {
            if (!vault.isCurrent(ctx)) return null
            engines[persona]?.let { kept ->
                if (kept.device == device && kept.rz == rz && kept.revoked == revoked &&
                    device.credentialId !in revoked) return kept
                engines.remove(persona)
                kept.host.closeAll()
                ownDevices.remove(persona)
                drivers.keys.removeAll { it.startsWith("$persona:") }
                live.keys.removeAll { it.startsWith("$persona:") }
            }
            if (device.credentialId in revoked) return null
            val sessions = EngineSessions(device.device.hexToBytes(), rz.hexToBytes(), invitationAccess = invitationAccess,
                revokedCredentialIds = revoked.map { it.hexToBytes() })
            val host = SessionHost(vault, sessions)
            val join = EngineJoin(vault, sessions, PRINCIPAL, prompt, clock = now) { rendezvous(persona) }
            return Engine(device, revoked, rz, sessions, host, join).also { engines[persona] = it }
        }
    }

    private fun driver(engine: Engine, route: VmlsBoxRoute): Driven = synchronized(this) {
        drivers[key(route.persona, route.box)]?.takeIf { it.routeId == route.routeId } ?: run {
            val events = ReleasedRoomEvents()
            val driver = SessionDriver(engine.host, client(engine, route), route.box.hexToBytes(), EngineCapabilities,
                events = events::add, allowPendingJoin = { session, persona, id ->
                    val localId = id.toHex()
                    !words.requiresComparison(invitationAccess.privateGroups, persona, localId) ||
                        session.inner.profile() != VmlsGroupProfile.INVITATION_ADMINS2 || words.allowsWelcome(persona, localId)
                })
            Driven(route.routeId, driver, events).also { drivers[key(route.persona, route.box)] = it }
        }
    }

    private fun client(engine: Engine, route: VmlsBoxRoute) = client(engine.device.persona, route)

    /** Nothing is signed for the box while a Tor-only room is open (C7), so a round under way stops at its next request. */
    private fun client(persona: String, route: VmlsBoxRoute) = VmlsBoxClient(link, route.routeId, route.box, {
        if (quiet.get()) VaultResult.Refused(VaultRefusal.Busy) else vault.signBoxRequestV1(vault.sessionContext(PRINCIPAL, persona), it, prompt)
    })

    /** Closes every engine but [persona]'s: its decrypted sessions go with it. */
    private fun retain(persona: String?) = synchronized(this) {
        val gone = engines.keys.filter { it != persona }
        for (other in gone) {
            engines.remove(other)?.host?.closeAll()
            drivers.keys.removeAll { it.startsWith("$other:") }
            live.keys.removeAll { it.startsWith("$other:") }
            received.keys.removeAll { it.startsWith("$other:") }
            chat.keys.removeAll { it.startsWith("$other:") }
            answered.keys.removeAll { it.startsWith("$other:") }
        }
    }

    /** Each outbox record of [session] deposited again, with the box's answer: the lab's view of a commit that will not leave. Lab hook: only androidTest calls it. */
    internal suspend fun redeposit(persona: String, session: String): List<String> = rounding.withLock {
        val engine = engine(persona) ?: return@withLock listOf("no engine")
        val stored = store.room(persona, session) ?: return@withLock listOf("no room")
        val route = store.route(persona, stored.box) ?: return@withLock listOf("no route")
        val outbox = (engine.host.readback(persona, session.hexToBytes()) { s, _ -> s.outbox() } as? Hosted.Released)?.value ?: return@withLock listOf("outbox unread")
        val client = client(engine, route)
        outbox.map { out ->
            when (val d = out.destination) {
                is Destination.Slot -> "slot epoch ${d.epoch} attempt ${d.attempt}: ${client.depositSlot(out.mailbox, d.attempt, out.envelope)}"
                is Destination.Leaf -> "leaf ${shortHex(d.leaf.toHex())}: ${client.deposit(out.mailbox, out.envelope)}"
                else -> "${d::class.simpleName}: not deposited here"
            }
        }
    }

    /** [persona]'s box [box]'s answer to its capabilities read, signed by this phone's device. Lab hook: only androidTest calls it. */
    internal suspend fun boxAnswer(persona: String, box: String): BoxAnswer<ByteArray> =
        client(persona, store.route(persona, box) ?: throw IllegalStateException("That box is not paired.")).capabilities()

    /** Whether [route]'s box answers with VMLS and its installation for this phone's device; null when unreachable. */
    private suspend fun ask(route: VmlsBoxRoute): Boolean? {
        val vmls = when (val answer = client(route.persona, route).capabilities()) {
            is BoxAnswer.Ok -> EngineCapabilities.installation(answer.value) != null
            is BoxAnswer.Refused, is BoxAnswer.NotSigned, BoxAnswer.Malformed -> false
            BoxAnswer.Unreachable -> null
        }
        synchronized(this) { if (vmls == null) answered.remove(key(route.persona, route.box)) else answered[key(route.persona, route.box)] = vmls }
        return vmls
    }

    /** The persona's device, enrolled now if it has none, with a person credential as long as the engine allows. */
    private suspend fun enrolled(persona: String, signer: ParticipantSigner): EnrolledDevice {
        val ctx = vault.sessionContext(PRINCIPAL, persona)
        (vault.device(ctx) as? VaultResult.Ok)?.value?.let { return it }
        return when (val enrolled = vault.enrol(ctx, signer, now() + LeafBinding.MAX_PERSON_CREDENTIAL_SECONDS - CLOCK_MARGIN_SECONDS)) {
            is VaultResult.Ok -> enrolled.value
            is VaultResult.Refused -> throw IllegalStateException(
                if (enrolled.refusal == VaultRefusal.Denied) "The signer did not sign this phone's MLS device credential."
                else "This account's vault could not enrol an MLS device (${enrolled.refusal}).",
            )
        }
    }

    /**
     * [device]'s grant at [route]'s box, signed by the keeper [signer],
     * stored before it is published, and dated by the box's clock (a scoped
     * grant counts only up to 120 s ahead of it). A live grant with time
     * left is published again as it is.
     */
    private suspend fun grant(signer: ParticipantSigner, route: VmlsBoxRoute, device: String) {
        val boxNow = boxClock(route) ?: now()
        ledger.prune(boxNow, now())
        val live = ledger.get(route.box, device)?.takeIf { it.state == VmlsGrantState.ACTIVE && it.expiration - boxNow > GRANT_RENEW_SECONDS }
        val plan = live?.plan ?: ledger.plan(signer, route.persona, route.box, device, boxNow, now())
            .also { ledger.record(VmlsGrantRecord(route.box, it, unconfirmed = true), now()) }
        publish(route, signer, listOf(plan.active))
        ledger.confirmed(route.box, device)
    }

    /**
     * The box's clock. The capabilities answer carries none, so an empty
     * mailbox no one uses is read: granted, the box answers with its time;
     * not yet granted, its refusal carries it. Null when it says neither.
     */
    private suspend fun boxClock(route: VmlsBoxRoute): Long? = when (val answer = client(route.persona, route).fetch(listOf(ByteArray(32).also(random::nextBytes)))) {
        is BoxAnswer.Ok -> answer.serverTime
        is BoxAnswer.Refused -> answer.serverTime
        else -> null
    }

    /** Publishes [events] to the box's sheltered relay over [route], authenticated as [signer]; the same event again is safe. */
    private suspend fun publish(route: VmlsBoxRoute, signer: ParticipantSigner, events: List<NostrEvent>) {
        val url = LinkRelayAddress.canonicalForNode(route.box)
        val relayScope = CoroutineScope(scope.coroutineContext + SupervisorJob())
        val authenticator = object : RelayAuthenticator {
            override val pubkey = signer.pubkey
            override suspend fun sign(url: String, challenge: String) =
                signer.sign(AUTH_KIND, now(), listOf(listOf("relay", url), listOf("challenge", challenge)), "")
        }
        val sockets = HybridRelaySockets(OkHttpRelaySockets(), link, ActiveLinkRoute { u -> route.routeId.takeIf { u == url } })
        val relay = RelayPool(listOf(url), sockets, relayScope, authenticators = RelayAuthenticatorProvider { u -> authenticator.takeIf { u == url } })
        try {
            relay.start()
            withTimeoutOrNull(RELAY_READY_MILLIS) { relay.connected.first { url in it } }
                ?: throw IllegalStateException("${route.boxName}'s relay did not become ready.")
            for (event in events) {
                check(!quiet.get()) { "Close the Tor-only room first: box traffic is paused while it is open." }
                // A grant answered `pending` waits on the box's witness: the identical event again is safe.
                var confirmed = false
                for (attempt in 1..PUBLISH_ATTEMPTS) {
                    confirmed = runCatching { relay.publishConfirmed(event) }.getOrDefault(false)
                    if (confirmed) break
                    delay(GRANT_CHECK_MILLIS)
                }
                if (!confirmed) throw IllegalStateException("${route.boxName} did not confirm this account's grant.")
            }
        } finally {
            relay.stop()
            relayScope.cancel()
        }
    }

    /** What [persona] lacks before it can hold a VMLS room, as words for the person; null when nothing. */
    private suspend fun need(persona: String): String? = when (needs(persona).firstOrNull()) {
        null -> null
        VmlsNeed.SIGN_IN -> "Sign in first."
        VmlsNeed.WITNESS -> when (synchronized(this) { coordination[persona] }) {
            is CoordinationStatus.Pending -> "Waiting for the restore witness to confirm this account."
            is CoordinationStatus.Fenced -> "This account's vault is fenced on this phone; see Restore witness."
            else -> "Enrol this account at its restore witness first: VMLS rooms need a vault your box confirms."
        }
        VmlsNeed.RENDEZVOUS -> "This account has no rendezvous key yet: provision one from your signer in Settings."
    }

    private suspend fun needs(persona: String?): List<VmlsNeed> {
        if (persona == null) return listOf(VmlsNeed.SIGN_IN)
        val needs = mutableListOf<VmlsNeed>()
        val status = try { vault.coordinationStatus(persona) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
        if (status != CoordinationStatus.Active) needs += VmlsNeed.WITNESS
        // Unknown (the read failed) leaves what was last known: the rooms are not flipped by one failed read.
        if (status != null) remember(persona, status)
        if (rendezvousKey(persona) == null) needs += VmlsNeed.RENDEZVOUS
        return needs
    }

    private fun remember(persona: String, status: CoordinationStatus) = synchronized(this) {
        coordination[persona] = status
        // Confirmed once, and not since refused or fenced: a Pending that is only a failed read may be read again.
        if (status == CoordinationStatus.Active) confirmed += persona
        else if (status !is CoordinationStatus.Pending || status.refused) confirmed -= persona
    }

    private suspend fun rendezvousKey(persona: String): String? {
        val child = try { rendezvous(persona) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null } ?: return null
        return try { child.receipt.rendezvousPubkey } finally { child.wipe() }
    }

    /** A binding for [device] at [box] from [at], as long as the engine's renewal allows and its credential lasts. */
    private fun binding(device: EnrolledDevice, box: String, at: Long): VmlsBindingRequest {
        val credential = device.credential ?: throw IllegalStateException("This phone's MLS device has no credential to bind.")
        val expiresAt = minOf(at + BINDING_SECONDS, device.credentialExpiresAt)
        check(expiresAt - at >= MIN_BINDING_SECONDS) { "This phone's MLS device credential is about to lapse." }
        return VmlsBindingRequest(
            VmlsCredential(credential.pubkey.hexToBytes(), credential.createdAt.toULong(), credential.tags, credential.content, credential.sig.hexToBytes()),
            box.hexToBytes(), expiresAt.toULong(),
        )
    }

    private suspend fun refresh(persona: String?) {
        val needs = needs(persona)
        if (persona == null) { _state.value = VmlsBoxesState(needs = needs); return }
        val device = (vault.device(vault.sessionContext(PRINCIPAL, persona)) as? VaultResult.Ok)?.value?.device
        val rooms = store.rooms().filter { it.persona == persona }
        val boxes = store.routes().filter { it.persona == persona }.map { route ->
            VmlsBoxView(route.box, route.boxName, synchronized(this) { answered[key(persona, route.box)] }, rooms.count { it.box == route.box }, route.routeId)
        }
        _state.update { it.copy(persona = persona, needs = needs, device = device, boxes = boxes) }
    }

    private fun act(persona: String?, work: suspend (String) -> Unit) {
        launchAction(persona, work)
    }

    private fun launchAction(persona: String?, work: suspend (String) -> Unit): Job {
        val begun = persona?.let(::begun) ?: EmptyCoroutineContext
        return scope.launch(begun) {
            acting.withLock {
                // Asked in a session since ended: dropped before it asks for anything.
                if (begun[VaultSession]?.context?.let(vault::isCurrent) == false) return@withLock
                _state.update { it.copy(busy = true, error = null, notice = null) }
                try {
                    if (persona == null) refresh(null) else work(persona)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    _state.update { it.copy(error = describe(error)) }
                } finally {
                    _state.update { it.copy(busy = false) }
                }
            }
        }
    }

    /**
     * The session work for [persona] was asked in: a sign-out or account switch while
     * it waits, or while it runs, makes it stale (§6.2). Every vault call it makes takes
     * this context ([VaultSession]), never the next session's. A vault that cannot
     * answer leaves the work to fail itself, as before.
     */
    private fun begun(persona: String): CoroutineContext =
        runCatching { vault.context(PRINCIPAL, persona) }.getOrNull()?.let(::VaultSession) ?: EmptyCoroutineContext

    private fun key(persona: String, id: String) = "$persona:$id"

    companion object {
        const val PRINCIPAL = "dev.forgesworn.kithmoot"
        private const val AUTH_KIND = 22242
        /**
         * A leaf binding's life. The engine asks for an Update (`UpdateDue`) once a binding has a day or
         * less left (`UPDATE_WINDOW_SECONDS`), so a binding of a day or less would be renewed on every tick.
         */
        const val BINDING_SECONDS = 7L * 86_400
        /** Longer than the engine's update window, or the new binding is due again at once. */
        private const val MIN_BINDING_SECONDS = 25L * 3_600
        private const val CLOCK_MARGIN_SECONDS = 300L
        /** A live grant with less than this left is renewed rather than published again. */
        const val GRANT_RENEW_SECONDS = 7L * 86_400
        /** The phone's clock may differ from a box's by this much before the box is asked for its own. */
        private const val CLOCK_SLACK_SECONDS = 86_400L
        private const val GRANT_CHECKS = 10
        private const val GRANT_CHECK_MILLIS = 2_000L
        private const val PUBLISH_ATTEMPTS = 10
        private const val RELAY_READY_MILLIS = 30_000L
        /** The bridge's pairing rendezvous allows 60 s. */
        private const val PAIR_TIMEOUT_MILLIS = 90_000L
        /** How long an admitted guest's capability is awaited. */
        private const val JOIN_DEADLINE_SECONDS = 86_400L
        /** A guest's capability lasts six days: inside Bothy's seven, by the box's clock. */
        private const val CAPABILITY_SECONDS = 6L * 86_400
        private const val CAPABILITY_MARGIN_SECONDS = 3_600L
        private const val REQUEST_REPEAT_MILLIS = 5_000L
        private const val LAPSE_CHECK_MILLIS = 15_000L
        private const val QUIET_CHECK_MILLIS = 2_000L
        /** A lost answer is sent again at most this often per join. */
        private const val REANSWER_SECONDS = 60L
        /** At most this many requests a link are opened each window: a guest asks every five seconds. */
        private const val MAX_OPENED = 60
        private const val OPEN_WINDOW_SECONDS = 60L
        /** A denied scope is not asked about again for this long. */
        private const val DENIED_SECONDS = 10L * 60
        private const val REVOKE_RETRY_SECONDS = 10L * 60
        /** A held keeper's fresh witness read is asked for at most this often (M1). */
        private const val RECHECK_SECONDS = 60L
        const val REMOVED_GRACE_SECONDS = 24L * 60 * 60
        private const val MAX_MESSAGES = 200
        /** A commit the box refused as rate-limited: its limit is per grant over the last hour, so no time is promised. */
        private const val LIMITED_WORDS = "The box takes only a few changes to members or keys an hour from this phone, across all its rooms there, " +
            "and has had them. This one waits and goes out by itself within the hour; nothing needs doing."
        private const val LIMITED_HELD = " Messages stay held until the compromised device's removal goes out."
        /** The engine holds one commit at a time, and asks for an Update before this phone may commit. */
        /** Refusals that clear by themselves: tried again later, not abandoned (an outbox over its limits empties as it is delivered). */
        private val DEFERRED = setOf("CommitInFlight", "UpdateRequired", "AwaitingCommitAck", "OutboxFull", "Callback")

        /** Why a send is refused while a compromised device's Remove is not yet witnessed. */
        internal const val HELD = "Sending is held until the compromised device's Remove is applied and witnessed."

        /** Why an action the keeper's signer makes does nothing without it. */
        internal const val NO_SIGNER = "This needs your account's signing key, which this phone does not hold now. Sign in again, then retry."

        private fun shortHex(hex: String) = "${hex.take(8)}…${hex.takeLast(8)}"

        /** Bidi controls and zero-width characters: a box's name must not reorder or hide what is shown beside it (D1 L4). */
        /** Characters a box name may not carry: they could hide text, reorder it, or start a line that imitates the box id. */
        private val UNSHOWN = setOf(
            Character.CONTROL.toInt(), Character.FORMAT.toInt(), Character.LINE_SEPARATOR.toInt(),
            Character.PARAGRAPH_SEPARATOR.toInt(), Character.PRIVATE_USE.toInt(), Character.SURROGATE.toInt(),
            Character.UNASSIGNED.toInt(),
        )

        /** By code point, so characters outside the basic plane (tag characters among them) are judged whole. */
        internal fun boxName(name: String): String = buildString {
            name.codePoints().filter { Character.getType(it) !in UNSHOWN }.forEach { appendCodePoint(it) }
        }.trim().take(VmlsRoom.MAX_NAME).ifBlank { "Bothy box" }

        /** Words for the person; never a stack trace or a secret. */
        private fun describe(error: Exception): String = when (error) {
            is IllegalStateException -> error.message ?: "That did not work."
            is IllegalArgumentException -> error.message ?: "That did not work."
            is MlsVaultUnavailableException -> "This account's vault could not be read or written."
            is RoomStorageException -> "This phone's VMLS rooms could not be read or written."
            else -> "The box could not be reached (${error.javaClass.simpleName})."
        }
    }
}

/** A fence's code as words for the person; an unknown code is shown as it came. */
internal fun fenceWords(reason: String): String = when (reason) {
    "witness-retired" -> "the restore witness retired it"
    "missing-seal-key" -> "its sealing key is gone from this phone"
    "missing-file" -> "its stored state is missing"
    "installation-replaced" -> "another phone has taken over this account's vault"
    "sequence-exhausted" -> "its sequence is used up"
    else -> reason
}

/** How a persona's coordination changes what its room shows (D1 R3). */
internal class RoomUnder(val state: VmlsRoomState, val reason: String?)

/**
 * What a room shows while its persona's vault is not confirmed: a fenced or
 * unenrolled vault stops it, an unconfirmed one is "checking with the box",
 * and neither can send. Null when the vault is active (or not yet known), and
 * for a room that has ended or is closing, which already says more.
 */
internal fun roomUnder(coordination: CoordinationStatus?, state: VmlsRoomState): RoomUnder? {
    if (coordination == null || coordination == CoordinationStatus.Active) return null
    if (state == VmlsRoomState.REMOVED || state == VmlsRoomState.LAPSED || state == VmlsRoomState.CLOSING) return null
    return when (coordination) {
        CoordinationStatus.Active -> null
        is CoordinationStatus.Pending -> RoomUnder(VmlsRoomState.CHECKING, null)
        CoordinationStatus.NotEnrolled ->
            RoomUnder(VmlsRoomState.STOPPED, "This room stopped sending: this account is not enrolled at its restore witness.")
        is CoordinationStatus.Fenced ->
            RoomUnder(VmlsRoomState.STOPPED, "This room stopped sending: this account's vault is fenced (${fenceWords(coordination.reason)}); see Restore witness.")
    }
}
