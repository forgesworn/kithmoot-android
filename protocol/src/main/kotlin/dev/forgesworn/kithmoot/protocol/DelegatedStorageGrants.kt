package dev.forgesworn.kithmoot.protocol

import dev.forgesworn.kithmoot.crypto.Digests
import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.hexToBytes
import dev.forgesworn.kithmoot.crypto.toHex
import java.math.BigInteger

/**
 * Delegated room storage grants (G26, G27, G31).
 *
 * Pure protocol verifier and signer matching `src/delegated-storage-grants.ts`
 * and `vectors/delegated-storage-grants-v1.json` byte-for-byte.
 */
val DELEGATED_STORAGE_LABELS: List<String> = listOf(
    "kithmoot/v1/storage-delegation:",
    "kithmoot/v1/storage-device-proof:",
    "kithmoot/v1/storage-delegation-revoke:",
)

val DELEGATABLE_STORAGE_SCOPES: List<String> = listOf("upload", "get", "delete")

val DELEGATION_REVOCATION_REASONS: Set<String> = setOf(
    "owner-revoked",
    "contact-blocked",
    "contact-downgraded",
    "device-removed",
    "keeper-revoked",
    "keeper-replaced",
)

private val HEX32 = Regex("^[0-9a-f]{64}$")
private val HEX16 = Regex("^[0-9a-f]{32}$")
private val HEX64B = Regex("^[0-9a-f]{128}$")
private val DECIMAL = Regex("^(0|[1-9][0-9]*)$")
private val MAX_BYTES_VALUE = BigInteger.ONE.shiftLeft(63).subtract(BigInteger.ONE)

data class StorageDelegation(
    val delegationId: String,
    val roomId: String,
    val server: String,
    val keeper: String,
    val owner: String,
    val contact: String,
    val scopes: List<String>,
    val maxDeviceBytes: String,
    val maxRoomBytes: String,
    val maxGrantSeconds: Long,
    val issuedAt: Long,
    val expiresAt: Long,
    val sig: String,
)

data class StorageDeviceProof(
    val delegationId: String,
    val roomId: String,
    val server: String,
    val contact: String,
    val device: String,
    val issuedAt: Long,
    val expiresAt: Long,
    val sig: String,
)

data class StorageDelegationRevocation(
    val roomId: String,
    val server: String,
    val delegationId: String? = null,
    val keeper: String,
    val device: String? = null,
    val reason: String,
    val revokedAt: Long,
    val sig: String,
)

sealed interface GrantWithinDelegationVerdict {
    data object Ok : GrantWithinDelegationVerdict
    data class Refused(val reason: String) : GrantWithinDelegationVerdict
}

data class DelegatedKeeperStatus(
    val state: String,
    val allowPublicFallback: Boolean,
    val message: String,
)

private fun canonicalScopes(scopes: List<String>): List<String>? {
    if (scopes.isEmpty()) return null
    val set = scopes.toSet()
    if (set.size != scopes.size) return null
    if (!scopes.all { it in DELEGATABLE_STORAGE_SCOPES }) return null
    val ordered = DELEGATABLE_STORAGE_SCOPES.filter { it in set }
    return ordered.takeIf { it == scopes }
}

private fun parseCanonicalBytes(value: String): BigInteger? {
    if (!DECIMAL.matches(value)) return null
    val n = value.toBigIntegerOrNull() ?: return null
    if (n < BigInteger.ONE || n > MAX_BYTES_VALUE) return null
    return n.takeIf { it.toString() == value }
}

fun delegationPayload(d: StorageDelegation): String =
    DELEGATED_STORAGE_LABELS[0] + listOf(
        d.roomId, d.delegationId, d.server, d.keeper, d.owner, d.contact,
        d.scopes.joinToString(","), d.maxDeviceBytes, d.maxRoomBytes,
        d.maxGrantSeconds.toString(), d.issuedAt.toString(), d.expiresAt.toString(),
    ).joinToString(":")

fun deviceProofPayload(p: StorageDeviceProof): String =
    DELEGATED_STORAGE_LABELS[1] + listOf(
        p.roomId, p.delegationId, p.server, p.contact, p.device,
        p.issuedAt.toString(), p.expiresAt.toString(),
    ).joinToString(":")

fun revocationPayload(r: StorageDelegationRevocation): String =
    DELEGATED_STORAGE_LABELS[2] + listOf(
        r.roomId, r.server, r.keeper, r.delegationId.orEmpty(), r.device.orEmpty(),
        r.reason, r.revokedAt.toString(),
    ).joinToString(":")

private fun validDelegationFields(d: StorageDelegation, authority: String?): Boolean {
    if (!HEX16.matches(d.delegationId) || !HEX32.matches(d.roomId) || !isHostName(d.server)) return false
    if (!HEX32.matches(d.keeper) || !HEX32.matches(d.owner) || !HEX32.matches(d.contact)) return false
    if (d.keeper == d.owner || d.keeper == d.contact || d.owner == d.contact) return false
    if (authority != null && d.keeper == authority.lowercase()) return false
    if (canonicalScopes(d.scopes) == null) return false
    val deviceBytes = parseCanonicalBytes(d.maxDeviceBytes) ?: return false
    val roomBytes = parseCanonicalBytes(d.maxRoomBytes) ?: return false
    if (deviceBytes > roomBytes) return false
    if (d.maxGrantSeconds !in 60L..MAX_GRANT_SECONDS) return false
    if (d.issuedAt <= 0L || d.expiresAt <= d.issuedAt) return false
    return true
}

fun signStorageDelegation(
    delegation: StorageDelegation,
    authoritySecretKey: ByteArray,
    auxRand: ByteArray = Entropy.bytes(32),
): StorageDelegation {
    val authority = Schnorr.publicKey(authoritySecretKey).toHex()
    require(validDelegationFields(delegation, authority)) { "Invalid storage delegation parameters." }
    val sig = Schnorr.sign(Digests.sha256(delegationPayload(delegation).toByteArray(Charsets.UTF_8)), authoritySecretKey, auxRand).toHex()
    return delegation.copy(sig = sig)
}

fun verifyStorageDelegation(
    d: StorageDelegation,
    roomId: String,
    authority: String,
    server: String? = null,
    now: Long? = null,
): Boolean = runCatching {
    if (!HEX64B.matches(d.sig)) return false
    if (!HEX32.matches(roomId.lowercase()) || !HEX32.matches(authority.lowercase())) return false
    if (!validDelegationFields(d, authority)) return false
    if (d.roomId != roomId.lowercase()) return false
    if (server != null && d.server != server.lowercase()) return false
    if (now != null && (d.issuedAt > now + 30L || d.expiresAt <= now)) return false
    Schnorr.verify(
        d.sig.hexToBytes(),
        Digests.sha256(delegationPayload(d).toByteArray(Charsets.UTF_8)),
        authority.lowercase().hexToBytes(),
    )
}.getOrDefault(false)

fun signStorageDeviceProof(
    proof: StorageDeviceProof,
    contactSecretKey: ByteArray,
    auxRand: ByteArray = Entropy.bytes(32),
): StorageDeviceProof {
    val pubkey = Schnorr.publicKey(contactSecretKey).toHex()
    require(
        HEX16.matches(proof.delegationId) && HEX32.matches(proof.roomId) && isHostName(proof.server) &&
            proof.contact == pubkey && HEX32.matches(proof.device) && proof.device != pubkey &&
            proof.issuedAt > 0L && proof.expiresAt > proof.issuedAt &&
            proof.expiresAt - proof.issuedAt <= 86_400L,
    ) { "Invalid device ownership proof." }
    val sig = Schnorr.sign(Digests.sha256(deviceProofPayload(proof).toByteArray(Charsets.UTF_8)), contactSecretKey, auxRand).toHex()
    return proof.copy(sig = sig)
}

fun verifyStorageDeviceProof(
    p: StorageDeviceProof,
    delegation: StorageDelegation,
    now: Long? = null,
): Boolean = runCatching {
    if (!HEX64B.matches(p.sig)) return false
    if (p.delegationId != delegation.delegationId || p.roomId != delegation.roomId || p.server != delegation.server) return false
    if (p.contact != delegation.contact || !HEX32.matches(p.device) || p.device == p.contact || p.device == delegation.keeper) return false
    if (p.issuedAt <= 0L || p.expiresAt <= p.issuedAt || p.expiresAt - p.issuedAt > 86_400L) return false
    if (now != null && (p.issuedAt > now + 30L || p.expiresAt <= now)) return false
    Schnorr.verify(
        p.sig.hexToBytes(),
        Digests.sha256(deviceProofPayload(p).toByteArray(Charsets.UTF_8)),
        delegation.contact.hexToBytes(),
    )
}.getOrDefault(false)

fun verifyStorageDelegationRevocation(
    r: StorageDelegationRevocation,
    roomId: String,
    authority: String,
    server: String? = null,
): Boolean = runCatching {
    if (!HEX64B.matches(r.sig)) return false
    if (!HEX32.matches(roomId.lowercase()) || !HEX32.matches(authority.lowercase())) return false
    if (r.roomId != roomId.lowercase() || !isHostName(r.server) || !HEX32.matches(r.keeper)) return false
    if (server != null && r.server != server.lowercase()) return false
    if (r.delegationId != null && !HEX16.matches(r.delegationId)) return false
    if (r.device != null && !HEX32.matches(r.device)) return false
    if (r.reason !in DELEGATION_REVOCATION_REASONS || r.revokedAt <= 0L) return false
    Schnorr.verify(
        r.sig.hexToBytes(),
        Digests.sha256(revocationPayload(r).toByteArray(Charsets.UTF_8)),
        authority.lowercase().hexToBytes(),
    )
}.getOrDefault(false)

fun verifyGrantWithinDelegation(
    grant: ParsedGrant,
    delegation: StorageDelegation,
    revocations: List<StorageDelegationRevocation> = emptyList(),
): GrantWithinDelegationVerdict {
    if (grant.signer != delegation.keeper) return GrantWithinDelegationVerdict.Refused("wrong-keeper")
    if (grant.roomId != delegation.roomId) return GrantWithinDelegationVerdict.Refused("wrong-room")
    if (grant.server != delegation.server) return GrantWithinDelegationVerdict.Refused("wrong-server")
    if (grant.expiration > delegation.expiresAt) return GrantWithinDelegationVerdict.Refused("exceeds-delegation-expiry")
    if (grant.expiration - grant.createdAt > delegation.maxGrantSeconds) {
        return GrantWithinDelegationVerdict.Refused("exceeds-max-grant-duration")
    }
    if (grant.scopes.any { it !in delegation.scopes }) return GrantWithinDelegationVerdict.Refused("scope-escalation")
    if ("upload" in grant.scopes) {
        val cap = BigInteger(delegation.maxDeviceBytes)
        if (grant.bytes == null || grant.bytes > cap) return GrantWithinDelegationVerdict.Refused("bytes-exceeded")
    }
    for (rev in revocations) {
        if (rev.roomId != delegation.roomId || rev.server != delegation.server || rev.keeper != delegation.keeper) continue
        if (rev.delegationId == null && rev.device == null) return GrantWithinDelegationVerdict.Refused("keeper-revoked")
        if (rev.delegationId == delegation.delegationId && rev.device == null) return GrantWithinDelegationVerdict.Refused("delegation-revoked")
        if (rev.device == grant.device && (rev.delegationId == null || rev.delegationId == delegation.delegationId)) {
            return GrantWithinDelegationVerdict.Refused("device-revoked")
        }
    }
    return GrantWithinDelegationVerdict.Ok
}

fun describeDelegatedKeeperStatus(
    keeperReachable: Boolean,
    hasValidExistingGrant: Boolean,
    delegationActive: Boolean,
    revoked: Boolean,
    ownerName: String? = null,
): DelegatedKeeperStatus {
    val owner = ownerName?.trim()?.takeIf { it.isNotEmpty() } ?: "the room owner"
    if (revoked || !delegationActive) {
        return DelegatedKeeperStatus(
            state = "revoked",
            allowPublicFallback = false,
            message = "Storage access for this room has ended. Uploads stay paused and will not fall back to a public server.",
        )
    }
    if (keeperReachable) {
        return DelegatedKeeperStatus(
            state = "ready",
            allowPublicFallback = false,
            message = "Room storage grants are managed by the delegated keeper.",
        )
    }
    if (hasValidExistingGrant) {
        return DelegatedKeeperStatus(
            state = "using-existing-grant",
            allowPublicFallback = false,
            message = "The storage grant keeper is offline. Existing devices keep using their current grant; new devices wait until the keeper is back or $owner replaces it without changing the room link.",
        )
    }
    return DelegatedKeeperStatus(
        state = "waiting-for-keeper",
        allowPublicFallback = false,
        message = "Waiting for the room’s storage grant keeper to come back online. Uploads stay held and will not fall back to a public server.",
    )
}
