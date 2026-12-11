package dev.forgesworn.kithmoot.media.broadcast

import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString

/** Sends an encoded programme via the same receiver as Web and Desktop.
 * The caller supplies the current call's HTTP route and a fail-closed lease
 * check. The encoded source is opened only after the ticket is accepted. */
internal class ProgrammeReceiver(client: OkHttpClient) {
    private val client = client.newBuilder().followRedirects(false).followSslRedirects(false).build()
    private data class Reply(val expected: String, val received: CompletableDeferred<Unit> = CompletableDeferred())

    suspend fun send(
        address: String,
        ticket: String,
        destination: String,
        mimeType: String,
        chunks: Flow<ByteArray>,
        requirePermission: () -> Unit,
        onSending: () -> Unit,
    ) = coroutineScope {
        val endpoint = receiverAddress(address)
        require(ticketPattern.matches(ticket) && destination.length in 1..128 && isProgrammeMime(mimeType)) {
            "Invalid programme receiver ticket or destination."
        }
        requirePermission()
        val admission = buildJsonObject {
            put("ticket", ticket)
            put("destination", destination)
            put("mimeType", mimeType)
        }.toString()
        val request = Request.Builder().url(endpoint)
            .header("Origin", "https://kithmoot.forgesworn.dev")
            .header("Sec-WebSocket-Protocol", PROGRAMME_PROTOCOL)
            .build()
        val connected = CompletableDeferred<Unit>()
        val pending = AtomicReference<Reply>()
        val ended = AtomicBoolean()
        val disconnected = CompletableDeferred<Nothing>()
        val connection = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (response.header("Sec-WebSocket-Protocol") == PROGRAMME_PROTOCOL) connected.complete(Unit)
                else disconnected.completeExceptionally(IOException("Incompatible programme receiver."))
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val reply = pending.getAndSet(null)
                if (reply?.expected == text) {
                    if (text == "done") ended.set(true)
                    reply.received.complete(Unit)
                } else {
                    disconnected.completeExceptionally(IOException("The programme receiver sent an unexpected reply."))
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                disconnected.completeExceptionally(IOException("The programme receiver sent an unexpected reply."))
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                disconnected.completeExceptionally(IOException("The programme receiver disconnected."))
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                // A graceful close can follow the final acknowledgement before
                // the sender's coroutine has read the queued reply.
                if (code != 1000) disconnected.completeExceptionally(IOException("The programme receiver declined or stopped the feed."))
                else if (!ended.get()) disconnected.completeExceptionally(IOException("The programme receiver disconnected."))
            }
        })
        val monitor = launch { disconnected.await() }
        var complete = false
        suspend fun exchange(expected: String, timeout: Long, transmit: () -> Boolean) {
            withTimeout(timeout) {
                val reply = Reply(expected)
                check(pending.compareAndSet(null, reply))
                requirePermission()
                if (!transmit()) throw IOException("The programme receiver disconnected.")
                reply.received.await()
            }
        }
        try {
            withTimeout(5_000) { connected.await() }
            exchange("ready", 8_000) { connection.send(admission) }
            var sending = false
            chunks.collect { chunk ->
                var offset = 0
                while (offset < chunk.size) {
                    val size = minOf(MAX_FRAME_SIZE, chunk.size - offset)
                    val frame = chunk.toByteString(offset, size)
                    exchange("ack", 10_000) { connection.send(frame) }
                    if (!sending) {
                        requirePermission()
                        onSending()
                        sending = true
                    }
                    offset += size
                }
            }
            exchange("done", 20_000) { connection.send("end") }
            complete = true
        } finally {
            monitor.cancel()
            pending.set(null)
            if (complete) connection.close(1000, null) else connection.cancel()
        }
    }

    companion object {
        private const val PROGRAMME_PROTOCOL = "kithmoot-programme-v1"
        private const val MAX_FRAME_SIZE = 256 * 1024
        private val ticketPattern = Regex("[0-9a-f]{64}")
        private val mimeTypes = setOf("audio/webm", "video/webm", "audio/mp4", "video/mp4")

        private fun isProgrammeMime(value: String): Boolean = value.length <= 128 && value.all { it in ' '..'~' } &&
            value.substringBefore(';').trim().lowercase() in mimeTypes

        private fun receiverAddress(address: String): HttpUrl {
            val scheme = address.substringBefore("://")
            require(scheme == "wss" || scheme == "ws") { "Enter a secure programme receiver address." }
            val authority = address.substringAfter("://", "").substringBefore('/').substringBefore('?').substringBefore('#')
            val endpoint = (if (scheme == "wss") "https" else "http") + address.removePrefix(scheme)
            val url = endpoint.toHttpUrlOrNull()
            require(url != null && authority.isNotEmpty() && '@' !in authority && '\\' !in address &&
                address.none { it <= ' ' || it == '\u007f' } && url.query == null && url.fragment == null &&
                (url.isHttps || url.host in setOf("localhost", "127.0.0.1", "::1"))) {
                "Enter a secure programme receiver address."
            }
            return url
        }
    }
}
