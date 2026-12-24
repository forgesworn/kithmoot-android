package dev.forgesworn.kithmoot.protocol

import dev.forgesworn.kithmoot.crypto.Digests
import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.MlKem768
import dev.forgesworn.kithmoot.crypto.Nip44

/**
 * Post-quantum hybrid DM invite wrapping (`pqdm1.<b64u(ct)>.<nip44>`) compatible with
 * `kithmoot/src/dm.ts`.
 */
const val PQ_DM_PREFIX = "pqdm1."
const val DM_HYBRID_INFO = "kithmoot/v1/pq-dm-invite-mlkem768"

private fun deriveDmPqKey(ss: ByteArray, ct: ByteArray, ek: ByteArray): ByteArray {
    val prefix = "$DM_HYBRID_INFO:".toByteArray(Charsets.UTF_8)
    val saltInput = ByteArray(prefix.size + ct.size + ek.size)
    System.arraycopy(prefix, 0, saltInput, 0, prefix.size)
    System.arraycopy(ct, 0, saltInput, prefix.size, ct.size)
    System.arraycopy(ek, 0, saltInput, prefix.size + ct.size, ek.size)
    val salt = Digests.sha256(saltInput)
    return Digests.hkdfSha256(ss, salt, DM_HYBRID_INFO.toByteArray(Charsets.UTF_8), 32)
}

fun wrapPqDmInvite(
    innerCiphertext: String,
    toPqEk: Any,
    kemSeed: ByteArray = Entropy.bytes(32),
    nip44Nonce: ByteArray = Entropy.bytes(32),
): String {
    val ek = parsePqSealEk(toPqEk) ?: throw IllegalArgumentException("invalid recipient ML-KEM-768 key")
    val enc = MlKem768.encaps(ek, kemSeed)
    var pqKey: ByteArray? = null
    return try {
        pqKey = deriveDmPqKey(enc.ss, enc.ct, ek)
        "$PQ_DM_PREFIX${base64UrlEncode(enc.ct)}.${Nip44.encrypt(innerCiphertext, pqKey, nip44Nonce)}"
    } finally {
        enc.ss.fill(0)
        pqKey?.fill(0)
    }
}

fun unwrapPqDmInvite(
    wrapped: String,
    pqSeeds: List<ByteArray>,
): String? {
    if (!wrapped.startsWith(PQ_DM_PREFIX)) return null
    val rest = wrapped.substring(PQ_DM_PREFIX.length)
    val dot = rest.indexOf('.')
    if (dot <= 0 || rest.indexOf('.', dot + 1) != -1) return null
    val ctB64 = rest.substring(0, dot)
    val outer = rest.substring(dot + 1)
    if (outer.isEmpty() || '=' in ctB64) return null
    val ct = try {
        base64UrlDecode(ctB64).takeIf { it.size == MlKem768.CT_BYTES && base64UrlEncode(it) == ctB64 }
    } catch (_: Exception) {
        null
    } ?: return null

    for (seed in pqSeeds) {
        if (seed.size != MlKem768.SEED_BYTES) continue
        var ss: ByteArray? = null
        var pqKey: ByteArray? = null
        try {
            val ek = pqSealFromSeed(seed).ek
            ss = MlKem768.decapsFromSeed(seed, ct)
            pqKey = deriveDmPqKey(ss, ct, ek)
            return Nip44.decrypt(outer, pqKey)
        } catch (_: Exception) {
            // Try next PQ seed.
        } finally {
            ss?.fill(0)
            pqKey?.fill(0)
        }
    }
    return null
}
