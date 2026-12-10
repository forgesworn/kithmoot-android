package dev.forgesworn.kithmoot.protocol

import kotlinx.serialization.json.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VeilRoomPollTest {
    private val members = listOf(
        "f9308a019258c31049344f85f89d5229b531c845836f99b08601f113bce036f9",
        "c6047f9441ed7d6d3045406e95c07cd85c778e4b8cef3ca7abac09b95c709ee5",
        "e493dbf1c10d80f3581e4904930b1404cc6c13900ee0758474fa94abe8c4cd13",
    )
    private val authority = ByteArray(32).also { it[31] = 1 }
    private val circle = VeilRoomPoll.Circle.from(members)
    private val opensAt = 1796800000L
    private val closesAt = opensAt + 180
    private val question = "Approve the agenda? 🗳"

    private fun sign() = VeilRoomPoll.signMotion(authority, circle, "interop-01", question, opensAt, closesAt, 2)

    @Test fun `shares the Veil 0 69 1 circle and signed motion with KithMoot Web`() {
        assertEquals(members.sorted(), circle.members)
        assertEquals("a19ae3268a06eba7c19b04f7c0b1cb33574cd7f0845e38cf5ffecec317f8a754", circle.id)
        val signed = sign().event
        assertEquals("8f5297e4dda6742cc4b8b504eceb3da85b2e0958ac574907e5513d2d0345ff9e", signed.id)
        assertTrue(Events.verify(signed))

        // The event id and this independent signature were produced by the
        // published TypeScript advisory profile for the same synthetic keys.
        val fromWeb = signed.copy(sig = "b026c4073caab4080899bba7e29bc2d1d9f412bb31b2da98a36d412aabd960117a6" +
            "0dc6a39acf961f088e348c9a51dfa6390e0c0e411f38309c99e9327f569a0")
        val read = VeilRoomPoll.readMotion(fromWeb.toJson(), signed.pubkey, circle, signed.id)
        assertEquals(fromWeb, read.event)
        assertEquals(closesAt, read.closesAt)
        assertEquals(2, read.quorum)
    }

    @Test fun `rejects a changed circle authority deadline or signed question`() {
        val signed = sign().event
        assertThrows(IllegalArgumentException::class.java) { VeilRoomPoll.Circle.from(members + members.first()) }
        assertThrows(IllegalArgumentException::class.java) { VeilRoomPoll.Circle.from(members + "ff".repeat(32)) }
        assertThrows(IllegalArgumentException::class.java) {
            VeilRoomPoll.signMotion(authority, circle, "interop-01", question, opensAt, closesAt + 1800, 2)
        }
        assertThrows(IllegalArgumentException::class.java) {
            VeilRoomPoll.readMotion(signed.toJson(), members.first(), circle, signed.id)
        }
        assertThrows(IllegalArgumentException::class.java) {
            VeilRoomPoll.readMotion(signed.toJson(), signed.pubkey, VeilRoomPoll.Circle.from(members.take(2)), signed.id)
        }
        val changed = buildJsonObject {
            signed.toJson().forEach { (name, value) -> put(name, value) }
            put("content", JsonPrimitive("Approve a different agenda?"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            VeilRoomPoll.readMotion(changed, signed.pubkey, circle, signed.id)
        }
    }

    @Test fun `verifies a Veil 0 69 1 tally before signing and verifies the published event`() {
        // The published TS advisory profile built this event using enrolment
        // scalars 2, 3 and 4, with scalars 2 and 3 voting yes and no.
        val published = requireNotNull(javaClass.getResourceAsStream("/veil-poll-tally.json")).bufferedReader().use {
            Json.parseToJsonElement(it.readText()).jsonObject
        }
        val motion = sign()
        val expected = VeilPollTally.Result(1, 1, 3)
        assertEquals(expected, VeilPollTally.verifyPublished(published, motion, closesAt))
        val draft = JsonObject(published - setOf("sig", "id", "pubkey"))
        assertEquals(expected, VeilPollTally.verifyDraft(draft, motion, closesAt).result)
        assertThrows(IllegalArgumentException::class.java) { VeilPollTally.verifyDraft(draft, motion, closesAt - 1) }
        assertThrows(IllegalArgumentException::class.java) {
            VeilPollTally.verifyPublished(JsonObject(published + ("sig" to JsonPrimitive("00".repeat(64)))), motion, closesAt)
        }

        val tags = draft.getValue("tags").jsonArray
        fun withTags(value: List<JsonElement>) = JsonObject(draft + ("tags" to JsonArray(value)))
        val forgedAggregate = tags.toMutableList().apply { this[2] = JsonArray(listOf(JsonPrimitive("rank"), JsonPrimitive("2"))) }
        assertThrows(IllegalArgumentException::class.java) { VeilPollTally.verifyDraft(withTags(forgedAggregate), motion, closesAt) }
        val duplicateProof = tags.dropLast(1) + tags[tags.lastIndex - 1]
        assertThrows(IllegalArgumentException::class.java) { VeilPollTally.verifyDraft(withTags(duplicateProof), motion, closesAt) }
        val ballot = tags.last().jsonArray.toMutableList()
        val proof = Json.parseToJsonElement(ballot[1].jsonPrimitive.content).jsonObject
        ballot[1] = JsonPrimitive(JsonObject(proof + ("c0" to JsonPrimitive("01".repeat(32)))).toString())
        assertThrows(IllegalArgumentException::class.java) { VeilPollTally.verifyDraft(withTags(tags.dropLast(1) + listOf(JsonArray(ballot))), motion, closesAt) }
    }
}
