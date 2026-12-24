package dev.forgesworn.kithmoot.protocol

import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.Schnorr
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CredentialSealKeysTest {
    private val now = 1_900_000_000L
    private val participant = ByteArray(32) { 2 }
    private val device = ByteArray(32) { 4 }
    private val roomId = "aa".repeat(32)

    @Test
    fun `matches matching seal and pqseal keys and rejects missing or mismatched ones`() {
        val seal = generateSealKey()
        val pq = generatePqSealKey()
        val otherSeal = generateSealKey()
        val otherPq = generatePqSealKey()
        val credential = createDeviceCredential(
            participantSecretKey = participant,
            devicePubkey = Schnorr.publicKeyHex(device),
            roomId = roomId,
            expiresAt = now + 3600,
            createdAt = now,
            seal = seal.pubkey,
            pqSeal = pq.commitment,
        )
        val decryptPq = listOf(PqSealDecryptKey(pq.seed, seal.secretKey, pq.ek))

        assertTrue(hasCredentialSealKeys(credential, listOf(seal.secretKey), decryptPq))
        assertFalse(hasCredentialSealKeys(credential, emptyList(), decryptPq))
        assertFalse(hasCredentialSealKeys(credential, listOf(seal.secretKey), emptyList()))
        assertFalse(hasCredentialSealKeys(credential, listOf(otherSeal.secretKey), decryptPq))
        assertFalse(hasCredentialSealKeys(credential, listOf(seal.secretKey), listOf(PqSealDecryptKey(otherPq.seed))))
    }

    @Test
    fun `allows legacy credentials without seal or pqseal tags and rejects malformed tags`() {
        val legacy = createDeviceCredential(
            participantSecretKey = participant,
            devicePubkey = Schnorr.publicKeyHex(device),
            roomId = roomId,
            expiresAt = now + 3600,
            createdAt = now,
        )
        assertTrue(hasCredentialSealKeys(legacy, emptyList(), emptyList()))

        val malformed = Events.sign(
            participant,
            KIND_DEVICE_CREDENTIAL,
            now,
            listOf(
                listOf("d", roomId),
                listOf("device", Schnorr.publicKeyHex(device)),
                listOf("expiration", (now + 3600).toString()),
                listOf("pqseal", "not-hex"),
            ),
            "",
        )
        assertFalse(hasCredentialSealKeys(malformed, listOf(Entropy.bytes(32)), listOf(PqSealDecryptKey(Entropy.bytes(64)))))
    }
}
