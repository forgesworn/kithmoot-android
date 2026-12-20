package dev.forgesworn.kithmoot.mls

import dev.forgesworn.kithmoot.mls.PrivateGroupTransfer.Kind
import dev.forgesworn.kithmoot.ui.qr.QrFrameDecoder
import dev.forgesworn.qr.EncodeOptions
import dev.forgesworn.qr.ErrorCorrection
import dev.forgesworn.qr.encode
import java.util.Base64
import kotlin.test.*

class PrivateGroupTransferTest {
    private val transfer = PrivateGroupTransfer
    private val auth = "YWJj"
    private val nonce = "34".repeat(32)
    private val raw = Base64.getEncoder().encodeToString(ByteArray(4156) { it.toByte() })
    private val reply = transfer.reply(auth, raw, nonce)
    private val frames = transfer.frames(Kind.REPLY, reply, auth)
    private fun join(user: String, secret: String) = ManualJoinCode.from(
        VmlsInvitationDetails(user, "88".repeat(32), "99".repeat(32), "77".repeat(32), "route"), secret).text

    @Test fun samePasteAndQrBytesAsWebAcrossSizeBoundaries() {
        val ordered = mutableListOf<String>()
        for ((i, n) in listOf(1, 2, 3, 287, 288, 289, 4156, 49152).withIndex()) {
            val secret = i.toString(16).padStart(2, '0').repeat(32)
            val code = join((if (i % 2 == 0) "11" else "22").repeat(32), secret)
            val invitation = Base64.getEncoder().encodeToString(ByteArray(minOf(12288, n)) { (it + 17 * i).toByte() })
            val response = Base64.getEncoder().encodeToString(ByteArray(n) { (it + 23 * i + 31).toByte() })
            val texts = listOf(code, transfer.invitation(invitation), transfer.reply(invitation, response, secret))
            ordered.addAll(texts)
            for ((kind, text) in Kind.entries.zip(texts)) {
                val original = if (kind == Kind.REPLY) invitation else null
                val parts = transfer.frames(kind, text, original)
                ordered.addAll(parts)
                val scan = PrivateGroupTransfer.Scan(kind, original)
                if (parts.size > 1) {
                    assertNull(scan.read(parts.last()))
                    assertNull(scan.read(parts.last()))
                    assertEquals(1, scan.received)
                    for (part in parts.drop(1).dropLast(1).reversed()) assertNull(scan.read(part))
                }
                assertEquals(text, scan.read(parts.first()))
                assertFails { scan.read(parts.first()) }
            }
        }
        assertEquals(290, ordered.size)
        assertEquals("ab288fdf2a24db451e4e193cab5cd510397e5539a9a7b3046ca2c6ca88f5867e",
            InvitationWords.hash(ordered.joinToString("\n", postfix = "\n").encodeToByteArray()))
    }

    @Test fun exactWebHeaderAndCompleteReplyRequired() {
        val guide = "KithMoot private group invitation. Paste it in KithMoot. Don't post it anywhere public."
        for (separator in listOf("\n\n", "\r\n\r\n")) {
            val read = transfer.readReply(auth, transfer.pasted(guide + separator + reply))
            assertEquals(raw, read.raw)
            assertEquals(nonce, read.nonce)
        }
        for (bad in listOf(raw, reply.dropLast(4), reply + reply, reply.replace(nonce, "x".repeat(64)),
            reply.replace("reply:", "invitation:"), guide + "\n\n" + guide + "\r\n\r\n" + reply)) {
            assertFails { transfer.readReply(auth, transfer.pasted(bad)) }
        }
        assertFails { transfer.readReply("eHl6", reply) }
        assertFails { transfer.readInvitation(transfer.invitation(auth).dropLast(4) + "eHl6") }
        assertFails { transfer.reply(auth, "A".repeat(65540), nonce) }
        assertFails { transfer.invitation("A".repeat(16388)) }
    }

    @Test fun noMixingRevealsRepliesOrLegacyFrames() {
        for (bad in listOf(frames[1].replace(nonce, "01".repeat(32)), invitationQrFrames(raw, auth)[1],
            transfer.frames(Kind.REPLY, transfer.reply("eHl6", raw, nonce), "eHl6")[1],
            frames[1] + "\n",
            transfer.frames(Kind.REPLY, transfer.reply(auth, auth, nonce), auth).first(), frames[0] + "x")) {
            val scan = PrivateGroupTransfer.Scan(Kind.REPLY, auth)
            assertNull(scan.read(frames.first()))
            assertFails { scan.read(bad) }
            assertEquals(0, scan.received)
            assertFails { scan.read(frames[1]) }
        }
        assertFails { PrivateGroupTransfer.Scan(Kind.JOIN, null).read(frames.first()) }
        assertFails { PrivateGroupTransfer.Scan(Kind.INVITATION, null).read(frames.first()) }
        assertFails { PrivateGroupTransfer.Scan(Kind.REPLY, null) }
    }

    @Test fun ordinaryRoomDraftsRecognisePastedAndScannedCodes() {
        for (value in listOf(join("11".repeat(32), nonce), transfer.invitation(auth), reply, frames[0], invitationQrFrames(auth)[0])) {
            assertTrue(transfer.inRoomText("See ($value)"))
        }
        assertFalse(transfer.inRoomText("PG1: ordinary invitation to lunch"))
    }

    @Test fun phoneDecoderCanReadNewSymbols() {
        for (text in listOf(join("11".repeat(32), nonce), frames.first(), frames.last())) {
            val qr = encode(text, EncodeOptions(ecc = ErrorCorrection.M))
            val size = (qr.size + 8) * 4
            val pixels = ByteArray(size * size) {
                val x = it % size / 4 - 4
                val y = it / size / 4 - 4
                if (x in 0 until qr.size && y in 0 until qr.size && qr.isDark(x, y)) 0 else -1
            }
            assertEquals(text, QrFrameDecoder().decode(pixels, size, size))
        }
    }
}
