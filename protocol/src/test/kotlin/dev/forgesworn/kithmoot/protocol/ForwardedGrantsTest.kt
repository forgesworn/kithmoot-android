package dev.forgesworn.kithmoot.protocol

import dev.forgesworn.kithmoot.crypto.Digests
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.toHex
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class ForwardedGrantsTest {
    private val publisher = Schnorr.publicKeyHex(ByteArray(32) { 7 })
    private val recipientKey = ByteArray(32) { 10 }
    private val recipient = Schnorr.publicKeyHex(recipientKey)
    private val file = checkNotNull(javaClass.getResourceAsStream("/forwarded-grants.json"))
        .bufferedReader().use { Json.parseToJsonElement(it.readText()).jsonObject }
    private val event = NostrEvent.fromJson(file.getValue("wrap").jsonObject)
    private val room = "cd".repeat(32)
    private val tracks = listOf("mic", "camera", "screen", "screen-audio")
        .mapIndexed { index, role -> role to (0xa1 + index).toString(16).repeat(16) }.toMap()

    private fun group(generation: String = "23".repeat(16), join: String = "15".repeat(16)) =
        ForwardedGrants(ForwardedAudience(room, "12".repeat(16), 7, generation, listOf(
            ForwardedAudience.Member(recipient, join), ForwardedAudience.Member(publisher, "14".repeat(16)),
        ), recipient))

    @Test fun acceptsTheBrowserEnvelopeOnceOnlyForTheCurrentDeviceAndExactTrackSet() {
        val now = event.createdAt
        assertNull(unwrapSignal(event, recipientKey, room, now))
        group(generation = "11".repeat(16)).use {
            assertFalse(it.accept(event, recipientKey, publisher, tracks, now))
        }
        group(join = "11".repeat(16)).use {
            assertFalse(it.accept(event, recipientKey, publisher, tracks, now))
        }
        val grants = group()
        grants.use {
            assertFalse(it.accept(event, ByteArray(32) { 9 }, publisher, tracks, now))
            assertFalse(it.accept(event, recipientKey, publisher, tracks, now + 3600))
            assertFalse(it.accept(event, recipientKey, recipient, tracks, now))
            assertFalse(it.accept(event, recipientKey, publisher, tracks - "screen", now))
            assertFalse(it.accept(event, recipientKey, publisher, tracks + ("screen-audio" to "ac".repeat(16)), now))
            assertFalse(it.consume(publisher, "mic") { _, _ -> fail() })
            assertTrue(it.accept(event, recipientKey, publisher, tracks, now))
            assertFalse(it.accept(event, recipientKey, publisher, tracks, now))
            val bytes = java.io.ByteArrayOutputStream()
            for ((role, id) in tracks) {
                var transient: ByteArray? = null
                assertTrue(it.consume(publisher, role) { actual, keys ->
                    assertEquals(id, actual)
                    bytes.write(keys)
                    transient = keys
                })
                assertArrayEquals(ByteArray(64), transient)
                assertFalse(it.consume(publisher, role) { _, _ -> fail() })
            }
            assertEquals(file.getValue("checksum").jsonPrimitive.content, Digests.sha256(bytes.toByteArray()).toHex())
            assertFalse(it.accept(event, recipientKey, publisher, tracks, now))
        }
        assertFalse(grants.accept(event, recipientKey, publisher, tracks, now))
    }

    @Test fun closingDiscardsUnusedGrantsAndAnInstallerFailureClearsItsCopy() {
        val grants = group()
        assertTrue(grants.accept(event, recipientKey, publisher, tracks, event.createdAt))
        var transient: ByteArray? = null
        assertThrows(IllegalStateException::class.java) {
            grants.consume(publisher, "mic") { _, keys -> transient = keys; error("failed") }
        }
        assertArrayEquals(ByteArray(64), transient)
        grants.close()
        assertFalse(grants.consume(publisher, "screen") { _, _ -> fail() })
    }
}
