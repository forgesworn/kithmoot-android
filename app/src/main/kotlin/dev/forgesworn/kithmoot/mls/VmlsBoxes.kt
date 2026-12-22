package dev.forgesworn.kithmoot.mls

import dev.forgesworn.kithmoot.account.ConsentDecision
import dev.forgesworn.kithmoot.account.ConsentScope
import dev.forgesworn.kithmoot.account.ParticipantSigner
import kotlinx.coroutines.flow.StateFlow

/** What a persona still lacks before it can hold a VMLS room on this phone, in the order to fix it. */
enum class VmlsNeed {
    /** Nobody is signed in. */
    SIGN_IN,
    /** The vault is not confirmed by its restore witness (P3-03b-2). */
    WITNESS,
    /** No rendezvous key from the signer (Heartwood provisions one). */
    RENDEZVOUS,
}

/**
 * One box a persona reaches for VMLS rooms (P3-03b-3 decision 16): its own
 * ordinary route, shared by every VMLS room there. [vmls] is whether the
 * box last answered with VMLS and its installation for this phone's device;
 * null before it was asked.
 */
data class VmlsBoxView(val box: String, val name: String, val vmls: Boolean?, val rooms: Int, val routeId: String = "")

/**
 * A guest's request to join a keeper's room, as its prompt shows it
 * (P3-03b-3 decision 18): the room, the box it lives on, and the guest's
 * persona and MLS device. Answer it with [VmlsBoxes.admit].
 */
data class VmlsJoinAsk(
    val persona: String,
    val session: String,
    val room: String,
    val box: String,
    val boxName: String,
    val guest: String,
    val device: String,
    val requestId: String,
)

/** Where a VMLS room stands, as its screen says it (P3-03b-3 decisions 22 and 23). */
enum class VmlsRoomState {
    READY,
    /** A guest waiting for the keeper to add it. */
    JOINING,
    SENDING,
    /** A commit waits on the box's hourly limit for new commits: [VmlsRoomView.reason] says so. */
    LIMITED,
    RETRYING,
    /** "Checking with the box". */
    CHECKING,
    /** Sending stopped: a recovery, an unknown event or a possible key compromise. [VmlsRoomView.reason] says which. */
    STOPPED,
    /** "You were removed": read-only for good. */
    REMOVED,
    /** "The invitation lapsed": read-only for good. */
    LAPSED,
    /** Leaving or closing: forgotten once that is done. */
    CLOSING,
}

/** A member as the room shows it; [invited] until its first Update confirms it. */
data class VmlsMemberView(val leaf: String, val identity: String, val device: String, val invited: Boolean)

/**
 * One removal from the membership journal (contract §7, P3-05b), each
 * component apart. [claim] is the engine's permitted-claims copy, shown
 * verbatim, or null: then the components are all the room may say.
 */
data class VmlsRemovalView(
    /** "Device ab12…" or "Person cd34… (2 devices)". */
    val target: String,
    val mls: String,
    /** A person's credential; null for a device. */
    val credential: String?,
    /** Each listed grant's state at its box. */
    val grants: List<String>,
    val claim: String?,
    /** For a compromised device's removal, whether this phone's sends are held (P3-05b part 3); null otherwise. */
    val hold: String? = null,
    /** The removal's key when the engine refused its Remove for good, to try it again ([VmlsBoxes.retryRemoval]); null otherwise. */
    val retry: String? = null,
)

/**
 * What a removal would touch, shown before it is confirmed (P3-05b): every
 * device, and each one's grant at the room's box, with the other rooms that
 * keep it there.
 */
data class VmlsRemovalPlan(val devices: List<VmlsPlannedDevice>)

/**
 * A device a removal names. [grant]: "revoked after the grace", "not this
 * keeper's to revoke", "kept: also in <rooms>", or "no grant at this box".
 */
data class VmlsPlannedDevice(val device: String, val grant: String)

data class VmlsRevocationAsk(val persona: String, val key: String, val sender: String, val device: String,
    val effects: List<String>, val conflict: Boolean, val pending: Boolean, val conflictDevices: List<String> = emptyList())

enum class VmlsHistoryMode { MEMORY, LOCAL, UNAVAILABLE }

/** A message for local display. It carries no membership or delivery authority. */
data class VmlsMessageView(val mine: Boolean, val sender: String, val body: String, val at: Long)

/** A VMLS room as the room list and its screen show it. */
data class VmlsRoomView(
    val session: String,
    val name: String,
    val box: String,
    val boxName: String,
    val keeper: Boolean,
    val state: VmlsRoomState,
    /** Words for a stopped room's reason; null otherwise. */
    val reason: String?,
    val members: List<VmlsMemberView>,
    /** The keeper's link is live. */
    val invite: Boolean,
    val canSend: Boolean,
    val messages: List<VmlsMessageView>,
    /** The keeper's removals in this room, from the journal. */
    val removals: List<VmlsRemovalView> = emptyList(),
    /** A compromised device's Remove is not yet witnessed: this phone's sends here are held (P3-05b part 3). */
    val held: Boolean = false,
    val ownIdentity: String? = null,
    val ownDevice: String? = null,
    val requestDevices: List<String> = emptyList(),
    val requestUnavailable: String? = null,
    val requests: List<String> = emptyList(),
    val historyMode: VmlsHistoryMode = VmlsHistoryMode.MEMORY,
    /** The opened session is Admin2. This conveys no admin or keeper authority. */
    val privateGroup: Boolean = false,
)

/** How a room is left from its menu. */
enum class VmlsRoomExit { CLOSE, FORGET, LEAVE }

/**
 * A keeper always closes, even a room that ended (it was removed, say): only a
 * close revokes the guests' grants at the box (D1 R1). A guest forgets a room
 * that ended and leaves one that has not.
 */
val VmlsRoomView.exit: VmlsRoomExit
    get() = when {
        keeper -> VmlsRoomExit.CLOSE
        state == VmlsRoomState.REMOVED || state == VmlsRoomState.LAPSED -> VmlsRoomExit.FORGET
        else -> VmlsRoomExit.LEAVE
    }

/** The VMLS boxes page: the signed-in persona, what it lacks, its MLS device and its boxes. */
data class VmlsBoxesState(
    val persona: String? = null,
    val needs: List<VmlsNeed> = emptyList(),
    val device: String? = null,
    val boxes: List<VmlsBoxView> = emptyList(),
    val busy: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
)

/** Public fields a person may explicitly share through an authenticated private channel. */
data class VmlsInvitationDetails(
    val persona: String,
    val device: String,
    val rendezvous: String,
    val home: String,
    /** Current local pairing identity, used only to hide a stale display. */
    val routeId: String,
)

/**
 * VMLS rooms' runtime as the app's screens reach it (P3-03b-3), with no
 * engine type in sight: every build has one.
 */
data class ExperimentalInvitationTarget(val persona: String, val device: String, val rendezvous: String, val leafHome: String,
    val expiresAt: Long, val joinCode: String? = null)

data class ChatMoveReview(val session: String, val destination: String, val members: List<VmlsMemberView>)

interface VmlsBoxes {
    /** A fresh read under the foreground witness. Never infer a destination from a room name. */
    suspend fun chatMoveReview(persona: String, session: String): ChatMoveReview? = null
    /** Read afresh for one selected paired home; never exports a device or rendezvous secret. */
    suspend fun publicInvitationDetails(persona: String, home: String, routeId: String, current: () -> Boolean): VmlsInvitationDetails =
        error("Invitation details unavailable.")
    val invitationConsent: StateFlow<dev.forgesworn.kithmoot.account.InvitationConsent?> get() = kotlinx.coroutines.flow.MutableStateFlow(null)
    fun answerInvitationConsent(consent: dev.forgesworn.kithmoot.account.InvitationConsent, approve: Boolean) {}
    /** Pairs a guest home without keeper authority. Its keeper must separately grant this device. */
    suspend fun pairPrivateInvitationHome(signer: ParticipantSigner, code: String, current: () -> Boolean): String = error("Experimental invitation profile unavailable.")
    suspend fun createInvitationRoom(persona: String, box: String, name: String): String = error("Experimental invitation profile unavailable.")
    suspend fun issuePrivateInvitation(persona: String, session: String, target: ExperimentalInvitationTarget): String = error("Unavailable.")
    suspend fun reviewPrivateInvitation(persona: String, trustedInviter: String, authorization: String): String = error("Unavailable.")
    suspend fun acceptPrivateInvitation(persona: String, trustedInviter: String, authorization: String, name: String): String = error("Unavailable.")
    suspend fun exportPrivateInvitationResponse(persona: String, session: String): String = error("Unavailable.")
    suspend fun importPrivateInvitationResponse(persona: String, session: String, authorization: String, response: String): String = error("Unavailable.")
    suspend fun exportInvitationRegistrationRequest(persona: String, session: String, authorization: String, response: String): String = error("Unavailable.")
    suspend fun reviewInvitationRegistrationRequest(request: String): String = error("Unavailable.")
    suspend fun registerInvitationRequest(persona: String, request: String): String = error("Unavailable.")
    suspend fun removeInvitationMember(persona: String, session: String, leaf: String): String = error("Unavailable.")
    suspend fun addPrivateInvitationMember(persona: String, session: String, authorization: String, response: String, registrationReceipt: String): String = error("Unavailable.")
    val adminInvitationConsent: StateFlow<dev.forgesworn.kithmoot.account.AdminInvitationConsent?> get() = kotlinx.coroutines.flow.MutableStateFlow(null)
    fun answerAdminInvitationConsent(consent: dev.forgesworn.kithmoot.account.AdminInvitationConsent, approve: Boolean) {}
    /** Creates a distinct Admin2 group. Initial admin authority belongs only to this device leaf. */
    suspend fun createAdminInvitationRoom(persona: String, box: String, name: String): String = error("Experimental invitation profile unavailable.")
    suspend fun issuePrivateAdminInvitation(persona: String, session: String, target: ExperimentalInvitationTarget): String = error("Unavailable.")
    suspend fun reviewPrivateAdminInvitation(persona: String, trustedInviter: String, authorization: String): String = error("Unavailable.")
    suspend fun acceptPrivateAdminInvitation(persona: String, trustedInviter: String, authorization: String, name: String): String = error("Unavailable.")
    suspend fun beginAdminJoin(persona: String, home: String, routeId: String, current: () -> Boolean): String = error("Unavailable.")
    suspend fun exportPrivateAdminInvitationResponse(persona: String, session: String, authorization: String? = null): String = error("Unavailable.")
    suspend fun importPrivateAdminInvitationResponse(persona: String, session: String, authorization: String, response: String, reveal: String? = null): String = error("Unavailable.")
    fun adminWordPrompt(persona: String, session: String): InvitationWordPrompt? = null
    suspend fun answerAdminWords(persona: String, session: String, prompt: InvitationWordPrompt, heard: String?): Unit = error("Unavailable.")
    fun clearAdminWords() {}
    suspend fun exportAdminInvitationRegistrationRequest(persona: String, session: String, authorization: String, response: String): String = error("Unavailable.")
    suspend fun removeAdminInvitationMember(persona: String, session: String, leaf: String): String = error("Unavailable.")
    suspend fun addPrivateAdminInvitationMember(persona: String, session: String, authorization: String, response: String, registrationReceipt: String): String = error("Unavailable.")
    suspend fun currentAdminRoles(persona: String, session: String): ExperimentalAdminRoles = error("Admin2 unavailable.")
    suspend fun changeAdminRole(persona: String, session: String, leaf: String, admin: Boolean, expectedCommitment: String): String = error("Admin2 unavailable.")


    val state: StateFlow<VmlsBoxesState>
    val revocationAsks: StateFlow<List<VmlsRevocationAsk>> get() = kotlinx.coroutines.flow.MutableStateFlow(emptyList())
    fun requestDirectory(relays: List<String>) {}
    suspend fun checkPrivateInbox(consent: VmlsPrivateInboxConsent, signer: ParticipantSigner, mode: VmlsInboxMode): String = "Private inbox unavailable."
    suspend fun checkPublicInbox(persona: String, signer: ParticipantSigner, mode: VmlsInboxMode, current: () -> Boolean): String = "Public inbox unavailable."
    fun requestOwnDevice(persona: String, signer: ParticipantSigner?, session: String, device: String) {}
    val keeperConsent: StateFlow<dev.forgesworn.kithmoot.account.KeeperInboxConsent?> get() = kotlinx.coroutines.flow.MutableStateFlow(null)
    fun answerKeeperConsent(scope: dev.forgesworn.kithmoot.account.KeeperInboxConsent, decision: ConsentDecision) {}
    /** Prepare storage withdrawal for another committed device. No MLS membership action. */
    suspend fun prepareAdminStorageRequest(signer: ParticipantSigner, session: String, leaf: String, device: String,
        box: String, routeId: String, expectedKeeper: String, permissionJson: String,
        current: () -> Boolean): String = error("Private group storage requests unavailable.")
    suspend fun requestOutbox(persona: String): List<Pair<String, RevocationEntry>> = emptyList()
    suspend fun permissionRecords(persona: String): List<KeeperPermissionRecord> = emptyList()
    suspend fun sendPrivateRequest(persona: String, signer: ParticipantSigner, key: String, box: String, permissionJson: String,
        revision: Long, current: () -> Boolean): String = error("Private sending unavailable.")
    suspend fun sendPublicRequest(persona: String, signer: ParticipantSigner, key: String, revision: Long, current: () -> Boolean): String = error("Public sending unavailable.")
    suspend fun prepareKeeperPermission(signer: ParticipantSigner, box: String, transmitter: String, days: Int,
        current: () -> Boolean): KeeperPermissionRecord = error("Keeper permissions unavailable.")
    suspend fun publishKeeperPermission(signer: ParticipantSigner, id: String, revision: Long, revoke: Boolean,
        current: () -> Boolean): KeeperPermissionRecord = error("Keeper permissions unavailable.")
    suspend fun exportKeeperPermission(persona: String, id: String, current: () -> Boolean): String = error("Keeper permissions unavailable.")
    fun deferRevocation(persona: String, key: String) {}
    fun answerRevocation(persona: String, signer: ParticipantSigner?, key: String, approve: Boolean) {}


    /**
     * A vault consent ask waiting on the person (§6.2): once per persona,
     * device, box and method, then retained. Answer it with [answer].
     */
    val consent: StateFlow<ConsentScope?>

    fun answer(scope: ConsentScope, decision: ConsentDecision)

    /** The name of [persona]'s paired [box], for the consent ask beside its short id; null when it is not paired or cannot be read. */
    suspend fun boxName(persona: String, box: String): String? = null

    /** The vault's session ended (sign-out or account switch): withdraw any ask still showing. */
    fun sessionEnded() {}

    /** The page opened for [persona], or none signed in. */
    fun open(persona: String?)

    /**
     * Pairs [signer]'s persona with the box whose pairing [code] it shows,
     * enrols the persona's MLS device if it has none, grants that device at
     * the box, and checks the box answers with VMLS. Only the box's owner's
     * grant is taken.
     */
    fun pair(signer: ParticipantSigner, code: String)

    /** Asks [box] again whether it answers with VMLS. */
    fun check(persona: String, box: String)

    /** Withdraws the device's grant at [box] and forgets its route; refused while a room uses it. */
    fun forget(signer: ParticipantSigner, box: String)

    /** The Link routes VMLS boxes use: the app's sweep of routes no room consented to keeps them. */
    fun routeIds(): Set<String>

    /** The signed-in persona's VMLS rooms, beside its saved rooms (decision 21). */
    val rooms: StateFlow<List<VmlsRoomView>>

    /** The keeper's new room [name] on [box], which must answer with VMLS. */
    fun createRoom(persona: String, box: String, name: String)

    fun say(persona: String, session: String, text: String)

    /** A new link for the keeper's room, answered over [relays], to share; an earlier link is retired by it. */
    suspend fun inviteLink(persona: String, session: String, base: String, relays: List<String>): String

    /** Retires the keeper's link: no more prompts (decision 18). */
    fun retireInvite(persona: String, session: String)

    /** The keeper removes the device at [leaf] from the room, journalled (P3-05b). */
    fun removeMember(persona: String, session: String, leaf: String)

    /** The keeper removes every device of the person [identity] from the room, journalled (P3-05b). */
    fun removePerson(persona: String, session: String, identity: String)

    /**
     * The keeper removes [target] (a leaf, or with [person] an identity) as
     * a compromised device (P3-05b part 3): the intent is journalled, this
     * phone's sends and joins in the room are held until the Remove is
     * witnessed, and [signer] revokes its grants at once, without the grace.
     * Without [signer] (or another persona's), nothing starts and the error says so.
     */
    fun removeCompromised(persona: String, signer: ParticipantSigner?, session: String, target: String, person: Boolean)

    /** Tries again a journalled Remove the engine refused for good ([VmlsRemovalView.retry]). */
    fun retryRemoval(persona: String, key: String)

    /**
     * What removing [target] (a leaf, or with [person] an identity) would
     * touch, to show before it is confirmed, [compromised] or not; null when
     * it cannot be read now.
     */
    suspend fun removalPlan(persona: String, session: String, target: String, person: Boolean, compromised: Boolean = false): VmlsRemovalPlan? = null

    /** A guest leaves (decision 20): its session ends on this phone, and the keeper removes its leaf when it lapses. */
    fun leave(persona: String, session: String)

    /**
     * The keeper closes the room (decision 24): its link is retired, the
     * grants of guests in none of its other rooms on the box are revoked by
     * [signer], and its session ends. Calling it again retries a close a
     * revocation held up; with [force], it finishes without that revocation.
     * Without [signer] (or another persona's), nothing is done and the error says so.
     */
    fun close(persona: String, signer: ParticipantSigner?, session: String, force: Boolean = false)

    /** Forgets a room that ended (removed, or its invitation lapsed). */
    fun forgetRoom(persona: String, session: String)

    /**
     * One pass over [persona]'s VMLS rooms while the app is in the foreground.
     * With the persona's [signer], a keeper's grants for devices removed from
     * its rooms are revoked at the box (D1 R2); without it they wait for the
     * next pass that has it, or for the room's close.
     */
    suspend fun foregroundRounds(persona: String?, signer: ParticipantSigner? = null)

    /**
     * A join request waiting on the keeper (decision 18): one at a time per
     * room, at most five an hour, a device asked about once per link.
     */
    val joinAsk: StateFlow<VmlsJoinAsk?>

    /**
     * The keeper's answer to [ask]. Approved, [signer] grants the guest's
     * device at the box and the guest is answered; refused, it is told so.
     */
    fun admit(signer: ParticipantSigner, ask: VmlsJoinAsk, approve: Boolean)

    /**
     * Asks to join the VMLS room behind [url] as [signer]'s persona: this
     * phone pairs with the link's box by the [code] it shows (unless already
     * paired there), and waits up to ten minutes for the keeper's answer.
     */
    fun join(signer: ParticipantSigner, url: String, code: String)

    /**
     * Listens for join requests over [persona]'s live links until cancelled,
     * while the app is in the foreground: both phones are online for the
     * exchange (decision 17). Nothing is answered without the keeper.
     */
    suspend fun serveInvites(persona: String?)
}

/** Authenticated applied roles per exact MLS device leaf; no keeper/node authority. */
data class ExperimentalAdminDevice(val leaf: String, val persona: String, val device: String, val admin: Boolean)
data class ExperimentalAdminRoles(val epoch: String, val commitment: String, val ownLeaf: String, val ownIsAdmin: Boolean, val devices: List<ExperimentalAdminDevice>)
