package dev.forgesworn.kithmoot.account

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.protocol.RendezvousProvisionRequest
import dev.forgesworn.kithmoot.protocol.RendezvousProvisionExpect
import dev.forgesworn.kithmoot.protocol.RendezvousProvisionEnvelopeResult
import dev.forgesworn.kithmoot.protocol.readRendezvousProvisionEnvelope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * The one thing a signer intent needs from the activity: start it and hand
 * back what came out. The activity owns the result launcher; the signer, which
 * lives in the view model, only knows how to ask.
 */
fun interface Nip55Bridge {
    /** The result intent, or null when the person backed out. */
    suspend fun request(intent: Intent): Intent?
}

/** Build an opaque signer URI without letting payload `#` or `?` become URI metadata. */
internal fun nip55PayloadUri(payload: String): Uri =
    Uri.Builder().scheme(Nip55.SCHEME).opaquePart(payload).build()

/** A signer app installed on this phone that answers `nostrsigner:` intents. */
data class InstalledSigner(val packageName: String, val label: String)

internal fun mySignetOnDevice(signers: List<InstalledSigner>): InstalledSigner? =
    signers.firstOrNull { it.packageName == Nip55.MY_SIGNET_PACKAGE }
        ?: signers.firstOrNull { dev.forgesworn.kithmoot.BuildConfig.DEBUG && it.packageName == "${Nip55.MY_SIGNET_PACKAGE}.debug" }

/** Every app that will take a `nostrsigner:` intent, so the person can pick one by name. */
fun installedSigners(context: Context): List<InstalledSigner> {
    val probe = Intent(Intent.ACTION_VIEW, Uri.parse("${Nip55.SCHEME}:"))
    val manager = context.packageManager
    val found = manager.queryIntentActivities(probe, PackageManager.MATCH_DEFAULT_ONLY)
    return found.map { info ->
        InstalledSigner(info.activityInfo.packageName, info.loadLabel(manager).toString().ifBlank { info.activityInfo.packageName })
    }.distinctBy { it.packageName }.sortedBy { it.label.lowercase() }
}

/**
 * A person whose key lives in a signer app on this phone.
 *
 * Signing tries the signer's content provider first, which answers without a
 * screen once the app has been approved there, and falls back to the intent,
 * which brings the signer up to ask. `get_public_key` always goes by intent:
 * it is the moment the person chooses the account, and it should be seen.
 */
class Nip55Signer(
    override val pubkey: String,
    val packageName: String,
    private val context: Context,
    private val bridge: Nip55Bridge,
) : ParticipantSigner, RendezvousProvisionSigner {
    override val method: String get() = "nip55"

    override suspend fun sign(kind: Int, createdAt: Long, tags: List<List<String>>, content: String): NostrEvent {
        val unsigned = unsignedEventJson(pubkey, kind, createdAt, tags, content)
        val signed = viaProvider(Nip55.TYPE_SIGN_EVENT, unsigned, null)?.let { (result, event) ->
            Nip55.signedEventFromResult(event, result, unsigned)
        } ?: run {
            val answer = ask(Nip55.TYPE_SIGN_EVENT, unsigned) ?: throw SignerException("Signing was cancelled in ${appLabel()}.")
            Nip55.signedEventFromResult(answer.getStringExtra("event"), answer.getStringExtra("result") ?: answer.getStringExtra("signature"), unsigned)
                ?: throw SignerException("${appLabel()} did not return a signed event.")
        }
        return checkedSignedEvent(signed, pubkey, kind, createdAt, tags, content)
    }

    override suspend fun nip44Encrypt(peer: String, plaintext: String): String = crypt(Nip55.TYPE_NIP44_ENCRYPT, peer, plaintext)
    override suspend fun nip44Decrypt(peer: String, payload: String): String = crypt(Nip55.TYPE_NIP44_DECRYPT, peer, payload)
    override suspend fun nip44DecryptSilently(peer: String, payload: String): String? =
        viaProvider(Nip55.TYPE_NIP44_DECRYPT, payload, peer)?.first?.takeUnless(String::isBlank)
    override suspend fun signRelayAuthenticationSilently(at: Long, tags: List<List<String>>): NostrEvent? {
        val unsigned = unsignedEventJson(pubkey, 22242, at, tags, "")
        val (result, event) = viaProvider(Nip55.TYPE_SIGN_EVENT, unsigned, null) ?: return null
        return Nip55.signedEventFromResult(event, result, unsigned)?.let { checkedSignedEvent(it, pubkey, 22242, at, tags, "") }
    }

    /** Always visible and one-shot. Never probes a provider or falls back to generic crypto. */
    override suspend fun provisionRendezvous(targetDevice: String, index: Long, nonce: ByteArray, expiresAt: Long, current: () -> Boolean): String {
        currentCoroutineContext().ensureActive()
        if (packageName != "dev.forgesworn.cambium" || !current()) throw SignerException("This operation requires the selected Cambium signer.")
        val request = RendezvousProvisionRequest(pubkey, targetDevice, index, nonce, expiresAt)
        if (!request.validAt(System.currentTimeMillis() / 1000)) throw SignerException("The provision request expired.")
        val id = java.util.UUID.randomUUID().toString()
        val intent = Intent(Intent.ACTION_VIEW, nip55PayloadUri(request.json())).apply {
            `package` = packageName
            putExtra("type", RendezvousProvisionRequest.METHOD); putExtra("id", id); putExtra("current_user", pubkey)
        }
        if (!current()) throw SignerException("The selected account changed.")
        val answer = askBridge(intent) ?: throw SignerException("Rendezvous provisioning was cancelled.")
        currentCoroutineContext().ensureActive()
        if (!current() || !request.validAt(System.currentTimeMillis() / 1000)) throw SignerException("The provision request is stale.")
        if (answer.getBooleanExtra("rejected", false) || answer.getStringExtra("id") != id || answer.getStringExtra("package") != packageName) throw SignerException("Cambium refused or mismatched the provision request.")
        val result = answer.getStringExtra("result")?.takeIf { it.length in 1..8192 } ?: throw SignerException("Cambium returned no bounded encrypted provision envelope.")
        val expect = RendezvousProvisionExpect(pubkey, targetDevice, nonce.copyOf(), System.currentTimeMillis() / 1000, index, expiresAt)
        if (readRendezvousProvisionEnvelope(result, expect) !is RendezvousProvisionEnvelopeResult.Accepted) throw SignerException("The encrypted provision envelope does not match this ceremony.")
        return result
    }

    /** Show the signer when an optional product journey needs more authority than ordinary rooms. */
    suspend fun requestPermissions(kinds: Collection<Int>) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("${Nip55.SCHEME}:")).apply {
            `package` = packageName
            putExtra("type", Nip55.TYPE_GET_PUBLIC_KEY)
            putExtra("id", java.util.UUID.randomUUID().toString())
            putExtra("current_user", pubkey)
            putExtra("permissions", Nip55.permissions(kinds))
        }
        val answer = askBridge(intent) ?: throw SignerException("Bothy permission was cancelled in ${appLabel()}.")
        if (answer.getBooleanExtra("rejected", false)) throw SignerException("${appLabel()} declined Bothy permission.")
        val confirmed = Nip55.publicKeyFromResult(answer.getStringExtra("result") ?: answer.getStringExtra("signature"))
        if (confirmed != pubkey) throw SignerException("${appLabel()} answered for a different account.")
    }

    private suspend fun crypt(type: String, peer: String, payload: String): String {
        viaProvider(type, payload, peer)?.first?.let { return it }
        val answer = ask(type, payload, peer) ?: throw SignerException("Cancelled in ${appLabel()}.")
        return answer.getStringExtra("result")?.takeIf { it.isNotEmpty() } ?: throw SignerException("${appLabel()} returned nothing.")
    }

    private suspend fun ask(type: String, payload: String, peer: String? = null): Intent? {
        val intent = Intent(Intent.ACTION_VIEW, nip55PayloadUri(payload)).apply {
            `package` = packageName
            putExtra("type", type)
            putExtra("id", java.util.UUID.randomUUID().toString())
            putExtra("current_user", pubkey)
            if (peer != null) putExtra("pubkey", peer)
        }
        val answer = askBridge(intent) ?: return null
        if (answer.getBooleanExtra("rejected", false)) throw SignerException("${appLabel()} declined to sign.")
        return answer
    }

    /** The intent path, with the signer's own name in the error when it does not answer in time. */
    private suspend fun askBridge(intent: Intent): Intent? = try {
        bridge.request(intent)
    } catch (e: SignerTimeoutException) {
        throw SignerTimeoutException(signerDidNotAnswer(appLabel()))
    }

    /**
     * The silent path. Amber's contract, which Cambium follows: query
     * `content://<package>.<TYPE>` with the payload, the other party's key and
     * our own key as the projection; a null cursor means "ask by intent".
     */
    private suspend fun viaProvider(type: String, payload: String, peer: String?): Pair<String?, String?>? =
        silentOrNull(SIGNER_SILENT_TIMEOUT_MS) { queryProvider(type, payload, peer) }

    private suspend fun queryProvider(type: String, payload: String, peer: String?): Pair<String?, String?>? {
        val uri = Uri.parse("content://$packageName.${type.uppercase()}")
        // A blocking binder call that cannot be interrupted, so it runs on a thread of its own: the caller
        // leaves when its budget ends or it is cancelled, even if the signer never replies.
        val response = abandonableQuery {
            context.contentResolver.query(uri, arrayOf(payload, peer ?: "", pubkey), null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val rejected = cursor.getColumnIndex("rejected").takeIf { it >= 0 }
                    ?.let(cursor::getString)?.equals("true", ignoreCase = true) == true
                if (rejected) return@use ProviderReply.Rejected
                val result = cursor.getColumnIndex("result").takeIf { it >= 0 }?.let(cursor::getString)
                    ?: cursor.getColumnIndex("signature").takeIf { it >= 0 }?.let(cursor::getString)
                val event = cursor.getColumnIndex("event").takeIf { it >= 0 }?.let(cursor::getString)
                if (result == null && event == null) null else ProviderReply.Answer(result, event)
            }
        }
        return when (response) {
            is ProviderReply.Answer -> response.result to response.event
            // NIP-55's "rejected" row is the signer refusing without a screen, so the person never
            // saw a request: say where to look rather than "declined", which reads as something they
            // did. My Signet sends it for an app it is set to refuse, a key it does not hold or child
            // mode, Cambium for a remembered denial or its Heartwood's policy. A locked signer answers
            // null instead, and the intent path opens it.
            ProviderReply.Rejected -> throw SignerException(refusedWithoutAsking(appLabel()))
            null -> null
        }
    }

    private sealed interface ProviderReply {
        data class Answer(val result: String?, val event: String?) : ProviderReply
        data object Rejected : ProviderReply
    }

    private fun appLabel(): String = runCatching {
        context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(packageName, 0)).toString()
    }.getOrDefault(packageName)

    companion object {
        /** Asks the signer app which key it holds. The person picks the account there. */
        suspend fun connect(context: Context, bridge: Nip55Bridge, packageName: String, choosePersona: Boolean = false): Nip55Signer {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("${Nip55.SCHEME}:")).apply {
                `package` = packageName
                putExtra("type", Nip55.TYPE_GET_PUBLIC_KEY)
                putExtra("permissions", Nip55.permissions())
                if (choosePersona) putExtra(Nip55.EXTRA_CHOOSE_PERSONA, true)
            }
            val answer = try { bridge.request(intent) } catch (e: SignerTimeoutException) {
                val name = runCatching { context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(packageName, 0)).toString() }.getOrNull()
                throw SignerTimeoutException(signerDidNotAnswer(name))
            } ?: throw SignerException("Sign-in was cancelled.")
            if (answer.getBooleanExtra("rejected", false)) throw SignerException("The signer app declined.")
            val pubkey = Nip55.publicKeyFromResult(answer.getStringExtra("result") ?: answer.getStringExtra("signature"))
                ?: throw SignerException("The signer app did not return a public key.")
            val chosen = answer.getStringExtra("package")?.takeIf { it.isNotBlank() } ?: packageName
            if (chosen != packageName) throw SignerException("The signer result named a different app.")
            return Nip55Signer(pubkey, chosen, context, bridge)
        }
    }
}

/**
 * The silent path's budget. A provider that has not answered in [timeoutMs] is
 * treated as one that answered "ask by intent" (null), which is what NIP-55
 * says to do with no answer: the caller goes on to open the signer, with the
 * intent path's own, longer budget. A slow provider is not a failed one: My
 * Signet's can take ~15 s while its page is frozen, and then forwards to the
 * intent. A refusal is an exception and passes through untouched.
 */
suspend fun <T : Any> silentOrNull(timeoutMs: Long, block: suspend () -> T?): T? =
    kotlinx.coroutines.withTimeoutOrNull(timeoutMs) { block() }

/** As many signer queries as Dispatchers.IO used to run at once. */
private const val MAX_WAITING_SIGNER_QUERIES = 64

/**
 * Threads for blocking content-provider queries to signer apps, apart from
 * Dispatchers.IO so that a signer which never replies cannot starve the app's
 * other IO. Each query gets a thread at once, as before, so a person's own
 * request never queues behind background ones and the signer's own priorities
 * still decide. A signer that never replies keeps its thread until it does;
 * its caller has already gone (see [abandonableQuery]). At most
 * [MAX_WAITING_SIGNER_QUERIES] can be held that way.
 */
private val providerQueries: java.util.concurrent.ExecutorService = java.util.concurrent.ThreadPoolExecutor(
    0, MAX_WAITING_SIGNER_QUERIES, 30, java.util.concurrent.TimeUnit.SECONDS, java.util.concurrent.SynchronousQueue(),
) { runnable -> Thread(runnable, "kithmoot-signer-query").apply { isDaemon = true } }

/**
 * Runs a blocking [query] on [executor] and waits for it only while the caller
 * still wants it. A binder call cannot be interrupted: run inside the caller,
 * it held the caller, and anything joining the caller (an account switch joins
 * the old account's jobs), until the signer replied, however long that took.
 * Cancelled, as [silentOrNull]'s budget does, this returns at once; a query not
 * yet started is skipped and a late reply is dropped. A thrown error, or every
 * thread already held by a signer that has not replied, reads as no answer,
 * which NIP-55 treats as "ask by intent".
 */
internal suspend fun <T : Any> abandonableQuery(executor: java.util.concurrent.Executor = providerQueries, query: () -> T?): T? {
    val reply = kotlinx.coroutines.CompletableDeferred<T?>()
    try {
        executor.execute { if (reply.isActive) reply.complete(runCatching(query).getOrNull()) }
    } catch (_: java.util.concurrent.RejectedExecutionException) {
        return null
    }
    return try { reply.await() } finally { reply.cancel() }
}
