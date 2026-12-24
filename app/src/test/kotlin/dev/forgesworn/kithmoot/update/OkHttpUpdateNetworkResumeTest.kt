package dev.forgesworn.kithmoot.update

import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.protocol.UpdateManifest
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OkHttpUpdateNetworkResumeTest {
    @Rule @JvmField val temp = TemporaryFolder()

    private val apk = ByteArray(200_000) { (it * 37 + 13).toByte() }
    private val sha256Hex = MessageDigest.getInstance("SHA-256").digest(apk).toHex()

    private fun manifestUpdate(
        versionCode: Long = 90L,
        bytes: Long = apk.size.toLong(),
        sha: String = sha256Hex,
        filename: String = "kithmoot-0.7.1-production.apk",
    ) = UpdateManifest.AndroidUpdate(
        versionName = "0.7.1",
        versionCode = versionCode,
        apkBytes = bytes,
        apkSha256 = sha,
        downloadFilename = filename,
        certificateSha256 = null,
    )

    private fun flow(origin: String) = UpdateFlow(
        network = OkHttpUpdateNetwork(),
        applicationId = "dev.forgesworn.kithmoot",
        versionCode = 80L,
        installedFrom = InstalledFrom.DIRECT,
        origin = origin,
    )

    private val dir: File get() = File(temp.root, "updates")

    @Test
    fun `resumes interrupted APK download via Range 206 and verifies SHA-256`() = runTest {
        val cutAt = (apk.size * 40) / 100
        val requests = mutableListOf<String?>()
        val server = MockWebServer()
        var first = true
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request.getHeader("Range")
                if (first) {
                    first = false
                    val body = Buffer().write(apk, 0, cutAt)
                    return MockResponse()
                        .setResponseCode(200)
                        .setBody(body)
                        .setHeader("Content-Length", apk.size)
                        .setSocketPolicy(SocketPolicy.DISCONNECT_AT_END)
                }
                val range = request.getHeader("Range")
                val expected = "bytes=$cutAt-"
                if (range != expected) return MockResponse().setResponseCode(400)
                val remaining = Buffer().write(apk, cutAt, apk.size - cutAt)
                return MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Range", "bytes $cutAt-${apk.size - 1}/${apk.size}")
                    .setHeader("Content-Length", apk.size - cutAt)
                    .setBody(remaining)
            }
        }
        server.start()
        try {
            val update = manifestUpdate()
            val client = flow(server.url("").toString().trimEnd('/'))
            assertFailsWith<IOException> { client.download(update, dir) }

            val partials = dir.listFiles()?.filter { it.name.endsWith(".part") }.orEmpty()
            assertEquals(1, partials.size, "Expected preserved partial file after interruption")
            assertEquals(cutAt.toLong(), partials.single().length())

            val progress = mutableListOf<Long>()
            val downloaded = client.download(update, dir) { progress += it }
            assertEquals(listOf<String?>(null, "bytes=$cutAt-"), requests)
            assertTrue(apk.contentEquals(downloaded.readBytes()))
            assertTrue(progress.last() == apk.size.toLong())
            assertTrue(dir.listFiles()?.none { it.name.endsWith(".part") } == true)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `falls back cleanly when server answers 200 OK instead of 206`() = runTest {
        val cutAt = 64 * 1024
        val server = MockWebServer()
        var first = true
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (first) {
                    first = false
                    return MockResponse()
                        .setResponseCode(200)
                        .setBody(Buffer().write(apk, 0, cutAt))
                        .setHeader("Content-Length", apk.size)
                        .setSocketPolicy(SocketPolicy.DISCONNECT_AT_END)
                }
                return MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Length", apk.size)
                    .setBody(Buffer().write(apk))
            }
        }
        server.start()
        try {
            val update = manifestUpdate()
            val client = flow(server.url("").toString().trimEnd('/'))
            assertFailsWith<IOException> { client.download(update, dir) }
            val downloaded = client.download(update, dir)
            assertTrue(apk.contentEquals(downloaded.readBytes()))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `recovers from 416 and Content-Range mismatch by restarting from byte zero`() = runTest {
        for (badResponse in listOf(
            MockResponse().setResponseCode(416),
            MockResponse().setResponseCode(206)
                .setHeader("Content-Range", "bytes 0-${apk.size - 1}/${apk.size + 123}")
                .setBody(Buffer().write(apk)),
        )) {
            val cutAt = 32 * 1024
            val subDir = File(dir, "case-${badResponse.status}")
            val requests = mutableListOf<String?>()
            val server = MockWebServer()
            var step = 0
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    requests += request.getHeader("Range")
                    return when (step++) {
                        0 -> MockResponse()
                            .setResponseCode(200)
                            .setBody(Buffer().write(apk, 0, cutAt))
                            .setHeader("Content-Length", apk.size)
                            .setSocketPolicy(SocketPolicy.DISCONNECT_AT_END)
                        1 -> badResponse
                        else -> MockResponse()
                            .setResponseCode(200)
                            .setHeader("Content-Length", apk.size)
                            .setBody(Buffer().write(apk))
                    }
                }
            }
            server.start()
            try {
                val update = manifestUpdate()
                val client = flow(server.url("").toString().trimEnd('/'))
                assertFailsWith<IOException> { client.download(update, subDir) }
                val downloaded = client.download(update, subDir)
                assertEquals(listOf<String?>(null, "bytes=$cutAt-", null), requests)
                assertTrue(apk.contentEquals(downloaded.readBytes()))
            } finally {
                server.shutdown()
            }
        }
    }

    @Test
    fun `rejects and deletes corrupt partial whose resumed full-file SHA-256 fails`() = runTest {
        val cutAt = (apk.size * 40) / 100
        val server = MockWebServer()
        var first = true
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (first) {
                    first = false
                    return MockResponse()
                        .setResponseCode(200)
                        .setBody(Buffer().write(apk, 0, cutAt))
                        .setHeader("Content-Length", apk.size)
                        .setSocketPolicy(SocketPolicy.DISCONNECT_AT_END)
                }
                return MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Range", "bytes $cutAt-${apk.size - 1}/${apk.size}")
                    .setHeader("Content-Length", apk.size - cutAt)
                    .setBody(Buffer().write(apk, cutAt, apk.size - cutAt))
            }
        }
        server.start()
        try {
            val update = manifestUpdate()
            val client = flow(server.url("").toString().trimEnd('/'))
            assertFailsWith<IOException> { client.download(update, dir) }

            val part = dir.listFiles()!!.single { it.name.endsWith(".part") }
            val bytes = part.readBytes()
            bytes[100] = (bytes[100].toInt() xor 0xff).toByte()
            part.writeBytes(bytes)

            assertFailsWith<UpdateUnverified> { client.download(update, dir) }
            assertFalse(part.exists(), "Corrupt partial must be deleted")
            assertFalse(File(dir, update.downloadFilename).exists(), "Unverified APK must not exist")
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `refuses HTTP redirects and cleans stale partials for older versions`() = runTest {
        val stale = File(dir.apply { mkdirs() }, "apk-79-${"00".repeat(32)}.part")
        stale.writeBytes(byteArrayOf(1, 2, 3))
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "https://other.example/x.apk"))
        server.start()
        try {
            val update = manifestUpdate()
            val client = flow(server.url("").toString().trimEnd('/'))
            assertFailsWith<IOException> { client.download(update, dir) }
            assertFalse(stale.exists(), "Stale partial from another release must be cleaned up")
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `pruneStaleUpdateFiles preserves partials for newer versions and deletes stale artefacts`() {
        val d = dir.apply { mkdirs() }
        val keep = File(d, "apk-90-${"aa".repeat(32)}.part").apply { writeBytes(byteArrayOf(1, 2)) }
        val same = File(d, "apk-80-${"bb".repeat(32)}.part").apply { writeBytes(byteArrayOf(3)) }
        val older = File(d, "apk-79-${"cc".repeat(32)}.part").apply { writeBytes(byteArrayOf(4)) }
        val apkFile = File(d, "kithmoot-0.7.0-production.apk").apply { writeBytes(byteArrayOf(5)) }

        pruneStaleUpdateFiles(d, currentVersionCode = 80L)

        assertTrue(keep.exists(), "Partial for newer release must be preserved across restarts")
        assertFalse(same.exists())
        assertFalse(older.exists())
        assertFalse(apkFile.exists())
    }
}
