package dev.forgesworn.kithmoot.mls

/** Transfer for two devices which are already paired. The engine sees only the original bytes. */
internal object PrivateGroupTransfer {
    enum class Kind { JOIN, INVITATION, REPLY }

    private const val GUIDE = "KithMoot private group invitation. Paste it in KithMoot. Don't post it anywhere public."
    private const val MAX = RESPONSE_LIMIT + 384
    private const val REPLY = "PG1:reply:"
    private const val INVITATION = "PG1:invitation:"

    private val privateCode = Regex("(?:PG1:(?:join-code|invitation|reply|home-pass)|VMI2:[AR]):[A-Za-z0-9+/=:-]{12,}")
    fun inRoomText(text: String) = text.contains(GUIDE) || privateCode.containsMatchIn(text)

    /** Strip only the exact optional copy header. Reject extra codes, prose or line breaks. */
    fun pasted(input: String): String {
        require(input.length <= MAX)
        val text = input.trim()
        return if (text.startsWith("$GUIDE\r\n\r\n")) text.removePrefix("$GUIDE\r\n\r\n")
            else text.removePrefix("$GUIDE\n\n")
    }

    fun invitation(raw: String): String = INVITATION + invitationDigest(raw, AUTH_LIMIT) + ":" + raw

    fun readInvitation(text: String): String {
        require(text.length <= AUTH_LIMIT + 80 && text.startsWith(INVITATION))
        val raw = text.substringAfterLast(':')
        require(invitation(raw) == text)
        return raw
    }

    /** Never persist the reveal or the combined text. */
    class Reply(val raw: String, val nonce: String)

    fun reply(original: String, raw: String, nonce: String): String {
        require(ROOM_HEX64.matches(nonce))
        return REPLY + nonce + ":" + invitationDigest(original, AUTH_LIMIT) + ":" +
            invitationDigest(raw, RESPONSE_LIMIT) + ":" + raw
    }

    fun readReply(original: String, text: String): Reply {
        require(text.length <= RESPONSE_LIMIT + 205 && text.startsWith(REPLY))
        val nonce = text.substring(REPLY.length).substringBefore(':')
        val raw = text.substringAfterLast(':')
        require(reply(original, raw, nonce) == text)
        return Reply(raw, nonce)
    }

    fun frames(kind: Kind, text: String, original: String?): List<String> = when (kind) {
        Kind.JOIN -> listOf(ManualJoinCode.parse(text).text)
        Kind.INVITATION -> invitationQrFrames(readInvitation(text))
        Kind.REPLY -> {
            val envelope = readReply(requireNotNull(original), text)
            invitationQrFrames(envelope.raw, original).map { REPLY + envelope.nonce + ":" + it }
        }
    }

    /** Require the same reveal on every reply frame, including repeats and reordered scans. */
    class Scan(private val kind: Kind?, private val original: String?) : AutoCloseable {
        private val reader = if (kind == Kind.JOIN) null
            else InvitationQrScan(when (kind) { Kind.REPLY -> requireNotNull(original); null -> original; else -> null })
        private var nonce: String? = null
        private var closed = false
        val received get() = reader?.received ?: 0
        val total get() = reader?.total ?: 1

        override fun close() {
            closed = true
            nonce = null
            reader?.close()
        }

        fun read(frame: String): String? {
            try {
                require(!closed && frame.length <= 619)
                val text = when (kind) {
                    null -> requireNotNull(reader).read(frame) ?: return null // Original preview only.
                    Kind.JOIN -> ManualJoinCode.parse(frame).text
                    Kind.INVITATION -> invitation(requireNotNull(reader).read(frame) ?: return null)
                    Kind.REPLY -> {
                        require(frame.startsWith(REPLY))
                        val part = frame.substring(REPLY.length)
                        val revealed = part.substringBefore(':')
                        require(ROOM_HEX64.matches(revealed) && (nonce == null || nonce == revealed))
                        nonce = revealed
                        val raw = requireNotNull(reader).read(part.substringAfter(':')) ?: return null
                        reply(requireNotNull(original), raw, revealed)
                    }
                }
                close()
                return text
            } catch (_: IllegalArgumentException) {
                close()
                throw IllegalArgumentException("Codes do not match. Start a new scan with the intended person.")
            }
        }
    }
}
