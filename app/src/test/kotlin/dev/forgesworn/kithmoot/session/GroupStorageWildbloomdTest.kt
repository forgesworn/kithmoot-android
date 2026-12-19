package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.protocol.GrantReceiver
import dev.forgesworn.kithmoot.protocol.buildGrant
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.security.SecureRandom

/**
 * The group storage client against a real `wildbloomd --group-mode`, not the
 * fake nodes of [GroupStorageTest]. The node enrols the room's authority key;
 * the device holds a grant that key signed, posts it to the node, uploads and
 * reads with its own tokens. A client that rewrites only where a request goes
 * (`https://grove.example.net:<port>` to the daemon on loopback) stands in for
 * DNS and TLS; every header and body reaches the daemon as sent.
 *
 * Set WILDBLOOMD_BINARY to a built `wildbloomd` to run it.
 */
class GroupStorageWildbloomdTest {
    private val binary = System.getenv("WILDBLOOMD_BINARY")
    private val random = SecureRandom()
    private fun key() = ByteArray(32).also(random::nextBytes)
    private val authoritySk = key()
    private val authority = Schnorr.publicKeyHex(authoritySk)
    private val room = ByteArray(32).also(random::nextBytes).joinToString("") { "%02x".format(it) }
    private val host = "grove.example.net"
    private val publicPort = 8443
    private val base = "https://$host:$publicPort"
    private var port = 0
    private lateinit var dir: File
    private var daemon: Process? = null

    private val client = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val url = request.url.newBuilder().scheme("http").host("127.0.0.1").port(port).build()
        chain.proceed(request.newBuilder().url(url).build())
    }.build()

    @Before fun start() {
        assumeTrue("set WILDBLOOMD_BINARY to a built wildbloomd", !binary.isNullOrEmpty())
        dir = Files.createTempDirectory("android-wildbloomd-").toFile()
        port = ServerSocket(0).use { it.localPort }
        daemon = ProcessBuilder(binary, "--no-tor", "--repair-interval", "0",
            "--bind", "127.0.0.1:$port", "--public-url", "$base/", "--server-name", host,
            "--group-mode", "--group-keeper", "$authority:100000000", "--max-blob-bytes", "100000000",
            "--data-dir", File(dir, "data").path)
            .redirectErrorStream(true).redirectOutput(File(dir, "wildbloomd.log")).start()
        val deadline = System.currentTimeMillis() + 30_000
        while (true) {
            check(daemon!!.isAlive) { "wildbloomd exited: " + File(dir, "wildbloomd.log").readText() }
            if (runCatching { Socket("127.0.0.1", port).close() }.isSuccess) break
            check(System.currentTimeMillis() < deadline) { "wildbloomd did not listen: " + File(dir, "wildbloomd.log").readText() }
            Thread.sleep(100)
        }
    }

    @After fun stop() {
        daemon?.destroy(); daemon?.waitFor()
        if (::dir.isInitialized) dir.deleteRecursively()
    }

    private fun storage(deviceSk: ByteArray, receiver: GrantReceiver, said: MutableList<String>) = GroupStorage(
        nodes = { listOf(base) }, deviceSecretKey = deviceSk, receiver = receiver, client = client,
        onNodeOpen = { said += "open:$it" }, onClockWrong = { s, k -> said += "clock:$s:$k" },
        onNoGrant = { said += "no-grant" }, onLockedOut = { said += "locked-out" },
    )

    @Test fun `a granted device stores a file on a real group node and reads it back, and a device with no grant cannot`() = runBlocking {
        val deviceSk = key()
        val device = Schnorr.publicKeyHex(deviceSk)
        val now = System.currentTimeMillis() / 1000
        val receiver = GrantReceiver(authority, room, device)
        val grant = buildGrant(authoritySk, room, device, host, listOf("upload", "get", "delete"), 100_000_000L,
            ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) }, now, now + 30 * 86_400)
        check(receiver.offer(grant.toJson())) { "the receiver refused its own grant" }
        val said = ArrayList<String>()
        val storage = storage(deviceSk, receiver, said)
        val envelope = ByteArray(70_000).also(random::nextBytes)
        val hash = envelopeHash(envelope)

        val stored = storage.upload(envelope, hash)
        assertEquals(GroupUploadResult.Stored("$base/$hash", base, host, envelope.size.toLong()), stored)
        assertArrayEquals(envelope, storage.get(hash, prefer = base, maxBytes = 32L * 1024 * 1024))
        assertEquals(listOf<String>(), said)

        // The node gives the file to nobody who asks without a token.
        val bare = client.newCall(Request.Builder().url("$base/$hash").build()).execute()
        assertEquals(401, bare.code); bare.close()

        // A device of the room with no grant is told so and gets nothing.
        val strangerSk = key()
        val strangerSaid = ArrayList<String>()
        val stranger = storage(strangerSk, GrantReceiver(authority, room, Schnorr.publicKeyHex(strangerSk)), strangerSaid)
        try { stranger.get(hash, prefer = base, maxBytes = 32L * 1024 * 1024); fail("a device with no grant read the file") }
        catch (_: GroupStorageException) {}
        storage.close(); stranger.close()
    }
}
