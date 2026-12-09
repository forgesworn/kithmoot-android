package dev.forgesworn.kithmoot.protocol

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallStudioMixTest {
    private val owner = "11".repeat(32)
    private val admin = "22".repeat(32)
    private val moderator = "33".repeat(32)
    private val host = "44".repeat(32)
    private val coHost = "55".repeat(32)
    private val listener = "66".repeat(32)
    private val roles = CallStudioRolePolicy(
        3, owner, 1200,
        mapOf(admin to CallStudioRole.ADMIN, moderator to CallStudioRole.MODERATOR,
            host to CallStudioRole.HOST, coHost to CallStudioRole.CO_HOST),
        "",
    )
    private val browserEdit = """{"call":"${"ab".repeat(16)}","epoch":3,"op":"studio-mix","source":"$host:mic","control":"mid","value":-5,"moderated":true,"roleRevision":1200}"""

    @Test
    fun acceptsAndRoundTripsTheBrowserMixShape() {
        val edit = checkNotNull(decodeCallStudioMixChange(browserEdit))
        assertEquals(CallStudioControl.MID, edit.control)
        assertEquals(-5, edit.value)
        assertEquals(1200L, edit.scope.roleRevision)
        assertEquals(Json.parseToJsonElement(browserEdit), Json.parseToJsonElement(encodeCallStudioMixChange(edit)))
    }

    @Test
    fun rejectsExtraFieldsBadSourcesAndOutOfRangeSettings() {
        for (body in listOf(
            browserEdit.replace("}", ""","undo":true}"""),
            browserEdit.replace("$host:mic", "$host:camera"),
            browserEdit.replace(""""mid"""", """"scene"""").replace("-5", "2"),
            browserEdit.replace("-5", "-13"),
            browserEdit.replace("-5", """"-5""""),
            browserEdit.replace(""""moderated":true""", """"moderated":"true""""),
        )) assertNull(body, decodeCallStudioMixChange(body))
    }

    @Test
    fun matchesOrdinaryAndModeratedPermissionsForEveryControl() {
        for (control in CallStudioControl.entries) {
            assertTrue(null.permitsMix(false, listener, control))
            assertFalse(null.permitsMix(true, owner, control))
            for (editor in listOf(owner, admin, host, coHost)) assertTrue(roles.permitsMix(true, editor, control))
            assertFalse(roles.permitsMix(true, listener, control))
            assertEquals(control == CallStudioControl.MUTE, roles.permitsMix(true, moderator, control))
        }
    }
}
