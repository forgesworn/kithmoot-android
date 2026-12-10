package dev.forgesworn.kithmoot.media

import dev.forgesworn.kithmoot.crypto.Digests
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.protocol.Events
import dev.forgesworn.kithmoot.protocol.NostrEvent
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SpryHttpsRequestTest {
    @Test fun `Spry posts application json and signs the exact bytes sent`() {
        MockWebServer().use { node ->
            node.enqueue(MockResponse().setResponseCode(204))
            val url = node.url("/v1/grants").toString()
            val body = """{"scope":"môr"}""".encodeToByteArray()
            val request = SpryClient.httpsRequest(url, body, ByteArray(32) { 1 })
            OkHttpClient().newCall(request).execute().use { assertEquals(204, it.code) }

            val recorded = assertNotNull(node.takeRequest(2, TimeUnit.SECONDS))
            assertEquals("POST", recorded.method)
            assertEquals("/v1/grants", recorded.path)
            assertEquals("application/json", recorded.getHeader("Content-Type"))
            val received = recorded.body.readByteArray()
            assertContentEquals(body, received)

            val header = assertNotNull(recorded.getHeader("Authorization"))
            assertTrue(header.startsWith("Nostr "))
            val event = NostrEvent.fromJson(Json.parseToJsonElement(Base64.getDecoder().decode(header.removePrefix("Nostr ")).decodeToString()))
            assertEquals(27235, event.kind)
            assertTrue(Events.verify(event))
            assertTrue(listOf("u", url) in event.tags)
            assertTrue(listOf("method", "POST") in event.tags)
            assertTrue(listOf("payload", Digests.sha256(received).toHex()) in event.tags)
        }
    }
}
