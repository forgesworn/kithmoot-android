package dev.forgesworn.kithmoot.update

import dev.forgesworn.kithmoot.protocol.BoundedDigest
import dev.forgesworn.kithmoot.protocol.UpdateManifest
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * The part of an update that decides what to trust: fetch the manifest and its
 * signature, check the signature against the keys built into the app, decide
 * whether the manifest offers anything, and download the APK it pins. Nothing
 * Android here, so all of it runs in the JVM unit tests; [AppUpdates] wires it
 * to the network, the package manager and the installer.
 *
 * Mirrors `desktop/archive-updater.mjs` in the web repository: nothing the
 * download server says is taken on trust. The APK must match the size and
 * SHA-256 the signed manifest gives, counted as it streams in and cut off the
 * moment it runs long.
 */
class UpdateFlow(
    private val network: UpdateNetwork,
    private val applicationId: String,
    private val versionCode: Long,
    private val installedFrom: InstalledFrom,
    private val keys: List<String> = UpdateManifest.KEYS,
    private val origin: String = ORIGIN,
) {
    /** What one check found. */
    sealed interface Check {
        /** Nothing newer, or nothing at all. */
        data object Current : Check
        /** A newer release. Through Zapstore, the app never downloads it itself. */
        data class Offered(val update: UpdateManifest.AndroidUpdate, val viaZapstore: Boolean) : Check
    }

    /**
     * Fetches and checks the manifest. Throws [UpdateUnverified] when the
     * signature does not verify or the signed manifest is not one this app
     * acts on, and anything else (an [java.io.IOException], usually) when the
     * server could not be reached.
     */
    suspend fun check(): Check {
        val url = "$origin/${UpdateManifest.ANDROID}"
        val manifest = network.fetch(url, MAX_MANIFEST_BYTES)
        val signature = network.fetch("$url.sig", MAX_MANIFEST_BYTES)
        if (!UpdateManifest.verify(UpdateManifest.ANDROID, manifest, signature, keys)) {
            throw UpdateUnverified("update manifest signature did not verify")
        }
        val update = try {
            UpdateManifest.androidUpdate(manifest, applicationId, versionCode)
        } catch (e: UpdateManifest.MalformedManifest) {
            throw UpdateUnverified("signed manifest refused: ${e.message}")
        } ?: return Check.Current
        return Check.Offered(update, viaZapstore = installedFrom == InstalledFrom.ZAPSTORE)
    }

    /** What the signed manifest says now about a release that is staged for an automatic install. */
    sealed interface Confirmation {
        /** Still the same release (version, size, checksum, certificate), flagged `applyWhenIdle` and old enough. */
        data object Proceed : Confirmation
        /** Still the same release, but not (or no longer) allowed to install itself: the notice only. [now] is what the manifest says. */
        data class NoticeOnly(val now: UpdateManifest.AndroidUpdate) : Confirmation
        /** The manifest names something else, or nothing newer than this copy: restage or drop what is staged. */
        data class Moved(val now: Check) : Confirmation
    }

    /**
     * Fetches and verifies the manifest again, right before [staged] is handed
     * to the installer on its own. Fails closed: a failed fetch, a signature
     * that does not verify or a manifest this app does not act on all throw,
     * and the caller does not install. Compares the checksum and size as well
     * as the version, so a re-signed release under the same number is a move.
     */
    suspend fun confirmAutomatic(staged: UpdateManifest.AndroidUpdate): Confirmation {
        val offered = when (val now = check()) {
            Check.Current -> return Confirmation.Moved(now)
            is Check.Offered -> now
        }
        val update = offered.update
        val same = update.versionCode == staged.versionCode && update.versionName == staged.versionName &&
            update.apkSha256 == staged.apkSha256 && update.apkBytes == staged.apkBytes &&
            update.downloadFilename == staged.downloadFilename && update.certificateSha256 == staged.certificateSha256
        if (!same) return Confirmation.Moved(offered)
        return if (update.mayApplyAutomatically()) Confirmation.Proceed else Confirmation.NoticeOnly(update)
    }

    /**
     * Streams the APK [update] pins into [dir], resuming an earlier partial
     * download when present, and verifying the full file size and SHA-256
     * before publishing [UpdateManifest.AndroidUpdate.downloadFilename].
     *
     * Partial downloads are preserved across transient [IOException] or
     * cancellation, deleted on size/hash verification failure, and automatically
     * restarted from byte zero on HTTP 416 / Content-Range mismatch.
     */
    suspend fun download(update: UpdateManifest.AndroidUpdate, dir: File, onProgress: (Long) -> Unit = {}): File {
        check(installedFrom != InstalledFrom.ZAPSTORE) { "Zapstore installs update through Zapstore" }
        dir.mkdirs()
        val partFile = File(dir, partFileName(update))
        val finalFile = File(dir, update.downloadFilename)
        finalFile.delete()
        dir.listFiles()?.forEach { candidate ->
            if (candidate.isFile && candidate.name.endsWith(".part") && candidate.name != partFile.name) {
                candidate.delete()
            }
        }
        if (partFile.isFile && partFile.length() > update.apkBytes) {
            partFile.delete()
        }
        for (attempt in 0..1) {
            val existing = if (partFile.isFile) partFile.length() else 0L
            if (existing < update.apkBytes) {
                var out: FileOutputStream? = null
                var written = 0L
                try {
                    try {
                        network.streamRange(
                            url = apkUrl(update),
                            offset = existing,
                            expectedTotal = update.apkBytes,
                            onResponse = { response ->
                                val append = response is StreamResponse.Resumed
                                written = when (response) {
                                    is StreamResponse.Resumed -> response.fromOffset
                                    StreamResponse.Full -> 0L
                                }
                                out = FileOutputStream(partFile, append)
                                if (written > 0L) onProgress(written)
                            },
                            sink = { chunk, length ->
                                if (written + length > update.apkBytes) {
                                    throw BoundedDigest.TooLong()
                                }
                                val stream = checkNotNull(out) { "stream callback arrived before response header" }
                                stream.write(chunk, 0, length)
                                written += length
                                onProgress(written)
                            },
                        )
                        out?.fd?.sync()
                    } finally {
                        runCatching { out?.fd?.sync() }
                        runCatching { out?.close() }
                    }
                } catch (e: RangeNotSatisfiableException) {
                    partFile.delete()
                    if (existing > 0L && attempt == 0) continue
                    throw e
                } catch (e: RangeMismatchException) {
                    partFile.delete()
                    if (existing > 0L && attempt == 0) continue
                    throw e
                } catch (e: BoundedDigest.TooLong) {
                    partFile.delete()
                    finalFile.delete()
                    throw UpdateUnverified(e.message ?: "download is too large")
                } catch (e: IOException) {
                    throw e
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    partFile.delete()
                    finalFile.delete()
                    throw e
                }
            } else {
                onProgress(update.apkBytes)
            }
            val digest = BoundedDigest(update.apkBytes)
            try {
                partFile.inputStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        digest.update(buffer, 0, read)
                    }
                }
                if (digest.bytes != update.apkBytes || digest.finish() != update.apkSha256) {
                    throw UpdateUnverified("download does not match the signed manifest")
                }
            } catch (e: Throwable) {
                partFile.delete()
                finalFile.delete()
                if (e is BoundedDigest.TooLong) throw UpdateUnverified(e.message ?: "download is too large")
                throw e
            }
            moveReplacing(partFile, finalFile)
            return finalFile
        }
        error("unreachable")
    }

    private fun moveReplacing(from: File, to: File) {
        try {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    fun apkUrl(update: UpdateManifest.AndroidUpdate): String = "$origin/apk/${update.downloadFilename}"

    companion object {
        const val ORIGIN = "https://kithmoot.forgesworn.dev"
        const val MAX_MANIFEST_BYTES = 64 * 1024
    }
}

internal fun partFileName(update: UpdateManifest.AndroidUpdate): String =
    "apk-${update.versionCode}-${update.apkSha256.lowercase()}.part"

/** How this copy was installed, which decides who updates it. */
enum class InstalledFrom { ZAPSTORE, DIRECT }

sealed interface StreamResponse {
    data object Full : StreamResponse
    data class Resumed(val fromOffset: Long) : StreamResponse
}

class RangeNotSatisfiableException(message: String) : IOException(message)

class RangeMismatchException(message: String) : IOException(message)

/** The network, as the update flow needs it. */
interface UpdateNetwork {
    /** The body of [url], refusing a failed answer or one longer than [limit] bytes. */
    suspend fun fetch(url: String, limit: Int): ByteArray

    /** Streams [url]'s body to [sink] a chunk at a time, refusing a failed answer.
     *  [sink] may throw to stop the download. */
    suspend fun stream(url: String, sink: (ByteArray, Int) -> Unit)

    /**
     * Streams [url], sending `Range: bytes=<offset>-` when [offset] > 0.
     * Default implementation falls back to full-body [stream].
     */
    suspend fun streamRange(
        url: String,
        offset: Long,
        expectedTotal: Long,
        onResponse: (StreamResponse) -> Unit,
        sink: (ByteArray, Int) -> Unit,
    ) {
        onResponse(StreamResponse.Full)
        stream(url, sink)
    }
}

/** Something offered as an update that the app could not verify, so did not install. */
class UpdateUnverified(message: String) : Exception(message)

/**
 * Whether a downloaded APK is the update it claims to be, before anybody is
 * asked to install it: our package, the manifest's version, signed by a
 * certificate this copy is already signed with (Android refuses anything else
 * on install anyway; refusing first never shows the person a hostile APK),
 * and, where the signed manifest names the release certificate, signed by
 * that one. Certificates are SHA-256 hex. Null when it is; otherwise why not.
 */
fun archiveRefusal(
    archive: ArchiveFacts?,
    applicationId: String,
    update: UpdateManifest.AndroidUpdate,
    runningCertificates: Set<String>,
): String? = when {
    archive == null -> "the download is not an APK Android can read"
    archive.packageName != applicationId -> "the download is another application"
    archive.versionCode != update.versionCode -> "the download is a different version"
    runningCertificates.isEmpty() || archive.certificates.none { it in runningCertificates } -> "the download is signed by a different key"
    update.certificateSha256 != null && update.certificateSha256 !in archive.signers -> "the download is not signed by the release key"
    else -> null
}

/** What the package manager reads from an APK file. */
data class ArchiveFacts(
    val packageName: String,
    val versionCode: Long,
    /** The certificates that signed this APK's contents. */
    val signers: Set<String>,
    /** [signers] and every certificate in their rotation history. */
    val certificates: Set<String>,
)
