package dev.forgesworn.kithmoot.storage

import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.hexToBytes
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.protocol.*
import dev.forgesworn.kithmoot.account.ParticipantSigner
import dev.forgesworn.kithmoot.session.PrimaryIdentity
import dev.forgesworn.kithmoot.session.RoomIdentity
import dev.forgesworn.kithmoot.session.SecondaryIdentity
import dev.forgesworn.kithmoot.session.conferenceEndedMessage
import dev.forgesworn.kithmoot.relay.RoomRoute
import dev.forgesworn.kithmoot.relay.TorOnlyRelayUrls
import dev.forgesworn.kithmoot.epoch.KeeperPhase
import dev.forgesworn.kithmoot.epoch.NativeKeeperBinding
import dev.forgesworn.kithmoot.epoch.NativeKeeperJournal
import kotlinx.serialization.json.*

internal const val SAVED_CREDENTIAL_TTL = 24L * 60 * 60

/**
 * How long the credential minted for a Ring me room lasts: seven days, so a
 * phone left alone over a weekend, or a signer left locked for a few days,
 * still rings and answers. A room credential has no maximum lifetime on any
 * verifier (only the person form is capped, at thirty days), and it is signed
 * by the account's signer and bound to one device key in one room, so a lost
 * phone is contained by that room and by this expiry either way.
 */
internal const val RING_CREDENTIAL_TTL = 7L * 24 * 60 * 60

/**
 * A Ring me room's kept credential is renewed once it has less than this left:
 * half its life, so a signer that is locked for the first three and a half days
 * of the window is still asked again later, quietly, before anything lapses.
 */
internal const val RING_CREDENTIAL_RENEW_BELOW = RING_CREDENTIAL_TTL / 2

class RoomRecoveryException(message: String) : Exception(message)

/** The UI receives labels and identifiers, never the saved capabilities. */
data class SavedRoomSummary(val id: String, val name: String, val secondary: Boolean, val openedAt: Long, val project: String? = null,
    /** The signed-in account this room was joined as, when it was; such a room opens only while that account is signed in. */
    val account: String? = null,
    /** This room has a locally-created identity and may use only the Tor carrier. */
    val anonymous: Boolean = false,
    /** The room's invitation has been retired, or its keys have moved on: it still opens (the error explains), but nothing new can join it. */
    val ended: Boolean = false,
    /** There is a link worth sharing: not ended, not a paired secondary device, and the saved link holds an invitation payload. */
    val canShareInvite: Boolean = false,
    /** A conference room's end, unix seconds; null for a room that does not end. */
    val endsAt: Long? = null,
    /** Pinned to the top of the home list on this device. Never leaves it: not in account bookmarks, not on a relay. */
    val pinned: Boolean = false,
    /** The room self-destructs when it ends: see [SavedRoom.destruct]. */
    val destruct: Boolean = false,
    /** When this device first knew the room, for scaling its countdown: see [SavedRoom.startsAt]. */
    val startsAt: Long? = null,
    /** The other member of a two-person policy this saved identity belongs to. */
    val privatePeer: String? = null,
    val route: RoomRoute = RoomRoute.INTERNET,
    val logo: LogoImage? = null,
    internal val logoScope: String? = null,
    /** Quiet rooms must not borrow project identity in navigation. */
    val quiet: Boolean = false,
    /** Personal label, synced only in this account's encrypted bookmarks. */
    val chatLabel: String? = null)

/** Contains secrets. Its string representation deliberately contains none. */
class SavedRoom private constructor(internal val json: JsonObject) {
    val id: String get() = json.text("id")
    val name: String get() = json.text("name")
    val chatLabel: String? get() = DisplayName.sanitise((json["chatLabel"] as? JsonPrimitive)?.takeIf { it.isString }?.content)

    fun withChatLabel(name: String?): SavedRoom = changed {
        val clean = DisplayName.sanitise(name)
        if (clean == null) remove("chatLabel") else put("chatLabel", clean)
    }
    val secret: ByteArray get() = json.text("secret").keyBytes()
    val joinUrl: String get() = json.text("joinUrl")
    /** Read historical signed policy for local expiry/recovery; live adapters
     * independently revalidate the record and admission against their clock. */
    val nodeRoom: NodeRoomRecord? get() = json["node"]?.let { raw ->
        val event = NostrEvent.fromJson(raw)
        requireNotNull(NodeRooms.read(raw, event.createdAt)) { "The saved node policy is unavailable" }
    }
    val invitation: InvitationPayload? get() = if (json["node"] != null) null else decodeInvitationUrl(joinUrl)
    val persistent: Boolean get() = nodeRoom != null || invitation?.invitation?.persistent == true
    /** A room on its keeper's version 8 link, its keeper the room's desk: one that asks before letting people in. */
    val keeperAsks: Boolean get() = ownerApprovedEpoch?.desk == true && invitation?.invitation?.ownerApprovedRoom == id
    /**
     * Kept for drafts and the account's bookmarks as a group is: a persistent group or node room,
     * or a keeper room on its version 8 link. A room that changed to asking first loses nothing.
     */
    val longLived: Boolean get() = persistent || keeperAsks
    /** The secret the account's bookmark carries, so its other devices keep the room: groups and keeper rooms only. */
    fun bookmarkAdmission(): String? = if (invitation?.invitation?.persistent == true || keeperAsks) secret.toHex() else null
    val policy: RoomPolicy? get() = if (json["node"] != null) nodeRoom?.existing?.policy?.let(RoomPolicy::fromJson) else invitation?.policy ?: if (invitation == null) decodeJoinUrl(joinUrl).policy else null
    val relays: List<String> get() = nodeRoom?.takeIf { it.existing != null }?.let { listOf(it.relay) } ?: json.getValue("relays").jsonArray.map { it.jsonPrimitive.content }
    val authority: String? get() = json["authority"]?.jsonPrimitive?.content
    /** A public reference, never proof of source availability or receiver readiness. */
    internal val nativeAuthority: NativeKeeperBinding?
        get() = if (json["node"] != null) null else json["nativeAuthority"]?.let(NativeKeeperReference::decode)

    /** Fresh sources only. Legacy host transfer requires a separately qualified migration. */
    internal fun withNativeAuthority(source: NativeKeeperJournal): SavedRoom {
        require("host" !in json) { "Legacy hosting requires explicit authority transfer" }
        val binding = source.binding
        val state = source.snapshot()
        require(state.suspended && state.phase == KeeperPhase.ACTIVE && state.epoch == 0 && state.pending.isEmpty() && state.cause == null &&
            state.invitationGeneration == 0 && state.replacement == null)
        require(!retired && !movedOn && !anonymous && !secondary)
        val payload = requireNotNull(invitation).invitation
        val sourceInvitation = source.invitation()
        val sourceEpoch = source.epoch()
        val savedSecret = secret
        try {
            require(payload == sourceInvitation && sourceEpoch.secret.contentEquals(savedSecret))
            val welcome = requireNotNull(decodePersistentInvitation(source.welcome(), payload))
            try { require(welcome.secret.contentEquals(savedSecret) && welcome.endsAt == ends && welcome.destruct == destruct) }
            finally { welcome.secret.fill(0) }
        } finally {
            sourceInvitation.bearer.fill(0)
            sourceEpoch.secret.fill(0)
            savedSecret.fill(0)
        }
        require(source.snapshot() == state) { "Source changed during reference installation" }
        nativeAuthority?.let { require(it.pin == binding.pin) }
        return changed { put("nativeAuthority", NativeKeeperReference.encode(binding, deriveInvitationId(payload))) }.also { it.validate() }
    }

    /** Checks the actual independent source after open; saved fields cannot recreate it. */
    internal fun verifyNativeAuthority(source: NativeKeeperJournal) {
        require(source.binding.pin == requireNotNull(nativeAuthority).pin)
        val before = source.snapshot()
        require(NativeKeeperReference.generation(json.getValue("nativeAuthority")) == before.invitationGeneration) {
            "Saved invitation generation does not match the native source"
        }
        val payload = requireNotNull(invitation).invitation
        try {
            val sourceInvitation = source.invitation()
            try {
                require(payload == sourceInvitation) { "Saved invitation does not match the native source" }
                val welcome = requireNotNull(decodePersistentInvitation(source.welcome(), payload))
                val savedSecret = secret
                try { require(welcome.secret.contentEquals(savedSecret)) }
                finally { welcome.secret.fill(0); savedSecret.fill(0) }
            } finally { sourceInvitation.bearer.fill(0) }
        } finally { payload.bearer.fill(0) }
        require(source.snapshot() == before) { "Source changed during reference verification" }
    }
    /**
     * The highest epoch this device has been told the room is at - by the
     * responder that admitted it (`RoomAdmission.epoch`) - kept so a room
     * whose authority did not answer at the time asks again next time, and
     * says it needs recovery meanwhile, rather than opening as if current.
     * Null for a room never told, and every record older than this field.
     */
    val epochHint: Int? get() = json["epochHint"]?.jsonPrimitive?.intOrNull
    /** A host grant is saved with the room and the approved local identity.
     * It can initialise the epoch journal after a crash during entry. */
    val ownerApprovedEpoch: OwnerApprovedRoomEpoch? get() = json["hostApproved"]?.jsonObject?.let { approval ->
        OwnerApprovedRoomEpoch(RoomEpoch(approval.getValue("epoch").jsonPrimitive.int, approval.text("key").keyBytes()),
            approval.getValue("rotatedAt").jsonPrimitive.long,
            desk = approval["desk"]?.jsonPrimitive?.boolean ?: false,
            passed = approval["passed"]?.jsonArray?.map { entry ->
                val left = entry.jsonObject
                LeftEpoch(left.getValue("epoch").jsonPrimitive.int, left.text("key").keyBytes(), left.getValue("leftAt").jsonPrimitive.long)
            }.orEmpty())
    }
    /** Old records predate this mode and therefore remain ordinary direct rooms. */
    val anonymous: Boolean get() = json["anonymous"]?.jsonPrimitive?.boolean ?: false
    /** Local transport selection; never copied into account bookmarks or invitations. */
    val route: RoomRoute get() = RoomRoute.fromStored(json["route"]?.jsonPrimitive?.also {
        require(it.isString) { "Invalid room connection mode" }
    }?.content)
    val secondary: Boolean get() = identityJson.text("type") == "secondary"
    /** Joined as a signed-in account, whose key is with a signer and not in this store. */
    val viaAccount: Boolean get() = identityJson.text("type") == "account"
    val participant: String get() = when (identityJson.text("type")) {
        "secondary" -> NostrEvent.fromJson(identityJson.getValue("credential")).pubkey
        "account" -> identityJson.text("participant")
        else -> Schnorr.publicKeyHex(identityJson.text("participantKey").keyBytes())
    }
    /** This device's own device pubkey in this room, readable without a
     *  signer - unlike [identity], which an "account" room needs one for.
     *  Used to keep the background call listener from ringing for its own
     *  other rooms' bells. */
    val devicePubkey: String get() = Schnorr.publicKeyHex(identityJson.text("deviceKey").keyBytes())
    /** This device's own device secret key in this room, readable without a signer like
     *  [devicePubkey]: what opens the copy a rekey seals to this device while the room is
     *  closed (`BackgroundRekeyFollower`). A fresh copy; the caller wipes it. */
    fun deviceSecretKey(): ByteArray = identityJson.text("deviceKey").keyBytes()
    val openedAt: Long get() = json.getValue("openedAt").jsonPrimitive.long
    /** The project this room is filed under on this device, if any. A label
     *  and nothing more: it changes nothing about the room or who is in it. */
    val project: String? get() = json["project"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
    /** Pinned on this device. A record written before pins existed has no key, so it reads false. */
    val pinned: Boolean get() = json["pinned"]?.jsonPrimitive?.boolean ?: false
    val retired: Boolean get() = json["retired"]?.jsonPrimitive?.boolean ?: false
    val movedOn: Boolean get() = json["movedOn"]?.jsonPrimitive?.boolean ?: false
    /** A conference room's end, unix seconds, from its group invitation.
     *  Null for a room that does not end, and for every record older than
     *  conference rooms. */
    val ends: Long? get() = json["ends"]?.jsonPrimitive?.long
    /** A conference room past its end: it cannot be opened, replied to or shared. */
    fun ended(now: Long): Boolean = conferenceEnded(ends, now)
    /**
     * The room self-destructs (fold-kit 0.9.0 `destruct`, from its group
     * invitation or its closing rekey): when it ends, by its time or by its
     * authority closing it, this device deletes what it wrote there and
     * forgets it. Kept so a device offline at the end still does so when the
     * app next starts, which needs this record's device key, so the record
     * stays until then. Never taken back once set.
     */
    val destruct: Boolean get() = json["destruct"]?.jsonPrimitive?.booleanOrNull == true
    /** Unix seconds this device first knew a room that ends, for scaling the
     *  countdown to the room's lifetime (a late joiner's is shorter than the
     *  room's: close enough for choosing colours). Null for a room with no
     *  end, and every record older than the countdown. */
    val startsAt: Long? get() = json["startsAt"]?.jsonPrimitive?.longOrNull
    /** The heads-up at the start of the countdown's red stage has been shown for this room. */
    val destructHeadsUp: Boolean get() = json["destructHeadsUp"]?.jsonPrimitive?.booleanOrNull == true
    val retirements: List<NostrEvent> get() = json["retirements"]?.jsonArray?.map { NostrEvent.fromJson(it) } ?: emptyList()
    private val identityJson: JsonObject get() = json.getValue("identity").jsonObject

    /** A retained reading capability, never a renewed signing identity. Directory
     * membership and bookmarks alone cannot admit a workspace activity reader. */
    fun workspaceAdmission(account: String?, now: Long): Boolean {
        if (account == null || !viaAccount || participant != account || openedAt <= 0 ||
            anonymous || retired || movedOn || ends != null || destruct || policy?.quiet == true || !route.internet) return false
        val credential = runCatching { NostrEvent.fromJson(identityJson.getValue("credential")) }.getOrNull() ?: return false
        if (credential.createdAt > now + 120) return false
        val verified = verifyDeviceCredential(credential, id, credential.createdAt)
        return verified is CredentialCheck.Valid && verified.participant == account && verified.device == devicePubkey
    }

    fun summary(now: Long = System.currentTimeMillis() / 1000): SavedRoomSummary {
        val ended = retired || movedOn || ended(now)
        return SavedRoomSummary(id, name, secondary, openedAt, project, participant.takeIf { viaAccount }, anonymous,
            ended = ended, canShareInvite = !ended && !secondary && joinUrl.substringAfter('#', "").isNotBlank(), endsAt = ends,
            pinned = pinned, destruct = destruct, startsAt = startsAt, route = route, quiet = policy?.quiet == true,
            privatePeer = if (anonymous) null else dev.forgesworn.kithmoot.session.dmPeer(policy, participant),
            logo = sharedLogo?.record?.image.takeUnless { ended },
            chatLabel = chatLabel.takeIf { !anonymous && dev.forgesworn.kithmoot.session.isDmPolicy(policy) },
            logoScope = "${participant}:${devicePubkey}".takeUnless { ended || anonymous || policy?.quiet == true ||
                dev.forgesworn.kithmoot.session.isDmPolicy(policy) })
    }

    fun withRoute(route: RoomRoute): SavedRoom = changed {
        if (route == RoomRoute.INTERNET) remove("route") else put("route", route.stored)
    }.also { it.validate() }

    /** Never resolves or calls an account signer. Reuses only valid authority already held here. */
    fun offlineIdentity(now: Long, accountPubkey: String? = null): RoomIdentity {
        if (!viaAccount) return identity(now)
        if (accountPubkey != participant) throw RoomRecoveryException(accountNeeded())
        if (movedOn || ended(now)) throw RoomRecoveryException("This room has ended or changed its keys.")
        val credential = keptCredential(now, 0)
            ?: throw RoomRecoveryException("This room's device credential has expired. Reopen using Internet to renew it before going nearby-only.")
        val seals = sealSecretKeys()
        val pqs = pqSealDecryptKeys()
        return PrimaryIdentity(dev.forgesworn.kithmoot.account.OfflineParticipantSigner(participant),
            identityJson.text("deviceKey").keyBytes(), credential, seals, pqs)
    }

    /** The identity for a room this device holds the keys for. A room joined as an account needs [identity] with its signer. */
    fun identity(now: Long): RoomIdentity {
        if (movedOn) throw RoomRecoveryException("This room has changed its keys. Ask for a current invitation.")
        ends?.takeIf { ended(now) }?.let { throw RoomRecoveryException(conferenceEndedMessage(it)) }
        val device = identityJson.text("deviceKey").keyBytes()
        val seals = sealSecretKeys()
        val pqs = pqSealDecryptKeys()
        return when (identityJson.text("type")) {
            "primary" -> PrimaryIdentity.create(id, now + SAVED_CREDENTIAL_TTL, now,
                identityJson.text("participantKey").keyBytes(), device, seals, pqs)
            "secondary" -> SecondaryIdentity.adopt(
                NostrEvent.fromJson(identityJson.getValue("credential")), device, id, now, seals, pqs,
            ) ?: throw RoomRecoveryException("This device's pairing has expired. Pair it again from your main device.")
            "account" -> throw RoomRecoveryException(accountNeeded())
            else -> error("Unknown saved identity")
        }
    }

    /**
     * The identity, with the signed-in account's signer for a room joined as
     * that account: a fresh device credential, one signature, which the
     * person may have to approve in their signer. Any other account, or none,
     * cannot open the room, and says so rather than joining as a stranger.
     *
     * Opening a room can reuse a credential for its full signed lifetime.
     * Renewal callers can ask for a replacement to last [lifetime] once less
     * than [reuseWhileRemaining] seconds remain.
     */
    suspend fun identity(
        now: Long,
        signer: ParticipantSigner?,
        lifetime: Long = SAVED_CREDENTIAL_TTL,
        reuseWhileRemaining: Long = 0,
    ): RoomIdentity {
        if (!viaAccount) return identity(now)
        if (movedOn) throw RoomRecoveryException("This room has changed its keys. Ask for a current invitation.")
        ends?.takeIf { ended(now) }?.let { throw RoomRecoveryException(conferenceEndedMessage(it)) }
        if (signer == null || signer.pubkey != participant) throw RoomRecoveryException(accountNeeded())
        val device = identityJson.text("deviceKey").keyBytes()
        val seals = sealSecretKeys()
        val pqs = pqSealDecryptKeys()
        // The credential minted last time, while it has life enough left:
        // opening a conversation again must not wait on a bunker or a signer
        // app that may take seconds, or never answer.
        keptCredential(now, reuseWhileRemaining)?.takeIf { hasCredentialSealKeys(it, seals, pqs) }?.let { return PrimaryIdentity(signer, device, it, seals, pqs) }
        return PrimaryIdentity.createWith(signer, id, now + lifetime, now, device, seals, pqs)
    }

    /**
     * What signs a message sent without opening the room, as a reply from a
     * notification: this device's key and a credential no signer has to be
     * asked for. A key held here mints its own; a paired device has its
     * pairing's; an account room has the credential kept from its last
     * opening, while it lasts. Null when only a signer could make one.
     */
    fun headlessSigning(now: Long): HeadlessSigning? {
        if (movedOn || ended(now)) return null
        val device = identityJson.text("deviceKey").keyBytes()
        if (viaAccount) return keptCredential(now, 0)?.let { cred ->
            val seals = sealSecretKeys()
            val pqs = pqSealDecryptKeys()
            val commitment = credentialPqSeal(cred)?.takeIf { it.isNotEmpty() }
            val activeEk = commitment?.let { target ->
                pqs.firstNotNullOfOrNull { entry ->
                    runCatching {
                        val pq = pqSealFromSeed(entry.pqSeed)
                        if (pq.commitment.equals(target, ignoreCase = true)) pq.ekBase64 else null
                    }.getOrNull()
                }
            }
            HeadlessSigning(participant, cred, device, seals, pqs, activeEk)
        }
        val identity = runCatching { identity(now) }.getOrNull() ?: return null
        return HeadlessSigning(identity.participant, identity.credential, identity.deviceSecretKey,
            identity.sealKeys, identity.pqSealKeys, identity.activePqSealEk)
    }

    /** When the account credential kept with this room expires, or null when
     *  there is none still valid at [now]. See `service/CredentialRenewal.kt`. */
    fun keptCredentialExpiry(now: Long): Long? {
        val credential = keptCredential(now, 0) ?: return null
        val seals = sealSecretKeys()
        val pqs = pqSealDecryptKeys()
        return try {
            credential.takeIf { hasCredentialSealKeys(it, seals, pqs) }?.tagValue("expiration")?.toLongOrNull()
        } finally {
            seals.forEach { it.fill(0) }
            pqs.forEach { it.pqSeed.fill(0); it.sealSk?.fill(0); it.pqEk?.fill(0) }
        }
    }

    /** The account credential kept with this room, if it still authorises this
     *  device as [participant] here at [now] with at least [minRemaining] seconds left. */
    private fun keptCredential(now: Long, minRemaining: Long): NostrEvent? {
        if (!viaAccount) return null
        val credential = runCatching { NostrEvent.fromJson(identityJson.getValue("credential")) }.getOrNull() ?: return null
        val check = verifyDeviceCredential(credential, id, now)
        if (check !is CredentialCheck.Valid || check.participant != participant || check.device != devicePubkey) return null
        val expiresAt = credential.tagValue("expiration")?.toLongOrNull() ?: return null
        return credential.takeIf { expiresAt - now >= minRemaining }
    }

    /** Stored classical X25519 seal keys for this room, newest first. */
    fun sealSecretKeys(): List<ByteArray> =
        (identityJson["sealKeys"] as? JsonArray).orEmpty().mapNotNull {
            runCatching { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.hexToBytes()?.takeIf { b -> b.size == 32 } }.getOrNull()
        }

    /** Stored paired ML-KEM-768 + classical seal keys for this room, newest first. */
    fun pqSealDecryptKeys(): List<PqSealDecryptKey> =
        (identityJson["pqSealKeys"] as? JsonArray).orEmpty().mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val seed = runCatching { (obj["pqSeed"] as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.hexToBytes()?.takeIf { b -> b.size == 64 } }.getOrNull()
                ?: return@mapNotNull null
            val sealSk = runCatching { (obj["sealSk"] as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.hexToBytes()?.takeIf { b -> b.size == 32 } }.getOrNull()
            PqSealDecryptKey(seed, sealSk)
        }

    /** Keeps a fresh credential and seal keys for this account and device so the next opening can reuse them. */
    fun keepingCredential(identity: RoomIdentity): SavedRoom {
        if (!viaAccount || identity !is PrimaryIdentity || identity.participant != participant || identity.devicePubkey != devicePubkey) return this
        val credential = identity.credential
        val check = verifyDeviceCredential(credential, id, credential.createdAt)
        if (check !is CredentialCheck.Valid || check.participant != participant || check.device != devicePubkey) return this
        val expiry = credential.tagValue("expiration")?.toLongOrNull() ?: return this
        if ((keptCredentialExpiry(credential.createdAt) ?: 0) >= expiry) return this
        val mergedSeals = (identity.sealKeys + sealSecretKeys()).distinctBy { it.toHex() }.take(128)
        val mergedPqs = (identity.pqSealKeys + pqSealDecryptKeys()).distinctBy { it.pqSeed.toHex() }.take(128)
        return changed {
            this["identity"] = JsonObject(identityJson.toMutableMap().apply {
                this["credential"] = credential.toJson()
                if (mergedSeals.isNotEmpty()) this["sealKeys"] = JsonArray(mergedSeals.map { JsonPrimitive(it.toHex()) })
                if (mergedPqs.isNotEmpty()) this["pqSealKeys"] = JsonArray(mergedPqs.map { pq ->
                    buildJsonObject {
                        put("pqSeed", pq.pqSeed.toHex())
                        pq.sealSk?.let { put("sealSk", it.toHex()) }
                    }
                })
            })
        }.also { it.validate() }
    }

    private fun accountNeeded(): String =
        "This room was joined as ${dev.forgesworn.kithmoot.account.shortNpub(participant)}. Sign in as that account to open it."

    /** Expired admission delegations cannot be renewed by a saved member. */
    fun host(now: Long): RoomInvitationHost? {
        if (nodeRoom != null || retired || movedOn || ended(now)) return null
        val host = storedHost() ?: return null
        return host.takeIf { verifyInvitationDelegation(it.invitation, it.delegation, now) != null }
    }

    /** Promotes an ordinary persistent room to hold its verified root inviter key
     *  shared by another of this account's devices. Upgrades both guest rooms
     *  without a host entry and rooms holding a delegated host chain. */
    fun withAdoptedOwnerKey(inviterSecretKey: ByteArray): SavedRoom {
        if (nodeRoom != null || "nativeAuthority" in json || retired || movedOn || anonymous) return this
        val payload = invitation ?: return this
        if (!payload.invitation.persistent) return this
        val expected = authority ?: payload.invitation.roomAuthority
        if (expected != payload.invitation.roomAuthority) return this
        if (inviterSecretKey.size != 32 || Schnorr.publicKeyHex(inviterSecretKey) != expected) return this
        val existing = runCatching { storedHost() }.getOrNull()
        if (existing != null && existing.delegation.isEmpty()) return this
        val adopted = RoomInvitationHost(payload.invitation, inviterSecretKey.copyOf(), emptyList())
        return changed {
            put("authority", expected)
            put("host", hostJson(adopted))
        }.also { it.validate() }
    }

    /**
     * Why this device can or cannot answer requests to join with the room's
     * link, for the log and for what the invite sheet promises. A link this
     * device holds only by delegation stops working here when the
     * delegation lapses, while the link itself still shows.
     */
    fun admissionStatus(now: Long): AdmissionStatus {
        if ("nativeAuthority" in json) return AdmissionStatus.Native
        if (retired) return AdmissionStatus.Unavailable("retired")
        if (movedOn) return AdmissionStatus.Unavailable("moved on")
        if (ended(now)) return AdmissionStatus.Unavailable("ended")
        val host = runCatching { storedHost() }.getOrNull() ?: return AdmissionStatus.Unavailable("no invitation key on this device")
        if (host.delegation.isEmpty()) return AdmissionStatus.Own
        val until = host.delegation.minOf { it.expiresAt }
        return if (verifyInvitationDelegation(host.invitation, host.delegation, now) != null) AdmissionStatus.Delegated(until)
            else AdmissionStatus.Unavailable(if (until <= now) "delegation expired at $until" else "delegation does not verify")
    }

    private fun storedHost(): RoomInvitationHost? {
        if ("nativeAuthority" in json) {
            require("host" !in json) { "Native and legacy authorities cannot coexist" }
            return null
        }
        val stored = json["host"]?.jsonObject ?: return null
        val payload = requireNotNull(invitation)
        val chain = stored.getValue("delegation").jsonArray.map { InvitationDelegation.fromJson(it.jsonObject) }
        require(chain.all { it.room == id })
        return RoomInvitationHost(payload.invitation, stored.text("key").keyBytes(), chain)
    }

    fun opened(now: Long): SavedRoom = changed { put("openedAt", now) }
    /** What a quiet room keeps on this device between visits: the drop-key
     *  counters spent this epoch, and the messages still waiting for a slot.
     *  See `session/QuietTransport.kt`. Null when nothing is kept. */
    val quietState: JsonObject? get() = json["quiet"] as? JsonObject
    fun withQuietState(state: JsonObject?): SavedRoom = changed { if (state == null) remove("quiet") else put("quiet", state) }
    fun renamed(name: String): SavedRoom = changed { put("name", cleanName(name, id)) }
    /** The rename this device last took as the room's shared name, with its
     *  order key, kept so a link written before the rename does not put the
     *  old name back and so this device can post it again after every copy
     *  has left the relays. Null while nobody has renamed the room. See
     *  `protocol/RoomName.kt`. */
    val sharedName: RoomNameRecord? get() = (json["sharedName"] as? JsonObject)?.let {
        val at = it.getValue("at").jsonPrimitive.long
        RoomNameRecord(it.text("name"), it.text("id"), at, sentAt = Math.floorDiv(at, 1000L))
    }
    /** The room's shared name is now [record]'s: kept with its order key, and
     *  this device's name for the room follows it. */
    fun withSharedName(record: RoomNameRecord): SavedRoom = changed {
        put("name", cleanName(record.name, id))
        put("sharedName", buildJsonObject {
            put("name", record.name)
            put("id", record.id)
            put("at", record.at)
        })
    }.also { it.validate() }

    /** Temporary, anonymous and person-identity rooms never persist artwork. */
    val canKeepLogo: Boolean get() = !anonymous && ends == null && !destruct && !retired && !movedOn &&
        policy?.quiet != true && !dev.forgesworn.kithmoot.session.isDmPolicy(policy)
    val sharedLogo: SavedRoomLogo? get() = if (canKeepLogo) SavedRoomLogo.read(json["sharedLogo"]) else null

    /** Invalid optional images fall back without making admission data unreadable. */
    fun withSharedLogo(record: RoomLogoRecord?, epoch: Int = 0): SavedRoom = changed {
        if (record == null || !canKeepLogo) remove("sharedLogo") else {
            val value = SavedRoomLogo(record.copy(by = null), epoch)
            require(SavedRoomLogo.read(value.toJson()) != null) { "Invalid room logo cache" }
            put("sharedLogo", value.toJson())
        }
    }
    fun inProject(project: String?): SavedRoom = changed {
        val clean = project?.trim()?.take(48).orEmpty()
        if (clean.isEmpty()) remove("project") else put("project", clean)
    }
    /** Learnt that the room self-destructs: from its closing rekey, or a
     *  later copy of its invitation. Sticky, so there is no way back. */
    fun withDestruct(): SavedRoom = if (destruct && "sharedLogo" !in json) this else changed {
        put("destruct", true); remove("sharedLogo")
    }.also { it.validate() }
    /** Lifetime learned from another admitted copy. Never extend an end or undo destruction. */
    fun withRoomLifetime(end: Long?, selfDestruct: Boolean, start: Long?): SavedRoom {
        if (!persistent) return this
        nodeRoom?.let { require(end == null || end == it.endsAt) { "The node room lifetime is pinned" } }
        val nextEnd = listOfNotNull(ends, end).minOrNull()
        val nextStart = listOfNotNull(startsAt, start).minOrNull()
        val nextDestruct = destruct || selfDestruct
        if (nextEnd == ends && nextStart == startsAt && nextDestruct == destruct) return this
        return changed {
            nextEnd?.let { put("ends", it) }
            nextStart?.let { put("startsAt", it) }
            if (nextDestruct) put("destruct", true)
            if (nextEnd != null || nextDestruct) remove("sharedLogo")
        }.also { it.validate() }
    }

    /** A new owner's room opens only after a relay accepts its initial speaker policy. */
    val pendingModerationAt: Long? get() = (json["pendingModerationAt"] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 }
    val pendingLiveAudio: Boolean get() = pendingModerationAt != null && json["pendingLiveAudio"] == JsonPrimitive(true)
    fun withPendingModeration(at: Long?, audio: Boolean = false): SavedRoom = changed {
        if (at == null) remove("pendingModerationAt") else put("pendingModerationAt", at)
        if (at != null && audio) put("pendingLiveAudio", true) else remove("pendingLiveAudio")
    }

    fun withDestructHeadsUp(): SavedRoom = if (destructHeadsUp) this else changed { put("destructHeadsUp", true) }
    fun withPinned(pinned: Boolean): SavedRoom = changed { if (pinned) put("pinned", JsonPrimitive(true)) else remove("pinned") }
    fun withRelays(relays: List<String>): SavedRoom = changed {
        require(relays.isNotEmpty() && relays.size <= 16)
        require(relays.all { it.startsWith("ws://") || it.startsWith("wss://") })
        put("relays", JsonArray(relays.map(::JsonPrimitive)))
    }.also { it.validate() }

    /** The newest signed `relays` record this device has taken from the
     *  room's authority, kept across visits so an old copy of the room does
     *  not re-adopt a version it has already moved past. Null until this
     *  room has ever seen one. Whether this record's copy in the control
     *  log is stale enough to repost is a per-visit judgement, not a saved
     *  one - see `RoomWork`'s in-memory `roomRelaysSeenAt`, which mirrors
     *  the web client keeping that clock only for the current session. */
    val roomRelayRecord: RoomRelaysRecord? get() = if (nodeRoom?.existing != null) null else (json["roomRelays"] as? JsonObject)?.let {
        RoomRelaysRecord(it.getValue("relays").jsonArray.map { url -> url.jsonPrimitive.content }, it.getValue("version").jsonPrimitive.long, it.text("sig"))
    }
    fun withRoomRelaysRecord(record: RoomRelaysRecord): SavedRoom = changed {
        put("roomRelays", buildJsonObject {
            put("relays", JsonArray(record.relays.map(::JsonPrimitive)))
            put("version", record.version)
            put("sig", record.sig)
        })
    }.also { it.validate() }

    /**
     * The group storage nodes this room lists, as this device holds them
     * (S5): the newest of what its signed group invitation and its
     * authority's `storage` ops said, kept across visits. A returning
     * member's opening reads no invitation, so this is what tells the app the
     * room keeps its files on its own computers. `[]` means the room's keeper
     * withdrew them all. Null for a room that has never named any.
     */
    val roomStorageRecord: RoomStorageRecord? get() = (json["roomStorage"] as? JsonObject)?.let { o ->
        val nodes = invitationStorageOf(o["nodes"]) ?: return@let null
        val version = (o["version"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull ?: return@let null
        RoomStorageRecord(nodes, version, (o["sig"] as? JsonPrimitive)?.takeIf { it.isString }?.content)
    }

    /** Hold [offered] if it is newer than what is held (see `adoptRoomStorage`); unchanged otherwise. */
    fun withRoomStorage(offered: RoomStorageRecord): SavedRoom {
        val next = adoptRoomStorage(roomStorageRecord, offered) ?: return this
        return changed { put("roomStorage", roomStorageJson(next)) }.also { it.validate() }
    }

    /** The room's own relays: the ones it was made on, fixed, at most eight.
     *  Every member's pool includes them, ahead of its own (see
     *  `RoomRelays.atOpen`); a room sheltered behind a Bothy uses only the
     *  ones its guard accepts. Empty for an anonymous room, whose link's
     *  onion relays are already its own, and any room that has not learnt
     *  them yet. */
    val roomRelays: List<String> get() = nodeRoom?.takeIf { it.existing != null }?.let { listOf(it.relay) } ?: json["fixedRelays"]?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList()
    /** [roomRelays] came from the room's signed group invitation, or this
     *  device made the room, rather than from a link's unsigned hints. */
    val roomRelaysSigned: Boolean get() = if (nodeRoom?.existing != null) true else json["fixedRelaysSigned"]?.jsonPrimitive?.boolean ?: false
    /** Every relay all of this room's members use: [roomRelays], then the
     *  ones its authority's newest `relays` record added. */
    val sharedRelays: List<String> get() = (roomRelays + (roomRelayRecord?.relays ?: emptyList())).distinct()

    /** Learns the room's relays. A signed list (from the group invitation)
     *  replaces whatever was held; an unsigned one (a link's hints) is taken
     *  only when nothing was. An empty list changes nothing. */
    fun withRoomRelays(relays: List<String>, signed: Boolean): SavedRoom {
        if (relays.isEmpty()) return this
        if (!signed && roomRelays.isNotEmpty()) return this
        if (relays == roomRelays && signed == roomRelaysSigned) return this
        return changed {
            put("fixedRelays", JsonArray(relays.map(::JsonPrimitive)))
            if (signed) put("fixedRelaysSigned", true) else remove("fixedRelaysSigned")
        }.also { it.validate() }
    }

    /** Remember [epoch] as told, keeping the highest; a null or no-higher hint changes nothing. */
    fun withEpochHint(epoch: Int?): SavedRoom {
        if (epoch == null || epoch < 0 || epoch <= (epochHint ?: -1)) return this
        return changed { put("epochHint", epoch.toLong()) }.also { it.validate() }
    }

    /**
     * Pin the room's authority from its invitation link, for a record saved
     * before the authority was recorded: the authority a member's own link
     * names (version 5), else the link's root inviter. That is what the web
     * client pins for the same link (`invitationAuthority`), and without it
     * the room never follows a rekey. A record with an authority, or with no
     * invitation (a legacy secret link), is unchanged.
     */
    fun withInvitationAuthority(): SavedRoom {
        if (authority != null) return this
        val authority = invitation?.invitation?.roomAuthority ?: return this
        return changed { put("authority", authority) }.also { it.validate() }
    }

    fun invitationRetired(): SavedRoom = changed { put("retired", true); remove("host") }

    /**
     * The version 8 link this room shares once its keeper asks first and has signed [bearer]
     * as the link's: the same page, relays, rules and name as the link kept now, naming this
     * room and its pinned authority. Null for a room with no authority or invitation link.
     */
    fun askFirstLinkUrl(bearer: String): String? {
        if (json["node"] != null || nativeAuthority != null) return null
        val pinned = authority ?: return null
        val payload = invitation ?: return null
        val key = bearer.hexToBytes()
        try {
            return encodeInvitationUrl(joinUrl.substringBefore('#'), RoomInvitation(key, pinned, ownerApprovedRoom = id),
                payload.relays, payload.policy, payload.name)
        } finally { key.fill(0) }
    }

    /** This room already shares the keeper's link [url] and keeps its keeper as its desk. */
    fun keepsAskFirstLink(url: String): Boolean {
        if (ownerApprovedEpoch?.desk != true || "host" in json) return false
        return joinUrl == url || runCatching { invitation?.invitation == decodeInvitationUrl(url)?.invitation }.getOrDefault(false)
    }

    /**
     * The room's keeper now asks before letting people in and has signed [url] as the room's
     * link: it becomes the link this device shares, this device stops answering any link of
     * its own, and the room is kept as one a keeper's desk brings up to date. A granted
     * rotation already kept stands; otherwise [held] is kept: the epoch this device is on,
     * with the room's rotatedAt as the keeper signed it. Saying it again changes nothing.
     */
    fun withAskFirstLink(url: String, held: OwnerApprovedRoomEpoch): SavedRoom {
        val pinned = requireNotNull(authority) { "A room with no authority has no keeper" }
        val decoded = requireNotNull(decodeInvitationUrl(url)) { "The link does not carry an invitation" }
        require(decoded.invitation.ownerApprovedRoom == id && decoded.invitation.canonicalInviter == pinned) {
            "The link must be this room's, from its authority"
        }
        if (keepsAskFirstLink(url)) return this
        val kept = ownerApprovedEpoch
        // The same invitation as kept is kept as it was written: a keeper's own link may carry
        // fields this app does not write.
        val same = invitation?.invitation == decoded.invitation
        return changed {
            if (!same) put("joinUrl", url)
            remove("host")
            put("retired", false)
            put("hostApproved", if (kept != null) {
                JsonObject(getValue("hostApproved").jsonObject + ("desk" to JsonPrimitive(true)))
            } else approvedJson(held.copy(desk = true)))
        }.also { it.validate() }
    }
    fun keysChanged(): SavedRoom = changed { put("movedOn", true); remove("host") }
    fun retainingHistory(previous: SavedRoom): SavedRoom {
        val previousNative = previous.nativeAuthority
        if (previousNative != null) {
            require(id == previous.id && participant == previous.participant && devicePubkey == previous.devicePubkey) {
                "Native keeper ownership cannot change through a bookmark refresh"
            }
            require("host" !in json) { "A bookmark cannot add a legacy signer to a native authority" }
            nativeAuthority?.let { require(it.pin == previousNative.pin) }
            // Keep the exact source invitation and public binding when an old link is reopened.
            if (invitation?.invitation != previous.invitation?.invitation) return previous.opened(openedAt)
            require(authority == null || authority == previousNative.authority)
        }
        // An old meeting link must not replace durable membership or creator authority.
        if (previous.invitation?.invitation?.persistent == true && invitation?.invitation?.persistent != true) {
            return previous.opened(openedAt)
        }
        return changed {
            if (previousNative != null) {
                put("nativeAuthority", previous.json.getValue("nativeAuthority"))
                put("authority", previousNative.authority)
                put("relays", previous.json.getValue("relays"))
                if (previousNative.route == RoomRoute.INTERNET) remove("route") else put("route", previousNative.route.stored)
                if (previous.movedOn) put("movedOn", true)
            }
            // A bookmark/link refresh cannot silently re-enable room internet traffic.
            previous.json["route"]?.let { this["route"] = it }
            // The end is the room's, not the link's: a later opening that did
            // not learn it (a synced bookmark) must not forget it.
            if (ends == null) previous.ends?.let { put("ends", it) }
            // So is self-destruct, which no later opening takes back, and
            // when this device first knew the room, which the countdown scales by.
            if (previous.destruct) put("destruct", true)
            previous.startsAt?.let { put("startsAt", it) }
            if (previous.destructHeadsUp) put("destructHeadsUp", true)
            // What this device was told about the room's epoch is the room's too.
            previous.epochHint?.takeIf { it > (epochHint ?: -1) }?.let { put("epochHint", it.toLong()) }
            // So are its relays: a link's hints never displace what the
            // room's signed invitation said, and an authority's record is kept.
            if (previous.roomRelays.isNotEmpty() && (roomRelays.isEmpty() || (previous.roomRelaysSigned && !roomRelaysSigned))) {
                put("fixedRelays", JsonArray(previous.roomRelays.map(::JsonPrimitive)))
                if (previous.roomRelaysSigned) put("fixedRelaysSigned", true) else remove("fixedRelaysSigned")
            }
            if (roomRelayRecord == null) previous.json["roomRelays"]?.let { this["roomRelays"] = it }
            // So are its storage nodes: the newer of the two lists stands.
            previous.roomStorageRecord?.let { held ->
                val mine = roomStorageRecord
                if (mine == null || held.version > mine.version) put("roomStorage", roomStorageJson(held))
            }
            // A link refresh keeps the same person's private chat label.
            if (id == previous.id && participant == previous.participant) previous.chatLabel?.let { put("chatLabel", it) }
            // A name the room's members chose outranks whatever the link said.
            if (sharedName == null) previous.sharedName?.let { shared ->
                previous.json["sharedName"]?.let { this["sharedName"] = it }
                put("name", cleanName(shared.name, id))
            }
            if (id == previous.id && participant == previous.participant && devicePubkey == previous.devicePubkey &&
                ends == null && previous.ends == null && !destruct && !previous.destruct && canKeepLogo && sharedLogo == null) {
                previous.sharedLogo?.let { put("sharedLogo", it.toJson()) }
            } else if (!canKeepLogo || previous.ends != null || previous.destruct) remove("sharedLogo")
            put("retirements", JsonArray(previous.retirements.map { it.toJson() }))
            // A move this device has seen stays seen: its getter checks it against this copy again.
            if (json["node"] == null && "nodeAnnounced" !in json) previous.json["nodeAnnounced"]?.let { this["nodeAnnounced"] = it }
            if (invitation?.invitation == previous.invitation?.invitation && previous.retired) {
                put("retired", true)
                remove("host")
            }
        }.also { if (previousNative != null || it.nativeAuthority != null) it.validate() }
    }

    /**
     * A temporary link this device made itself, for a member that cannot answer
     * for the room's current link: one held by a delegation that has run out, or
     * made on another device. Nothing retires the old link, because only its
     * maker could sign that; it simply stops being this device's link.
     */
    fun withOwnInvitation(host: RoomInvitationHost, url: String): SavedRoom {
        require(nativeAuthority == null) { "A native room's link belongs to its keeper" }
        require(host.delegation.isEmpty() && !host.invitation.persistent)
        // The link names the authority every member pinned (version 5), so a
        // newcomer let in with it follows the room's rekeys and catches up.
        val pinned = requireNotNull(authority) { "A room with no authority has no link of a member's own" }
        require(host.invitation.roomAuthority == pinned) { "The link must name this room's authority" }
        val decoded = requireNotNull(decodeInvitationUrl(url)) { "The link does not carry this invitation" }
        require(decoded.invitation == host.invitation && decoded.invitation.roomAuthority == pinned) { "The link does not carry this invitation" }
        return changed {
            put("joinUrl", url)
            put("host", hostJson(host))
            put("retired", false)
        }.also { it.validate() }
    }

    /**
     * The newest signed `ask-first-state` this phone, the maker of a room made in a browser,
     * holds for it: whether it asks before letting people in. Null for every other room.
     */
    val askFirstState: dev.forgesworn.kithmoot.protocol.SignedAskFirstState? get() = json["askFirst"]?.jsonObject?.let {
        dev.forgesworn.kithmoot.protocol.SignedAskFirstState(dev.forgesworn.kithmoot.protocol.AskFirstState(
            it.getValue("on").jsonPrimitive.boolean, it.getValue("can").jsonPrimitive.boolean, it.getValue("version").jsonPrimitive.long),
            it.getValue("sig").jsonPrimitive.content)
    }

    /** This room can be kept with a link that knocks (version 8): a primary identity on the
     *  internet route, neither anonymous nor quiet nor run by this phone's own keeper. */
    val canKeepKnockingLink: Boolean get() = !secondary && !anonymous && route == RoomRoute.INTERNET &&
        policy?.quiet != true && json["nativeAuthority"] == null && json["node"] == null

    /** When this phone last told the room about its change to asking first, in unix seconds. */
    val askFirstAnnounced: Long? get() = json["askFirstAnnounced"]?.jsonPrimitive?.longOrNull

    /** The link this phone retired on changing the room to asking first, signed, to say again. */
    val askFirstRetirement: NostrEvent? get() = if (askFirstState != null && "host" in json) retirements.lastOrNull() else null

    /**
     * This phone, the room's maker, changes the room to asking first, in one write before
     * anybody hears of it: [host] answers the new link [url] (version 8, the same inviter key),
     * [retirement] is the old link's signed tombstone, [held] is the epoch the switch rekeyed
     * to with the room's rotatedAt, kept as a room whose desk is this phone, and [state] is the
     * signed word that it asks. As the web's `changeToAskFirst` store.
     */
    fun askingFirst(host: RoomInvitationHost, url: String, retirement: NostrEvent, held: OwnerApprovedRoomEpoch,
                    state: dev.forgesworn.kithmoot.protocol.SignedAskFirstState): SavedRoom {
        require(retirements.size < 128) { "Too many saved invitation changes" }
        val before = requireNotNull(invitation).invitation
        require(before.ownerApprovedRoom == null) { "This room already asks before letting people in" }
        require(decodeInvitationRetirement(retirement, before)) { "The tombstone is not this room's link's" }
        val decoded = requireNotNull(decodeInvitationUrl(url)) { "The link does not carry this invitation" }
        require(decoded.invitation == host.invitation && host.invitation.ownerApprovedRoom == id &&
            host.invitation.canonicalInviter == authority && host.delegation.isEmpty()) { "The link must be this room's, from its authority" }
        return changed {
            put("joinUrl", url)
            put("host", hostJson(host))
            put("retired", false)
            put("retirements", JsonArray(retirements.map { it.toJson() } + retirement.toJson()))
            put("hostApproved", approvedJson(held.copy(desk = true)))
            put("askFirst", askFirstJson(state))
            remove("askFirstAnnounced")
        }.also { it.validate() }
    }

    /** A newer signed state from this phone, the room's maker; an older one changes nothing. */
    fun withAskFirstState(state: dev.forgesworn.kithmoot.protocol.SignedAskFirstState): SavedRoom {
        val held = askFirstState
        if (held != null && held.state.version >= state.state.version) return this
        return changed { put("askFirst", askFirstJson(state)) }.also { it.validate() }
    }

    fun askFirstAnnouncedAt(at: Long): SavedRoom = changed { put("askFirstAnnounced", at) }

    /** Save both the new capability and the old signed tombstone before publishing. */
    fun rotated(host: RoomInvitationHost, url: String, retirement: NostrEvent): SavedRoom {
        require(retirements.size < 128) { "Too many saved invitation changes" }
        require(decodeInvitationRetirement(retirement, requireNotNull(invitation).invitation))
        return changed {
            put("joinUrl", url)
            put("host", hostJson(host))
            put("retired", false)
            put("retirements", JsonArray(retirements.map { it.toJson() } + retirement.toJson()))
        }.also { it.validate() }
    }

    /** Keep the complete original record and identity; only its selected
     * route and public invitation change. Old routing metadata remains in
     * custody for explicit recovery and is never used for node traffic. */
    /** Preserve the agent admission rule even though the older Android
     * RoomPolicy DTO does not expose it. All other fields use its canonical
     * parsed values; NodeRooms validates the complete signed evidence. */
    internal fun migrationPolicyEvidence(): JsonObject? {
        nodeRoom?.let {return it.existing?.policy}
        val parsed=policy?.toJson() ?: return null
        val fragment=java.net.URI(joinUrl).rawFragment ?: return parsed
        val payload=Json.parseToJsonElement(String(java.util.Base64.getUrlDecoder().decode(fragment),Charsets.UTF_8)).jsonObject
        val agents=(payload["a"] as? JsonObject)?.get("agents")
        return if(agents==null)parsed else JsonObject(parsed+("agents" to agents))
    }

    /**
     * A destination this device has seen announced for the room, signed by the
     * authority this copy pinned and matching it, that this device has not yet
     * followed. While it stands nothing this person writes goes on the old
     * route: it waits in the outbox for the node. Kept so a restart, the
     * background service and a notification reply all know before the room's
     * control channel has been read again. Null once followed, and for any
     * record this copy can no longer confirm.
     */
    internal val announcedNode: NodeRoomRecord? get() {
        if (json["node"] != null) return null
        val raw = json["nodeAnnounced"] as? JsonObject ?: return null
        val pinned = authority ?: return null
        val at = runCatching { NostrEvent.fromJson(raw).createdAt }.getOrNull() ?: return null
        return NodeRooms.read(raw, at, pinned)?.takeIf { dev.forgesworn.kithmoot.node.existingNodeMatches(this, it) }
    }

    /** Remember [node] as this room's announced destination; an older one never replaces a newer. */
    internal fun withAnnouncedNode(node: NodeRoomRecord): SavedRoom {
        require(json["node"] == null && dev.forgesworn.kithmoot.node.existingNodeMatches(this, node))
        announcedNode?.let { held -> if (held.event.id == node.event.id || held.event.createdAt > node.event.createdAt) return this }
        return changed { put("nodeAnnounced", node.wire) }.also { it.validate() }
    }

    internal fun withExistingNodeDestination(node: NodeRoomRecord, now: Long): SavedRoom {
        val existing = requireNotNull(node.existing)
        require(node.room == id && node.authority == authority && node.endsAt == ends && existing.destruct == destruct)
        require(dev.forgesworn.kithmoot.node.samePolicyEvidence(existing.policy, migrationPolicyEvidence()))
        require(nodeRoom == null || nodeRoom?.event?.id == node.event.id) { "Another node destination is already saved" }
        val source = json["nodeSource"] ?: JsonPrimitive(joinUrl)
        return changed {
            remove("nodeAnnounced")
            put("node", node.wire); put("nodeSource", source)
            put("joinUrl", JsonPrimitive(NodeRooms.encodeLink(joinUrl.substringBefore('#'), node.wire, now)))
        }.also { it.validate() }
    }

    private fun changed(block: MutableMap<String, JsonElement>.() -> Unit): SavedRoom =
        SavedRoom(JsonObject(json.toMutableMap().apply(block)))

    override fun toString(): String = "SavedRoom(id=$id, secrets=<redacted>)"

    private fun validate() {
        val selectedRoute = route
        require(selectedRoute.internet || !destruct) { "Self-destructing rooms still need their Internet cleanup route." }
        require(!selectedRoute.nearby || (!anonymous && policy?.quiet != true)) {
            "Nearby routes are not yet available for anonymous or quiet rooms."
        }
        require(id.matches(Regex("[0-9a-f]{64}")))
        require(deriveRoom(secret).roomId == id)
        require(name.isNotBlank() && name.length <= 80)
        require(openedAt >= 0)
        require(relays.size <= 16 && (!selectedRoute.internet || relays.isNotEmpty())) { "Configure this room’s relays before choosing an Internet connection." }
        require(relays.all { it.startsWith("wss://") || it.startsWith("ws://") })
        if (anonymous) TorOnlyRelayUrls.assertRoomTransport(relays, emptyList())
        authority?.let { require(it.matches(Regex("[0-9a-f]{64}"))) }
        json["epochHint"]?.let { require(it is JsonPrimitive && !it.isString && (it.intOrNull ?: -1) >= 0) }
        json["ends"]?.let { require(it is JsonPrimitive && !it.isString && (it.longOrNull ?: 0L) > 0L) }
        if (ends != null) require(persistent) { "Only a group room can end." }
        json["destruct"]?.let { require(it is JsonPrimitive && !it.isString && it.booleanOrNull == true) }
        if (destruct) require(persistent) { "Only a group room can self-destruct." }
        json["startsAt"]?.let { require(it is JsonPrimitive && !it.isString && (it.longOrNull ?: -1L) >= 0L) }
        json["destructHeadsUp"]?.let { require(it is JsonPrimitive && !it.isString && it.booleanOrNull == true) }
        // Only its shape: an announcement this copy can no longer confirm reads as none, and never stops the room loading.
        json["nodeAnnounced"]?.let { require(it is JsonObject && it.toString().length <= 8192) }
        val node = nodeRoom
        if (node != null) {
            require(node.room == id && node.authority == authority && node.endsAt == ends && !anonymous && route == RoomRoute.INTERNET)
            require(NodeRooms.parseLink(joinUrl, node.event.createdAt)?.event?.id == node.event.id) { "The node room link must remain ask-only" }
            require(relays == listOf(node.relay) && roomRelays == listOf(node.relay) && roomRelaysSigned && roomRelayRecord == null)
            if (node.existing == null) {
                require(destruct && !secondary && json["nodeSource"] == null)
                require(json["host"] == null && json["nativeAuthority"] == null && json["roomStorage"] == null && json["sharedLogo"] == null)
            } else {
                require(destruct == requireNotNull(node.existing).destruct)
                val source = json["nodeSource"]
                if (source == null) {
                    // A newcomer has only its private admission and the signed
                    // ask-only link. It never held an original invitation.
                    require(!secondary && json["host"] == null && json["nativeAuthority"] == null)
                    require(json.getValue("relays").jsonArray.map { it.jsonPrimitive.content } == listOf(node.relay))
                    require(json["fixedRelays"]?.jsonArray?.map { it.jsonPrimitive.content } == listOf(node.relay))
                } else {
                    require(source is JsonPrimitive && source.isString && source.content.length <= 32768)
                    val original = SavedRoom(JsonObject((json - "node" - "nodeSource") + ("joinUrl" to source)))
                    original.validate()
                    require(original.id == id && original.authority == node.authority &&
                        dev.forgesworn.kithmoot.node.samePolicyEvidence(original.policy?.toJson(), policy?.toJson()) &&
                        dev.forgesworn.kithmoot.node.samePolicyEvidence(original.migrationPolicyEvidence(), node.existing?.policy))
                }
            }
        } else if (invitation == null) require(decodeJoinUrl(joinUrl).secret.contentEquals(secret))
        val ownerRoom = invitation?.invitation?.ownerApprovedRoom
        val approved = ownerApprovedEpoch
        require((ownerRoom == null) == (approved == null)) { "This room needs an approved fresh key." }
        if (approved != null) {
            require(ownerRoom == id && authority == invitation?.invitation?.canonicalInviter &&
                !secondary && !anonymous && selectedRoute == RoomRoute.INTERNET && policy?.quiet != true && json["nativeAuthority"] == null)
            require(approved.key.epoch in 1..MAX_EPOCH && approved.rotatedAt > 0 && !approved.key.secret.contentEquals(secret))
            require(approved.passed.all { it.epoch in 1 until approved.key.epoch && it.leftAt > 0 })
            val kept = json.getValue("hostApproved").jsonObject
            kept["desk"]?.let { require(it is JsonPrimitive && !it.isString && it.booleanOrNull == true) }
        }
        // The maker's signed word on asking first goes only with the link that knocks.
        if ("askFirst" in json) {
            val signed = requireNotNull(askFirstState)
            require(approved?.desk == true && signed.state.version >= 0 && signed.sig.matches(Regex("[0-9a-f]{128}")))
        }
        Schnorr.publicKeyHex(identityJson.text("deviceKey").keyBytes())
        when (identityJson.text("type")) {
            "primary" -> {
                require("credential" !in identityJson)
                Schnorr.publicKeyHex(identityJson.text("participantKey").keyBytes())
            }
            "secondary" -> {
                require("participantKey" !in identityJson)
                val credential = NostrEvent.fromJson(identityJson.getValue("credential"))
                require(SecondaryIdentity.adopt(credential, identityJson.text("deviceKey").keyBytes(), id, credential.createdAt) != null)
            }
            "account" -> {
                require("participantKey" !in identityJson)
                require(identityJson.text("participant").matches(Regex("[0-9a-f]{64}")))
                // A kept credential is this account's, for this device in this room.
                identityJson["credential"]?.let {
                    val credential = NostrEvent.fromJson(it)
                    val check = verifyDeviceCredential(credential, id, credential.createdAt)
                    require(check is CredentialCheck.Valid && check.participant == participant && check.device == devicePubkey)
                }
            }
            else -> error("Unknown saved identity")
        }
        if (anonymous) require(!secondary && !viaAccount) { "Anonymous rooms need a local primary identity." }
        nativeAuthority?.let { binding ->
            require("host" !in json && !secondary && !anonymous && policy?.quiet != true)
            require(binding.room == id && binding.authority == authority && binding.participant == participant && binding.device == devicePubkey)
            require(invitation?.invitation?.let { it.persistent && it.canonicalInviter == binding.authority } == true)
            require(json.getValue("nativeAuthority").jsonObject.text("invitation") == deriveInvitationId(requireNotNull(invitation).invitation))
            require(binding.route == selectedRoute) { "Native authority route needs an explicit journal policy transition" }
            require(binding.relays == if (selectedRoute.internet) relays.map(::canonicalRelayUrl).sorted() else emptyList<String>()) {
                "Native authority relays need an explicit journal policy transition"
            }
        }
        storedHost()
        require(retirements.size <= 128)
        require(retirements.all { it.kind == KIND_INVITATION_RETIREMENT && Events.verify(it) })
        roomRelayRecord?.let { require(it.relays.isNotEmpty() && it.relays.size <= MAX_ROOM_RELAYS && it.version >= 0 && it.sig.matches(Regex("[0-9a-f]{128}"))) }
        json["fixedRelays"]?.let { require(invitationRelaysOf(it) != null) { "The room's relays are not a valid list." } }
        json["roomStorage"]?.let { stored ->
            val record = requireNotNull(roomStorageRecord) { "The room's storage list is not valid." }
            require(stored.jsonObject.keys.all { it in setOf("nodes", "version", "sig") } && record.version >= 0 &&
                record.sig?.matches(Regex("[0-9a-f]{128}")) != false) { "The room's storage list is not valid." }
        }
        json["sharedName"]?.let {
            val shared = requireNotNull(sharedName)
            require(DisplayName.sanitise(shared.name) == shared.name && shared.id.matches(Regex("[0-9a-f]{32}")) && shared.at > 0) { "The room's shared name is not valid." }
        }
        json["fixedRelaysSigned"]?.let { require(it is JsonPrimitive && it.booleanOrNull == true && roomRelays.isNotEmpty()) }
    }

    companion object {
        internal fun createNodeGuest(secret: ByteArray, identity: RoomIdentity, node: NodeRoomRecord,
            joinUrl: String, now: Long, accountOwned: Boolean): SavedRoom =
            create(secret, identity, joinUrl, listOf(node.relay), "Room ${node.room.take(8)}", now,
                null, node.authority, ends = node.endsAt, roomRelays = listOf(node.relay), roomRelaysSigned = true,
                destruct = node.existing?.destruct ?: true, nodeRoom = node, accountOwned = accountOwned)

        fun create(secret: ByteArray, identity: RoomIdentity, joinUrl: String, relays: List<String>,
                   name: String, now: Long, host: RoomInvitationHost?, authority: String?, anonymous: Boolean = false,
                   ends: Long? = null, roomRelays: List<String> = emptyList(), roomRelaysSigned: Boolean = false,
                   destruct: Boolean = false, route: RoomRoute = RoomRoute.INTERNET, nodeRoom: NodeRoomRecord? = null,
                   accountOwned: Boolean = false, ownerApprovedEpoch: OwnerApprovedRoomEpoch? = null): SavedRoom {
            require(!accountOwned || nodeRoom != null && identity is PrimaryIdentity)
            val id = deriveRoom(secret).roomId
            return SavedRoom(buildJsonObject {
                put("id", id)
                put("secret", secret.toHex())
                put("joinUrl", joinUrl)
                nodeRoom?.let { put("node", it.wire) }
                put("relays", JsonArray(relays.map(::JsonPrimitive)))
                put("name", cleanName(name, id))
                put("openedAt", now)
                if (route != RoomRoute.INTERNET) put("route", route.stored)
                if (anonymous) put("anonymous", true)
                ends?.let { put("ends", it); put("startsAt", now) }
                if (destruct) put("destruct", true)
                if (roomRelays.isNotEmpty()) {
                    put("fixedRelays", JsonArray(roomRelays.map(::JsonPrimitive)))
                    if (roomRelaysSigned) put("fixedRelaysSigned", true)
                }
                authority?.let { put("authority", it) }
                ownerApprovedEpoch?.let { approved -> put("hostApproved", approvedJson(approved)) }
                put("identity", buildJsonObject {
                    put("deviceKey", identity.deviceSecretKey.toHex())
                    if (identity.sealKeys.isNotEmpty()) put("sealKeys", JsonArray(identity.sealKeys.take(128).map { JsonPrimitive(it.toHex()) }))
                    if (identity.pqSealKeys.isNotEmpty()) put("pqSealKeys", JsonArray(identity.pqSealKeys.take(128).map { pq ->
                        buildJsonObject {
                            put("pqSeed", pq.pqSeed.toHex())
                            pq.sealSk?.let { put("sealSk", it.toHex()) }
                        }
                    }))
                    when (identity) {
                        is PrimaryIdentity -> {
                            val key = if (accountOwned) null else identity.participantKeyForStorage()
                            if (key != null) {
                                put("type", "primary")
                                put("participantKey", key.toHex())
                            } else {
                                put("type", "account")
                                put("participant", identity.participant)
                                put("credential", identity.credential.toJson())
                            }
                        }
                        is SecondaryIdentity -> {
                            put("type", "secondary")
                            put("credential", identity.credential.toJson())
                        }
                    }
                })
                host?.let { put("host", hostJson(it)) }
            }).also { it.validate() }
        }

        internal fun decode(json: JsonObject): SavedRoom = SavedRoom(json).also { it.validate() }
        private fun cleanName(value: String, id: String): String = value.trim().take(80).ifEmpty { "Room ${id.take(8)}" }
        /** A grant's rotation as kept; a grant from before desks is kept exactly as it always was. */
        private fun approvedJson(approved: OwnerApprovedRoomEpoch): JsonObject = buildJsonObject {
            put("epoch", approved.key.epoch)
            put("key", approved.key.secret.toHex())
            put("rotatedAt", approved.rotatedAt)
            if (approved.desk) put("desk", true)
            if (approved.passed.isNotEmpty()) put("passed", JsonArray(approved.passed.map { left ->
                buildJsonObject { put("epoch", left.epoch); put("key", left.secret.toHex()); put("leftAt", left.leftAt) }
            }))
        }
        private fun askFirstJson(signed: dev.forgesworn.kithmoot.protocol.SignedAskFirstState): JsonObject = buildJsonObject {
            put("on", signed.state.on)
            put("can", signed.state.can)
            put("version", signed.state.version)
            put("sig", signed.sig)
        }

        private fun hostJson(host: RoomInvitationHost): JsonObject = buildJsonObject {
            put("key", host.inviterSecretKey.toHex())
            put("delegation", JsonArray(host.delegation.map { it.toJson() }))
        }
    }
}

/** Everything a chat event needs signed: never the participant key. Contains a secret. */
class HeadlessSigning(
    val participant: String,
    val credential: NostrEvent,
    val deviceSecretKey: ByteArray,
    val sealKeys: List<ByteArray> = emptyList(),
    val pqSealKeys: List<PqSealDecryptKey> = emptyList(),
    val activePqSealEk: String? = null,
) {
    /** When [credential] stops authorising this device; zero if it does not say. */
    val credentialExpiresAt: Long get() = credential.tagValue("expiration")?.toLongOrNull() ?: 0L
    override fun toString(): String = "HeadlessSigning(redacted)"
}

private fun JsonObject.text(key: String): String = getValue(key).jsonPrimitive.content
private fun String.keyBytes(): ByteArray = hexToBytes().also { require(it.size == 32) }
private fun MutableMap<String, JsonElement>.put(key: String, value: String) { this[key] = JsonPrimitive(value) }
private fun MutableMap<String, JsonElement>.put(key: String, value: Boolean) { this[key] = JsonPrimitive(value) }
private fun MutableMap<String, JsonElement>.put(key: String, value: Long) { this[key] = JsonPrimitive(value) }

private fun roomStorageJson(record: RoomStorageRecord): JsonObject = buildJsonObject {
    put("nodes", JsonArray(record.nodes.map(::JsonPrimitive)))
    put("version", record.version)
    record.sig?.let { put("sig", it) }
}

/** See [SavedRoom.admissionStatus]. */
sealed interface AdmissionStatus {
    /** The room's own keeper answers on this device. */
    data object Native : AdmissionStatus
    /** This device created the link and answers for it for as long as the link lasts. */
    data object Own : AdmissionStatus
    /** This device answers for the link until [until], by a delegation from the device that made it. */
    data class Delegated(val until: Long) : AdmissionStatus
    /** Nobody on this device answers for the link. */
    data class Unavailable(val reason: String) : AdmissionStatus
}
