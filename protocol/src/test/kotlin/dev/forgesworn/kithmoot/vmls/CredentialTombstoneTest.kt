package dev.forgesworn.kithmoot.vmls

import dev.forgesworn.kithmoot.protocol.NostrEvent
import kotlinx.serialization.json.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class CredentialTombstoneTest {
    @Test fun onlyTheCredentialIssuerCanRevokeThatExactCredential() {
        val stream = requireNotNull(javaClass.getResourceAsStream("/vmls/credential-tombstone.json"))
        val suite = Json.parseToJsonElement(stream.bufferedReader().use { it.readText() }).jsonObject
        val now = suite.getValue("now").jsonPrimitive.long
        val expected = suite.getValue("expected").jsonObject
        val credential = NostrEvent.fromJson(suite.getValue("credential"))
        val person = LeafBinding.verifyPersonCredential(credential, now, expected.getValue("identity").jsonPrimitive.content)
        assertEquals(expected.getValue("credentialId").jsonPrimitive.content, person.id)
        val cases = suite.getValue("cases").jsonArray
        assertEquals(13, cases.size)
        for (case in cases.map { it.jsonObject }) {
            val event = NostrEvent.fromJson(case.getValue("event"))
            val accepted = CredentialTombstone.verifies(event, person, now)
            assertEquals(case.getValue("name").jsonPrimitive.content, case.getValue("ok").jsonPrimitive.boolean, accepted)
            assertFalse(CredentialTombstone.verifies(event, person.copy(identity = "0".repeat(64)), now))
            assertFalse(CredentialTombstone.verifies(event, person.copy(id = "0".repeat(64)), now))
            val revoked = if (accepted) setOf(person.id) else emptySet()
            val result = runCatching { LeafBinding.verifyPersonCredential(credential, now, person.identity, revoked) }
            assertEquals(!accepted, result.isSuccess)
        }
    }
}
