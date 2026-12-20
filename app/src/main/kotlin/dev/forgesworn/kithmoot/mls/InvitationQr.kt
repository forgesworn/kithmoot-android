package dev.forgesworn.kithmoot.mls

import dev.forgesworn.kithmoot.crypto.Digests
import dev.forgesworn.kithmoot.crypto.toHex
import java.util.Base64

// Transfer only. A matching digest cannot replace a trusted contact or the
// native engine's checks of the invitation and its encrypted response.
private const val CHUNK = 384
internal const val AUTH_LIMIT = 16384
internal const val RESPONSE_LIMIT = 65536
private val FRAME = Regex("VMI2:([AR]):([a-f0-9]{64}):([a-f0-9]{64}):([1-9][0-9]{0,2}):([1-9][0-9]{0,2}):([a-zA-Z0-9+/]+={0,2})")

internal fun invitationDigest(text: String, limit: Int): String {
    require(text.length in 1..limit)
    val bytes = Base64.getDecoder().decode(text)
    try {
        require(Base64.getEncoder().encodeToString(bytes) == text)
        return Digests.sha256(bytes).toHex()
    } finally { bytes.fill(0) }
}

/** Supply the original invitation when returning its response. */
internal fun invitationQrFrames(value: String, invitation: String? = null): List<String> {
    val kind = if (invitation == null) "A" else "R"
    val hash = invitationDigest(value, if (invitation == null) AUTH_LIMIT else RESPONSE_LIMIT)
    val original = invitation?.let { invitationDigest(it, AUTH_LIMIT) } ?: hash
    val count = (value.length + CHUNK - 1) / CHUNK
    return value.chunked(CHUNK).mapIndexed { i, data -> "VMI2:$kind:$original:$hash:${i + 1}:$count:$data" }
}

internal class InvitationQrScan(invitation: String? = null) : AutoCloseable {
    private val original = invitation?.let { invitationDigest(it, AUTH_LIMIT) }
    private val limit = if (original == null) AUTH_LIMIT else RESPONSE_LIMIT
    private var hash: String? = null
    private val parts = mutableMapOf<Int, String>()
    private var closed = false
    var total = 0
        private set
    val received: Int get() = parts.size

    override fun close() { closed = true; parts.clear() }

    fun read(text: String): String? {
        try {
            require(!closed && text.length <= 544)
            val (kind, source, id, part, size, data) = requireNotNull(FRAME.matchEntire(text)).destructured
            val i = part.toInt()
            val count = size.toInt()
            require(kind == (if (original == null) "A" else "R") && source == (original ?: id))
            require(hash == null || (id == hash && total == count))
            require(i <= count && count <= (limit + CHUNK - 1) / CHUNK && data.length <= CHUNK && data.length % 4 == 0)
            require(i == count || (data.length == CHUNK && '=' !in data))
            require(i !in parts || parts[i] == data)
            hash = id
            total = count
            parts[i] = data
            if (received != count) return null
            val value = (1..count).joinToString("") { parts.getValue(it) }
            require(invitationDigest(value, limit) == id)
            close()
            return value
        } catch (_: IllegalArgumentException) {
            close()
            throw IllegalArgumentException("Private codes do not match. Start a new scan with the intended person.")
        }
    }
}
