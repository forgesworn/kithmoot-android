package dev.forgesworn.kithmoot.protocol

import dev.forgesworn.kithmoot.crypto.Digests
import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.MlKem768
import dev.forgesworn.kithmoot.crypto.Nip44
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.hexEquals
import dev.forgesworn.kithmoot.crypto.hexToBytes
import dev.forgesworn.kithmoot.crypto.normaliseHex
import dev.forgesworn.kithmoot.crypto.toHex
import java.security.MessageDigest

/**
 * Seal keys & FIPS 203 ML-KEM-768 hybrid sealing (`pq1.<b64u(ct)>.<nip44>`),
 * byte-identical to `@forgesworn/fold-kit`'s `src/seal.ts`.
 */

const val SEAL_TAG = "seal"
const val PQ_SEAL_TAG = "pqseal"
const val SENDER_TAG = "from"
const val PQ_SEAL_COMMITMENT_INFO = "kithmoot/v1/pq-seal-mlkem768"
const val HYBRID_SEAL_INFO = "kithmoot/v1/hybrid-seal-mlkem768"
const val PQ_SEAL_PREFIX = "pq1."

private val SEAL_HEX64 = Regex("[0-9a-fA-F]{64}")

class SealKey(secretKey: ByteArray, val pubkey: String) {
    val secretKey = secretKey.copyOf()
}

class PqSealKey(
    seed: ByteArray,
    ek: ByteArray,
    val ekBase64: String,
    val commitment: String,
) {
    val seed = seed.copyOf()
    val ek = ek.copyOf()
}

class PqSealDecryptKey(
    pqSeed: ByteArray,
    sealSk: ByteArray? = null,
    pqEk: ByteArray? = null,
) {
    val pqSeed = pqSeed.copyOf()
    val sealSk = sealSk?.copyOf()
    val pqEk = pqEk?.copyOf()
}

/** 32-byte hex that lifts to a point on secp256k1. Matches fold-kit's `isSealPubkey`. */
fun isSealPubkey(value: String?): Boolean =
    value != null && SEAL_HEX64.matches(value) && runCatching { Schnorr.liftsToPoint(value.hexToBytes()) }.getOrDefault(false)

/** True for a 32-byte hex `pqseal` commitment. */
fun isPqSealCommitment(value: String?): Boolean =
    value != null && SEAL_HEX64.matches(value)

fun generateSealKey(): SealKey {
    val sk = Entropy.bytes(32)
    return SealKey(sk, Schnorr.publicKeyHex(sk))
}

fun pqSealCommitment(ek: ByteArray): String {
    require(MlKem768.checkEk(ek)) { "invalid ML-KEM-768 encapsulation key" }
    val prefix = "$PQ_SEAL_COMMITMENT_INFO:".toByteArray(Charsets.UTF_8)
    val input = ByteArray(prefix.size + ek.size)
    System.arraycopy(prefix, 0, input, 0, prefix.size)
    System.arraycopy(ek, 0, input, prefix.size, ek.size)
    return Digests.sha256(input).toHex()
}

fun pqSealFromSeed(seed64: ByteArray): PqSealKey {
    require(seed64.size == MlKem768.SEED_BYTES) { "ML-KEM-768 seed must be 64 bytes" }
    val d = seed64.copyOfRange(0, 32)
    val z = seed64.copyOfRange(32, 64)
    val kp = try {
        MlKem768.keygen(d, z)
    } finally {
        d.fill(0)
        z.fill(0)
    }
    kp.dk.fill(0)
    return PqSealKey(
        seed = seed64,
        ek = kp.ek,
        ekBase64 = base64UrlEncode(kp.ek),
        commitment = pqSealCommitment(kp.ek),
    )
}

fun generatePqSealKey(): PqSealKey {
    val seed = Entropy.bytes(MlKem768.SEED_BYTES)
    return try {
        pqSealFromSeed(seed)
    } finally {
        seed.fill(0)
    }
}

/** Decode and validate an ML-KEM-768 encapsulation key (1,184 raw bytes or canonical 1,579-char base64url). */
fun parsePqSealEk(raw: Any?): ByteArray? = try {
    when (raw) {
        is ByteArray -> if (MlKem768.checkEk(raw)) raw.copyOf() else null
        is String -> {
            if (raw.length != 1579 || '=' in raw) null
            else {
                val bytes = base64UrlDecode(raw)
                if (bytes.size != MlKem768.EK_BYTES || base64UrlEncode(bytes) != raw) null
                else if (MlKem768.checkEk(bytes)) bytes else null
            }
        }
        else -> null
    }
} catch (_: Exception) {
    null
}

fun credentialSeal(credential: NostrEvent): String? {
    val seals = credential.tags.filter { it.firstOrNull() == SEAL_TAG }
    if (seals.isEmpty()) return null
    if (seals.size > 1) return "" // unusable duplicate sentinel for strict callers
    return seals.single().getOrNull(1)?.takeIf(::isSealPubkey)?.normaliseHex() ?: ""
}

fun credentialPqSeal(credential: NostrEvent): String? {
    val tags = credential.tags.filter { it.firstOrNull() == PQ_SEAL_TAG }
    if (tags.isEmpty()) return null
    if (tags.size > 1) return ""
    return tags.single().getOrNull(1)?.takeIf(::isPqSealCommitment)?.normaliseHex() ?: ""
}

fun verifiedPqSealEk(pqEk: Any?, credential: NostrEvent? = null, allowUncommitted: Boolean = false): ByteArray? {
    if (pqEk == null) return null
    val ek = parsePqSealEk(pqEk) ?: return null
    if (credential == null) return ek
    val tag = credentialPqSeal(credential)
    if (tag == "") return null
    if (tag == null) return if (allowUncommitted) ek else null
    val actual = pqSealCommitment(ek)
    return if (actual.hexEquals(tag)) ek else null
}

/**
 * Whether every classical (`seal`) and post-quantum (`pqseal`) commitment on [credential]
 * has a matching local decryption key in [sealKeys] / [pqSealKeys]. Legacy credentials that
 * omit both tags return true so they continue working without forced renewal.
 */
fun hasCredentialSealKeys(
    credential: NostrEvent,
    sealKeys: List<ByteArray>,
    pqSealKeys: List<PqSealDecryptKey>,
): Boolean {
    val seal = credentialSeal(credential)
    if (seal != null) {
        if (seal.isEmpty()) return false
        if (sealKeys.none { it.size == 32 && Schnorr.publicKeyHex(it).hexEquals(seal) }) return false
    }
    val pqSeal = credentialPqSeal(credential)
    if (pqSeal != null) {
        if (pqSeal.isEmpty()) return false
        if (pqSealKeys.none {
                it.pqSeed.size == MlKem768.SEED_BYTES &&
                    runCatching { pqSealFromSeed(it.pqSeed).commitment.hexEquals(pqSeal) }.getOrDefault(false)
            }
        ) return false
    }
    return true
}

fun sealTarget(device: String, credential: NostrEvent?): String {
    val to = device.normaliseHex()
    if (credential == null) return to
    val named = credential.tagValue("device") ?: return to
    if (!named.hexEquals(to)) return to
    val seal = credentialSeal(credential)
    return if (seal != null && seal.isNotEmpty()) seal else to
}

/**
 * Who sealed the copies in a rekey or an authority's grant: the key its single `from` tag
 * names (lower case), or the signer when there is no such tag.
 */
fun sealSender(event: NostrEvent): String? {
    val from = event.tags.filter { it.firstOrNull() == SENDER_TAG }
    if (from.isEmpty()) return event.pubkey.normaliseHex()
    if (from.size > 1) return null
    return from.single().getOrNull(1)?.takeIf(::isSealPubkey)?.normaliseHex()
}

fun hybridConversationKey(
    senderSecpSk: ByteArray,
    targetSecpPkHex: String,
    targetPqEk: ByteArray,
    kemCt: ByteArray,
    kemSs: ByteArray,
): ByteArray {
    val targetHex = targetSecpPkHex.normaliseHex()
    val peerPk = targetHex.hexToBytes()
    val ecdh = Nip44.conversationKey(senderSecpSk, peerPk)
    val localPk = Schnorr.publicKey(senderSecpSk)
    val label = HYBRID_SEAL_INFO.toByteArray(Charsets.UTF_8)
    val saltInput = ByteArray(label.size + localPk.size + peerPk.size + targetPqEk.size + kemCt.size)
    var off = 0
    System.arraycopy(label, 0, saltInput, off, label.size); off += label.size
    System.arraycopy(localPk, 0, saltInput, off, localPk.size); off += localPk.size
    System.arraycopy(peerPk, 0, saltInput, off, peerPk.size); off += peerPk.size
    System.arraycopy(targetPqEk, 0, saltInput, off, targetPqEk.size); off += targetPqEk.size
    System.arraycopy(kemCt, 0, saltInput, off, kemCt.size)
    val salt = Digests.sha256(saltInput)
    val ikm = ByteArray(kemSs.size + ecdh.size)
    System.arraycopy(kemSs, 0, ikm, 0, kemSs.size)
    System.arraycopy(ecdh, 0, ikm, kemSs.size, ecdh.size)
    return try {
        Digests.hkdfSha256(ikm, salt, label, 32)
    } finally {
        ecdh.fill(0)
        ikm.fill(0)
    }
}

private fun hybridReceiveConversationKey(
    localSecpSk: ByteArray,
    senderSecpPkHex: String,
    targetPqEk: ByteArray,
    kemCt: ByteArray,
    kemSs: ByteArray,
): ByteArray {
    val senderHex = senderSecpPkHex.normaliseHex()
    val senderPk = senderHex.hexToBytes()
    val ecdh = Nip44.conversationKey(localSecpSk, senderPk)
    val targetPk = Schnorr.publicKey(localSecpSk)
    val label = HYBRID_SEAL_INFO.toByteArray(Charsets.UTF_8)
    val saltInput = ByteArray(label.size + senderPk.size + targetPk.size + targetPqEk.size + kemCt.size)
    var off = 0
    System.arraycopy(label, 0, saltInput, off, label.size); off += label.size
    System.arraycopy(senderPk, 0, saltInput, off, senderPk.size); off += senderPk.size
    System.arraycopy(targetPk, 0, saltInput, off, targetPk.size); off += targetPk.size
    System.arraycopy(targetPqEk, 0, saltInput, off, targetPqEk.size); off += targetPqEk.size
    System.arraycopy(kemCt, 0, saltInput, off, kemCt.size)
    val salt = Digests.sha256(saltInput)
    val ikm = ByteArray(kemSs.size + ecdh.size)
    System.arraycopy(kemSs, 0, ikm, 0, kemSs.size)
    System.arraycopy(ecdh, 0, ikm, kemSs.size, ecdh.size)
    return try {
        Digests.hkdfSha256(ikm, salt, label, 32)
    } finally {
        ecdh.fill(0)
        ikm.fill(0)
    }
}

fun hybridSealTo(
    plaintext: String,
    senderSecpSk: ByteArray,
    targetSecpPkHex: String,
    targetPqEk: Any?,
    kemSeed: ByteArray = Entropy.bytes(32),
    nip44Nonce: ByteArray = Entropy.bytes(32),
): String {
    val ek = parsePqSealEk(targetPqEk) ?: throw IllegalArgumentException("invalid ML-KEM-768 encapsulation key")
    val enc = MlKem768.encaps(ek, kemSeed)
    var key: ByteArray? = null
    return try {
        key = hybridConversationKey(senderSecpSk, targetSecpPkHex, ek, enc.ct, enc.ss)
        "$PQ_SEAL_PREFIX${base64UrlEncode(enc.ct)}.${Nip44.encrypt(plaintext, key, nip44Nonce)}"
    } finally {
        enc.ss.fill(0)
        key?.fill(0)
    }
}

fun openHybridSealed(
    ciphertext: String,
    senderSecpPkHex: String,
    deviceSecretKey: ByteArray,
    pqSealKeys: List<PqSealDecryptKey>,
    fallbackSealSks: List<ByteArray> = emptyList(),
): String {
    require(ciphertext.startsWith(PQ_SEAL_PREFIX)) { "not a hybrid PQ seal ciphertext" }
    val rest = ciphertext.substring(PQ_SEAL_PREFIX.length)
    val dot = rest.indexOf('.')
    require(dot > 0 && rest.indexOf('.', dot + 1) == -1) { "malformed hybrid PQ seal ciphertext" }
    val ctB64 = rest.substring(0, dot)
    val nip44Body = rest.substring(dot + 1)
    require(nip44Body.isNotEmpty() && '=' !in ctB64) { "malformed hybrid PQ seal ciphertext" }
    val ct = base64UrlDecode(ctB64)
    require(ct.size == MlKem768.CT_BYTES && base64UrlEncode(ct) == ctB64) { "malformed ML-KEM-768 ciphertext" }

    for (entry in pqSealKeys) {
        if (entry.pqSeed.size != MlKem768.SEED_BYTES) continue
        var ss: ByteArray? = null
        try {
            val targetEk = if (entry.pqEk != null && entry.pqEk.size == MlKem768.EK_BYTES) {
                entry.pqEk
            } else {
                pqSealFromSeed(entry.pqSeed).ek
            }
            ss = MlKem768.decapsFromSeed(entry.pqSeed, ct)
            val candidates = if (entry.sealSk != null) listOf(entry.sealSk) else (fallbackSealSks + listOf(deviceSecretKey))
            for (secpSk in candidates) {
                var key: ByteArray? = null
                try {
                    key = hybridReceiveConversationKey(secpSk, senderSecpPkHex, targetEk, ct, ss)
                    return Nip44.decrypt(nip44Body, key)
                } catch (_: Exception) {
                    // Try next secp256k1 seal key candidate.
                } finally {
                    key?.fill(0)
                }
            }
        } catch (_: Exception) {
            // Try next PQ key entry.
        } finally {
            ss?.fill(0)
        }
    }
    throw IllegalArgumentException("could not open hybrid PQ seal ciphertext")
}

fun openHybridSealedAsSender(
    ciphertext: String,
    senderSecpSk: ByteArray,
    targetSecpPkHex: String,
    targetPqEk: Any?,
    kemSs: ByteArray,
): String {
    require(ciphertext.startsWith(PQ_SEAL_PREFIX)) { "not a hybrid PQ seal ciphertext" }
    require(kemSs.size == MlKem768.SS_BYTES) { "invalid ML-KEM-768 shared secret length" }
    val ek = parsePqSealEk(targetPqEk) ?: throw IllegalArgumentException("invalid ML-KEM-768 encapsulation key")
    val rest = ciphertext.substring(PQ_SEAL_PREFIX.length)
    val dot = rest.indexOf('.')
    require(dot > 0 && rest.indexOf('.', dot + 1) == -1) { "malformed hybrid PQ seal ciphertext" }
    val ctB64 = rest.substring(0, dot)
    val nip44Body = rest.substring(dot + 1)
    require(nip44Body.isNotEmpty() && '=' !in ctB64) { "malformed hybrid PQ seal ciphertext" }
    val ct = base64UrlDecode(ctB64)
    require(ct.size == MlKem768.CT_BYTES && base64UrlEncode(ct) == ctB64) { "invalid ML-KEM-768 ciphertext" }
    val key = hybridConversationKey(senderSecpSk, targetSecpPkHex, ek, ct, kemSs)
    return try {
        Nip44.decrypt(nip44Body, key)
    } finally {
        key.fill(0)
    }
}

fun sealTo(
    plaintext: String,
    senderSecpSk: ByteArray,
    device: String,
    credential: NostrEvent? = null,
    pqSeal: Any? = null,
    allowUncommittedPq: Boolean = false,
    kemSeed: ByteArray = Entropy.bytes(32),
    nip44Nonce: ByteArray = Entropy.bytes(32),
): String {
    val target = sealTarget(device, credential)
    val pqEk = verifiedPqSealEk(pqSeal, credential, allowUncommittedPq)
    if (pqEk != null) return hybridSealTo(plaintext, senderSecpSk, target, pqEk, kemSeed, nip44Nonce)
    val key = Nip44.conversationKey(senderSecpSk, target.hexToBytes())
    return try {
        Nip44.encrypt(plaintext, key, nip44Nonce)
    } finally {
        key.fill(0)
    }
}

fun openSealed(
    ciphertext: String,
    senderSecpPkHex: String,
    deviceSecretKey: ByteArray,
    sealSks: List<ByteArray> = emptyList(),
    pqSealKeys: List<PqSealDecryptKey> = emptyList(),
): String {
    if (ciphertext.startsWith(PQ_SEAL_PREFIX)) {
        return openHybridSealed(ciphertext, senderSecpPkHex, deviceSecretKey, pqSealKeys, sealSks)
    }
    val senderPk = senderSecpPkHex.normaliseHex().hexToBytes()
    for (sk in sealSks) {
        val conv = try { Nip44.conversationKey(sk, senderPk) } catch (_: Exception) { continue }
        try {
            return Nip44.decrypt(ciphertext, conv)
        } catch (_: Exception) {
            // Try next seal key.
        } finally {
            conv.fill(0)
        }
    }
    val devConv = Nip44.conversationKey(deviceSecretKey, senderPk)
    return try {
        Nip44.decrypt(ciphertext, devConv)
    } finally {
        devConv.fill(0)
    }
}
