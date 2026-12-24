package dev.forgesworn.kithmoot.protocol

import dev.forgesworn.kithmoot.crypto.Digests
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.toHex
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class RoadmapProtocolVectorsTest {

    private fun resource(name: String): String =
        requireNotNull(javaClass.classLoader?.getResourceAsStream(name)) { "Missing test resource $name" }
            .bufferedReader(Charsets.UTF_8).use { it.readText() }

    @Test
    fun `verifies shared room-message-timer vector, historical accepts and NIP-09 expiry purge`() {
        val root = Json.parseToJsonElement(resource("room-message-timer-v1.json")).jsonObject
        val roomId = root.getValue("roomId").jsonPrimitive.content
        val authority = root.getValue("authority").jsonPrimitive.content
        val timers = RoomMessageTimers(roomId, authority)
        for (entry in root.getValue("settings").jsonArray) {
            val obj = entry.jsonObject
            val expectedDigest = obj.getValue("digest").jsonPrimitive.content
            val ctrl = obj.getValue("control").jsonObject
            val decoded = decodeRoomMessageTimer(ctrl.toString())
            assertNotNull(decoded)
            assertEquals(expectedDigest, roomMessageTimerDigest(roomId, decoded!!.version, decoded.seconds).toHex())
            assertTrue(verifyRoomMessageTimer(roomId, authority, decoded))
        }

        // Sign & verify round-trip plus historical enforcement across Off switch.
        val sk = ByteArray(32) { (it + 7).toByte() }
        val pk = Schnorr.publicKey(sk).toHex()
        val live = RoomMessageTimers(roomId, pk)
        val t1 = signRoomMessageTimer(roomId, 1_800_000_000L, 300L, sk)
        val t2 = signRoomMessageTimer(roomId, 1_800_000_060L, 0L, sk)
        assertTrue(live.apply(t1, 1_800_000_000L))
        assertTrue(live.apply(t2, 1_800_000_060L))
        assertFalse(live.accepts(roomId, 1_800_000_010L, null))
        assertTrue(live.accepts(roomId, 1_800_000_010L, 1_800_000_310L))
        assertTrue(live.accepts(roomId, 1_800_000_070L, null))
        assertTrue(disappearingRoomNotice(300L).contains(DISAPPEARING_LIMITS_NOTE))
        assertTrue(DISAPPEARING_LIMITS_NOTE.contains("Members who stay offline past the timer may never receive the message."))

        val nip09 = buildNip09DeletionEvent(listOf("ab".repeat(32)), sk, 1_800_000_400L, expiresAt = 1_800_001_000L)
        assertEquals(5, nip09.kind)
        assertTrue(Events.verify(nip09))
    }

    @Test
    fun `verifies shared Kinclude voice-note vector magic and FSWNENC2 payload structure`() {
        val root = Json.parseToJsonElement(resource("voice-note-kinclude-v1.json")).jsonObject
        assertEquals("FSWNENC2", root.getValue("format").jsonPrimitive.content)
        val cases = root.getValue("cases").jsonArray
        assertTrue(cases.size >= 2)
        for (item in cases) {
            val obj = item.jsonObject
            val envBytes = Base64.getDecoder().decode(obj.getValue("envelopeBase64").jsonPrimitive.content)
            assertEquals("FSWNENC2", String(envBytes.copyOfRange(0, 8), Charsets.US_ASCII))
            val descriptor = obj.getValue("descriptor").jsonObject
            assertEquals(descriptor.getValue("sha256").jsonPrimitive.content, Digests.sha256(envBytes).toHex())
        }
    }

    @Test
    fun `verifies every agent-file-capabilities shared vector byte-for-byte and roster sanitisation`() {
        val root = Json.parseToJsonElement(resource("agent-file-capabilities-v1.json")).jsonObject
        val now = root.getValue("nowSeconds").jsonPrimitive.long
        val staleAfter = root.getValue("staleAfterSeconds").jsonPrimitive.long
        for (c in root.getValue("cases").jsonArray) {
            val obj = c.jsonObject
            val fileObj = obj.getValue("file").jsonObject
            val file = StagedFileInfo(
                name = fileObj.getValue("name").jsonPrimitive.content,
                type = fileObj["type"]?.jsonPrimitive?.content,
                size = fileObj["size"]?.jsonPrimitive?.longOrNull,
            )
            val agentObj = obj.getValue("agent").jsonObject
            val caps = agentObj["capabilities"]?.let { sanitiseAgentFileCapabilities(it) }
            val subject = RoomAgentCapabilitySubject(
                participant = agentObj.getValue("participant").jsonPrimitive.content,
                name = agentObj["name"]?.jsonPrimitive?.content,
                present = agentObj.getValue("present").jsonPrimitive.boolean,
                capabilities = caps,
            )
            val expected = obj.getValue("expected").jsonObject
            val verdict = assessFileForAgent(file, subject, now, staleAfter)
            assertEquals(obj.getValue("name").jsonPrimitive.content, expected.getValue("support").jsonPrimitive.content, verdict.support.wire)
            assertEquals(obj.getValue("name").jsonPrimitive.content, expected.getValue("reason").jsonPrimitive.content, verdict.reason.wire)
        }

        // Mixed files + human recipients remain explicitly visible.
        val agent = RoomAgentCapabilitySubject(
            participant = "aa".repeat(32),
            name = "Tally",
            present = true,
            capabilities = AgentFileCapabilities(listOf("text/plain"), maxBytes = 10_000L, updatedAt = now - 10L),
        )
        val guidance = assessStagedFilesForAgents(
            files = listOf(
                StagedFileInfo("readme.txt", "text/plain", 100L),
                StagedFileInfo("slides.pdf", "application/pdf", 500L),
            ),
            agents = listOf(agent),
            nowSeconds = now,
            humanRecipientCount = 2,
        )
        assertTrue(guidance.hasWarning)
        assertTrue(guidance.hasHumanRecipients)
        assertTrue(guidance.memberNotice!!.contains("People in this room can still receive every file."))
    }

    @Test
    fun `verifies delegated-storage-grants shared vectors byte-for-byte and offline no-fallback rules`() {
        val root = Json.parseToJsonElement(resource("delegated-storage-grants-v1.json")).jsonObject
        val roomId = root.getValue("roomId").jsonPrimitive.content
        val authority = root.getValue("authority").jsonPrimitive.content
        val server = root.getValue("server").jsonPrimitive.content
        val now = root.getValue("now").jsonPrimitive.long

        val delObj = root.getValue("delegation").jsonObject
        val delegation = StorageDelegation(
            delegationId = delObj.getValue("delegationId").jsonPrimitive.content,
            roomId = delObj.getValue("roomId").jsonPrimitive.content,
            server = delObj.getValue("server").jsonPrimitive.content,
            keeper = delObj.getValue("keeper").jsonPrimitive.content,
            owner = delObj.getValue("owner").jsonPrimitive.content,
            contact = delObj.getValue("contact").jsonPrimitive.content,
            scopes = delObj.getValue("scopes").jsonArray.map { it.jsonPrimitive.content },
            maxDeviceBytes = delObj.getValue("maxDeviceBytes").jsonPrimitive.content,
            maxRoomBytes = delObj.getValue("maxRoomBytes").jsonPrimitive.content,
            maxGrantSeconds = delObj.getValue("maxGrantSeconds").jsonPrimitive.long,
            issuedAt = delObj.getValue("issuedAt").jsonPrimitive.long,
            expiresAt = delObj.getValue("expiresAt").jsonPrimitive.long,
            sig = delObj.getValue("sig").jsonPrimitive.content,
        )
        assertEquals(root.getValue("delegationPayload").jsonPrimitive.content, delegationPayload(delegation))
        assertEquals(
            root.getValue("delegationDigest").jsonPrimitive.content,
            Digests.sha256(delegationPayload(delegation).toByteArray(Charsets.UTF_8)).toHex(),
        )
        assertTrue(verifyStorageDelegation(delegation, roomId, authority, server, now))

        val proofObj = root.getValue("deviceProof").jsonObject
        val proof = StorageDeviceProof(
            delegationId = proofObj.getValue("delegationId").jsonPrimitive.content,
            roomId = proofObj.getValue("roomId").jsonPrimitive.content,
            server = proofObj.getValue("server").jsonPrimitive.content,
            contact = proofObj.getValue("contact").jsonPrimitive.content,
            device = proofObj.getValue("device").jsonPrimitive.content,
            issuedAt = proofObj.getValue("issuedAt").jsonPrimitive.long,
            expiresAt = proofObj.getValue("expiresAt").jsonPrimitive.long,
            sig = proofObj.getValue("sig").jsonPrimitive.content,
        )
        assertEquals(root.getValue("deviceProofPayload").jsonPrimitive.content, deviceProofPayload(proof))
        assertEquals(
            root.getValue("deviceProofDigest").jsonPrimitive.content,
            Digests.sha256(deviceProofPayload(proof).toByteArray(Charsets.UTF_8)).toHex(),
        )
        assertTrue(verifyStorageDeviceProof(proof, delegation, now))

        val revObj = root.getValue("revocation").jsonObject
        val revocation = StorageDelegationRevocation(
            roomId = revObj.getValue("roomId").jsonPrimitive.content,
            server = revObj.getValue("server").jsonPrimitive.content,
            delegationId = revObj["delegationId"]?.jsonPrimitive?.content,
            keeper = revObj.getValue("keeper").jsonPrimitive.content,
            device = revObj["device"]?.jsonPrimitive?.content,
            reason = revObj.getValue("reason").jsonPrimitive.content,
            revokedAt = revObj.getValue("revokedAt").jsonPrimitive.long,
            sig = revObj.getValue("sig").jsonPrimitive.content,
        )
        assertEquals(root.getValue("revocationPayload").jsonPrimitive.content, revocationPayload(revocation))
        assertEquals(
            root.getValue("revocationDigest").jsonPrimitive.content,
            Digests.sha256(revocationPayload(revocation).toByteArray(Charsets.UTF_8)).toHex(),
        )
        assertTrue(verifyStorageDelegationRevocation(revocation, roomId, authority, server))

        // Offline keeper status never falls back to a public file server.
        val waiting = describeDelegatedKeeperStatus(
            keeperReachable = false,
            hasValidExistingGrant = false,
            delegationActive = true,
            revoked = false,
            ownerName = "Ada",
        )
        assertEquals("waiting-for-keeper", waiting.state)
        assertFalse(waiting.allowPublicFallback)
        assertTrue(waiting.message.contains("will not fall back to a public server"))
    }
}
