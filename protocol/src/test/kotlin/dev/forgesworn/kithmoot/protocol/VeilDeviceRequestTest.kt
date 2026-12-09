package dev.forgesworn.kithmoot.protocol

import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.hexToBytes
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class VeilDeviceRequestTest {
    private val fixture = javaClass.getResource("/veil-admission-fixture.json")!!.readText()
        .let { Json.parseToJsonElement(it).jsonObject }
    private val room = fixture.getValue("room").jsonPrimitive.content
    private val ends = fixture.getValue("endsAt").jsonPrimitive.long
    private val now = fixture.getValue("now").jsonPrimitive.long
    private val challenge = fixture.getValue("challenge").jsonObject
    private val device = ByteArray(32) { 0x11 }
    private fun rejects(action: () -> Unit) { assertThrows(IllegalArgumentException::class.java, action) }

    @Test fun `signs the released Veil device digest and combines the held presentation with a roster proof`() {
        val request = VeilDeviceRequest.prepare(challenge, room, ends, device, now)
        val presentation = request.wire.getValue("presentation").jsonObject
        assertTrue(Schnorr.verify(presentation.getValue("signature").jsonPrimitive.content.hexToBytes(),
            fixture.getValue("presentationDigest").jsonPrimitive.content.hexToBytes(), Schnorr.publicKey(device)))
        assertEquals(setOf("challenge", "presentation"), request.wire.keys)
        assertFalse(request.wire.toString().contains("11".repeat(32)))
        assertEquals(challenge.getValue("expiresAt").jsonPrimitive.long, request.expiresAt)
        val response = JsonObject(request.wire + ("proof" to fixture.getValue("proof")))
        assertEquals(response, request.complete(response.toString(), now))
    }

    @Test fun `rejects challenges for another device or room and checks the issued id and deadline`() {
        rejects { VeilDeviceRequest.prepare(challenge, room, ends, ByteArray(32) { 0x12 }, now) }
        rejects { VeilDeviceRequest.prepare(challenge, "38".repeat(32), ends, device, now) }
        rejects { VeilDeviceRequest.prepare(JsonObject(challenge + ("nonce" to JsonPrimitive("52".repeat(32)))), room, ends, device, now) }
        rejects { VeilDeviceRequest.prepare(challenge, room, ends, device, now + 120) }
        rejects { VeilDeviceRequest.prepare(challenge, room, now + 60, device, now) }
    }

    @Test fun `accepts only a bounded proof for the exact signed presentation`() {
        val request = VeilDeviceRequest.prepare(challenge, room, ends, device, now)
        val response = JsonObject(request.wire + ("proof" to fixture.getValue("proof")))
        val presentation = response.getValue("presentation").jsonObject
        val proof = response.getValue("proof").jsonObject
        rejects { request.complete(response.toString(), request.expiresAt) }
        rejects { request.complete(" ".repeat(16385), now) }
        rejects { request.complete(JsonObject(response + ("localState" to JsonPrimitive("fixture"))).toString(), now) }
        rejects { request.complete(JsonObject(response + ("presentation" to JsonObject(presentation +
            ("signature" to JsonPrimitive("00".repeat(64)))))).toString(), now) }
        rejects { request.complete(JsonObject(response + ("proof" to JsonObject(proof +
            ("responses" to JsonArray(List(65) { JsonPrimitive("00".repeat(32)) }))))).toString(), now) }
    }
}
