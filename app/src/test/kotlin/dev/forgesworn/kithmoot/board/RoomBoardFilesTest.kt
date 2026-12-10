package dev.forgesworn.kithmoot.board

import java.nio.file.Files
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class RoomBoardFilesTest {
    @Test fun chunksReachTheAttachmentPipelineAndCancellationDiscardsTheSpool() = runTest {
        val cache = Files.createTempDirectory("kithmoot-board-files").toFile()
        val received = mutableListOf<JsonObject>()
        var uploaded = 0
        val files = RoomBoardFiles(this, { cache }, { file, name, type, status ->
            uploaded++
            assertEquals("notes.txt", name)
            assertEquals("text/plain", type)
            assertEquals("room", file.readText())
            status("Encrypting")
            buildJsonObject { put("hash", "a".repeat(64)) }
        }, {})
        try {
            fun begin(id: String) = files.receive(buildJsonObject {
                put("name", "notes.txt"); put("type", "text/plain"); put("size", 4)
            }, "file.add", id, received::add)
            fun chunk(id: String, offset: Int, data: String) = files.receive(buildJsonObject {
                put("offset", offset); put("data", data)
            }, "file.chunk", id, received::add)

            begin("wrong")
            chunk("wrong", 1, "cm8=")
            assertEquals("false", received.last()["ok"]?.jsonPrimitive?.content)
            assertTrue(cache.listFiles().orEmpty().isEmpty())

            begin("cancel")
            chunk("cancel", 0, "cm8=")
            files.receive(JsonObject(emptyMap()), "file.cancel", "cancel", received::add)
            assertTrue(cache.listFiles().orEmpty().isEmpty())

            begin("good")
            chunk("good", 0, "cm8=")
            chunk("good", 2, "b20=")
            runCurrent()
            assertEquals(1, uploaded)
            assertEquals(listOf("file.ack", "file.ack", "file.said", "reply"),
                received.takeLast(4).map { it["t"]?.jsonPrimitive?.content })
            assertEquals("true", received.last()["ok"]?.jsonPrimitive?.content)
            assertTrue(cache.listFiles().orEmpty().isEmpty())
        } finally {
            files.stop()
            cache.deleteRecursively()
        }
    }

    @Test fun webCardReferencesUseTheRoomsSignedStoragePath() {
        val hash = "a".repeat(64)
        val file = buildJsonObject {
            put("hash", hash); put("key", "b".repeat(64)); put("name", "notes.txt"); put("encryptedSize", 65_536L)
            put("servers", buildJsonArray { add(JsonPrimitive("https://files.example/")) })
        }
        val group = "https://files.example/group/store"
        val (attachment, base) = assertNotNull(boardChatFile(file, listOf(group)))
        assertEquals(group, base)
        assertEquals("$group/$hash", attachment.url)
        assertEquals(65_536L, attachment.size)
        assertEquals("https://files.example/$hash", boardChatFile(file, null)?.first?.url)
        assertNull(boardChatFile(file, emptyList()))
        assertNull(boardChatFile(file, listOf("https://different.example/group/store")))
    }
}
