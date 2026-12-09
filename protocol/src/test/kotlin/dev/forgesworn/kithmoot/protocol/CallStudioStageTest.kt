package dev.forgesworn.kithmoot.protocol

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallStudioStageTest {
    // The role records were signed by the released web implementation
    // at 22b43449 using a disposable fixture key.
    private val vector = Json.parseToJsonElement(
        checkNotNull(javaClass.getResource("/call-studio-web-roles.json")).readText(),
    ).jsonObject

    private val room = vector.getValue("room").jsonPrimitive.content
    private val authority = vector.getValue("authority").jsonPrimitive.content

    @Test
    fun parsesAndVerifiesTheWebRolesWithThePinnedAuthority() {
        val policy = checkNotNull(decodeCallStudioRolePolicy(vector.getValue("policy").toString()))
        assertTrue(verifyCallStudioRolePolicy(room, policy, authority))
        assertEquals(3L, policy.epoch)
        assertEquals(1_200L, policy.revision)
        for (name in listOf("admin", "moderator")) {
            assertTrue(policy.roles.getValue(vector.getValue(name).jsonPrimitive.content).canManageStage)
        }
        assertFalse(policy.roles.getValue(vector.getValue("host").jsonPrimitive.content).canManageStage)
        assertFalse(CallStudioRole.CO_HOST.canManageStage)

        val revoked = checkNotNull(decodeCallStudioRolePolicy(vector.getValue("revoked").toString()))
        assertTrue(verifyCallStudioRolePolicy(room, revoked, authority))
        assertTrue(revoked.roles.isEmpty())
        assertTrue(revoked.revision > policy.revision)
    }

    @Test
    fun rejectsATamperedRosterOrAValidRosterFromAnotherRoom() {
        val raw = vector.getValue("policy").jsonObject
        val policy = checkNotNull(decodeCallStudioRolePolicy(raw.toString()))
        assertFalse(verifyCallStudioRolePolicy("ac".repeat(32), policy, authority))
        assertFalse(verifyCallStudioRolePolicy(room, policy.copy(epoch = 4), authority))
        assertFalse(verifyCallStudioRolePolicy(room, policy.copy(roles = emptyMap()), authority))

        val unordered = JsonArray(raw.getValue("roles").jsonArray.reversed())
        assertNull(decodeCallStudioRolePolicy(JsonObject(raw + ("roles" to unordered)).toString()))
        assertNull(decodeCallStudioRolePolicy(JsonObject(raw + ("revision" to JsonPrimitive("1200"))).toString()))
    }

    @Test
    fun roundTripsTheWebStageRequestAndRefusesExtraFields() {
        val raw = vector.getValue("stage").jsonObject
        val request = checkNotNull(decodeCallStudioStageRequest(raw.toString()))
        assertEquals(42L, request.meetingVersion)
        assertTrue(request.speaking)
        assertEquals(raw, Json.parseToJsonElement(encodeCallStudioStageRequest(request)))
        assertNull(decodeCallStudioStageRequest(JsonObject(raw + ("override" to JsonPrimitive(true))).toString()))
        assertNull(decodeCallStudioStageRequest(JsonObject(raw + ("speaking" to JsonPrimitive("true"))).toString()))
    }
}
