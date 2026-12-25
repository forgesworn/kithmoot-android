package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.media.recording.RecordingUploadJournal
import dev.forgesworn.kithmoot.storage.RoomStorage
import dev.forgesworn.kithmoot.storage.sentDeletion
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.Assume.assumeTrue
import java.io.File
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.*

/**
 * My own server against a real `wildbloomd`, named by `E2E_WILDBLOOMD_BINARY`
 * (the web's `own-file-server.spec.ts` has the same journey). Skipped without
 * one. The node is addressed by its public HTTPS name, which the client sends
 * straight to the daemon as the person's own proxy would.
 */
class OwnFileServerNodeTest {
    private val origin = "https://node.example.net"
    private val directory = Files.createTempDirectory("own-file-server-").toFile()
    private val port = ServerSocket(0).use { it.localPort }
    private var daemon: Process? = null
    private val client = OkHttpClient.Builder().followRedirects(false).callTimeout(20, TimeUnit.SECONDS).addInterceptor { chain ->
        val url = chain.request().url
        chain.proceed(chain.request().newBuilder().url("http://127.0.0.1:$port${url.encodedPath}".toHttpUrl()).header("Host", url.host).build())
    }.build()
    private fun now() = System.currentTimeMillis() / 1000

    private fun start(binary: String, vararg access: String) {
        halt()
        daemon = ProcessBuilder(binary, "--no-tor", "--repair-interval", "0", "--bind", "127.0.0.1:$port", "--public-url", "$origin/",
            "--server-name", "node.example.net", *access, "--data-dir", File(directory, "data").path)
            .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.appendTo(File(directory, "log"))).start()
        repeat(300) {
            check(daemon!!.isAlive) { File(directory, "log").readText() }
            if (runCatching { Socket("127.0.0.1", port).close() }.isSuccess) return
            Thread.sleep(100)
        }
        error("wildbloomd did not listen:\n${File(directory, "log").readText()}")
    }

    private fun halt() { daemon?.let { it.destroy(); it.waitFor(10, TimeUnit.SECONDS) }; daemon = null }

    @AfterTest fun stop() { halt(); directory.deleteRecursively() }

    @Test fun `a node refuses this device, takes its line, stores a file and a recording and deletes both`() {
        val binary = System.getenv("E2E_WILDBLOOMD_BINARY")
        assumeTrue("No wildbloomd to test against", !binary.isNullOrBlank())
        val key = Entropy.bytes(32)
        val stranger = Entropy.bytes(32)
        start(binary!!, "--friend-grant", fileGrantLine(stranger, now()))
        assertEquals(FileServerCheck.NOT_LET_IN, checkFileServer(origin, null, ::now, client))
        assertEquals(FileServerCheck.NOT_LET_IN, checkFileServer(origin, key, ::now, client))

        start(binary, "--friend-grant", fileGrantLine(key, now()))
        assertEquals(FileServerCheck.FILE_KEY, checkFileServer(origin, key, ::now, client))

        val sealed = sealAttachment(ByteArray(2_000) { 7 }.inputStream(), 2_000, File(directory, "sealed"), "garden.png", "image/png")
        fun upload(signer: ByteArray) = try {
            uploadFileMedia(sealed, origin, now().let { mediaAuthorisation("upload", sealed.hash, origin, signer, it, it + 300) }, client)
        } catch (error: IOException) { throw refusalBehind(error, origin, signer, ::now, client) }
        val refused = assertFails { upload(Entropy.bytes(32)) }
        assertTrue(uploadRefused(refused), refused.toString())
        assertEquals("node.example.net didn’t let this device store garden.png.",
            describeUploadFailure(refused, "node.example.net", "garden.png", "2 KB", null, own = true))
        // Again at once: the node has closed that connection, and the phone still hears why.
        assertTrue(uploadRefused(assertFails { upload(Entropy.bytes(32)) }))
        val stored = upload(key)
        val opened = fetchFileAttachment(stored, File(directory, "opened"), client)
        assertContentEquals(ByteArray(2_000) { 7 }, opened.file.readBytes())

        // The ledger keeps a permission good for the room's life, which a person's own node refuses.
        val kept = mediaAuthorisation("delete", sealed.hash, origin, key, now(), now() + 395L * 86_400)
        assertFalse(deleteUploadedMedia(origin, sealed.hash, kept, client))
        assertTrue(deleteUploadedMedia(origin, sealed.hash, sentDeletion(kept, origin, sealed.hash, now()) { key }, client))

        // A recording goes there under the same key, and leaves when its room is forgotten.
        var behind = 0L
        val journal = RecordingUploadJournal(object : RoomStorage {
            var held: ByteArray? = null
            override fun read() = held?.copyOf()
            override fun write(value: ByteArray) { held = value.copyOf() }
            override fun reset() { held = null }
        }) { now() - behind }.apply { recover() }
        val room = "ab".repeat(32)
        assertEquals(Schnorr.publicKeyHex(key), journal.identity(origin, key))
        val call = sealAttachment(ByteArray(9_000) { 3 }.inputStream(), 9_000, File(directory, "call"), "call.mp4", "video/mp4")
        val ticket = journal.begin(room, origin, call.hash, null)
        val shared = uploadFileMedia(call, origin, journal.uploadAuthorisation(ticket), client)
        assertTrue(journal.finish(ticket, true))
        assertContentEquals(ByteArray(9_000) { 3 }, fetchFileAttachment(shared, File(directory, "played"), client).file.readBytes())
        // Forgotten a while ago, so the grace before a delete is over.
        behind = 86_400
        journal.forgetRoom(room)
        behind = 0
        var gone = 0
        journal.retry { at, hash, auth -> deleteUploadedMedia(at, hash, auth, client).also { if (it) gone++ } }
        assertEquals(1, gone)
    }
}
