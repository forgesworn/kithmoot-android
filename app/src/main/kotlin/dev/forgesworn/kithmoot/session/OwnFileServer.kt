package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.lab.MetadataHttp
import dev.forgesworn.kithmoot.storage.RoomStorage
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit

/*
 * Settings › Privacy › Where files go › My own server: the key a person's own
 * server knows this device by, and the check that says whether it will take a
 * file (the web's `own-file-server.ts`).
 *
 * Wildbloom Node takes files only from keys its owner has let in. KithMoot
 * signs an ordinary upload with a key made for each room, which no node has
 * seen, so a node refused every one. A server the person runs is given one key
 * for the whole device instead: the file key. It signs uploads to that server
 * and their deletes, and nothing else. A public server, or one that takes
 * files from any key, never sees it, so none can link one device's rooms.
 */

/** This device's file key, made on first need and kept in device-encrypted [storage]. */
class OwnFileKey(private val storage: RoomStorage) {
    /** The key, or null when none was made or it can't be read: then nothing is signed with it. */
    fun existing(): ByteArray? = synchronized(lock) { runCatching { storage.read() }.getOrNull()?.takeIf { it.size == 32 } }

    /** Throws when it can't be kept: a line naming a key that is gone later would let nobody in. */
    fun orCreate(): ByteArray = synchronized(lock) {
        storage.read()?.let { check(it.size == 32) { "This device’s file key can’t be read." }; return it }
        Entropy.bytes(32).also(storage::write)
    }

    private companion object { val lock = Any() }
}

/** What one device asks its owner's server to let it store, and for how long. */
const val FILE_GRANT_BYTES: Long = 5L * 1024 * 1024 * 1024
const val FILE_GRANT_SECONDS: Long = 365L * 86_400

/** How long a delete signed with the file key stays good: it is signed as it is sent, and a node takes five minutes at most. */
const val FILE_KEY_DELETE_SECONDS: Long = 240

/** The line Wildbloom Node takes under Friend grants, and `wildbloomd` takes after `--friend-grant`: public key, bytes, when it ends. */
fun fileGrantLine(key: ByteArray, nowSeconds: Long): String =
    "${Schnorr.publicKeyHex(key)}:$FILE_GRANT_BYTES:${nowSeconds + FILE_GRANT_SECONDS}"

/** What is wrong with an address that is not one, for the two that Wildbloom Node itself shows before it has an HTTPS address: Tor and its own computer. */
fun fileAddressProblem(value: String): String {
    val uri = runCatching { URI(value.trim()) }.getOrNull()
    val host = uri?.host?.lowercase()
    return when {
        host?.endsWith(".onion") == true -> "That’s a Tor address, which KithMoot can’t send files to. In Wildbloom Node, choose Direct and give it an HTTPS address."
        uri?.scheme?.lowercase() == "http" && host != null && (host == "localhost" || host == "[::1]" || host.matches(Regex("127\\.\\d+\\.\\d+\\.\\d+"))) ->
            "That address only works on the computer it’s on. To let other people open your files, give your server an HTTPS address."
        else -> "Type an address that starts with https://."
    }
}

enum class FileServerCheck {
    /** Takes files from anybody, so uploads keep the room's own key. */
    ANY_KEY,
    /** Takes files from this device's file key, and refused a stranger's. */
    FILE_KEY,
    /** It answered, and refuses this device. */
    NOT_LET_IN,
    /** It won't store KithMoot's encrypted files, whoever asks. */
    WRONG_TYPE,
    /** It is there, but doesn't say in advance what it takes. */
    UNCHECKED,
    /** It answered with an error of its own. */
    TROUBLE,
    /** No answer, or one that sends us elsewhere, which an upload never follows. */
    UNREACHABLE;

    /** Whether files may go there now. */
    val used: Boolean get() = this == ANY_KEY || this == FILE_KEY || this == UNCHECKED
}

private val checkHttp = MetadataHttp.builder().followRedirects(false).followSslRedirects(false).callTimeout(15, TimeUnit.SECONDS).build()

/**
 * Asks a server whether it would take a file from this device (BUD-06,
 * `HEAD /upload`). Nothing is stored. A fresh throwaway key asks first; the
 * [fileKey] asks only after a stranger's key is refused. Blocks: call it off
 * the main thread, interruptibly.
 */
fun checkFileServer(origin: String, fileKey: ByteArray?, now: () -> Long, client: OkHttpClient = checkHttp): FileServerCheck {
    require(mediaStorageOrigin(origin) == origin)
    fun ask(key: ByteArray): Int {
        val hash = Entropy.bytes(32).toHex()
        val at = now()
        return client.newCall(Request.Builder().url("$origin/upload").head()
            .header("Authorization", authHeader(mediaAuthorisation("upload", hash, origin, key, at, at + 90)))
            .header("X-SHA-256", hash).header("X-Content-Length", "4096").header("X-Content-Type", "application/vnd.forgesworn.encrypted")
            .build()).execute().use { it.code }
    }
    fun refused(status: Int) = status == 401 || status == 403
    return try {
        var status = ask(Entropy.bytes(32))
        var accepted = FileServerCheck.ANY_KEY
        if (refused(status)) {
            status = ask(fileKey ?: return FileServerCheck.NOT_LET_IN)
            accepted = FileServerCheck.FILE_KEY
        }
        when {
            status in 200..299 -> accepted
            status in 300..399 -> FileServerCheck.UNREACHABLE
            refused(status) -> FileServerCheck.NOT_LET_IN
            status == 415 -> FileServerCheck.WRONG_TYPE
            status >= 500 && status != 501 -> FileServerCheck.TROUBLE
            else -> FileServerCheck.UNCHECKED
        }
    } catch (_: java.io.InterruptedIOException) {
        // The call's own time limit is no answer. A caller that stopped waiting is a cancellation,
        // and only InterruptedException reads as one to runInterruptible; anything else would crash it.
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        FileServerCheck.UNREACHABLE
    } catch (_: IOException) { FileServerCheck.UNREACHABLE }
}

/**
 * A Wildbloom Node that refuses a file closes the connection behind it. Another
 * try within seconds goes out on that closed connection and fails as a lost one,
 * so the phone never hears the second refusal. An upload to the person's own
 * server that ends in [error] asks which it was. Blocks, as [checkFileServer] does.
 */
fun refusalBehind(error: IOException, origin: String, fileKey: ByteArray?, now: () -> Long, client: OkHttpClient = checkHttp): Exception =
    if (checkFileServer(origin, fileKey, now, client) == FileServerCheck.NOT_LET_IN) IllegalStateException("Storage refused this upload (401).", error)
    else error

/**
 * What Settings shows for My own server while and after it asks: [said] under
 * the address, and, when the server refuses this device, how to let it in
 * ([letIn] is its origin, [line] what to paste there).
 */
data class OwnServerSetup(
    val said: String? = null,
    val checking: Boolean = false,
    val letIn: String? = null,
    val line: String? = null,
    /** This device was let in before, so the node still lists its old line. */
    val renewing: Boolean = false,
)

/** Whether the server at [origin] may be used after this [result]. A ForgeSworn name is used only for a node that let this device in by its key. */
fun ownServerUsable(result: FileServerCheck, origin: String): Boolean =
    result.used && (result == FileServerCheck.FILE_KEY || !isForgeSwornHost(origin))

/** The words and steps for a check's [result]. [waiting] is the server whose steps were already showing: one that is restarting keeps them. */
fun ownServerSetup(result: FileServerCheck, origin: String, waiting: OwnServerSetup, line: String?, renewing: Boolean): OwnServerSetup {
    val host = fileHost(origin)
    val restarting = waiting.letIn == origin && (result == FileServerCheck.UNREACHABLE || result == FileServerCheck.TROUBLE)
    val said = when {
        restarting -> "Couldn’t reach $host. If it’s restarting, give it a moment and check again."
        result.used && !ownServerUsable(result, origin) -> "$FORGESWORN_LET_IN_ONLY Choose another server."
        result == FileServerCheck.UNCHECKED -> "Files you send go to $host. It didn’t say whether it takes them, so send one to find out."
        result.used -> "Files you send go to $host."
        result == FileServerCheck.NOT_LET_IN -> "$host hasn’t let this device in yet."
        result == FileServerCheck.WRONG_TYPE -> "$host won’t store KithMoot’s encrypted files. Choose another server."
        result == FileServerCheck.TROUBLE -> "$host answered with an error. Try again."
        else -> "Couldn’t reach $host. Check the address."
    }
    return when {
        restarting -> waiting.copy(said = said, checking = false)
        result == FileServerCheck.NOT_LET_IN -> OwnServerSetup(said, letIn = origin, line = line, renewing = renewing)
        else -> OwnServerSetup(said)
    }
}
