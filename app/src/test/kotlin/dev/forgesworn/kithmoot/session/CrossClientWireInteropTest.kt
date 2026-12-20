package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.account.ParticipantSigner
import dev.forgesworn.kithmoot.crypto.Nip44
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.hexToBytes
import dev.forgesworn.kithmoot.protocol.Events
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.protocol.deriveRoom
import dev.forgesworn.kithmoot.storage.ConversationHistory
import dev.forgesworn.kithmoot.storage.RoomStorage
import dev.forgesworn.kithmoot.support.FakeRelay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Verifies cross-client wire interoperability for edits, retractions, preserved
 * mentions and signer-backed same-second read positions. When system properties
 * `kithmoot.interop.in` and `kithmoot.interop.out` are set, exchanges live
 * signed Nostr events directly with the TypeScript reference implementation.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CrossClientWireInteropTest {

    private class MemoryStore : RoomStorage {
        private var bytes: ByteArray? = null
        override fun read(): ByteArray? = bytes?.copyOf()
        override fun write(value: ByteArray) { bytes = value.copyOf() }
        override fun reset() { bytes = null }
    }

    private class NonExportingSigner(private val secret: ByteArray) : ParticipantSigner {
        override val pubkey: String = Schnorr.publicKeyHex(secret)
        override val method: String = "nip55"
        override suspend fun sign(kind: Int, createdAt: Long, tags: List<List<String>>, content: String): NostrEvent =
            Events.sign(secret, kind, createdAt, tags, content)
        override suspend fun nip44Encrypt(peer: String, plaintext: String): String =
            Nip44.encrypt(plaintext, Nip44.conversationKey(secret, peer.hexToBytes()))
        override suspend fun nip44Decrypt(peer: String, payload: String): String =
            Nip44.decrypt(payload, Nip44.conversationKey(secret, peer.hexToBytes()))
    }

    @Test
    fun `edits, retractions, explicit mentions and signer-backed same-second read sync interoperate on the wire`() = runTest {
        val inPath = System.getenv("KITHMOOT_INTEROP_IN") ?: System.getProperty("kithmoot.interop.in")
        val outPath = System.getenv("KITHMOOT_INTEROP_OUT") ?: System.getProperty("kithmoot.interop.out")

        if (inPath.isNullOrBlank() || outPath.isNullOrBlank()) {
            // Standalone unit verification when run inside normal Gradle test suites.
            val room = Fixtures.room(seed = 71)
            val aliceSk = Fixtures.key(81)
            val aliceSigner = NonExportingSigner(aliceSk)
            val aliceId = Fixtures.primary(room, 81, 82)
            val bobId = Fixtures.primary(room, 91, 92)
            val relay = FakeRelay().apply { replays = true }
            val alice = session(room, aliceId, relay)
            alice.join(); advanceTimeBy(1_000); runCurrent()

            assertTrue(alice.sendChatConfirmed("Original cross-client text", mentions = listOf(bobId.participant, EVERYONE)))
            runCurrent()
            val original = alice.chat.value.single()
            assertTrue(alice.sendChatConfirmed("Edited cross-client text", replaces = original.id, mentions = listOf(bobId.participant)))
            runCurrent()
            val resolvedEdited = resolveConversation(alice.chat.value)
            assertEquals("Edited cross-client text", resolvedEdited.byKey.getValue(refOf(original).key).shown.body)
            assertEquals(listOf(bobId.participant), resolvedEdited.byKey.getValue(refOf(original).key).shown.mentions)

            val historyDisk = MemoryStore()
            ConversationHistory(historyDisk, "interop-standalone").merge(0, alice.chat.value, 100L) { true }
            val reloaded = ConversationHistory(historyDisk, "interop-standalone").load(0).messages
            assertEquals(listOf(bobId.participant), resolveConversation(reloaded).byKey.getValue(refOf(original).key).shown.mentions)

            assertTrue(alice.sendChatConfirmed(retractionText(), retracts = original.id))
            runCurrent()
            assertTrue(resolveConversation(alice.chat.value).byKey.getValue(refOf(original).key).retracted)

            val pos = ReadPosition(500L, "11111111111111111111111111111111")
            val readEvent = encodeReadPositions(mapOf("" to pos), room.roomId, room.roomKey, aliceSigner, createdAt = 501L)
            val decoded = assertNotNull(decodeReadPositions(readEvent, room.roomId, room.roomKey, aliceSigner))
            assertEquals(pos, decoded.read[""])
            alice.leave()
            return@runTest
        }

        // Live bidirectional exchange with TypeScript reference implementation (kithmoot).
        val input = Json.parseToJsonElement(File(inPath).readText()).jsonObject
        val room = deriveRoom(input.getValue("roomSecretHex").jsonPrimitive.content.hexToBytes())
        val aliceSk = input.getValue("aliceSkHex").jsonPrimitive.content.hexToBytes()
        val aliceDeviceSk = input.getValue("aliceDeviceSkHex").jsonPrimitive.content.hexToBytes()
        val bobPubkey = input.getValue("bobPubkey").jsonPrimitive.content
        val now = input.getValue("now").jsonPrimitive.long
        val sameSecond = input.getValue("sameSecond").jsonPrimitive.long
        val firstId = input.getValue("firstId").jsonPrimitive.content
        val secondId = input.getValue("secondId").jsonPrimitive.content
        val web = input.getValue("web").jsonObject

        fun parseEvent(name: String): NostrEvent = NostrEvent.fromJson(web.getValue(name).jsonObject)
        fun decodeChat(e: NostrEvent): ChatMessage = assertNotNull(
            decodeChatEvent(e, room.roomId, room.roomKey, now),
            "Android must decode Web-authored chat event ${e.id}",
        )

        // 1. Decode Web-authored original, edit, retraction, explicit mentions, and same-second pair.
        val webOrig = decodeChat(parseEvent("original"))
        val webEdit = decodeChat(parseEvent("edit"))
        val webRetract = decodeChat(parseEvent("retract"))
        val webMentioned = decodeChat(parseEvent("explicitMention"))
        val webSame1 = decodeChat(parseEvent("sameSecondFirst"))
        val webSame2 = decodeChat(parseEvent("sameSecondMention"))

        val afterEdit = resolveConversation(listOf(webOrig, webEdit))
        val editedEntry = afterEdit.byKey.getValue(refOf(webOrig).key)
        assertTrue(editedEntry.edited)
        assertEquals("Edited on Web", editedEntry.shown.body)

        val afterRetract = resolveConversation(listOf(webOrig, webEdit, webRetract))
        assertTrue(afterRetract.byKey.getValue(refOf(webOrig).key).retracted)

        // Persist Web messages across Android ConversationHistory restart and verify explicit mentions survive.
        val historyDisk = MemoryStore()
        ConversationHistory(historyDisk, "interop-web-to-android")
            .merge(0, listOf(webMentioned, webSame1, webSame2), now) { true }
        val restored = ConversationHistory(historyDisk, "interop-web-to-android").load(0).messages
        val restoredMention = restored.first { it.id == webMentioned.id }
        assertEquals(listOf(Schnorr.publicKeyHex(aliceSk), EVERYONE), restoredMention.mentions)

        // 2. Decode Web-authored NIP-78 read positions using a non-exporting ParticipantSigner,
        //    and verify same-second BackgroundInbox unread + mention accuracy.
        val aliceSigner = NonExportingSigner(aliceSk)
        val webReadFirst = assertNotNull(decodeReadPositions(parseEvent("readFirst"), room.roomId, room.roomKey, aliceSigner))
        val webReadSecond = assertNotNull(decodeReadPositions(parseEvent("readSecond"), room.roomId, room.roomKey, aliceSigner))
        assertEquals(ReadPosition(sameSecond, firstId), webReadFirst.read[""])
        assertEquals(ReadPosition(sameSecond, secondId), webReadSecond.read[""])

        val inbox = BackgroundInbox(MemoryStore(), room.roomId, aliceSigner.pubkey, Schnorr.publicKeyHex(aliceDeviceSk))
        assertTrue(inbox.record(parseEvent("sameSecondFirst").id, sameSecond, webSame1))
        assertTrue(inbox.record(parseEvent("sameSecondMention").id, sameSecond, webSame2))
        assertTrue(inbox.applyRemoteRead(webReadFirst.read.getValue("")))
        assertEquals(listOf(secondId), inbox.state().unread.map { it.id })
        assertTrue(inbox.state().unread.single().mentioned)
        assertTrue(inbox.applyRemoteRead(webReadSecond.read.getValue("")))
        assertTrue(inbox.state().unread.isEmpty())

        // 3. Author Android events (original, edit, retraction, explicit mention, signer-backed read position)
        //    through RoomSession + ParticipantSigner and write them out for Web to verify!
        val aliceIdentity = PrimaryIdentity.create(
            roomId = room.roomId,
            expiresAt = now + 3600,
            createdAt = now - 60,
            participantSecretKey = aliceSk,
            deviceSecretKey = aliceDeviceSk,
        )
        val relay = FakeRelay().apply { replays = true }
        val androidSession = RoomSession(
            room = room,
            identity = aliceIdentity,
            transport = relay.transport(),
            scope = backgroundScope,
            timing = Fixtures.QUIET,
            now = { now },
        )
        androidSession.join(); runCurrent()

        assertTrue(androidSession.sendChatConfirmed("Original from Android", mentions = listOf(bobPubkey)))
        runCurrent()
        val androidOriginalEvent = relay.published.last { it.kind == KIND_CHAT }
        val androidOriginalMsg = androidSession.chat.value.first { it.body == "Original from Android" }

        assertTrue(androidSession.sendChatConfirmed("Edited on Android", replaces = androidOriginalMsg.id, mentions = listOf(bobPubkey, EVERYONE)))
        runCurrent()
        val androidEditEvent = relay.published.last { it.kind == KIND_CHAT }

        assertTrue(androidSession.sendChatConfirmed(retractionText(), retracts = androidOriginalMsg.id))
        runCurrent()
        val androidRetractEvent = relay.published.last { it.kind == KIND_CHAT }

        val androidReadFirstEvent = encodeReadPositions(
            mapOf("" to ReadPosition(sameSecond, firstId)),
            room.roomId, room.roomKey, aliceSigner, createdAt = sameSecond + 3,
        )
        val androidReadSecondEvent = encodeReadPositions(
            mapOf("" to ReadPosition(sameSecond, secondId)),
            room.roomId, room.roomKey, aliceSigner, createdAt = sameSecond + 4,
        )
        androidSession.leave()

        val output: JsonObject = buildJsonObject {
            put("original", androidOriginalEvent.toJson())
            put("edit", androidEditEvent.toJson())
            put("retract", androidRetractEvent.toJson())
            put("readFirst", androidReadFirstEvent.toJson())
            put("readSecond", androidReadSecondEvent.toJson())
            put("originalMsgId", androidOriginalMsg.id)
        }
        File(outPath).writeText(output.toString())
    }
}
