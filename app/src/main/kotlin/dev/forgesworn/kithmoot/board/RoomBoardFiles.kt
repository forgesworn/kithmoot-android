package dev.forgesworn.kithmoot.board

import dev.forgesworn.kithmoot.session.ChatAttachment
import dev.forgesworn.kithmoot.session.GroupFileSource
import dev.forgesworn.kithmoot.session.MAX_CLEAN_ATTACHMENT_BYTES
import dev.forgesworn.kithmoot.session.parseAttachment
import dev.forgesworn.kithmoot.session.privateBothyLocation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import java.io.File
import java.io.OutputStream
import java.net.URI
import java.util.Base64

/** Receives one file in the board port's acknowledged chunks and hands it to
 * the room's attachment pipeline. The private source file is owned here. */
class RoomBoardFiles(
    private val scope: CoroutineScope,
    private val cache: () -> File,
    private val upload: suspend (File, String, String?, (String) -> Unit) -> JsonObject,
    private val open: (JsonObject) -> Unit,
) {
    private class Incoming(val re: String, val name: String, val type: String?, val total: Long, val file: File, val sink: OutputStream) {
        var received = 0L
        var sending: Job? = null

        fun release() {
            runCatching { sink.close() }
            file.delete()
        }
    }

    private var incoming: Incoming? = null

    internal fun stop() {
        val transfer = incoming ?: return
        incoming = null
        transfer.sending?.cancel()
        transfer.release()
    }

    internal fun receive(message: JsonObject, type: String, re: String?, post: (JsonObject) -> Unit) {
        when (type) {
            "file.add" -> if (re != null) add(message, re, post)
            "file.chunk" -> if (re != null) chunk(message, re, post)
            "file.cancel" -> if (re != null && incoming?.re == re) stop()
            "file.open" -> (message["file"] as? JsonObject)?.takeIf {
                message.text("how", 8) in setOf("open", "download")
            }?.let(open)
        }
    }

    private fun add(message: JsonObject, re: String, post: (JsonObject) -> Unit) {
        if (incoming != null) return fail(re, "Another file is being attached. Try again when it finishes.", post)
        val size = message.number("size")?.takeIf { it in 1..MAX_CLEAN_ATTACHMENT_BYTES }
            ?: return fail(re, "Choose a non-empty file up to 64 MiB.", post)
        val name = message.text("name", 4096) ?: return fail(re, "This file has no readable name.", post)
        try {
            val directory = cache()
            check(directory.isDirectory || directory.mkdirs())
            val file = File.createTempFile("source-", ".part", directory)
            try {
                incoming = Incoming(re, name, message.text("type", 128), size, file, file.outputStream().buffered())
            } catch (failure: Exception) {
                file.delete()
                throw failure
            }
        } catch (_: Exception) {
            fail(re, "There is no space to prepare this file.", post)
        }
    }

    private fun chunk(message: JsonObject, re: String, post: (JsonObject) -> Unit) {
        val transfer = incoming?.takeIf { it.re == re && it.sending == null } ?: return
        val offset = message.number("offset")
        val piece = message.text("data", RoomBoardBridge.CHUNK_BYTES * 4 / 3 + 4)
            ?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
        if (offset == null || offset != transfer.received || piece == null ||
            piece.size !in 1..RoomBoardBridge.CHUNK_BYTES || piece.size > transfer.total - offset) {
            stop()
            return fail(re, "This file arrived incomplete. Add it again.", post)
        }
        try {
            transfer.sink.write(piece)
            transfer.received += piece.size
            post(buildJsonObject { put("t", "file.ack"); put("re", re); put("offset", offset) })
            if (transfer.received == transfer.total) {
                transfer.sink.close()
                send(transfer, post)
            }
        } catch (_: Exception) {
            stop()
            fail(re, "This file could not be kept while attaching it.", post)
        } finally {
            piece.fill(0)
        }
    }

    private fun send(transfer: Incoming, post: (JsonObject) -> Unit) {
        transfer.sending = scope.launch {
            val re = transfer.re
            try {
                val result = upload(transfer.file, transfer.name, transfer.type) { message ->
                    if (incoming === transfer) post(buildJsonObject {
                        put("t", "file.said"); put("re", re); put("words", message.take(500))
                    })
                }
                if (incoming === transfer) post(buildJsonObject {
                    put("t", "reply"); put("re", re); put("ok", true); put("file", result)
                })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: RoomBoardFileRefusal) {
                if (incoming === transfer) fail(re, error.message.orEmpty(), post)
            } catch (_: Exception) {
                if (incoming === transfer) fail(re, "This file could not be attached.", post)
            } finally {
                if (incoming === transfer) incoming = null
                transfer.release()
            }
        }
    }

    private fun fail(re: String, words: String, post: (JsonObject) -> Unit) =
        post(buildJsonObject { put("t", "reply"); put("re", re); put("ok", false); put("error", words) })

    private fun JsonObject.text(name: String, max: Int) = (get(name) as? JsonPrimitive)
        ?.takeIf { it.isString }?.content?.takeIf { it.length <= max }

    private fun JsonObject.number(name: String) = (get(name) as? JsonPrimitive)
        ?.takeUnless { it.isString }?.longOrNull
}

internal class RoomBoardFileRefusal(words: String) : Exception(words)

internal class RoomBoardFileConsent(val origin: String, val decision: CompletableDeferred<Boolean> = CompletableDeferred())

internal class RoomBoardAttachment(val attachment: ChatAttachment, val source: GroupFileSource?)

/** The board carries the origin and hash, including for a group node with a separate upload path. */
internal fun boardFileOrigin(address: String): String? {
    if (address.length !in 9..2048) return null
    val uri = runCatching { URI(address) }.getOrNull() ?: return null
    if (uri.scheme != "https" || uri.host == null || uri.userInfo != null || uri.query != null ||
        uri.fragment != null || (uri.port != -1 && uri.port !in 1..65535)) return null
    val port = uri.port.takeIf { it != -1 && it != 443 }?.let { ":$it" }.orEmpty()
    return "https://${uri.host.lowercase()}$port/"
}

internal fun boardChatFile(file: JsonObject, groupBases: List<String>?): Pair<ChatAttachment, String?>? {
    val hash = (file["hash"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        ?.takeIf { it.matches(Regex("[0-9a-f]{64}")) } ?: return null
    val servers = (file["servers"] as? JsonArray)?.takeIf { it.size in 1..12 } ?: return null
    val addresses = servers.mapNotNull { (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.content }
    val origins = addresses.filter { it == boardFileOrigin(it) }
    val paired = addresses.singleOrNull()?.takeIf { servers.size == 1 && privateBothyLocation("$it$hash", hash) != null }
    val listed = groupBases?.firstOrNull { boardFileOrigin(it) in origins }
    // A room with signed storage (including withdrawal) never falls back to an address on the card.
    val url = if (groupBases != null) listed?.let { "$it/$hash" }
        else (paired ?: origins.firstOrNull())?.let { "$it$hash" }
    if (url == null) return null
    val fields = buildJsonObject {
        put("url", url); put("sha256", hash)
        file["key"]?.let { put("key", it) }
        file["name"]?.let { put("name", it) }
        file["type"]?.let { put("type", it) }
        file["encryptedSize"]?.let { put("size", it) }
    }
    return parseAttachment(fields)?.let { it to listed }
}
