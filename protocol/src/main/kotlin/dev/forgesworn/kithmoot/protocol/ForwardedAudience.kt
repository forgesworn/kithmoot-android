package dev.forgesworn.kithmoot.protocol

import dev.forgesworn.kithmoot.crypto.Digests

/**
 * Experimental KRF2 publication context. The caller must supply an already
 * authorised snapshot and replace it when any member, join or permission
 * changes. Packet labels and grants cannot establish membership.
 */
class ForwardedAudience(
    val room: String,
    call: String,
    val epoch: Long,
    generation: String,
    members: List<Member>,
    val local: String,
) {
    class Member(val device: String, val join: String)

    private val devices: Set<String>
    private val context: String

    init {
        require(id.matches(room) && nonce.matches(call) && nonce.matches(generation))
        require(epoch in 0..9_007_199_254_740_991L && members.size in 2..32)
        val sorted = members.sortedBy { it.device }
        require(sorted.all { id.matches(it.device) && nonce.matches(it.join) })
        devices = sorted.mapTo(mutableSetOf()) { it.device }
        require(devices.size == sorted.size && local in devices)
        val roster = sorted.joinToString("/") { "${it.device}/${it.join}" }
        context = "kithmoot/forwarded/fleetwing/v1/$room/$call/$epoch/$generation/$roster"
    }

    /** Supply the independently authenticated publisher and expected role. */
    fun binding(publisher: String, publication: String, role: String): ByteArray {
        require(publisher in devices && nonce.matches(publication) && role in roles)
        return Digests.sha256("$context/$publisher/$publication/$role".encodeToByteArray())
    }

    private companion object {
        val id = Regex("[0-9a-f]{64}")
        val nonce = Regex("[0-9a-f]{32}")
        val roles = setOf("mic", "camera", "screen", "screen-audio")
    }
}
