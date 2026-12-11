package dev.forgesworn.kithmoot.account

import dev.forgesworn.kithmoot.crypto.Nip44
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.hexToBytes
import dev.forgesworn.kithmoot.protocol.Events
import dev.forgesworn.kithmoot.protocol.NostrEvent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Whoever holds the participant key.
 *
 * A room needs one signature from the person per join, on the device
 * credential, and the person's key need not be on this phone to give it. It
 * can be in a signer app on the same phone (NIP-55), in a bunker reached over
 * a relay (NIP-46: My Signet, a Heartwood), or, as a last resort, pasted in.
 * `sign` is a round trip in every case but the last, and can take as long as a
 * person takes to tap Approve.
 */
interface ParticipantSigner {
    val pubkey: String

    /** `local`, `nip55` or `bunker`. What the saved account says it is. */
    val method: String

    /** Whether NIP-44 is offered: what keeps room bookmarks and read positions private to the person. */
    val canEncrypt: Boolean get() = true

    suspend fun sign(kind: Int, createdAt: Long, tags: List<List<String>>, content: String): NostrEvent
    suspend fun nip44Encrypt(peer: String, plaintext: String): String
    suspend fun nip44Decrypt(peer: String, payload: String): String
    /** A read without launching a signer activity or asking for consent. */
    suspend fun nip44DecryptSilently(peer: String, payload: String): String? = null
    suspend fun signRelayAuthenticationSilently(at: Long, tags: List<List<String>>): NostrEvent? = null
    suspend fun openInboxCiphertext(peer: String, payload: String, current: () -> Boolean): String? =
        if (current()) nip44DecryptSilently(peer, payload) else null
    suspend fun sealInboxText(peer: String, plaintext: String, current: () -> Boolean): String {
        check(current())
        return nip44Encrypt(peer, plaintext)
    }
    suspend fun signInboxEvent(kind: Int, at: Long, tags: List<List<String>>, content: String, current: () -> Boolean): NostrEvent? {
        if (!current()) return null
        return if (kind == 22242) signRelayAuthenticationSilently(at, tags) else sign(kind, at, tags, content)
    }

    fun close() {}
}

open class SignerException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** The signer was asked and did not answer in time. Retryable: nothing was signed, and a late answer is ignored. */
class SignerTimeoutException(message: String) : SignerException(message)

/** How long KithMoot waits for a signer app to answer on screen: time to unlock it and approve. */
const val SIGNER_INTENT_TIMEOUT_MS: Long = 60_000

/**
 * How long the silent query to a signer's content provider may take before KithMoot goes on to open the signer
 * instead. It sits above the signers' own silent caps (Cambium gives up at 15 s, My Signet's frozen page after
 * about 15 s), so their own verdict arrives inside it: at 10 s, a Heartwood answering through Cambium in
 * 10,048 ms had its room renewal logged as "the signer would have to ask" (28 November). A signer that never
 * replies is left behind here rather than waited on (abandonableQuery).
 */
const val SIGNER_SILENT_TIMEOUT_MS: Long = 20_000

/** What the person is told when a signer app did not answer. [appName] is the signer's own name, when it is known. */
fun signerDidNotAnswer(appName: String?): String =
    "${appName?.takeIf { it.isNotBlank() } ?: "Your signer"} didn't answer. Open it, unlock it, then try again."

/**
 * What the person is told when a signer app refused without showing them anything: its settings
 * or policy refuse KithMoot, or it no longer holds the key they signed in with. Pressing the
 * button again changes neither, so this names where to look instead of saying "try again".
 */
fun refusedWithoutAsking(appName: String?): String {
    val name = appName?.takeIf { it.isNotBlank() } ?: "Your signer"
    return "$name refused without asking you. Check its settings for KithMoot, and that it still holds the key you signed in with."
}

/** A key held in memory on this device. Rooms started with no account use one per room. */
class LocalSigner(private val secretKey: ByteArray) : ParticipantSigner {
    override val pubkey: String = Schnorr.publicKeyHex(secretKey)
    override val method: String get() = "local"

    fun sign(kind: Int, createdAt: Long, tags: List<List<String>>, content: String, auxRand: ByteArray): NostrEvent =
        Events.sign(secretKey, kind, createdAt, tags, content, auxRand)

    override suspend fun sign(kind: Int, createdAt: Long, tags: List<List<String>>, content: String): NostrEvent =
        Events.sign(secretKey, kind, createdAt, tags, content)

    override suspend fun nip44Encrypt(peer: String, plaintext: String): String =
        Nip44.encrypt(plaintext, Nip44.conversationKey(secretKey, peer.hexToBytes()))

    override suspend fun nip44Decrypt(peer: String, payload: String): String =
        Nip44.decrypt(payload, Nip44.conversationKey(secretKey, peer.hexToBytes()))

    override suspend fun nip44DecryptSilently(peer: String, payload: String): String =
        nip44Decrypt(peer, payload)

    override suspend fun signRelayAuthenticationSilently(at: Long, tags: List<List<String>>): NostrEvent =
        sign(22242, at, tags, "")

    /** Only the encrypted local store, and the account store, need a copy. */
    fun secretKeyForStorage(): ByteArray = secretKey.copyOf()
}

/**
 * The unsigned event a remote signer is handed, in the shape NIP-01 gives it
 * and NIP-46 and NIP-55 both expect: the `pubkey` filled in and the `id`
 * computed, so the signer has nothing to invent and a strict one has nothing
 * to refuse.
 */
fun unsignedEventJson(pubkey: String, kind: Int, createdAt: Long, tags: List<List<String>>, content: String): String =
    buildJsonObject {
        put("id", Events.eventId(pubkey, createdAt, kind, tags, content))
        put("pubkey", pubkey)
        put("created_at", createdAt)
        put("kind", kind)
        put("tags", JsonArray(tags.map { tag -> JsonArray(tag.map(::JsonPrimitive)) }))
        put("content", content)
    }.toString()

/**
 * What a remote signer sent back, checked. A signer is somebody else's code
 * on the far side of a round trip; the one thing that binds its answer to the
 * request is that the event verifies under the key we asked for, with the
 * fields we asked it to sign.
 */
fun checkedSignedEvent(
    signed: NostrEvent, pubkey: String, kind: Int, createdAt: Long, tags: List<List<String>>, content: String,
): NostrEvent {
    if (signed.pubkey != pubkey) throw SignerException("The signer answered for a different key.")
    if (signed.kind != kind || signed.createdAt != createdAt || signed.tags != tags || signed.content != content) {
        throw SignerException("The signer changed the event before signing it.")
    }
    if (!Events.verify(signed)) throw SignerException("The signature from the signer does not verify.")
    return signed
}
