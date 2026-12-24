package dev.forgesworn.kithmoot.protocol

import dev.forgesworn.kithmoot.crypto.Digests
import dev.forgesworn.kithmoot.crypto.hexToBytes
import dev.forgesworn.kithmoot.crypto.toHex
import java.nio.ByteBuffer
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.junit.Assert.*
import org.junit.Test

class ForwardedAudienceTest {
    private fun id(n: Int) = n.toString(16).padStart(64, '0')
    private val members = (32 downTo 1).map { ForwardedAudience.Member(id(it), id(it).takeLast(32)) }
    private fun audience(roster: List<ForwardedAudience.Member> = members, epoch: Long = 7) =
        ForwardedAudience(id(40), "12".repeat(16), epoch, "23".repeat(16), roster, id(2))

    @Test fun nativeRtpIsBoundToTheApprovedTransportAndAllDeviceJoins() {
        val group = ForwardedAudience(id(40), "12".repeat(16), 7, "23".repeat(16), members,
            id(2), ForwardedAudience.Profile.RTP)
        val rows = checkNotNull(javaClass.getResourceAsStream("/forwarded-rtp.txt"))
            .bufferedReader().use { it.readLines().drop(1) }
        assertEquals(4, rows.size)
        for ((index, row) in rows.withIndex()) {
            val (role, binding) = row.split(' ')
            val pub = (0xa1 + index).toString(16).repeat(16)
            assertEquals(binding, group.binding(id(1), pub, role).toHex())
            assertNotEquals(binding, audience().binding(id(1), pub, role).toHex())
        }
    }

    @Test fun browserPacketsAgreeWithAndroidBindingsAndNativeInputs() {
        val rows = checkNotNull(javaClass.getResourceAsStream("/forwarded-fleetwing.txt"))
            .bufferedReader().use { it.readLines().drop(1) }
        val group = audience()
        val roles = listOf("mic", "camera", "screen", "screen-audio")
        assertEquals(4, rows.size)
        for ((index, row) in rows.withIndex()) {
            val (role, binding, _, signedBody, packet) = row.split(' ')
            assertEquals(roles[index], role)
            val pub = (0xa1 + index).toString(16).repeat(16)
            assertEquals(binding, group.binding(id(1), pub, role).toHex())
            val data = packet.hexToBytes()
            val header = ByteBuffer.wrap(data)
            assertEquals("KRF2", data.copyOfRange(0, 4).decodeToString())
            assertEquals(pub, data.copyOfRange(4, 20).toHex())
            assertEquals(0, header.getInt(28))
            val video = role == "camera" || role == "screen"
            assertEquals(if (video) 1 else 2, data[32].toInt())
            assertEquals(if (role == "screen") 0 else 1, data[33].toInt())
            assertEquals(0, header.getShort(34).toInt())
            assertEquals(1, header.getShort(36).toInt())
            assertEquals(4_294_967_298.0, header.getDouble(38), 0.0)
            assertEquals(if (video) 66_667 else 20_000, header.getInt(46))
            assertEquals(data.size - 54, header.getInt(50))
            // Check the exact signed body used by the native test. This
            // fixture has a single fragment and public test keys only.
            val info = "kithmoot/realtime/v1/${id(1)}/$pub".encodeToByteArray()
            val key = Digests.hkdfSha256(ByteArray(32) { 0x30 }, null, info, 32)
            val cipher = ChaCha20Poly1305()
            cipher.init(false, AEADParameters(KeyParameter(key), 128,
                data.copyOfRange(20, 32), data.copyOfRange(0, 54)))
            val body = ByteArray(cipher.getOutputSize(data.size - 54))
            val written = cipher.processBytes(data, 54, data.size - 54, body, 0)
            assertEquals(body.size, written + cipher.doFinal(body, written))
            assertEquals(signedBody, body.toHex())
        }
    }

    @Test fun changingTheCurrentJoinOrRoleChangesTheBinding() {
        val pub = "a1".repeat(16)
        val group = audience()
        val expected = group.binding(id(1), pub, "mic").toHex()
        val rejoined = members.dropLast(1) + ForwardedAudience.Member(id(1), "ab".repeat(16))
        assertEquals(expected, audience(members.reversed()).binding(id(1), pub, "mic").toHex())
        assertNotEquals(expected, audience(rejoined).binding(id(1), pub, "mic").toHex())
        assertNotEquals(expected, audience(epoch = 8).binding(id(1), pub, "mic").toHex())
        assertNotEquals(expected, group.binding(id(1), pub, "screen-audio").toHex())
        assertThrows(IllegalArgumentException::class.java) { audience(members + members[0]) }
        assertThrows(IllegalArgumentException::class.java) { audience(listOf(members[30], members[30])) }
        assertThrows(IllegalArgumentException::class.java) { audience(members.dropLast(2)) }
        assertThrows(IllegalArgumentException::class.java) { audience(epoch = 9_007_199_254_740_992L) }
        assertThrows(IllegalArgumentException::class.java) { group.binding(id(33), pub, "mic") }
        assertThrows(IllegalArgumentException::class.java) { group.binding(id(1), pub.uppercase(), "mic") }
        assertThrows(IllegalArgumentException::class.java) { group.binding(id(1), pub, "unbound") }
    }
}
