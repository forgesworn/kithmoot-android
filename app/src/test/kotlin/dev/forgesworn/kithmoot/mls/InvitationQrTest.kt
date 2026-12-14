package dev.forgesworn.kithmoot.mls

import dev.forgesworn.kithmoot.ui.qr.QrFrameDecoder
import dev.forgesworn.qr.encode
import java.util.Base64
import kotlin.test.*

class InvitationQrTest {
    private val abc = "YWJj"
    private val sha = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    private val other = "eHl6"
    private val data = Base64.getEncoder().encodeToString(ByteArray(4156) { it.toByte() })
    private val codes = invitationQrFrames(data, abc)

    @Test fun canonicalHeaderAndStrictBase64() {
        assertEquals("VMI2:A:$sha:$sha:1:1:$abc", invitationQrFrames(abc).single())
        for (invalid in listOf("", "YQ", "YR==", "!!!=", "AAAA\n", "A".repeat(16388))) {
            assertFailsWith<IllegalArgumentException> { invitationQrFrames(invalid) }
        }
        assertFailsWith<IllegalArgumentException> { invitationQrFrames("A".repeat(65540), abc) }
    }

    @Test fun unorderedRepeatedCameraFramesRequireAllParts() {
        val scan = InvitationQrScan(abc)
        assertEquals(15, codes.size)
        assertNull(scan.read(codes.last()))
        assertNull(scan.read(codes.last()))
        assertEquals(1, scan.received)
        for (frame in codes.drop(1).dropLast(1).reversed()) assertNull(scan.read(frame))
        assertEquals(data, scan.read(codes.first()))
        assertEquals(0, scan.received)
        assertFailsWith<IllegalArgumentException> { scan.read(codes.first()) }
    }

    @Test fun mixedDamagedOrUnrelatedScansDiscardPartialState() {
        val first = codes.first()
        val wrong = first.dropLast(1) + if (first.last() == 'Z') "Y" else "Z"
        val invalid = listOf(wrong, first + "\n", first.replace(":1:15:", ":01:15:"),
            first.replace(":1:15:", ":1:172:"), first.replace(":1:15:", ":2:14:"), first.dropLast(4),
            invitationQrFrames(abc).single(), invitationQrFrames(data, other).first(), invitationQrFrames(other, abc).single())
        for (bad in invalid) {
            val scan = InvitationQrScan(abc)
            scan.read(first)
            assertFailsWith<IllegalArgumentException> { scan.read(bad) }
            assertEquals(0, scan.received)
            assertFailsWith<IllegalArgumentException> { scan.read(codes[1]) }
        }
        val damaged = InvitationQrScan(abc)
        damaged.read(wrong)
        assertFailsWith<IllegalArgumentException> { codes.drop(1).forEach { damaged.read(it) } }
        assertFailsWith<IllegalArgumentException> { InvitationQrScan().read(first) }
        assertFailsWith<IllegalArgumentException> { InvitationQrScan(other).read(first) }
        val closed = InvitationQrScan(abc)
        closed.read(first); closed.close()
        assertFailsWith<IllegalArgumentException> { closed.read(codes[1]) }
    }

    @Test fun cameraDecoderReadsLargeAndFinalSymbols() {
        for (text in listOf(codes.first(), codes.last(), invitationQrFrames(abc).single())) {
            val qr = encode(text)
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
