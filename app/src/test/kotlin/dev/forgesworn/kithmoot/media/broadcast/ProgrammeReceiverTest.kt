package dev.forgesworn.kithmoot.media.broadcast

import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProgrammeReceiverTest {
    private val client = OkHttpClient()
    private val sender = ProgrammeReceiver(client)
    private val ticket = "39".repeat(32)
    private val destination = "UC" + "x".repeat(22)
    private val mime = "video/mp4; codecs=avc1.42E01E,mp4a.40.2"

    @Test fun `waits for admission then acknowledges only one media frame at a time`() = runBlocking {
        val admission = CopyOnWriteArrayList<String>()
        val admitted = AtomicBoolean()
        val frames = CopyOnWriteArrayList<Int>()
        val bytes = 256 * 1024
        MockWebServer().use { server ->
            server.serve(object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (text == "end") {
                        webSocket.send("done")
                        webSocket.close(1000, null)
                    } else {
                        admission.add(text)
                        admitted.set(true)
                        webSocket.send("ready")
                    }
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    frames.add(bytes.size)
                    webSocket.send("ack")
                }
            })
            var reports = 0
            sender.send(server.address(), ticket, destination, mime, flow {
                assertTrue(admitted.get())
                emit(ByteArray(bytes * 2 + 1))
            }, requirePermission = {}, onSending = { reports++ })
            val headers = server.takeRequest()
            assertEquals("/programme", headers.path)
            assertEquals("https://kithmoot.forgesworn.dev", headers.getHeader("Origin"))
            assertEquals("kithmoot-programme-v1", headers.getHeader("Sec-WebSocket-Protocol"))
            val hello = Json.parseToJsonElement(admission.single()).jsonObject.mapValues { it.value.jsonPrimitive.content }
            assertEquals(mapOf("ticket" to ticket, "destination" to destination, "mimeType" to mime), hello)
            assertEquals(listOf(bytes, bytes, 1), frames)
            assertEquals(1, reports)
        }
    }

    @Test fun `a declined ticket does not open the encoded source`() = runBlocking {
        MockWebServer().use { server ->
            server.serve(object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    webSocket.close(1008, "invalid or reused ticket")
                }
            })
            var opened = false
            val error = runCatching {
                sender.send(server.address(), ticket, destination, mime, flow {
                    opened = true
                    emit(byteArrayOf(1))
                }, requirePermission = {}, onSending = { error("Declined session reported sending") })
            }.exceptionOrNull()
            assertTrue(error is IOException)
            assertFalse(opened)
        }
    }

    @Test fun `permission loss during receiver backpressure prevents the remaining bytes`() = runBlocking {
        val permitted = AtomicBoolean(true)
        val frames = CopyOnWriteArrayList<Int>()
        MockWebServer().use { server ->
            server.serve(object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) { webSocket.send("ready") }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    frames.add(bytes.size)
                    permitted.set(false)
                    webSocket.send("ack")
                }
            })
            val error = runCatching {
                sender.send(server.address(), ticket, destination, mime, flowOf(ByteArray(512 * 1024)),
                    requirePermission = { check(permitted.get()) { "A device withdrew" } },
                    onSending = { error("Media was acknowledged after withdrawal") })
            }.exceptionOrNull()
            assertEquals("A device withdrew", error?.message)
            assertEquals(listOf(256 * 1024), frames)
        }
    }

    @Test fun `refuses insecure or credential bearing receiver addresses before checking capture`() = runBlocking {
        val addresses = listOf(
            "ws://receiver.example/programme",
            "wss://john:secret@receiver.example/programme",
            "wss://receiver.example/programme?ticket=secret",
            "wss://receiver.example/programme#secret",
        )
        for (address in addresses) {
            val error = runCatching {
                sender.send(address, ticket, destination, mime, flowOf(byteArrayOf(1)),
                    requirePermission = { error("Invalid address reached the permission check") }, onSending = {})
            }.exceptionOrNull()
            assertTrue(error is IllegalArgumentException)
        }
    }

    private fun MockWebServer.serve(listener: WebSocketListener) {
        enqueue(MockResponse().setHeader("Sec-WebSocket-Protocol", "kithmoot-programme-v1").withWebSocketUpgrade(listener))
        start()
    }

    private fun MockWebServer.address() = url("/programme").toString().replaceFirst("http:", "ws:")
}
