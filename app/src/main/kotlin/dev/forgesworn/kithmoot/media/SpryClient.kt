package dev.forgesworn.kithmoot.media

import dev.forgesworn.kithmoot.lab.MetadataHttp
import android.content.Context
import dev.forgesworn.kithmoot.crypto.Digests
import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.hexToBytes
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.protocol.SpryLink
import dev.forgesworn.kithmoot.protocol.SpryControlEndpoint
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.protocol.Events
import dev.forgesworn.kithmoot.protocol.SpryOffer
import dev.forgesworn.kithmoot.protocol.SPRY_GRANT_SECONDS
import dev.forgesworn.kithmoot.protocol.spryEndpoint
import dev.forgesworn.kithmoot.protocol.isSpryStandardTurnUrls
import dev.forgesworn.kithmoot.protocol.standard
import dev.forgesworn.kithmoot.storage.EncryptedRoomStorage
import dev.forgesworn.kithmoot.callrelay.LocalTurn
import dev.forgesworn.kithmoot.callrelay.RelayConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URI
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal data class SpryPairing(val endpoint: String, val id: String, val secretKey: String, val account: String?) {
    override fun toString() = "SpryPairing(redacted)"
}
internal data class SpryPairLink(val endpoint: String, val code: String, val expiresAt: Long) {
    override fun toString() = "SpryPairLink(redacted)"
    companion object {
        fun parse(url: String, now: Long = System.currentTimeMillis() / 1000): SpryPairLink {
            try {
                require(url.length <= 4096)
                val fragment = URI(url).rawFragment ?: error("Missing pairing")
                require(fragment.startsWith("spry=") && fragment.length <= 4096)
                val raw = Json.parseToJsonElement(Base64.getUrlDecoder().decode(fragment.substring(5)).toString(Charsets.UTF_8)).jsonObject
                require(raw.getValue("v").jsonPrimitive.int == 1)
                val endpoint = spryEndpoint(raw.getValue("endpoint").jsonPrimitive.content)
                val code = raw.getValue("code").jsonPrimitive.content
                val expiresAt = raw.getValue("expiresAt").jsonPrimitive.long
                require(Regex("^[A-Za-z0-9_-]{43}$").matches(code) && expiresAt > now && expiresAt <= now + 360)
                return SpryPairLink(endpoint, code, expiresAt)
            } catch (_: Exception) { throw IllegalArgumentException("This Spry pairing link has expired. Open Spry on your node and pair again.") }
        }
    }
}
internal class SpryPairingStore(context: Context) {
    private val storage = EncryptedRoomStorage(context, "kithmoot.spry-pairing.v1", 4096)
    fun read(account: String?): SpryPairing? {
        try {
            val value = storage.read() ?: return null
            val raw = Json.parseToJsonElement(value.toString(Charsets.UTF_8)).jsonObject
            val savedAccount = raw["account"]?.jsonPrimitive?.contentOrNull
            if (savedAccount != account) return null
            val id = raw.getValue("id").jsonPrimitive.content
            val key = raw.getValue("secretKey").jsonPrimitive.content
            require(Regex("^[A-Za-z0-9_-]{43}$").matches(id) && Regex("^[a-f0-9]{64}$").matches(key))
            return SpryPairing(spryEndpoint(raw.getValue("endpoint").jsonPrimitive.content), id, key, savedAccount)
        } catch (_: Exception) { throw IllegalArgumentException("The Spry pairing is unavailable. Pair it again from your node.") }
    }
    /** The saved pairing's id whatever account it is for; null when none. Throws when unreadable. */
    fun readId(): String? {
        val value = storage.read() ?: return null
        val id = Json.parseToJsonElement(value.toString(Charsets.UTF_8)).jsonObject.getValue("id").jsonPrimitive.content
        require(Regex("^[A-Za-z0-9_-]{43}$").matches(id))
        return id
    }
    fun save(pair: SpryPairing) = storage.write(buildJsonObject {
        put("v", 1); put("endpoint", pair.endpoint); put("id", pair.id); put("secretKey", pair.secretKey)
        put("account", pair.account?.let(::JsonPrimitive) ?: JsonNull)
    }.toString().toByteArray(Charsets.UTF_8))
    fun remove() = storage.reset()
}

/** A room's saved offer and, when it came from this device's own `/v1/grants` answer, that pairing's id. */
internal data class SpryOfferEntry(val offer: SpryOffer, val pairing: String?)

/**
 * Each room's last offer. An entry is `{"v":2,"offer":…,"pairing":id|null}`:
 * the pairing id says the token is this pairing's own, the only kind a stop
 * may record. A v1 entry, a bare offer, reads with no pairing.
 */
internal class SpryOfferStore(context: Context) {
    companion object {
        private val lock = Any()
        private val PAIRING = Regex("^[A-Za-z0-9_-]{43}$")

        internal fun entry(value: JsonElement?, now: Long): SpryOfferEntry? = runCatching {
            val raw = value?.jsonObject ?: return null
            if (raw["v"]?.jsonPrimitive?.intOrNull != 2) return SpryOffer.parse(raw, now)?.let { SpryOfferEntry(it, null) }
            val offer = SpryOffer.parse(raw["offer"], now) ?: return null
            val pairing = (raw["pairing"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf(PAIRING::matches)
            SpryOfferEntry(offer, pairing)
        }.getOrNull()

        internal fun encode(offer: SpryOffer, pairing: String?): JsonObject = buildJsonObject {
            put("v", 2); put("offer", offer.toJson()); put("pairing", pairing?.let(::JsonPrimitive) ?: JsonNull)
        }
    }
    private val storage = EncryptedRoomStorage(context, "kithmoot.spry-rooms.v1", 262_144)
    private fun entries(): MutableMap<String, JsonElement> = runCatching {
        storage.read()?.let { Json.parseToJsonElement(it.toString(Charsets.UTF_8)).jsonObject.toMutableMap() } ?: mutableMapOf()
    }.getOrDefault(mutableMapOf())
    fun read(participant: String, room: String): SpryOffer? = readEntry(participant, room)?.offer
    fun readEntry(participant: String, room: String): SpryOfferEntry? = synchronized(lock) {
        entry(entries()["$participant:$room"], System.currentTimeMillis() / 1000)
    }
    /** [pairing] only for a token from that pairing's own `/v1/grants` answer. */
    fun save(participant: String, room: String, offer: SpryOffer, pairing: String? = null) = synchronized(lock) {
        val now = System.currentTimeMillis() / 1000
        val values = entries().mapNotNull { (name, value) -> entry(value, now)?.let { name to it } }.toMap().toMutableMap()
        // A renewal or the room's own descriptor of the same token keeps the pairing it was granted to.
        val previous = values["$participant:$room"]
        val kept = pairing ?: previous?.pairing?.takeIf { previous.offer.token == offer.token && previous.offer.endpoint == offer.endpoint }
        values["$participant:$room"] = SpryOfferEntry(offer, kept)
        val bounded = values.entries.sortedByDescending { it.value.offer.expiresAt }.take(64).associate { it.key to encode(it.value.offer, it.value.pairing) }
        storage.write(JsonObject(bounded).toString().toByteArray(Charsets.UTF_8))
    }
}
/** The pairing hint: what a failed request to this device's own Spry says. */
internal const val SPRY_PAIRING_HINT = "Spry could not connect. Check the pairing and try again."
/** What a guest sees when the relay another member shared in the room fails:
 *  it has no pairing to check, so no pairing hint. The web's wording. */
internal const val SHARED_RELAY_UNAVAILABLE = "The call relay shared in this room is not available right now."

/** A Spry request that failed. [status] is the node's HTTP status (403 a
 *  refusal, 404 a path it does not know, 409 out of date, 429 busy), 200 for
 *  an answer that is not what the path promises, or 0 when the node could not
 *  be reached or its answer could not be read. The message is the pairing
 *  hint; a redemption of another member's relay replaces it. Of what the node
 *  said only [refusal] is carried: a trusted body's `code` and which old text
 *  it matched, never the text. */
internal class SpryRequestException(val status: Int = 0, message: String = SPRY_PAIRING_HINT, val refusal: SpryRefusal = SpryRefusal.NONE) : IOException(message) {
    val code: String? get() = refusal.code
    val legacy: SpryLegacyRefusal? get() = refusal.legacy
}

/** What `/v1/pairings/remove-self` confirmed. */
internal enum class SpryRevoke {
    /** The node removed the pairing and its grants. */
    REMOVED,
    /** The node held no such pairing. */
    NONE_HELD,
}

/** One `/v1/grants/devices` change. Removals and a seal always travel on
 *  their own, apart from adds: the node applies a request all or nothing. */
internal data class SpryDevicesChange(val add: List<String> = emptyList(), val remove: List<String> = emptyList(), val seal: Boolean = false)

/** The node's answer to a registration: whether the grant is sealed, whether
 *  the node enforces that, and how many keys it now holds. */
internal data class SpryDevicesAnswer(val sealed: Boolean, val enforced: Boolean, val devices: Int)

internal data class SpryCallCredential(val relay: CallRelayConfig, val expiresAt: Long, val accessExpiresAt: Long, val node: NostrEvent? = null) {
    override fun toString() = "SpryCallCredential(redacted)"
}

internal object SpryClient {
    // PublicOnlyDns throws UnknownHostException, an IOException OkHttp reports through onFailure. A runtime
    // exception from a Dns would be rethrown on the dispatcher thread and end the app.
    internal val client = MetadataHttp.builder().callTimeout(6, TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false)
        .dns(PublicOnlyDns()).build()
    private val KEY = Regex("^[0-9a-f]{64}$")
    private val HTTPS_TURN_ADDRESS = Regex("""(turns?):([a-z0-9.-]+):([1-9][0-9]{0,4})\?transport=(udp|tcp)""")
    private const val MAX_SAFE_INTEGER = 9_007_199_254_740_991L

    internal fun httpsRequest(url: String, body: ByteArray, key: ByteArray): Request {
        val event = Events.sign(key, 27235, System.currentTimeMillis() / 1000,
            listOf(listOf("u", url), listOf("method", "POST"), listOf("payload", Digests.sha256(body).toHex()),
                listOf("nonce", Base64.getUrlEncoder().withoutPadding().encodeToString(Entropy.bytes(32)))), "")
        // Deployed Spry nodes require exactly application/json. OkHttp adds
        // a charset to String bodies, so send the same UTF-8 bytes we signed.
        return Request.Builder().url(url).post(body.toRequestBody("application/json".toMediaType()))
            .header("Authorization", "Nostr " + Base64.getEncoder().encodeToString(event.toCompactJson().toByteArray(Charsets.UTF_8)))
            .header("Cache-Control", "no-store").build()
    }

    /** Signed, body-bound requests: no cookies, referrer, room key or redirect.
     *  Throws [SpryRequestException], carrying the node's status when it answered. */
    private suspend fun request(endpoint: String, path: String, body: JsonObject, key: ByteArray): JsonObject = withContext(Dispatchers.Default) {
        require(path in SpryLink.PATHS) { "Invalid Spry request." }
        try {
            val origin = spryEndpoint(endpoint)
            val bytes = body.toString().toByteArray(Charsets.UTF_8)
            require(bytes.size <= 8192)
            if (origin.startsWith("spry:")) return@withContext SpryControl.request(client, origin, path, body, key)
            val request = httpsRequest(origin + path, bytes, key)
            withTimeout(6500) { suspendCancellableCoroutine { waiting ->
                val call = client.newCall(request)
                waiting.invokeOnCancellation { call.cancel() }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, error: IOException) { waiting.resumeWithException(SpryRequestException()) }
                    override fun onResponse(call: Call, response: Response) {
                        val status = response.code
                        if (!response.isSuccessful) {
                            val known = status in 400..599
                            val refusal = if (known) runCatching { response.use { refusal(status, it) } }.getOrDefault(SpryRefusal.NONE)
                                else { response.close(); SpryRefusal.NONE }
                            waiting.resumeWithException(SpryRequestException(if (known) status else 0, refusal = refusal))
                            return
                        }
                        val result = runCatching { response.use {
                            val input = requireNotNull(it.body).byteStream()
                            val bytes = ByteArray(8193)
                            var length = 0
                            while (length < bytes.size) {
                                val count = input.read(bytes, length, bytes.size - length)
                                if (count < 0) break
                                length += count
                            }
                            require(length <= 8192)
                            Json.parseToJsonElement(String(bytes, 0, length, Charsets.UTF_8)).jsonObject
                        } }
                        result.fold(waiting::resume) { waiting.resumeWithException(SpryRequestException()) }
                    }
                })
            } }
        } catch (refused: SpryRequestException) { throw refused }
        // A slow node is unreachable, not a cancelled caller.
        catch (_: kotlinx.coroutines.TimeoutCancellationException) { throw SpryRequestException() }
        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { throw SpryRequestException() }
    }
    /** An HTTPS refusal's body, trusted only as exactly `application/json` and at most 512 bytes. */
    internal fun refusal(status: Int, response: Response): SpryRefusal {
        val type = response.header("Content-Type")
        if (type != "application/json") return SpryRefusal.NONE
        val input = response.body?.byteStream() ?: return SpryRefusal.NONE
        val bytes = ByteArray(SpryRefusal.HTTPS_BODY_LIMIT + 1)
        var length = 0
        while (length < bytes.size) {
            val count = input.read(bytes, length, bytes.size - length)
            if (count < 0) break
            length += count
        }
        return SpryRefusal.https(status, type, bytes.copyOf(length))
    }

    suspend fun pair(link: SpryPairLink, account: String?): SpryPairing {
        val key = Entropy.bytes(32)
        val answer = request(link.endpoint, "/v1/pairings/claim", buildJsonObject { put("code", link.code) }, key)
        require(answer["version"]?.jsonPrimitive?.int == 1 && answer["endpoint"]?.jsonPrimitive?.content == link.endpoint)
        val id = answer.getValue("id").jsonPrimitive.content
        require(Regex("^[A-Za-z0-9_-]{43}$").matches(id))
        return SpryPairing(link.endpoint, id, key.toHex(), account)
    }
    suspend fun grant(pair: SpryPairing, scope: String): SpryOffer {
        val answer = request(pair.endpoint, "/v1/grants", buildJsonObject { put("pairing", pair.id); put("scope", Digests.hmacSha256(pair.secretKey.hexToBytes(), "spry-scope-v1:$scope".toByteArray(Charsets.UTF_8)).toHex()) }, pair.secretKey.hexToBytes())
        return requireNotNull(SpryOffer.parse(answer, System.currentTimeMillis() / 1000)).also { require(it.endpoint == pair.endpoint) }
    }
    /**
     * Redeem [offer] for a TURN login. [localTurn] is this device's own
     * built-in relay as its listener on the local network: many home routers
     * have no NAT loopback, so what a device sends to its own public address
     * never comes back. It replaces the node's public URLs only for this
     * device's own standard `spry:` pairing ([own]), and only after the node's
     * answer passed every check; another member's offer always keeps the
     * node's own answer. The desktop's `localTurn` option of `spryCredentials`.
     */
    suspend fun credentials(offer: SpryOffer, key: ByteArray, own: SpryPairing? = null, localTurn: LocalTurn? = null): SpryCallCredential {
        val control = offer.endpoint.startsWith("spry:")
        val now = System.currentTimeMillis() / 1000
        // Another member's relay: refusals and failures say so, without pointing
        // at a pairing this device does not have.
        val shared = own?.endpoint != offer.endpoint
        // Another member's `spry:` offer is redeemed only from a standard node
        // that says so (a built-in relay); a private mesh node serves its own pairing alone.
        require(!control || !shared || offer.standard) { "Pair your own Spry node to use private call access." }
        if (offer.expiresAt <= now || offer.expiresAt > now + SPRY_GRANT_SECONDS + 60)
            throw SpryRequestException(403, if (shared) SHARED_RELAY_UNAVAILABLE else "Spry call access has expired.")
        val answer = try { request(offer.endpoint, "/v1/credentials", buildJsonObject { put("grant", offer.token) }, key) }
            catch (refused: SpryRequestException) { if (shared) throw SpryRequestException(refused.status, SHARED_RELAY_UNAVAILABLE) else throw refused }
        return parseCredentialAnswer(offer, answer, now, shared, localTurn)
    }

    internal fun parseCredentialAnswer(
        offer: SpryOffer, answer: JsonObject, now: Long, shared: Boolean, localTurn: LocalTurn? = null,
    ): SpryCallCredential {
        val control = offer.endpoint.startsWith("spry:")
        // A `spry:` answer carries the node's card, signed by the endpoint's key:
        // a standard card from a standard node (its URL rule below), or a peer
        // card from this device's own private node.
        val peer = SpryLink.card(answer["node"], now)
        val standard = if (control && peer == null) SpryLink.standardCard(answer["node"], now) else null
        val node = peer ?: standard
        require(!control || node != null && node.pubkey == SpryControlEndpoint.parse(offer.endpoint).publicKey && (!shared || standard != null)) { "Invalid Spry node answer." }
        val urls = answer.getValue("urls").jsonArray.map { require(it.jsonPrimitive.isString); it.jsonPrimitive.content }
        val validUrls = if (control) {
            urls.size in 1..3 && (standard == null || isSpryStandardTurnUrls(urls))
        } else {
            val host = requireNotNull(URI(offer.endpoint).host)
            urls.size in 1..4 && urls.all { isHttpsNodeTurnUrl(it, host) }
        }
        val username = answer.getValue("username").jsonPrimitive.content
        val credential = answer.getValue("credential").jsonPrimitive.content
        val expires = answer.getValue("expiresAt").jsonPrimitive.long
        val accessExpires = answer.getValue("accessExpiresAt").jsonPrimitive.long
        require(validUrls && expires > now && expires <= now + 360 &&
            Regex("^[0-9]{1,12}:[a-f0-9]{24}$").matches(username) && username.substringBefore(':').toLong() == expires && Regex("^[A-Za-z0-9+/]{27}=$").matches(credential) &&
            accessExpires >= expires && accessExpires <= now + SPRY_GRANT_SECONDS + 60)
        val used = credentialUrls(urls, shared, standard != null, localTurn)
        return SpryCallCredential(requireNotNull(CallRelayConfig.parse(used.joinToString(","), username, credential)), expires, accessExpires, node)
    }

    /** An HTTPS node can choose its listener ports and front TLS with turn.<host>:443. */
    private fun isHttpsNodeTurnUrl(url: String, host: String): Boolean {
        if (url == "turns:turn.$host:443?transport=tcp") return true
        val (scheme, address, port, transport) = HTTPS_TURN_ADDRESS.matchEntire(url)?.destructured ?: return false
        return address == host && port.toInt() <= 65535 && (scheme == "turn" || transport == "tcp")
    }

    /** The URLs a checked answer gives this device: its own built-in relay's
     *  local listener in place of the node's public URLs, or the node's own. */
    internal fun credentialUrls(urls: List<String>, shared: Boolean, standard: Boolean, localTurn: LocalTurn?): List<String> =
        if (!shared && standard && localTurn != null) RelayConfig.localTurnUrls(localTurn) else urls
    suspend fun peers(pair: SpryPairing, room: String, device: String, peers: List<NostrEvent>, revision: Long) {
        if (!pair.endpoint.startsWith("spry:")) return
        request(pair.endpoint, "/v1/peers", buildJsonObject {
            put("pairing", pair.id); put("revision", revision); put("scope", Digests.hmacSha256(pair.secretKey.hexToBytes(), "spry-scope-v1:$room".toByteArray(Charsets.UTF_8)).toHex())
            put("device", Digests.sha256(device.toByteArray(Charsets.UTF_8)).toHex()); put("peers", JsonArray(peers.map { it.toJson() }))
        }, pair.secretKey.hexToBytes())
    }
    private fun keyList(keys: List<String>, most: Int): List<String> {
        val out = keys.distinct()
        require(out.size <= most && out.all(KEY::matches)) { "Invalid Spry request." }
        return out
    }

    private fun JsonObject.flag(name: String): Boolean? = (this[name] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
    private fun JsonObject.count(name: String): Int? = (this[name] as? JsonPrimitive)?.takeIf { !it.isString }?.content
        ?.toLongOrNull()?.takeIf { it in 0..MAX_SAFE_INTEGER }?.let { minOf(it, Int.MAX_VALUE.toLong()).toInt() }

    /**
     * Register or drop room devices' Spry keys on this pairing's grant
     * (`/v1/grants/devices`, spry-turn `docs/api.md` "Room-grant paths"). At
     * most 32 keys each way, never one in both; `seal` seals the grant for good.
     * The node applies a request all or nothing, so callers send removals and
     * a seal on their own, apart from adds. [revision] must grow per grant.
     */
    suspend fun registerDevices(pair: SpryPairing, offer: SpryOffer, change: SpryDevicesChange, revision: Long): SpryDevicesAnswer {
        val add = keyList(change.add, 32)
        val remove = keyList(change.remove, 32)
        require(add.none { it in remove } && revision in 0..MAX_SAFE_INTEGER && offer.endpoint == pair.endpoint) { "Invalid Spry request." }
        val answer = request(pair.endpoint, "/v1/grants/devices", buildJsonObject {
            put("v", 1); put("pairing", pair.id); put("grant", offer.token)
            put("add", JsonArray(add.map { JsonPrimitive(it) })); put("remove", JsonArray(remove.map { JsonPrimitive(it) }))
            if (change.seal) put("seal", true)
            put("revision", revision)
        }, pair.secretKey.hexToBytes())
        val sealed = answer.flag("sealed")
        val enforced = answer.flag("enforced")
        val devices = answer.count("devices")
        if (answer.count("v") != 1 || sealed == null || enforced == null || devices == null) throw SpryRequestException(200, "Invalid Spry answer.")
        return SpryDevicesAnswer(sealed, enforced, devices)
    }

    /** Vouch, as a device the grant's owner registered, for up to four keys of
     *  devices admitted after it (`/v1/grants/vouch`). Signed with this
     *  device's room Spry key. Returns `added`: the number of keys named. */
    suspend fun vouch(offer: SpryOffer, key: ByteArray, add: List<String>): Int {
        val keys = keyList(add, 4)
        require(keys.isNotEmpty()) { "Invalid Spry request." }
        val answer = request(offer.endpoint, "/v1/grants/vouch", buildJsonObject {
            put("v", 1); put("grant", offer.token); put("add", JsonArray(keys.map { JsonPrimitive(it) }))
        }, key)
        val added = answer.count("added")
        if (answer.count("v") != 1 || added == null) throw SpryRequestException(200, "Invalid Spry answer.")
        return added
    }

    /** Drop this pairing's grant and every key registered on it, so a token
     *  already shared stops working within five minutes. */
    suspend fun removeGrant(pair: SpryPairing, offer: SpryOffer) {
        require(offer.endpoint == pair.endpoint) { "Invalid Spry request." }
        val answer = request(pair.endpoint, "/v1/grants/remove", buildJsonObject { put("pairing", pair.id); put("grant", offer.token) }, pair.secretKey.hexToBytes())
        if (answer.flag("removed") != true) throw SpryRequestException(200, "Invalid Spry answer.")
    }

    /** Remove this pairing on the node. Its 403 means "none held" only
     *  here, as L1 or `pairing-unknown`: a keeper's or a proxy's refusal, or
     *  a 401, throws. */
    suspend fun revoke(pair: SpryPairing): SpryRevoke = try {
        request(pair.endpoint, "/v1/pairings/remove-self", buildJsonObject { put("id", pair.id) }, pair.secretKey.hexToBytes())
        SpryRevoke.REMOVED
    } catch (refused: SpryRequestException) { if (refused.noPairingHeld()) SpryRevoke.NONE_HELD else throw refused }
}
