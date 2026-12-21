package dev.forgesworn.kithmoot.protocol

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IdentityLookalikeVectorsTest {
    private val root: JsonObject = javaClass.getResourceAsStream("/identity-lookalike-v1.json")!!.use {
        Json.parseToJsonElement(String(it.readBytes(), Charsets.UTF_8)).jsonObject
    }

    private val accusatory = Regex("""\b(impostor|imposter|fake|scammer|attacker|fraud|spoof)\b""", RegexOption.IGNORE_CASE)

    @Test fun everyPublishedNormalisationCase() {
        val cases = root.getValue("normalisation").jsonArray
        assertEquals(16, cases.size)
        for (element in cases) {
            val row = element.jsonObject
            val id = row.getValue("id").jsonPrimitive.content
            val actual = IdentityLookalike.normaliseLabel(row.getValue("raw").jsonPrimitive.content)
            assertEquals("$id stripped", row.getValue("stripped").jsonPrimitive.content, actual.stripped)
            assertEquals("$id folded", row.getValue("folded").jsonPrimitive.content, actual.folded)
            assertEquals("$id skeleton", row.getValue("skeleton").jsonPrimitive.content, actual.skeleton)
            assertEquals("$id hasInvisibleOrBidi", row.getValue("hasInvisibleOrBidi").jsonPrimitive.boolean, actual.hasInvisibleOrBidi)
            assertEquals(
                "$id invisibleCodePoints",
                row.getValue("invisibleCodePoints").jsonArray.map { it.jsonPrimitive.content },
                actual.invisibleCodePoints,
            )
        }
    }

    @Test fun everyPublishedAssessmentCase() {
        val cases = root.getValue("assessments").jsonArray
        assertEquals(27, cases.size)
        for (element in cases) {
            val row = element.jsonObject
            val id = row.getValue("id").jsonPrimitive.content
            val contacts = row.getValue("contacts").jsonArray.map { c ->
                val obj = c.jsonObject
                KnownIdentityContact(
                    pubkey = obj.getValue("pubkey").jsonPrimitive.content,
                    name = obj["name"]?.jsonPrimitive?.content,
                    nip05 = obj["nip05"]?.jsonPrimitive?.content,
                    source = ContactSource.fromWire(obj.getValue("source").jsonPrimitive.content),
                    checked = obj["checked"]?.jsonPrimitive?.boolean ?: false,
                    checkedAt = obj["checkedAt"]?.jsonPrimitive?.longOrNull,
                )
            }
            val candObj = row.getValue("candidate").jsonObject
            val candidate = LookalikeCandidate(
                pubkey = candObj["pubkey"]?.jsonPrimitive?.content,
                name = candObj["name"]?.jsonPrimitive?.content,
                nip05 = candObj["nip05"]?.jsonPrimitive?.content,
            )
            val actual = IdentityLookalike.assess(contacts, candidate)
            assertEquals("$id status", LookalikeStatus.fromWire(row.getValue("expectedStatus").jsonPrimitive.content), actual.status)
            row["expectedPreviousName"]?.jsonPrimitive?.content?.let { expectedPrev ->
                assertEquals("$id previousName", expectedPrev, actual.previousName)
            }
            val expectedMatches = row.getValue("expectedMatches").jsonArray.map { m ->
                val mo = m.jsonObject
                listOf(
                    mo.getValue("contactPubkey").jsonPrimitive.content,
                    mo.getValue("field").jsonPrimitive.content,
                    mo.getValue("reason").jsonPrimitive.content,
                    mo.getValue("changedCheckedKey").jsonPrimitive.boolean.toString(),
                )
            }
            val actualMatches = actual.matches.map { m ->
                listOf(m.contactPubkey, m.field.wire, m.reason.wire, m.changedCheckedKey.toString())
            }
            assertEquals("$id matches", expectedMatches, actualMatches)

            val phrases = listOfNotNull(actual.summary, actual.verifyHint) + actual.matches.map { it.difference }
            for (phrase in phrases) {
                assertFalse("$id used accusatory wording: $phrase", accusatory.containsMatchIn(phrase))
            }
            if (actual.status == LookalikeStatus.WARNING) {
                assertTrue("$id missing summary", !actual.summary.isNullOrBlank())
                assertTrue("$id missing verifyHint", !actual.verifyHint.isNullOrBlank())
                for (m in actual.matches) assertTrue("$id missing difference", m.difference.isNotBlank())
            }
        }
    }
}
