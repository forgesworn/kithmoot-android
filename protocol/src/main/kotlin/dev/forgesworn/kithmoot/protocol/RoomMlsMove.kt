package dev.forgesworn.kithmoot.protocol

import dev.forgesworn.kithmoot.crypto.Digests
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.hexToBytes
import dev.forgesworn.kithmoot.crypto.toHex

private val moveId = Regex("[0-9a-f]{64}")
private val moveCode = Regex("KMM1:([0-9a-f]{64}):([0-9a-f]{128})")

/** Match the shared group and home, never the local session or a display name. */
fun mlsDestination(group: String, home: String): String {
    require(moveId.matches(group) && moveId.matches(home))
    return Digests.sha256("kithmoot/v1/admin2:$group:$home".toByteArray(Charsets.UTF_8)).toHex()
}

/** A signature over the source and destination conveys no membership. */
fun verifyMlsMove(room: String, authority: String, code: String): String? {
    if (code.length != 198 || !moveId.matches(room) || !moveId.matches(authority)) return null
    val (target, signature) = moveCode.matchEntire(code)?.destructured ?: return null
    val message = Digests.sha256("kithmoot/v1/move-chat:$room:$target".toByteArray(Charsets.UTF_8))
    return target.takeIf {
        runCatching { Schnorr.verify(signature.hexToBytes(), message, authority.hexToBytes()) }.getOrDefault(false)
    }
}
