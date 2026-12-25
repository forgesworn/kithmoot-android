package dev.forgesworn.kithmoot.session

import android.content.SharedPreferences
import java.net.URI

/**
 * Where a person's files go: a public server run by someone else unless they
 * choose otherwise (FileDestination.kt), their own server, or nowhere. Never
 * ForgeSworn's: since 22 October 2026 its storage takes no new files. A private
 * node under a ForgeSworn name is its owner's own server, and is used once it
 * has let this device in. This matches the web client's `file-storage.ts`.
 */

/** Version 2: what the image dialog wrote from 0.6.99 to 0.6.103, read as a typed server. New choices are version 3 ([FILE_CONSENT_VERSION]). Version 1 was written while the app pre-filled its own host. */
const val MEDIA_STORAGE_DISCLOSURE: Int = 2

/** Version 1: honoured for any server except a ForgeSworn one, which may never have been a choice. */
internal const val SUGGESTED_MEDIA_STORAGE_DISCLOSURE: Int = 1

/** How to run your own file server. */
const val RUN_YOUR_OWN_FILES_URL: String = "https://github.com/forgesworn/kithmoot/blob/main/docs/run-your-own.md#files"

private val FORGESWORN_DOMAINS = listOf("forgesworn.dev", "kithmoot.app")

/**
 * True for ForgeSworn's own hosts and any name under them. Anything that does
 * not parse is false: a caller that cares must validate the URL itself.
 */
fun isForgeSwornHost(origin: String): Boolean {
    // A trailing dot names the same host in DNS, so it must not be a way round.
    val host = runCatching { URI(origin.trim()).host }.getOrNull()?.lowercase()?.trimEnd('.') ?: return false
    return FORGESWORN_DOMAINS.any { domain -> host == domain || host.endsWith(".$domain") }
}

/** Where KithMoot's own shared storage was until 22 October 2026. Another ForgeSworn name is somebody's node. */
private val CLOSED_STORAGE = listOf("kithmoot.forgesworn.dev", "kithmoot.app")

/** True for the shared storage that closed, which stays closed however it is chosen. */
fun isClosedForgeSwornStorage(origin: String): Boolean =
    runCatching { URI(origin.trim()).host }.getOrNull()?.lowercase()?.trimEnd('.') in CLOSED_STORAGE

/**
 * A public Blossom server run by someone else, offered as a convenience.
 * Listing one is not consent to use it.
 */
data class PublicFileServer(val origin: String, val name: String, val operator: String, val maxBytes: Long, val checked: String)

/**
 * Public file servers run by other people, the default first. This is a short
 * list on purpose, and the same one as the web's `public-file-servers.ts`,
 * which a daily job in that repository checks.
 *
 * An entry qualifies when we can name its operator and find published rules
 * or a contact, and a real round trip passed on the `checked` date: upload of
 * an `application/vnd.forgesworn.encrypted` envelope, fetch by hash, and a
 * BUD-02 delete. Never a ForgeSworn host (the tests check).
 *
 * Ditto and data.haus take more than KithMoot sends, so their size is
 * KithMoot's own limit. Nostria's 20 MiB is for the encrypted file, which
 * holds the name and type (up to 4,100 bytes) as well and is padded to the
 * next whole MiB, so the most that fits is 19 MiB less those bytes.
 */
val PUBLIC_FILE_SERVERS: List<PublicFileServer> = listOf(
    PublicFileServer("https://blossom.ditto.pub", "Ditto", "Soapbox", 268_435_456L, "2026-12-24"),
    PublicFileServer("https://blossom.data.haus", "data.haus", "psic4t", 268_435_456L, "2026-12-24"),
    PublicFileServer("https://mibo.nostria.app", "Nostria", "Nostria", 19_922_944L - 4_100L, "2026-12-24"),
)

/**
 * Servers KithMoot once listed that now refuse its encrypted files. A choice
 * naming one can only fail, so it is not a destination and is asked again.
 * Files already there still open, and can still be deleted.
 */
val RETIRED_PUBLIC_FILE_SERVERS: List<String> = listOf("https://blossom.yakihonne.com")

/** What Settings says under a public server's name: where it is, who runs it and the largest file. */
fun PublicFileServer.detail(): String =
    "A public server at ${URI(origin).host}, run by $operator. Files up to ${formatLimit(maxBytes)}."

private const val ORIGIN_KEY = "origin"
private const val DISCLOSURE_KEY = "disclosure"

/** Said once to a device whose choice named a ForgeSworn host, and to anyone who types one (the web's `FORGESWORN_STORAGE_CLOSED`). */
const val FORGESWORN_STORAGE_CLOSED: String = "KithMoot no longer sends files to ForgeSworn’s storage."

/** Said to anyone who types a ForgeSworn address that did not let this device in (the web's `FORGESWORN_LET_IN_ONLY`). */
const val FORGESWORN_LET_IN_ONLY: String = "KithMoot sends files to a ForgeSworn server only after it has let this device in."

/** A server that will not take KithMoot's files, whoever asks. */
class ClosedFileServerException(message: String) : IllegalArgumentException(message)

/**
 * Why files can't go to a server chosen this way, or null when nothing rules
 * it out. ForgeSworn stores nobody's files by default, or because an address
 * was typed. A node under one of its names is a different thing once its owner
 * has let this device in by its key: then it is that person's own server.
 */
fun closedFileServerReason(origin: String, via: FileServerVia? = FileServerVia.TYPED): String? = when {
    isForgeSwornHost(origin) && (via != FileServerVia.WILDBLOOM || isClosedForgeSwornStorage(origin)) -> FORGESWORN_STORAGE_CLOSED
    origin in RETIRED_PUBLIC_FILE_SERVERS -> "${URI(origin).host} no longer takes KithMoot’s encrypted files."
    else -> null
}

/**
 * A stored choice naming a server that no longer takes KithMoot's files,
 * whichever version wrote it, is removed: a ForgeSworn host, or a public
 * server that was listed once and now refuses them. Returns why when it had
 * been agreed to, so the caller says it once. Files already stored there are
 * not touched, and nothing else in the preferences is.
 */
fun retireClosedFileServer(prefs: SharedPreferences): String? {
    val disclosure = runCatching { prefs.getInt(DISCLOSURE_KEY, 0) }.getOrDefault(0)
    val origin = runCatching { prefs.getString(ORIGIN_KEY, null) }.getOrNull()
    // Only a version 3 choice can say that a server let this device in.
    val via = if (disclosure == FILE_CONSENT_VERSION) storedVia(prefs) else FileServerVia.TYPED
    val reason = origin?.let { closedFileServerReason(it, via) } ?: return null
    prefs.edit().remove(ORIGIN_KEY).remove(DISCLOSURE_KEY).remove("mode").remove("via").apply()
    val agreed = disclosure == SUGGESTED_MEDIA_STORAGE_DISCLOSURE || disclosure == MEDIA_STORAGE_DISCLOSURE || disclosure == FILE_CONSENT_VERSION
    return reason.takeIf { agreed }
}

/**
 * A server a person chose to send files to: a valid HTTPS origin, never one
 * that no longer takes KithMoot's files. [via] is how it was chosen. To ask a
 * server whether it lets this device in, read its address as WILDBLOOM: only
 * its answer says whether it may be used.
 */
fun chosenMediaStorage(value: String, via: FileServerVia = FileServerVia.TYPED): String =
    mediaStorageOrigin(value).also { origin -> closedFileServerReason(origin, via)?.let { throw ClosedFileServerException(it) } }

/** The same for an address this device may already have been let into: how it was chosen comes from the stored choice. */
fun chosenMediaStorage(prefs: SharedPreferences, value: String): String =
    chosenMediaStorage(value, if (signsWithFileKey(prefs, mediaStorageOrigin(value))) FileServerVia.WILDBLOOM else FileServerVia.TYPED)
