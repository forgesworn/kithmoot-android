package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.storage.RoomStorage
import dev.forgesworn.kithmoot.storage.sentDeletion
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.IOException
import java.util.Base64
import kotlin.test.*

/** My own server: the same answers and words as the web's `own-file-server.test.ts`. */
@OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
class OwnFileServerTest {
    private val origin = "https://files.example.net"
    private val now = 1_800_000_000L

    private class Memory(var held: ByteArray? = null, val full: Boolean = false) : RoomStorage {
        override fun read(): ByteArray? = held?.copyOf()
        override fun write(value: ByteArray) { if (full) throw IOException("No space") else held = value.copyOf() }
        override fun reset() { held = null }
    }

    /** A server that answers by who signed; null is no answer at all. */
    private inner class Server(val answer: (String) -> Int?) {
        val asked = mutableListOf<Pair<Request, NostrEvent>>()
        val client: OkHttpClient = OkHttpClient.Builder().followRedirects(false).addInterceptor { chain ->
            val request = chain.request()
            val token = request.header("Authorization")!!.removePrefix("Nostr ")
            val event = NostrEvent.fromJson(Json.parseToJsonElement(Base64.getUrlDecoder().decode(token).toString(Charsets.UTF_8)).jsonObject)
            asked += request to event
            val code = answer(event.pubkey) ?: throw IOException("unreachable")
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("-").body("".toResponseBody()).build()
        }.build()
        fun check(key: ByteArray?) = checkFileServer(origin, key, { now }, client)
    }

    @Test fun `the file key is made once and read back, and never replaced by a store that can't be read`() {
        val storage = Memory()
        assertNull(OwnFileKey(storage).existing())
        val made = OwnFileKey(storage).orCreate()
        assertEquals(32, made.size)
        assertContentEquals(made, OwnFileKey(storage).orCreate())
        assertContentEquals(made, OwnFileKey(storage).existing())
        val broken = Memory(ByteArray(5))
        assertNull(OwnFileKey(broken).existing())
        assertFails { OwnFileKey(broken).orCreate() }
        assertEquals(5, broken.held!!.size)
        assertFails { OwnFileKey(Memory(full = true)).orCreate() }
    }

    @Test fun `the line is Wildbloom Node's friend grant`() {
        val key = OwnFileKey(Memory()).orCreate()
        assertEquals("${Schnorr.publicKeyHex(key)}:5368709120:${now + 31_536_000}", fileGrantLine(key, now))
    }

    @Test fun `a server that takes files from anybody never sees the file key`() {
        val key = OwnFileKey(Memory()).orCreate()
        val server = Server { 200 }
        assertEquals(FileServerCheck.ANY_KEY, server.check(key))
        val (request, event) = server.asked.single()
        assertNotEquals(Schnorr.publicKeyHex(key), event.pubkey)
        assertEquals("HEAD", request.method)
        assertEquals("$origin/upload", request.url.toString())
        assertEquals("application/vnd.forgesworn.encrypted", request.header("X-Content-Type"))
        assertEquals("4096", request.header("X-Content-Length"))
        assertEquals(request.header("X-SHA-256"), event.tagValue("x"))
        assertEquals("files.example.net", event.tagValue("server"))
        assertEquals("upload", event.tagValue("t"))
    }

    @Test fun `it asks with the file key only after a stranger is refused, and only when there is one`() {
        val key = OwnFileKey(Memory()).orCreate(); val pub = Schnorr.publicKeyHex(key)
        val letIn = Server { if (it == pub) 200 else 401 }
        assertEquals(FileServerCheck.FILE_KEY, letIn.check(key))
        assertEquals(listOf(false, true), letIn.asked.map { it.second.pubkey == pub })
        assertEquals(FileServerCheck.NOT_LET_IN, Server { 403 }.check(key))
        val stranger = Server { 401 }
        assertEquals(FileServerCheck.NOT_LET_IN, stranger.check(null))
        assertEquals(1, stranger.asked.size)
    }

    @Test fun `every other answer has its own meaning`() {
        for ((code, result) in listOf(415 to FileServerCheck.WRONG_TYPE, 404 to FileServerCheck.UNCHECKED, 405 to FileServerCheck.UNCHECKED,
            501 to FileServerCheck.UNCHECKED, 400 to FileServerCheck.UNCHECKED, 500 to FileServerCheck.TROUBLE, 502 to FileServerCheck.TROUBLE,
            301 to FileServerCheck.UNREACHABLE, null to FileServerCheck.UNREACHABLE)) {
            assertEquals(result, Server { code }.check(null), "$code")
        }
        assertEquals(setOf(FileServerCheck.ANY_KEY, FileServerCheck.FILE_KEY, FileServerCheck.UNCHECKED), FileServerCheck.entries.filter { it.used }.toSet())
    }

    @Test fun `a check nobody waits for any more is a cancellation, not a failure`() = kotlinx.coroutines.runBlocking {
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val slow = OkHttpClient.Builder().addInterceptor {
            started.complete(Unit)
            // What OkHttp does with an interrupted thread: the flag stays, and the call fails as an IOException.
            try { Thread.sleep(10_000) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
            throw java.io.InterruptedIOException("interrupted")
        }.build()
        var failed: Throwable? = null
        val job = kotlinx.coroutines.GlobalScope.launch(kotlinx.coroutines.CoroutineExceptionHandler { _, error -> failed = error }) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                kotlinx.coroutines.runInterruptible { checkFileServer(origin, null, { now }, slow) }
            }
        }
        started.await()
        job.cancel(); job.join()
        assertNull(failed)
    }

    @Test fun `a connection lost part way is a refusal only when the server says so`() {
        val key = OwnFileKey(Memory()).orCreate(); val lost = java.net.SocketException("Broken pipe")
        fun behind(server: Server) = refusalBehind(lost, origin, key, { now }, server.client)
        assertTrue(uploadRefused(behind(Server { 401 })))
        assertSame(lost, behind(Server { null }))
        assertSame(lost, behind(Server { 200 }))
        assertSame(lost, behind(Server { 502 }))
    }

    @Test fun `an address files cannot go to says why`() {
        for (tor in listOf("http://abcdefgh.onion", "https://abcdefgh.onion/")) assertTrue("Tor" in fileAddressProblem(tor))
        for (here in listOf("http://127.0.0.1:3742", "http://localhost:3742/", "http://[::1]:3742")) assertTrue("only works on the computer it’s on" in fileAddressProblem(here), here)
        for (other in listOf("http://files.example", "files.example", "")) assertEquals("Type an address that starts with https://.", fileAddressProblem(other))
    }

    @Test fun `a refusal shows the steps, and a node that is restarting keeps them`() {
        val none = OwnServerSetup()
        val refused = ownServerSetup(FileServerCheck.NOT_LET_IN, origin, none, "line", renewing = false)
        assertEquals(OwnServerSetup("files.example.net hasn’t let this device in yet.", letIn = origin, line = "line"), refused)
        val restarting = ownServerSetup(FileServerCheck.UNREACHABLE, origin, refused.copy(checking = true), null, renewing = false)
        assertEquals("Couldn’t reach files.example.net. If it’s restarting, give it a moment and check again.", restarting.said)
        assertEquals(origin to "line", restarting.letIn to restarting.line)
        assertFalse(restarting.checking)
        assertEquals(OwnServerSetup("Couldn’t reach files.example.net. Check the address."), ownServerSetup(FileServerCheck.UNREACHABLE, origin, none, null, false))
        assertEquals(OwnServerSetup("Files you send go to files.example.net."), ownServerSetup(FileServerCheck.FILE_KEY, origin, refused, null, false))
        assertTrue(ownServerSetup(FileServerCheck.NOT_LET_IN, origin, none, "line", renewing = true).renewing)
    }

    @Test fun `a ForgeSworn name is used only for a node that let this device in`() {
        val shelter = "https://shelter.forgesworn.dev"
        for (result in FileServerCheck.entries) {
            assertEquals(result == FileServerCheck.FILE_KEY, ownServerUsable(result, shelter), "$result")
            assertEquals(result.used, ownServerUsable(result, origin), "$result")
        }
        for (result in listOf(FileServerCheck.ANY_KEY, FileServerCheck.UNCHECKED)) assertEquals(
            OwnServerSetup("KithMoot sends files to a ForgeSworn server only after it has let this device in. Choose another server."),
            ownServerSetup(result, shelter, OwnServerSetup(), null, false))
        assertEquals(OwnServerSetup("Files you send go to shelter.forgesworn.dev."), ownServerSetup(FileServerCheck.FILE_KEY, shelter, OwnServerSetup(), null, false))
        assertEquals(shelter, ownServerSetup(FileServerCheck.NOT_LET_IN, shelter, OwnServerSetup(), "line", false).letIn)
    }

    @Test fun `only a server this device was let into is signed for with the file key`() {
        val prefs = FakePreferences()
        chooseFileServer(prefs, origin)
        assertFalse(signsWithFileKey(prefs, origin))
        chooseFileServer(prefs, origin, FileServerVia.WILDBLOOM)
        assertTrue(signsWithFileKey(prefs, origin))
        assertFalse(signsWithFileKey(prefs, "https://other.example"))
        assertTrue(isOwnFileServer(prefs, origin))
        assertEquals(FileDestination.Server(origin, FileServerVia.WILDBLOOM), resolveFileDestination(prefs))
    }

    @Test fun `a delete the file key signed is signed again for five minutes at most, and any other is sent as kept`() {
        val key = OwnFileKey(Memory()).orCreate(); val room = OwnFileKey(Memory()).orCreate(); val hash = "ab".repeat(32)
        val kept = mediaAuthorisation("delete", hash, origin, key, now, now + 34_128_000)
        val sent = sentDeletion(kept, origin, hash, now + 86_400) { key }
        assertEquals(kept.pubkey, sent.pubkey)
        assertEquals(hash, sent.tagValue("x"))
        assertTrue(sent.tagValue("expiration")!!.toLong() - sent.createdAt <= 300 && sent.createdAt == now + 86_400)
        val rooms = mediaAuthorisation("delete", hash, origin, room, now, now + 34_128_000)
        assertSame(rooms, sentDeletion(rooms, origin, hash, now) { key })
        assertSame(kept, sentDeletion(kept, origin, hash, now) { null })
    }
}
