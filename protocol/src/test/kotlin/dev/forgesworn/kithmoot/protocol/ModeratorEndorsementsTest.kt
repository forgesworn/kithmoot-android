package dev.forgesworn.kithmoot.protocol

import dev.forgesworn.kithmoot.crypto.Schnorr
import kotlinx.serialization.json.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File

class ModeratorEndorsementsTest {
    private fun key(value: Int) = ByteArray(32).also { it[31] = value.toByte() }
    private val now = 1_800_000_000L
    private val active = ModeratorEndorsements.Call("12".repeat(16), 4, 123)
    private val candidate = Schnorr.publicKeyHex(key(6))
    private val roster = (2..5).map { Schnorr.publicKeyHex(key(it)) }
    private val vector by lazy {
        requireNotNull(javaClass.getResourceAsStream("/veil-moderator-endorsement.json")).bufferedReader().use {
            Json.parseToJsonElement(it.readText()).jsonObject
        }
    }
    private val node get() = requireNotNull(NodeRooms.read(vector["node"], now))
    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content

    @Test fun acceptsARealWebRequestAndAnonymousProof() {
        val request = ModeratorEndorsements.review(node, vector.text("request"), key(2), now)
        assertEquals(active, request.call)
        assertEquals(candidate, request.candidate)
        assertEquals(roster.sorted(), request.members)
        assertEquals(vector.text("keyImage"), ModeratorEndorsements.verify(request, vector.text("proof"), key(1)))
        val duplicate = ModeratorEndorsements.endorse(node, request, key(2), now)
        assertEquals(vector.text("keyImage"), ModeratorEndorsements.verify(request, duplicate, key(1)))
        assertThrows(IllegalArgumentException::class.java) {
            ModeratorEndorsements.review(node, vector.text("request"), key(3), now)
        }
    }

    @Test fun sealsVerifiesAndScopesNewRequestsForBothPubkeyParities() {
        val request = ModeratorEndorsements.start(node, active, candidate, roster, key(1), now)
        val first = ModeratorEndorsements.endorse(node, request, key(3), now)
        val second = ModeratorEndorsements.endorse(node, request, key(5), now)
        assertNotEquals(ModeratorEndorsements.verify(request, first, key(1)),
            ModeratorEndorsements.verify(request, second, key(1)))
        val next = ModeratorEndorsements.start(node, active.copy(revision = 124), candidate, roster, key(1), now)
        assertThrows(IllegalArgumentException::class.java) { ModeratorEndorsements.verify(next, first, key(1)) }
        assertThrows(IllegalArgumentException::class.java) { ModeratorEndorsements.endorse(node, request, key(3), now + 900) }
        assertThrows(IllegalArgumentException::class.java) {
            ModeratorEndorsements.start(node, active, roster.first(), roster, key(1), now)
        }
        val sealed = ModeratorEndorsements.sealRequest(request, Schnorr.publicKeyHex(key(3)))
        assertEquals(request, ModeratorEndorsements.review(node, sealed, key(3), now))
        // An opt-in test receipt for the browser interop check, using synthetic keys only.
        System.getenv("VEIL_MODERATOR_OUTBOUND")?.let { path ->
            File(path).writeText(buildJsonObject {
                put("request", sealed)
                put("event", request.event.toJson())
                put("proof", first)
            }.toString())
        }
    }
}
