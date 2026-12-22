package dev.forgesworn.kithmoot.protocol

import dev.forgesworn.kithmoot.crypto.Digests
import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.Nip44
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.hexToBytes
import dev.forgesworn.kithmoot.crypto.toHex
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

const val KIND_INVITATION_REQUEST: Int = 20466
const val KIND_INVITATION_GRANT: Int = 20467
const val KIND_INVITATION_RETIREMENT: Int = 1461
const val INVITATION_ID_INFO: String = "kithmoot/v2/invitation-id"
const val INVITATION_REQUEST_KEY_INFO: String = "kithmoot/v2/invitation-request-key"
private const val OWNER_INVITATION_ID_INFO = "kithmoot/v8/invitation-id"
private const val OWNER_INVITATION_REQUEST_KEY_INFO = "kithmoot/v8/invitation-request-key"
private val ROOM_HEX = Regex("^[0-9a-fA-F]{64}$")
const val INVITATION_ACCOUNT_PROOF: String = "kithmoot/v2/invitation-account-proof"
const val INVITATION_MAX_AGE_SECONDS: Long = 90
const val INVITATION_DELEGATION_TTL_SECONDS: Long = 12 * 60 * 60
const val MAX_INVITATION_DELEGATION_DEPTH: Int = 16

/** A share-link capability. The bearer is not the room traffic secret. */
/**
 * What a share link grants. [authority] is the room's authority when it is
 * not [inviter]: a member's own link (version 5, `o`) for a room somebody
 * else started, whose fresh [inviter] key answers requests to join while the
 * key that signs the room's rekeys stays the one every member pinned. It
 * plays no part in equality: the rendezvous is the bearer and the inviter.
 * Mirrors fold-kit 0.15.0's `RoomInvitation.authority`.
 */
class RoomInvitation(
    val bearer: ByteArray,
    val inviter: String,
    val persistent: Boolean = false,
    authority: String? = null,
    ownerApprovedRoom: String? = null,
) {
    init {
        require(bearer.size == 32) { "an invitation bearer is 32 bytes" }
        require(inviter.matches(Regex("^[0-9a-fA-F]{64}$"))) { "an inviter is a 32-byte hex pubkey" }
        require(authority == null || authority.matches(Regex("^[0-9a-fA-F]{64}$"))) { "a room authority is a 32-byte hex pubkey" }
        // A member's own link only ever asks: a group link that admits by
        // itself is the authority's to make, as fold-kit's encodeRoomLink rules.
        require(!persistent || authority == null || authority.equals(inviter, ignoreCase = true)) { "a group link cannot name another authority" }
        require(ownerApprovedRoom == null || (ROOM_HEX.matches(ownerApprovedRoom) && !persistent && authority == null)) {
            "an owner-approved invitation must name its own room authority"
        }
    }

    val canonicalInviter: String = inviter.lowercase()

    /** The room's authority when it differs from the inviter, lower-case; null otherwise. */
    val authority: String? = authority?.lowercase()?.takeIf { it != canonicalInviter }

    /** The original room id for an invitation to its host-approved key. */
    val ownerApprovedRoom: String? = ownerApprovedRoom?.lowercase()

    /** The key a joiner pins as the room's authority: [authority], else the inviter. */
    val roomAuthority: String get() = authority ?: canonicalInviter

    /** The same invitation naming [authority] as the room's (null for its own inviter). */
    fun withAuthority(authority: String?): RoomInvitation = RoomInvitation(bearer, inviter, persistent, authority, ownerApprovedRoom)

    override fun equals(other: Any?): Boolean =
        other is RoomInvitation && bearer.contentEquals(other.bearer) && canonicalInviter == other.canonicalInviter &&
            persistent == other.persistent && ownerApprovedRoom == other.ownerApprovedRoom

    override fun hashCode(): Int =
        31 * (31 * (31 * bearer.contentHashCode() + canonicalInviter.hashCode()) + persistent.hashCode()) + ownerApprovedRoom.hashCode()
}

data class InvitationDelegation(
    val invitation: String,
    val room: String,
    val issuer: String,
    val delegate: String,
    val expiresAt: Long,
    val sig: String,
) {
    fun toJson(): JsonObject = buildJsonObject {
        put("invitation", invitation)
        put("room", room)
        put("issuer", issuer)
        put("delegate", delegate)
        put("expiresAt", expiresAt)
        put("sig", sig)
    }

    companion object {
        fun fromJson(json: JsonObject): InvitationDelegation = InvitationDelegation(
            invitation = json.getValue("invitation").jsonPrimitive.content.lowercase(),
            room = json.getValue("room").jsonPrimitive.content.lowercase(),
            issuer = json.getValue("issuer").jsonPrimitive.content.lowercase(),
            delegate = json.getValue("delegate").jsonPrimitive.content.lowercase(),
            expiresAt = json.getValue("expiresAt").jsonPrimitive.long,
            sig = json.getValue("sig").jsonPrimitive.content.lowercase(),
        )
    }
}

/** A root creator or an admitted member delegated to keep this link live. */
class RoomInvitationHost(
    val invitation: RoomInvitation,
    val inviterSecretKey: ByteArray,
    val delegation: List<InvitationDelegation> = emptyList(),
) {
    init {
        require((!invitation.persistent && invitation.ownerApprovedRoom == null) || delegation.isEmpty()) {
            "this invitation does not allow delegation"
        }
        require(inviterSecretKey.size == 32) { "an inviter secret key is 32 bytes" }
        require(
            verifyInvitationDelegation(invitation, delegation, 0L) == Schnorr.publicKeyHex(inviterSecretKey),
        ) {
            "the responder is not delegated for the invitation"
        }
    }
}

data class RoomAdmission(
    val secret: ByteArray,
    val delegate: RoomInvitationHost?,
    /** A conference room's end, unix seconds, from its group invitation; null for a room that does not end. */
    val endsAt: Long? = null,
    /** The room's own relays, from its group invitation: every member's pool includes them. Null when it names none. */
    val relays: List<String>? = null,
    /**
     * The epoch the responder says the room is at: a hint, not a key. [secret]
     * opens epoch 0; a joiner told a later epoch asks the room's authority for
     * it before it says anything (fold-kit `RoomAdmission.epoch`). Null when
     * the responder did not say, which is a responder that predates epochs.
     */
    val epoch: Int? = null,
    /**
     * The room self-destructs (fold-kit 0.9.0): when it ends, by its time or
     * by its authority closing it, every member's device deletes what it
     * wrote there and forgets the room. From `"destruct": true` in the group
     * invitation's encrypted body; sticky across copies (see
     * `requestPersistentAdmission`). False for every room before it.
     */
    val destruct: Boolean = false,
    /**
     * The room's own storage nodes, from its group invitation (fold-kit
     * 0.14.0): a room that lists any keeps its files on them, and `[]` means
     * its keeper withdrew them all. Null when no copy names storage, which
     * says nothing about it. See `InvitationStorage.kt`.
     */
    val storage: List<String>? = null,
    /** The `created_at` of the copy [storage] came from: what orders it against a signed `storage` op. */
    val storageAt: Long? = null,
    /** Only a verified v8 host grant carries the approved traffic key. */
    val ownerApprovedEpoch: OwnerApprovedRoomEpoch? = null,
)

data class OwnerApprovedRoomEpoch(
    val key: RoomEpoch,
    val rotatedAt: Long,
    /**
     * The grant names the room's authority as its desk (`desk: "authority"`): it answers epoch
     * requests for this room, so a member that misses a rekey may ask it, and only it, to catch
     * up. False for every grant that says nothing, which is every grant before keeper rooms
     * asked first. fold-kit's `OwnerApprovedRoomEpoch.desk`.
     */
    val desk: Boolean = false,
    /**
     * The room's earlier epochs a member still reads, oldest first: each after epoch 0 and
     * before [key]'s, listed once, at most [MAX_HISTORY_EPOCHS], left between [rotatedAt] and
     * the grant and within [HISTORY_WINDOW_SECONDS] of it. Empty when there are none.
     */
    val passed: List<LeftEpoch> = emptyList(),
)

class OwnerApprovedRoomAdmission(val secret: ByteArray, val epoch: OwnerApprovedRoomEpoch)

class InvitationPayload(
    val invitation: RoomInvitation,
    val relays: List<String>,
    val policy: RoomPolicy?,
    /**
     * The room's name as the link that invited this device spelt it (`n`),
     * sanitised as a display name is, since a link is text a stranger wrote.
     * What a joiner calls the room until its members' shared name arrives.
     * Null when the link names none, or only something unprintable. Mirrors
     * fold-kit's `parseRoomLink` `name`.
     */
    val name: String? = null,
)

fun createRoomInvitation(persistent: Boolean = false, ownerApprovedRoom: String? = null): RoomInvitationHost {
    val secretKey = Entropy.bytes(32)
    return RoomInvitationHost(
        RoomInvitation(Entropy.bytes(32), Schnorr.publicKeyHex(secretKey), persistent, ownerApprovedRoom = ownerApprovedRoom),
        secretKey,
    )
}

fun deriveInvitationId(invitation: RoomInvitation): String =
    Digests.hkdfSha256(
        invitation.bearer,
        invitation.ownerApprovedRoom?.hexToBytes(),
        (if (invitation.ownerApprovedRoom == null) INVITATION_ID_INFO else OWNER_INVITATION_ID_INFO).toByteArray(Charsets.UTF_8),
        32,
    ).toHex()

private fun invitationRequestKey(invitation: RoomInvitation): ByteArray =
    Digests.hkdfSha256(
        invitation.bearer,
        invitation.ownerApprovedRoom?.hexToBytes(),
        (if (invitation.ownerApprovedRoom == null) INVITATION_REQUEST_KEY_INFO else OWNER_INVITATION_REQUEST_KEY_INFO).toByteArray(Charsets.UTF_8),
        32,
    )

fun encodeInvitationUrl(
    base: String,
    invitation: RoomInvitation,
    relays: List<String>,
    policy: RoomPolicy? = null,
    name: String? = null,
): String {
    // A member's own link names the room's authority (version 5); a group
    // link that admits by itself is the authority's alone to make.
    val named = invitation.authority
    val ownerRoom = invitation.ownerApprovedRoom
    require(named == null || !invitation.persistent) { "a group link cannot name another authority" }
    val payload = buildJsonObject {
        put("v", when {
            ownerRoom != null -> 8
            named != null -> 5
            invitation.persistent -> 3
            else -> 2
        })
        put("j", base64UrlEncode(invitation.bearer))
        put("h", invitation.canonicalInviter)
        if (named != null) put("o", named)
        if (ownerRoom != null) put("m", ownerRoom)
        put("r", buildJsonArray { for (relay in relays) add(JsonPrimitive(relay)) })
        if (policy != null) put("a", policy.toJson())
        DisplayName.sanitise(name)?.let { put("n", it) }
    }
    return "$base#${base64UrlEncode(payload.toString().toByteArray(Charsets.UTF_8))}"
}

/** Returns null for a legacy link; unknown versions and malformed invitations fail closed. */
fun decodeInvitationUrl(url: String): InvitationPayload? {
    val fragment = url.substringAfter('#', "")
    if (fragment.isEmpty()) throw JoinUrlException("join URL fragment is not valid")
    val payload = try {
        Json.parseToJsonElement(String(base64UrlDecode(fragment), Charsets.UTF_8)).jsonObject
    } catch (_: Exception) {
        throw JoinUrlException("join URL fragment is not valid")
    }
    val version = payload["v"]?.jsonPrimitive?.longOrNull
    if ((version == null && "v" !in payload) || version == 1L) return null
    if (version != 2L && version != 3L && version != 5L && version != 8L) throw JoinUrlException("This invitation needs a newer version of KithMoot.")
    if (payload.getValue("v").jsonPrimitive.isString) throw JoinUrlException("join URL fragment is not valid")

    val bearer = try {
        base64UrlDecode(payload.getValue("j").jsonPrimitive.content)
    } catch (_: Exception) {
        throw JoinUrlException("join URL carries a malformed invitation")
    }
    val inviter = try {
        payload.getValue("h").jsonPrimitive.content
    } catch (_: Exception) {
        throw JoinUrlException("join URL carries a malformed invitation")
    }
    // Version 5 names the room's authority, 32-byte hex and not the inviter;
    // only version 5 does, as fold-kit's parseRoomLink reads it.
    val authority = if (version == 5L) {
        val o = (payload["o"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (o == null || !o.matches(Regex("^[0-9a-fA-F]{64}$")) || o.equals(inviter, ignoreCase = true)) {
            throw JoinUrlException("join URL carries a malformed invitation")
        }
        o
    } else {
        null
    }
    val ownerRoom = if (version == 8L) {
        val room = (payload["m"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (room == null || !ROOM_HEX.matches(room) || listOf("s", "o", "c").any(payload::containsKey)) {
            throw JoinUrlException("join URL carries a malformed owner-approved invitation")
        }
        room
    } else null
    val invitation = try {
        RoomInvitation(bearer, inviter, version == 3L, authority, ownerRoom)
    } catch (_: Exception) {
        throw JoinUrlException("join URL carries a malformed invitation")
    }
    val relays: List<String> = try {
        (payload["r"] as? JsonArray)?.map { it.jsonPrimitive.content }
    } catch (_: Exception) {
        null
    } ?: throw JoinUrlException("join URL fragment is not valid")
    val policyJson = payload["a"]
    val policy = if (policyJson == null) {
        null
    } else {
        val json = policyJson as? JsonObject ?: throw JoinUrlException("join URL fragment is not valid")
        RoomPolicy.fromJson(json)
            ?: throw JoinUrlException("join URL carries an access policy at an unknown tier")
    }
    val name = DisplayName.sanitise((payload["n"] as? JsonPrimitive)?.takeIf { it.isString }?.content)
    return InvitationPayload(invitation, relays, policy, name)
}

data class InvitationRequest(
    val device: String,
    val requestId: String,
    val name: String? = null,
    /** A guest's claim, never sufficient for automatic account admission. */
    val participant: String? = null,
    /** An account freshly verified for this invitation, device and request timestamp. */
    val verifiedParticipant: String? = null,
    val pqEk: String? = null,
)

/** The exact event an account signer is asked to sign, without a room key. */
data class InvitationAccountProofTemplate(val kind: Int, val createdAt: Long, val tags: List<List<String>>, val content: String)

private const val MAX_INVITATION_ACCOUNT_TIME = 9_007_199_254_740_991L
private const val MAX_INVITATION_REQUEST_NAME = 64
private val invitationPubkeyPattern = Regex("^[0-9a-fA-F]{64}$")

fun invitationAccountProofTemplate(invitation: RoomInvitation, device: String, now: Long): InvitationAccountProofTemplate {
    require(now in 0..MAX_INVITATION_ACCOUNT_TIME) { "invalid invitation account proof time" }
    require(device.matches(invitationPubkeyPattern)) { "a device is a 32-byte hex pubkey" }
    return InvitationAccountProofTemplate(KIND_INVITATION_REQUEST, now,
        listOf(listOf("t", INVITATION_ACCOUNT_PROOF), listOf("d", deriveInvitationId(invitation)), listOf("p", invitation.canonicalInviter)),
        buildJsonObject { put("v", 1); put("device", device.lowercase()) }.toString())
}

fun encodeInvitationAccountProof(
    invitation: RoomInvitation,
    device: String,
    accountSecretKey: ByteArray,
    now: Long,
    auxRand: ByteArray = Entropy.bytes(32),
): NostrEvent {
    val template = invitationAccountProofTemplate(invitation, device, now)
    return Events.sign(accountSecretKey, template.kind, template.createdAt, template.tags, template.content, auxRand)
}

/** Recompute the signature and exact context every time; a cached account is not proof. */
fun verifyInvitationAccountProof(
    proof: NostrEvent,
    invitation: RoomInvitation,
    device: String,
    participant: String?,
    requestedAt: Long,
): Boolean = try {
    if (participant == null || !participant.matches(invitationPubkeyPattern)) false
    else {
        val expected = invitationAccountProofTemplate(invitation, device, requestedAt)
        proof.pubkey.equals(participant, ignoreCase = true) && proof.kind == expected.kind &&
            proof.createdAt == expected.createdAt && proof.tags == expected.tags && proof.content == expected.content && Events.verify(proof)
    }
} catch (_: Exception) { false }

/** Stable field order for nested proofs, matching the published account-proof vectors. */
private fun invitationAccountProofJson(proof: NostrEvent): JsonObject = buildJsonObject {
    put("id", proof.id); put("pubkey", proof.pubkey); put("created_at", proof.createdAt); put("kind", proof.kind)
    put("tags", tagsToJson(proof.tags)); put("content", proof.content); put("sig", proof.sig)
}

fun encodeInvitationRequest(
    invitation: RoomInvitation,
    requesterSecretKey: ByteArray,
    now: Long,
    nonce: ByteArray = Entropy.bytes(32),
    auxRand: ByteArray = Entropy.bytes(32),
    name: String? = null,
    participant: String? = null,
    accountProof: NostrEvent? = null,
    pqEk: Any? = null,
): NostrEvent {
    val device = Schnorr.publicKeyHex(requesterSecretKey)
    require(participant == null || participant.matches(invitationPubkeyPattern)) { "a participant is a 32-byte hex pubkey" }
    require(accountProof == null || verifyInvitationAccountProof(accountProof, invitation, device, participant, now)) { "invalid invitation account proof" }
    val validPq = pqEk?.let { parsePqSealEk(it) ?: throw IllegalArgumentException("invalid ML-KEM-768 encapsulation key") }
    val body = buildJsonObject {
        put("v", 1)
        put("device", device)
        name?.trim()?.take(MAX_INVITATION_REQUEST_NAME)?.takeIf { it.isNotEmpty() }?.let { put("name", it) }
        participant?.let { put("participant", it.lowercase()) }
        accountProof?.let { put("accountProof", invitationAccountProofJson(it)) }
        validPq?.let { put("pq", base64UrlEncode(it)) }
    }
    return Events.sign(
        secretKey = requesterSecretKey,
        kind = KIND_INVITATION_REQUEST,
        createdAt = now,
        tags = listOf(
            listOf("d", deriveInvitationId(invitation)),
            listOf("p", invitation.canonicalInviter),
        ),
        content = Nip44.encrypt(body.toString(), invitationRequestKey(invitation), nonce),
        auxRand = auxRand,
    )
}

fun decodeInvitationRequest(
    event: NostrEvent,
    invitation: RoomInvitation,
    now: Long,
    maxAgeSeconds: Long = INVITATION_MAX_AGE_SECONDS,
): InvitationRequest? {
    return try {
        if (event.kind != KIND_INVITATION_REQUEST || !Events.verify(event)) return null
        if (now !in 0..MAX_INVITATION_ACCOUNT_TIME || event.createdAt !in 0..MAX_INVITATION_ACCOUNT_TIME || maxAgeSeconds < 0) return null
        if (kotlin.math.abs(now - event.createdAt) > maxAgeSeconds) return null
        if (event.tagValue("d") != deriveInvitationId(invitation)) return null
        if (!event.tagValue("p").equals(invitation.canonicalInviter, ignoreCase = true)) return null
        val body = Json.parseToJsonElement(
            Nip44.decrypt(event.content, invitationRequestKey(invitation)),
        ).jsonObject
        if (body["v"]?.jsonPrimitive?.longOrNull != 1L) return null
        val device = body.getValue("device").jsonPrimitive.content.lowercase()
        if (!device.matches(Regex("^[0-9a-f]{64}$")) || device != event.pubkey.lowercase()) return null
        val name = (body["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?.trim()?.take(MAX_INVITATION_REQUEST_NAME)?.takeIf { it.isNotEmpty() }
        val participant = (body["participant"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?.takeIf { it.matches(invitationPubkeyPattern) }?.lowercase()
        // Invalid nested claims remain ordinary bearer requests for manual
        // admission; they must never confer an account's automatic access.
        val proof = runCatching { NostrEvent.fromJson(body.getValue("accountProof")) }.getOrNull()
        val verified = participant?.takeIf { proof != null && verifyInvitationAccountProof(proof, invitation, device, participant, event.createdAt) }
        val validPq = (body["pq"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(::parsePqSealEk)?.let(::base64UrlEncode)
        InvitationRequest(device, event.id.lowercase(), name, participant, verified, validPq)
    } catch (_: Exception) {
        null
    }
}

private fun delegationMessage(
    invitation: String,
    room: String,
    issuer: String,
    delegate: String,
    expiresAt: Long,
): ByteArray = Digests.sha256(
    "kithmoot/v2/invitation-delegation:$invitation:$room:$issuer:$delegate:$expiresAt"
        .toByteArray(Charsets.UTF_8),
)

private fun issueInvitationDelegation(
    invitation: RoomInvitation,
    room: String,
    issuerSecretKey: ByteArray,
    delegate: String,
    expiresAt: Long,
): InvitationDelegation {
    require(delegate.matches(Regex("^[0-9a-fA-F]{64}$"))) { "a delegate is a 32-byte hex pubkey" }
    require(expiresAt > 0) { "a delegation expiry is unix seconds" }
    val invitationId = deriveInvitationId(invitation)
    require(room.matches(Regex("^[0-9a-fA-F]{64}$"))) { "a room id is 32-byte hex" }
    val canonicalRoom = room.lowercase()
    val issuer = Schnorr.publicKeyHex(issuerSecretKey)
    val canonicalDelegate = delegate.lowercase()
    return InvitationDelegation(
        invitation = invitationId,
        room = canonicalRoom,
        issuer = issuer,
        delegate = canonicalDelegate,
        expiresAt = expiresAt,
        sig = Schnorr.sign(
            delegationMessage(invitationId, canonicalRoom, issuer, canonicalDelegate, expiresAt),
            issuerSecretKey,
        ).toHex(),
    )
}

/** Returns the final authorised pubkey, or null for a malformed, expired or
 * incorrectly rooted chain. An empty chain authorises the inviter in the URL. */
fun verifyInvitationDelegation(
    invitation: RoomInvitation,
    chain: List<InvitationDelegation>,
    now: Long,
): String? {
    return try {
        if (chain.size > MAX_INVITATION_DELEGATION_DEPTH) return null
        val invitationId = deriveInvitationId(invitation)
        var room: String? = null
        var authority = invitation.canonicalInviter
        for (certificate in chain) {
            if (!certificate.invitation.equals(invitationId, ignoreCase = true)) return null
            if (!certificate.room.matches(Regex("^[0-9a-fA-F]{64}$"))) return null
            if (room != null && !certificate.room.equals(room, ignoreCase = true)) return null
            room = certificate.room.lowercase()
            if (!certificate.issuer.equals(authority, ignoreCase = true)) return null
            if (certificate.expiresAt <= now) return null
            if (!certificate.issuer.matches(Regex("^[0-9a-fA-F]{64}$"))) return null
            if (!certificate.delegate.matches(Regex("^[0-9a-fA-F]{64}$"))) return null
            if (!certificate.sig.matches(Regex("^[0-9a-fA-F]{128}$"))) return null
            if (!Schnorr.verify(
                    certificate.sig.hexToBytes(),
                    delegationMessage(
                        certificate.invitation.lowercase(),
                        certificate.room.lowercase(),
                        certificate.issuer.lowercase(),
                        certificate.delegate.lowercase(),
                        certificate.expiresAt,
                    ),
                    certificate.issuer.hexToBytes(),
                )
            ) return null
            authority = certificate.delegate.lowercase()
        }
        authority
    } catch (_: Exception) {
        null
    }
}

fun encodeInvitationGrant(
    host: RoomInvitationHost,
    requester: String,
    requestId: String,
    roomSecret: ByteArray,
    now: Long,
    nonce: ByteArray = Entropy.bytes(32),
    auxRand: ByteArray = Entropy.bytes(32),
    /** The epoch this responder is at, so the requester knows whether the
     *  secret it receives is the room's current one. Omitted when null. */
    epoch: Int? = null,
    approvedEpoch: OwnerApprovedRoomEpoch? = null,
    pqEk: Any? = null,
    kemSeed: ByteArray = Entropy.bytes(32),
): NostrEvent {
    require(roomSecret.size == 32) { "a room secret is 32 bytes" }
    require(requester.matches(Regex("^[0-9a-fA-F]{64}$"))) { "a requester is a 32-byte hex pubkey" }
    require(requestId.matches(Regex("^[0-9a-fA-F]{64}$"))) { "a request id is 32-byte hex" }
    val authority = verifyInvitationDelegation(host.invitation, host.delegation, now)
    require(authority == Schnorr.publicKeyHex(host.inviterSecretKey)) {
        "the responder is not delegated for the invitation"
    }
    val roomId = deriveRoom(roomSecret).roomId
    require(host.delegation.isEmpty() || host.delegation.first().room.equals(roomId, ignoreCase = true)) {
        "the delegation names another room"
    }
    require(host.delegation.size < MAX_INVITATION_DELEGATION_DEPTH) {
        "the invitation delegation is at maximum depth"
    }
    val canonicalRequester = requester.lowercase()
    val ownerRoom = host.invitation.ownerApprovedRoom
    require((ownerRoom == null) == (approvedEpoch == null)) { "owner-approved admission requires a fresh epoch" }
    if (approvedEpoch != null) {
        require(ownerRoom == roomId && epoch == null && host.delegation.isEmpty() &&
            validApprovedEpoch(approvedEpoch, roomSecret, now)) { "owner-approved admission requires the root and a fresh epoch" }
    }
    val body = buildJsonObject {
        put("v", if (approvedEpoch == null) 2 else 3)
        put("request", requestId.lowercase())
        put("secret", base64UrlEncode(roomSecret))
        if (approvedEpoch != null) {
            put("epoch", approvedEpoch.key.epoch)
            put("epochSecret", base64UrlEncode(approvedEpoch.key.secret))
            put("rotatedAt", approvedEpoch.rotatedAt)
            if (approvedEpoch.desk) put("desk", "authority")
            // One the window no longer covers is dropped rather than refused, as fold-kit's writer does.
            val passed = approvedEpoch.passed.filter { it.leftAt >= now - HISTORY_WINDOW_SECONDS }.sortedBy { it.epoch }
            approvedPassedProblem(passed, approvedEpoch, now)?.let { problem -> throw IllegalArgumentException(problem) }
            if (passed.isNotEmpty()) put("passed", buildJsonArray {
                for (left in passed) add(buildJsonObject {
                    put("epoch", left.epoch)
                    put("secret", base64UrlEncode(left.secret))
                    put("leftAt", left.leftAt)
                })
            })
        } else {
            val authorityExpiry = host.delegation.minOfOrNull { it.expiresAt } ?: Long.MAX_VALUE
            val expiresAt = minOf(authorityExpiry, now + INVITATION_DELEGATION_TTL_SECONDS)
            val next = issueInvitationDelegation(host.invitation, roomId, host.inviterSecretKey, canonicalRequester, expiresAt)
            put("delegation", buildJsonArray { for (certificate in host.delegation + next) add(certificate.toJson()) })
            if (epoch != null && epoch >= 0) put("epoch", epoch)
        }
    }
    val sealedContent = sealTo(body.toString(), host.inviterSecretKey, canonicalRequester, null, pqEk, allowUncommittedPq = true, kemSeed = kemSeed, nip44Nonce = nonce)
    return Events.sign(
        secretKey = host.inviterSecretKey,
        kind = KIND_INVITATION_GRANT,
        createdAt = now,
        tags = listOf(
            listOf("d", deriveInvitationId(host.invitation)),
            listOf("p", canonicalRequester),
        ),
        content = sealedContent,
        auxRand = auxRand,
    )
}

private fun validApprovedEpoch(approved: OwnerApprovedRoomEpoch, original: ByteArray, at: Long): Boolean =
    approved.key.epoch in 1..MAX_EPOCH && approved.rotatedAt in 1..at && !approved.key.secret.contentEquals(original)

/** Why these passed epochs cannot ride in a grant made at [at] beside [approved], or null when
 *  they can. fold-kit's `approvedPassedProblem`, rule for rule. */
private fun approvedPassedProblem(passed: List<LeftEpoch>, approved: OwnerApprovedRoomEpoch, at: Long): String? {
    if (passed.size > MAX_HISTORY_EPOCHS) return "a grant carries at most $MAX_HISTORY_EPOCHS passed epochs"
    val seen = HashSet<Int>()
    for (left in passed) {
        if (left.epoch < 1 || left.epoch >= approved.key.epoch) return "a passed epoch comes after epoch 0 and before the one granted"
        if (!seen.add(left.epoch)) return "a passed epoch is listed once"
        if (left.secret.size != 32) return "a passed epoch secret must be 32 bytes"
        if (left.leftAt < approved.rotatedAt || left.leftAt > at) return "a passed epoch was left between rotatedAt and the grant"
        if (left.leftAt < at - HISTORY_WINDOW_SECONDS) return "a passed epoch is outside the history window"
    }
    return null
}

/** A grant's passed epochs as written, oldest first, or null for anything not in that form.
 *  fold-kit's `readApprovedPassed`: the field is `leftAt`, not the epoch grant's `left`. */
private fun readApprovedPassed(raw: kotlinx.serialization.json.JsonElement?): List<LeftEpoch>? {
    val list = raw as? JsonArray ?: return null
    if (list.size > MAX_HISTORY_EPOCHS) return null
    val out = mutableListOf<LeftEpoch>()
    for (entry in list) {
        val value = entry as? JsonObject ?: return null
        val epoch = value["epoch"].exactLong()?.takeIf { it in 0..MAX_EPOCH.toLong() }?.toInt() ?: return null
        val leftAt = value["leftAt"].exactLong() ?: return null
        val text = (value["secret"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        // Unpadded, as `base64urlnopad` insists; Java's decoder would take the padding too.
        if ('=' in text) return null
        val secret = runCatching { base64UrlDecode(text) }.getOrNull()?.takeIf { it.size == 32 } ?: return null
        try { out += LeftEpoch(epoch, secret, leftAt) } finally { secret.fill(0) }
    }
    return out.sortedBy { it.epoch }
}

fun decodeInvitationGrant(
    event: NostrEvent,
    invitation: RoomInvitation,
    requesterSecretKey: ByteArray,
    requestId: String,
    now: Long,
    maxAgeSeconds: Long = INVITATION_MAX_AGE_SECONDS,
    pqSeed: ByteArray? = null,
): ByteArray? = decodeRoomAdmissionGrant(
    event,
    invitation,
    requesterSecretKey,
    requestId,
    now,
    maxAgeSeconds,
    pqSeed,
)?.secret

fun decodeRoomAdmissionGrant(
    event: NostrEvent,
    invitation: RoomInvitation,
    requesterSecretKey: ByteArray,
    requestId: String,
    now: Long,
    maxAgeSeconds: Long = INVITATION_MAX_AGE_SECONDS,
    pqSeed: ByteArray? = null,
): RoomAdmission? {
    return try {
        if (invitation.ownerApprovedRoom != null) return null
        val (body, requester, secret) = openInvitationGrant(event, invitation, requesterSecretKey, requestId, now, maxAgeSeconds, pqSeed) ?: return null
        if (body["v"]?.jsonPrimitive?.longOrNull != 2L) return null
        val delegation = body.getValue("delegation").jsonArray.map {
            InvitationDelegation.fromJson(it.jsonObject)
        }
        if (delegation.isEmpty()) return null
        if (!delegation.first().room.equals(deriveRoom(secret).roomId, ignoreCase = true)) return null
        if (verifyInvitationDelegation(invitation, delegation, now) != requester) return null
        if (!delegation.last().issuer.equals(event.pubkey, ignoreCase = true)) return null
        // A hint, so a malformed one is dropped rather than refusing the
        // admission, as fold-kit's decoder does.
        val epoch = (body["epoch"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
            ?.takeIf { it in 0..Int.MAX_VALUE.toLong() }?.toInt()
        RoomAdmission(secret, RoomInvitationHost(invitation, requesterSecretKey.copyOf(), delegation), epoch = epoch)
    } catch (_: Exception) {
        null
    }
}

/** Only the root named by this device's invitation can grant it the rotated key. */
fun decodeOwnerApprovedRoomAdmissionGrant(
    event: NostrEvent,
    invitation: RoomInvitation,
    requesterSecretKey: ByteArray,
    requestId: String,
    now: Long,
    maxAgeSeconds: Long = INVITATION_MAX_AGE_SECONDS,
    pqSeed: ByteArray? = null,
): OwnerApprovedRoomAdmission? {
    val room = invitation.ownerApprovedRoom ?: return null
    if (!event.pubkey.equals(invitation.canonicalInviter, ignoreCase = true)) return null
    return try {
        val (body, _, secret) = openInvitationGrant(event, invitation, requesterSecretKey, requestId, now, maxAgeSeconds, pqSeed) ?: return null
        if (body.number("v") != 3L || "delegation" in body || deriveRoom(secret).roomId != room) return null
        val number = body.number("epoch")?.takeIf { it in 1..MAX_EPOCH.toLong() }?.toInt() ?: return null
        val encodedKey = (body["epochSecret"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        val rotatedAt = body.number("rotatedAt") ?: return null
        val approved = OwnerApprovedRoomEpoch(RoomEpoch(number, base64UrlDecode(encodedKey)), rotatedAt)
        if (!validApprovedEpoch(approved, secret, event.createdAt)) return null
        // A desk this reader does not know is no desk it can use, as before.
        val desk = (body["desk"] as? JsonPrimitive)?.takeIf { it.isString }?.content == "authority"
        // A bad list refuses the whole grant, as fold-kit's reader does.
        val passed = if ("passed" in body) readApprovedPassed(body["passed"])
            ?.takeIf { approvedPassedProblem(it, approved, event.createdAt) == null } ?: return null else emptyList()
        OwnerApprovedRoomAdmission(secret, approved.copy(desk = desk, passed = passed))
    } catch (_: Exception) {
        null
    }
}

private fun JsonObject.number(name: String): Long? =
    (get(name) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull

private data class OpenInvitationGrant(val body: JsonObject, val requester: String, val secret: ByteArray)

private fun openInvitationGrant(
    event: NostrEvent,
    invitation: RoomInvitation,
    requesterSecretKey: ByteArray,
    requestId: String,
    now: Long,
    maxAgeSeconds: Long,
    pqSeed: ByteArray? = null,
): OpenInvitationGrant? {
    if (event.kind != KIND_INVITATION_GRANT || !Events.verify(event)) return null
    if (event.createdAt !in (now - maxAgeSeconds)..(now + maxAgeSeconds)) return null
    if (event.tagValue("d") != deriveInvitationId(invitation)) return null
    val requester = Schnorr.publicKeyHex(requesterSecretKey)
    if (!event.tagValue("p").equals(requester, ignoreCase = true)) return null
    val pqKeys = if (pqSeed != null) listOf(PqSealDecryptKey(pqSeed)) else emptyList()
    val body = Json.parseToJsonElement(openSealed(event.content, event.pubkey, requesterSecretKey, emptyList(), pqKeys)).jsonObject
    if (!body.getValue("request").jsonPrimitive.content.equals(requestId, ignoreCase = true)) return null
    val encodedSecret = body.getValue("secret").jsonPrimitive.takeIf { it.isString }?.content ?: return null
    val secret = base64UrlDecode(encodedSecret)
    return if (secret.size == 32) OpenInvitationGrant(body, requester, secret) else null
}

fun encodeInvitationRetirement(
    invitation: RoomInvitation,
    inviterSecretKey: ByteArray,
    now: Long,
    auxRand: ByteArray = Entropy.bytes(32),
    /** A conference room's end: the tombstone lapses with the room it closes. */
    ends: Long? = null,
): NostrEvent {
    require(Schnorr.publicKeyHex(inviterSecretKey) == invitation.canonicalInviter) {
        "only the root inviter can retire an invitation"
    }
    return Events.sign(
        secretKey = inviterSecretKey,
        kind = KIND_INVITATION_RETIREMENT,
        createdAt = now,
        tags = withRoomExpiration(listOf(listOf("d", deriveInvitationId(invitation))), ends),
        content = "{\"v\":1}",
        auxRand = auxRand,
    )
}

fun decodeInvitationRetirement(event: NostrEvent, invitation: RoomInvitation): Boolean = try {
    event.kind == KIND_INVITATION_RETIREMENT &&
        Events.verify(event) &&
        event.pubkey.equals(invitation.canonicalInviter, ignoreCase = true) &&
        event.tagValue("d") == deriveInvitationId(invitation) &&
        Json.parseToJsonElement(event.content).jsonObject["v"]?.jsonPrimitive?.longOrNull == 1L
} catch (_: Exception) {
    false
}
