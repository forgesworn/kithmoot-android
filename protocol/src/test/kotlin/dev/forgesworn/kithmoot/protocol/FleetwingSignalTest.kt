package dev.forgesworn.kithmoot.protocol

import dev.forgesworn.kithmoot.crypto.Schnorr
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class FleetwingSignalTest {
    private val id = "ab".repeat(16)
    private val binding = "fleetwing-signed-v1/$id/7/$id/$id"
    private val grant = "de".repeat(352)
    private val signal = SignalBody("offer", id.repeat(2), gen = 1, conn = id.take(16),
        fleetwing = binding, fleetwingGrant = grant)

    @Test fun cameraRequestsArePrivateAndRequireAnAddressedSequence() {
        val view = signal.copy(type = "camera-view", seq = 2, peerConn = "1234567890123456",
            cameraVisible = false, fleetwingGrant = null)
        val sender = ByteArray(32) { 7 }
        val recipient = ByteArray(32) { 10 }
        val wrapped = wrapSignal(view, sender, Schnorr.publicKeyHex(recipient), createdAt = 10)
        assertFalse(wrapped.wrap.toCompactJson().contains("cameraVisible"))
        assertEquals(view, unwrapSignal(wrapped.wrap, recipient, view.roomId, now = 10)?.body)
        for (bad in listOf(view.copy(seq = null), view.copy(seq = 0), view.copy(peerConn = null),
            view.copy(cameraVisible = null), view.copy(type = "ack"), view.copy(conn = null), view.copy(first = 1))) {
            assertTrue(runCatching { SignalBody.fromJson(bad.toJson()) }.isFailure)
        }
        for ((field, wrongType) in mapOf("cameraVisible" to JsonPrimitive("false"),
            "conn" to JsonPrimitive(1234567890123456L), "peerConn" to JsonPrimitive(1234567890123456L))) {
            assertTrue(runCatching { SignalBody.fromJson(JsonObject(view.toJson() + (field to wrongType))) }.isFailure)
        }
    }

    @Test fun grantSurvivesOnlyTheDeviceAddressedWrap() {
        val me = ByteArray(32) { 7 }
        val other = ByteArray(32) { 10 }
        val wrapped = wrapSignal(signal, me, Schnorr.publicKeyHex(other), createdAt = 10)
        assertFalse(wrapped.wrap.toCompactJson().contains(grant))
        assertFalse(signal.toString().contains(grant))
        assertFalse(wrapped.toString().contains(grant))
        assertEquals(signal, unwrapSignal(wrapped.wrap, other, signal.roomId, now = 10)?.body)
        assertNull(unwrapSignal(wrapped.wrap, me, signal.roomId, now = 10))
        assertEquals(signal.copy(type = "answer"), SignalBody.fromJson(signal.copy(type = "answer").toJson()))
        val ice = signal.copy(type = "ice", fleetwingGrant = null)
        assertEquals(ice, SignalBody.fromJson(ice.toJson()))
    }

    @Test fun malformedClaimsCannotBeParsedAsOrdinarySignals() {
        for (invalid in listOf(signal.copy(type = "ice"), signal.copy(fleetwing = null),
            signal.copy(fleetwingGrant = null), signal.copy(fleetwingGrant = grant.drop(2)),
            signal.copy(fleetwingGrant = grant.uppercase()), signal.copy(gen = null), signal.copy(gen = 0),
            signal.copy(conn = "dead"), signal.copy(fleetwing = binding + "/"))) {
            assertTrue(runCatching { SignalBody.fromJson(invalid.toJson()) }.isFailure)
        }
        for (key in listOf("fleetwing", "fleetwingGrant", "gen", "conn")) {
            val json = JsonObject(signal.toJson() + (key to JsonPrimitive(false)))
            assertTrue(runCatching { SignalBody.fromJson(json) }.isFailure)
        }
    }
}
