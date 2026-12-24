package dev.forgesworn.kithmoot.update

import android.net.Network
import dev.forgesworn.kithmoot.lab.MetadataHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * [UpdateNetwork] over OkHttp. Redirects are not followed, as elsewhere in the
 * app: the manifest and the APK live at fixed addresses, and a redirect would
 * be the server choosing somewhere else to send us.
 */
class OkHttpUpdateNetwork(
    private val client: OkHttpClient = builder().build(),
) : UpdateNetwork {

    companion object {
        private fun builder(): OkHttpClient.Builder = MetadataHttp.builder()
            .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(false).followSslRedirects(false)

        /**
         * Everything, name lookups included, goes out over [network] and nothing
         * else: the quiet download is allowed only on an unmetered network, so
         * it must not follow the default network onto a metered one.
         */
        fun boundTo(network: Network): OkHttpUpdateNetwork = OkHttpUpdateNetwork(
            builder().socketFactory(network.socketFactory)
                .dns(object : Dns { override fun lookup(hostname: String): List<InetAddress> = network.getAllByName(hostname).toList() })
                .build(),
        )
    }

    override suspend fun fetch(url: String, limit: Int): ByteArray = withContext(Dispatchers.IO) {
        open(url) { response ->
            val body = response.body ?: throw IOException("$url has no body")
            if (body.contentLength() > limit) throw IOException("$url is too large")
            val out = ByteArrayOutputStream()
            body.byteStream().use { input ->
                val buffer = ByteArray(8 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (out.size() + read > limit) throw IOException("$url is too large")
                    out.write(buffer, 0, read)
                }
            }
            out.toByteArray()
        }
    }

    override suspend fun stream(url: String, sink: (ByteArray, Int) -> Unit) = withContext(Dispatchers.IO) {
        open(url) { response ->
            val body = response.body ?: throw IOException("$url has no body")
            body.byteStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    sink(buffer, read)
                }
            }
        }
    }

    override suspend fun streamRange(
        url: String,
        offset: Long,
        expectedTotal: Long,
        onResponse: (StreamResponse) -> Unit,
        sink: (ByteArray, Int) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url).apply {
            if (offset > 0L) header("Range", "bytes=$offset-")
        }.build()
        val call = client.newCall(request)
        val cancel = currentCoroutineContext()[Job]?.invokeOnCompletion { call.cancel() }
        try {
            call.execute().use { response ->
                when (response.code) {
                    416 -> throw RangeNotSatisfiableException("$url answered 416")
                    206 -> {
                        if (offset <= 0L) throw RangeMismatchException("$url answered 206 without Range request")
                        val header = response.header("Content-Range")
                            ?: throw RangeMismatchException("$url omitted Content-Range on 206")
                        val match = CONTENT_RANGE.matchEntire(header.trim())
                            ?: throw RangeMismatchException("$url returned malformed Content-Range: $header")
                        val start = match.groupValues[1].toLongOrNull()
                            ?: throw RangeMismatchException("$url returned invalid range start")
                        val end = match.groupValues[2].toLongOrNull()
                            ?: throw RangeMismatchException("$url returned invalid range end")
                        val total = match.groupValues[3].toLongOrNull()
                            ?: throw RangeMismatchException("$url returned invalid range total")
                        if (start != offset || total != expectedTotal || end != expectedTotal - 1 || start > end) {
                            throw RangeMismatchException("$url returned mismatched Content-Range: $header")
                        }
                        val body = response.body ?: throw IOException("$url has no body")
                        val remaining = expectedTotal - offset
                        val contentLength = body.contentLength()
                        if (contentLength >= 0L && contentLength != remaining) {
                            throw RangeMismatchException("$url returned mismatched 206 Content-Length: $contentLength")
                        }
                        onResponse(StreamResponse.Resumed(start))
                        val copied = copyBody(body.byteStream(), sink)
                        if (copied < remaining) throw EOFException("$url truncated 206 response at $copied of $remaining bytes")
                    }
                    200 -> {
                        val body = response.body ?: throw IOException("$url has no body")
                        val contentLength = body.contentLength()
                        onResponse(StreamResponse.Full)
                        val copied = copyBody(body.byteStream(), sink)
                        if (contentLength >= 0L && copied < contentLength) {
                            throw EOFException("$url truncated 200 response at $copied of $contentLength bytes")
                        }
                    }
                    else -> throw IOException("$url answered ${response.code}")
                }
            }
        } finally {
            cancel?.dispose()
        }
    }

    private suspend fun copyBody(input: java.io.InputStream, sink: (ByteArray, Int) -> Unit): Long {
        var total = 0L
        input.use { stream ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = stream.read(buffer)
                if (read < 0) break
                sink(buffer, read)
                total += read
            }
        }
        return total
    }

    private val CONTENT_RANGE = Regex("^bytes (\\d+)-(\\d+)/(\\d+)$")
    /** Runs [read] on a 200 answer from [url], cancelling the request if the coroutine is cancelled. */
    private suspend fun <T> open(url: String, read: suspend (Response) -> T): T {
        val call = client.newCall(Request.Builder().url(url).build())
        val cancel = currentCoroutineContext()[Job]?.invokeOnCompletion { call.cancel() }
        try {
            return call.execute().use { response ->
                if (response.code != 200) throw IOException("$url answered ${response.code}")
                read(response)
            }
        } finally {
            cancel?.dispose()
        }
    }
}
