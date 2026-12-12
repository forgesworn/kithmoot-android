package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.crypto.Nip44
import dev.forgesworn.kithmoot.protocol.EpochKeys
import dev.forgesworn.kithmoot.protocol.Events
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.service.decodeBackgroundChat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChatExpiryTest {
    private val room = Fixtures.room()
    private val me = Fixtures.primary(room, 1, 2)
    private val stream = ChatEvents.Stream(room.roomId, room.roomKey)
    private val id = "ab".repeat(16)
    private val ordinary = ChatEvents.v1(room, me, stream, id)

    private fun tagged(vararg tags: List<String>) = Events.sign(me.deviceSecretKey, KIND_CHAT, ordinary.createdAt,
        ordinary.tags + tags, ordinary.content)

    private fun read(event: NostrEvent, now: Long) = decodeChatEvent(event, room.roomId, room.roomKey, now)
    private fun deadline(event: NostrEvent) = originalChatPublicationDeadline(event, room.roomId, room.roomKey)

    @Test fun `conference events stop decoding at their exact end in both envelopes and after restore`() {
        assertNull(chatEventDeadline(ordinary))
        assertEquals(Fixtures.CREDENTIAL_EXPIRY, deadline(ordinary))
        assertNotNull(read(ordinary, 501))
        for (event in listOf(
            ChatEvents.v1(room, me, stream, id, roomEnds = 500),
            ChatEvents.v2(room, me, stream, id, roomEnds = 500),
        )) {
            assertEquals(500L, deadline(event))
            assertNotNull(read(event, 499))
            val restored = NostrEvent.fromJson(event.toJson())
            assertNull(read(restored, 500))
            assertNull(read(restored, 501))
            assertNull(decodeBackgroundChat(restored, EpochKeys(0, room.roomId, room.roomKey),
                emptyList(), emptySet(), 500, null, room.roomId))
        }
    }

    @Test fun `only one decimal safe integer deadline survives decode and original retry`() {
        val valid = listOf("expiration", "500")
        val bad = listOf(tagged(valid, valid), tagged(valid, listOf("expiration", "600")),
            tagged(listOf("expiration")), tagged(valid + "extra")) +
            listOf("", "0", "-1", "+500", "500 ", "5e2", "500.0", "９９９", "9007199254740992",
                "00000000000000500").map { tagged(listOf("expiration", it)) }
        for (event in bad) {
            assertNull(read(event, 200), event.tags.toString())
            assertEquals(0L, deadline(event), event.tags.toString())
        }
        val last = tagged(listOf("expiration", "9007199254740991"))
        assertNotNull(read(last, 200))
        assertEquals(Fixtures.CREDENTIAL_EXPIRY, deadline(last))
        assertEquals(500L, deadline(tagged(listOf("expiration", "000500"))))
    }

    @Test fun `a timed body cannot be displayed or retried but can still be found for deletion`() {
        val plain = Json.parseToJsonElement(Nip44.decrypt(ordinary.content, stream.key)).jsonObject
        val keys = ChatStream(stream.id, stream.key)
        try {
            for (value in listOf(JsonPrimitive(500L), JsonNull, JsonPrimitive("500"))) {
                val body = JsonObject(plain + ("disappearsAt" to value)).toString()
                val v1 = Events.sign(me.deviceSecretKey, KIND_CHAT, ordinary.createdAt, ordinary.tags,
                    Nip44.encrypt(body, stream.key))
                val v2 = ChatEvents.v2(room, me, stream, id, roomEnds = 500, body = body)
                for (event in listOf(v1, v2)) {
                    assertNull(read(event, 200))
                    assertEquals(0L, deadline(event))
                    assertTrue(isOwnChatEvent(event, listOf(keys), me.deviceSecretKey))
                }
            }
        } finally { keys.wipe() }
    }
}
