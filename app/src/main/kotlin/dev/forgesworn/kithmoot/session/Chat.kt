package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.protocol.Lane
import dev.forgesworn.kithmoot.crypto.Digests
import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.Nip44
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.hexEquals
import dev.forgesworn.kithmoot.crypto.hexToBytes
import dev.forgesworn.kithmoot.crypto.normaliseHex
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.protocol.CredentialCheck
import dev.forgesworn.kithmoot.protocol.EpochKeys
import dev.forgesworn.kithmoot.protocol.Events
import dev.forgesworn.kithmoot.protocol.KindredProof
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.protocol.RoomPolicy
import dev.forgesworn.kithmoot.protocol.RoomLogoPayload
import dev.forgesworn.kithmoot.protocol.roomLogoPayload
import dev.forgesworn.kithmoot.protocol.evaluateAccess
import dev.forgesworn.kithmoot.protocol.verifyDeviceCredential
import dev.forgesworn.kithmoot.protocol.withRoomExpiration
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

/**
 * Room chat.
 *
 * Not part of the published interop vectors, so it lives here rather than in
 * `:protocol`, where everything is pinned byte-for-byte against the reference
 * implementation. It is built the same way as the roster - encrypted to the
 * room key, signed by the device, carrying the device's credential so any member
 * can check who said it without asking a server.
 */
const val KIND_CHAT: Int = 1460
/** The limit of the `text` field, in UTF-16 units. A longer plain message uses `longText`; see InlineChat.kt. */
const val MAX_CHAT_TEXT_LENGTH: Int = 2_000
const val CHAT_RETENTION_SECONDS: Long = 30L * 24 * 60 * 60
/**
 * How far behind the newest chat a relay delivered its reconnect REQ reaches
 * back. A relay's `since` matches `created_at`, so this must exceed the longest
 * a client offers a signed message after writing it. This app stops automatic
 * offers [UNSENT_AUTO_RETRY_LIMIT_SECONDS] after created_at, and the web client
 * stops at the same age; Retry after that signs a new event with a new
 * created_at. 24 hours, plus up to 30 minutes of a relay's hold
 * (`RelayGate.MAX_HOLD_MS`) and 5 minutes of allowed clock skew, is 24 h 35 min.
 * 26 hours leaves most of an hour and a half over. Raise it if either cap rises.
 *
 * Still older: web and desktop builds released before the cap (0.1.120 and
 * earlier) re-publish unsent messages of any age, older Android builds do so for
 * up to 7 days in a Ring me room, and Retry on a message a relay took but did not
 * keep offers that same event again. One of those published while a relay is
 * connected still arrives live; one that lands while it is disconnected reaches
 * this phone only on the next full fetch, a room opened afresh or an epoch
 * change, not on the reconnect.
 */
const val CHAT_CATCH_UP_SKEW_SECONDS: Long = 26L * 60 * 60
const val MAX_CHAT_MESSAGES_PER_MINUTE: Int = 30
/**
 * How long after it was written, by its own created_at, a kept message is
 * still offered again without anybody pressing Retry: sooner if the credential
 * or proof inside it ends first (`PendingChat.autoUntil`). After this it stays
 * "Not sent" until Retry, which signs it afresh rather than offering the old
 * event. Relays rate-limit and ban addresses that keep re-sending. The web
 * client caps its resend at the same age, and [CHAT_CATCH_UP_SKEW_SECONDS]
 * depends on both.
 */
const val UNSENT_AUTO_RETRY_LIMIT_SECONDS: Long = 24L * 60 * 60

/** Whether automatic offers of a kept message written at [createdAt] have stopped by [now]. */
fun unsentAutoRetryEnded(createdAt: Long, now: Long): Boolean = now - createdAt >= UNSENT_AUTO_RETRY_LIMIT_SECONDS

private const val MAX_CHAT_CLOCK_SKEW_SECONDS: Long = 300

data class ChatChannel(val id: String, val key: ByteArray)

/** A relay knowing only the public room ID cannot derive a private channel. */
fun deriveChatChannel(roomId: String, roomKey: ByteArray, channel: String? = null): ChatChannel {
    if (channel == null) return ChatChannel(roomId, roomKey)
    require(channel.isNotEmpty() && channel.length <= 64) { "channel name out of range" }
    fun derive(info: String) = Digests.hkdfSha256(roomKey, null, info.toByteArray(Charsets.UTF_8), 32)
    return ChatChannel(derive("kithmoot/v1/channel-id/$channel").toHex(), derive("kithmoot/v1/channel-key/$channel"))
}

/** A line of chat, attributed to the person rather than the device that typed it. */
data class ChatMessage(
    val id: String,
    val participant: String,
    val device: String,
    val body: String,
    val sentAt: Long,
    val name: String? = null,
    /**
     * The same moment in milliseconds, for order only: two messages in one
     * second otherwise fall to their ids. Inside the ciphertext alone; kept
     * only within [sentAt]'s second. See [compareMessages].
     */
    val sentAtMs: Long? = null,
    val reaction: ChatReaction? = null,
    /** The message this answers, and the root of its thread. See Messages.kt. */
    val reply: MessageRef? = null,
    val thread: MessageRef? = null,
    /** The id of the ORIGINAL this replaces, same author: an edit. */
    val replaces: String? = null,
    /** The id of the original this retracts, same author: a tombstone. */
    val retracts: String? = null,
    /** Who this addresses: participant keys, and `everyone`. */
    val mentions: List<String>? = null,
    /** A direct-message invitation sealed to one member. */
    val invite: ChatInvite? = null,
    /**
     * The lane this message actually travelled, worked out by the reader from
     * the relays it came over. Never on the wire: the decoder reads named
     * fields only, so a `lane` a payload carries is ignored, because the
     * sender does not get to say how private the delivery was. Null when the
     * transport could not say. See `Lane.kt`.
     */
    val lane: Lane? = null,
    /** Verified participant signature, bound to this room and outer device. */
    val assignment: NostrEvent? = null,
    val attachments: List<ChatAttachment> = emptyList(),
    val artwork: List<ChatArtwork> = emptyList(),
    /** Private metadata on control chat; a payload with no image removes the override. */
    val roomLogo: RoomLogoPayload? = null,
    /** One part of a change to the room's own board, in the board channel only. Not conversation: see RoomBoardPart.kt. */
    val board: BoardPart? = null,
    val poll: ChatPoll? = null,
    /** Unix second when this message expires under the room's signed disappearing-message timer. */
    val disappearsAt: Long? = null,
)

/** NIP-40 Unix seconds, matching the web reader. Only an absent tag means
 * no deadline. Invalid or ambiguous values are already expired. */
internal fun chatEventDeadline(event: NostrEvent): Long? {
    var deadline: Long? = null
    for (tag in event.tags) {
        if (tag.firstOrNull() != "expiration") continue
        if (deadline != null || tag.size != 2) return 0L
        val seconds = tag[1]
        if (seconds.length !in 1..16 || seconds.any { it !in '0'..'9' }) return 0L
        deadline = seconds.toLong()
        if (deadline > 9_007_199_254_740_991L) return 0L
    }
    return deadline
}

/** After authenticating an owned message, retain its original authority
 * window before entering a transport guard. Renewed session credentials or
 * admission proofs must not extend an already signed, restored message.
 * Decryption happens here, never inside the cheap dispatch/ACK callback.
 */
internal fun originalChatPublicationDeadline(event: NostrEvent, roomId: String, roomKey: ByteArray): Long {
    val roomDeadline = chatEventDeadline(event) ?: Long.MAX_VALUE
    if (roomDeadline == 0L) return 0L
    val address = deriveChatChannel(roomId, roomKey)
    val outer = Json.parseToJsonElement(Nip44.decrypt(event.content, address.key)).jsonObject
    // In envelope 2 the message, and so its credential and proof, is the `body` string; see `decodeChatEvent`.
    val json = openChatEnvelope2(outer)?.let { Json.parseToJsonElement(it.body).jsonObject } ?: outer
    // Never retry a timed message as ordinary chat, even while its outer tag is live.
    if ("disappearsAt" in json) return 0L
    val credential = NostrEvent.fromJson(json.getValue("credential").jsonObject)
    val credentialDeadline = credential.tagValue("expiration")?.toLongOrNull() ?: 0L
    val proofDeadline = json["proof"]?.let { requireNotNull(KindredProof.fromJson(it.jsonObject)).expiresAt } ?: Long.MAX_VALUE
    return minOf(credentialDeadline, proofDeadline, roomDeadline)
}

fun encodeChatEvent(
    body: String,
    participant: String,
    credential: NostrEvent,
    roomId: String,
    roomKey: ByteArray,
    deviceSecretKey: ByteArray,
    sentAt: Long,
    proof: KindredProof? = null,
    id: String = Entropy.bytes(16).toHex(),
    nonce: ByteArray = Entropy.bytes(32),
    auxRand: ByteArray = Entropy.bytes(32),
    reaction: ChatReaction? = null,
    reply: MessageRef? = null,
    thread: MessageRef? = null,
    replaces: String? = null,
    retracts: String? = null,
    mentions: List<String>? = null,
    invite: ChatInvite? = null,
    channel: String? = null,
    assignment: NostrEvent? = null,
    credentialRoomId: String = roomId,
    /** A conference room's end; see `withRoomExpiration`. */
    roomEnds: Long? = null,
    /** [sentAt] in milliseconds, within its second; see [ChatMessage.sentAtMs]. */
    sentAtMs: Long? = null,
    attachments: List<ChatAttachment> = emptyList(),
    artwork: List<ChatArtwork> = emptyList(),
    roomLogo: RoomLogoPayload? = null,
    board: BoardPart? = null,
    poll: ChatPoll? = null,
    disappearsAt: Long? = null,
): NostrEvent {
    require(sentAtMs == null || Math.floorDiv(sentAtMs, 1000L) == sentAt) { "sentAtMs must fall within sentAt's second" }
    if (disappearsAt != null) {
        val reserved = setOf("control", "assignments", "board", "boards", "minutes", "agents", "transcript")
        require(channel == null || channel.trim().lowercase() !in reserved) { "The room timer applies only to conversation" }
        require(disappearsAt > sentAt && disappearsAt - sentAt <= 2_592_000L) { "Invalid disappearing message deadline" }
        require(artwork.isEmpty() && roomLogo == null && invite == null && poll == null && board == null && assignment == null) {
            "Unsupported content in a disappearing message"
        }
    }
    if (poll != null) {
        require(channel == null && parseChatPoll(poll.toJson()) == poll && body == chatPollFallback(poll)) {
            "Invalid room poll message"
        }
        require(listOfNotNull(reaction, reply, thread, replaces, retracts, mentions, invite, assignment, roomLogo, board).isEmpty() &&
            attachments.isEmpty() && artwork.isEmpty()) { "A poll is a single statement" }
    }
    if (board != null) {
        require(channel == ROOM_BOARD_CHANNEL && parseBoardPart(board.toJson()) == board) { "Invalid board envelope" }
        require(listOfNotNull(reaction, reply, thread, replaces, retracts, mentions, invite, assignment, roomLogo).isEmpty() &&
            attachments.isEmpty() && artwork.isEmpty()) { "A board part is a single statement" }
    }
    if (roomLogo != null) {
        require(roomLogoPayload(body, roomLogo.image?.toJson() ?: JsonNull, channel) != null) { "Invalid room logo envelope" }
        require(listOfNotNull(reaction, reply, thread, replaces, retracts, mentions, invite, assignment).isEmpty() &&
            attachments.isEmpty() && artwork.isEmpty()) { "A room logo is a single statement" }
    }
    if (assignment != null) {
        val payload = assignmentPayload(assignment, credentialRoomId)
        require(channel == ASSIGNMENT_CHANNEL && payload != null && assignment.pubkey == participant &&
            (payload.device == null || payload.device == Schnorr.publicKeyHex(deviceSecretKey))) { "Invalid assignment envelope" }
        require(listOfNotNull(reaction, reply, thread, replaces, retracts, mentions, invite).isEmpty()) { "An assignment is a single statement" }
    }
    val address = deriveChatChannel(roomId,roomKey,channel)
    require(reaction == null || parseReaction(reaction.toJson()) != null) { "Invalid reaction" }
    require(listOfNotNull(reaction, replaces, retracts, invite).size <= 1) { "a message says one thing about another message, not two" }
    require(replaces == null || validMessageId(replaces)) { "an edit must name the message it replaces" }
    require(retracts == null || validMessageId(retracts)) { "a retraction must name the message it retracts" }
    require(mentions == null || mentions.size <= MAX_MENTIONS) { "a message names at most $MAX_MENTIONS participants" }
    require(attachments.size <= 4 && attachments.all { parseAttachment(it.toJson()) != null })
    require(attachments.isEmpty() || listOfNotNull(reaction, retracts, invite, assignment).isEmpty())
    require(artwork.size <= MAX_CHAT_ARTWORK)
    val normalArtwork = artwork.map { requireNotNull(normaliseArtwork(it)) { "Invalid artwork reference" } }
    require(artwork.isEmpty() || listOfNotNull(reaction, retracts, invite, assignment).isEmpty())
    val text = if (body.isBlank() && normalArtwork.isNotEmpty()) artworkFallback(normalArtwork) else body
    val plain = listOfNotNull(reaction, retracts, invite, assignment, roomLogo, board, poll).isEmpty()
    val longText = text.takeIf { it.length > MAX_CHAT_TEXT_LENGTH }
    require(longText == null || (plain && fitsInlineChat(text, channel))) {
        "This message exceeds the text limit for this conversation."
    }
    val plaintext = buildJsonObject {
        put("id", id)
        put("participant", participant)
        put("device", Schnorr.publicKeyHex(deviceSecretKey))
        put("credential", credential.toJson())
        proof?.let { put("proof", it.toJson()) }
        if (attachments.isNotEmpty()) put("attachments", JsonArray(attachments.map { it.toJson() }))
        if (normalArtwork.isNotEmpty()) put("artwork", JsonArray(normalArtwork.map { it.toJson() }))
        put("text", if (longText != null) longTextFallback(longText) else text)
        longText?.let { put(LONG_TEXT_FIELD, it) }
        put("sentAt", sentAt)
        sentAtMs?.let { put("sentAtMs", it) }
        reaction?.let { put("reaction", it.toJson()) }
        reply?.let { put("reply", it.toJson()) }
        thread?.let { put("thread", it.toJson()) }
        replaces?.let { put("replaces", it) }
        retracts?.let { put("retracts", it) }
        mentions?.takeIf { it.isNotEmpty() }?.let { list -> put("mentions", buildJsonArray { for (m in list) add(JsonPrimitive(m)) }) }
        invite?.let { put("invite", it.toJson()) }
        assignment?.let { put("assignment", it.toJson()) }
        roomLogo?.let { put("roomLogo", it.image?.toJson() ?: JsonNull) }
        board?.let { put("board", it.toJson()) }
        poll?.let { put("poll", it.toJson()) }
        disappearsAt?.let { put("disappearsAt", it) }
    }.toString()
    if (longText != null) requireLongChatPlaintext(plaintext)
    val effectiveExpiration = listOfNotNull(disappearsAt, roomEnds).minOrNull()
    return Events.sign(
        secretKey = deviceSecretKey,
        kind = KIND_CHAT,
        createdAt = sentAt,
        tags = withRoomExpiration(listOf(listOf("d", address.id)), effectiveExpiration),
        content = Nip44.encrypt(plaintext, address.key, nonce),
        auxRand = auxRand,
    )
}

private const val CHAT_ENVELOPE_2 = "kithmoot/v1/chat-envelope-2"
private val CHAT_ENVELOPE_2_SIGNATURE = Regex("[0-9a-f]{128}")

/** The message JSON, as the string the device signed, and that signature. */
private class ChatEnvelope2(val body: String, val sig: String)

/**
 * What the device signs inside envelope 2: SHA-256 of
 * `kithmoot/v1/chat-envelope-2:<room id>:<d tag>:<outer pubkey>:<created_at>:` and then [body],
 * every hex lower case. The room id is the room's epoch-0 id, as the credential names it.
 */
internal fun chatEnvelope2Digest(roomId: String, d: String, outer: String, createdAt: Long, body: String): ByteArray =
    Digests.sha256("$CHAT_ENVELOPE_2:${roomId.normaliseHex()}:${d.normaliseHex()}:${outer.normaliseHex()}:$createdAt:$body".toByteArray(Charsets.UTF_8))

/**
 * The body and signature of an envelope-2 plaintext, or null for envelope 1, which has no `v`.
 * Anything else carrying a `v` is refused by throwing: exactly `{"v":2,"body":<string>,"sig":<128
 * lower-case hex>}`. Mirrors `openEnvelope2` in src/chat.ts.
 */
private fun openChatEnvelope2(outer: JsonObject): ChatEnvelope2? {
    if (!outer.containsKey("v")) return null
    val v = outer["v"] as? JsonPrimitive
    val body = (outer["body"] as? JsonPrimitive)?.takeIf { it.isString }?.content
    val sig = (outer["sig"] as? JsonPrimitive)?.takeIf { it.isString }?.content
    require(outer.keys == setOf("v", "body", "sig") && v != null && !v.isString && v.content == "2" &&
        body != null && sig != null && CHAT_ENVELOPE_2_SIGNATURE.matches(sig)) { "malformed chat envelope" }
    return ChatEnvelope2(body, sig)
}

private const val CHAT_OUTER_KEY_INFO = "kithmoot/v1/chat-outer"

/**
 * The outer key of one envelope-2 message: HKDF-SHA256 of the device key, empty salt, info
 * `kithmoot/v1/chat-outer:<d tag>:<message id>`. Derived, not drawn, so the device can sign a
 * NIP-09 deletion of its own message later without keeping a key per message. The caller zeroes
 * the result. Refused, never reduced, outside [1, n). Matches `chatOuterSecretKey` in src/chat.ts.
 */
internal fun chatOuterSecretKey(deviceSecretKey: ByteArray, d: String, messageId: String): ByteArray =
    requireChatSecretKey(Digests.hkdfSha256(deviceSecretKey, null, "$CHAT_OUTER_KEY_INFO:${d.normaliseHex()}:$messageId".toByteArray(Charsets.UTF_8), 32))

/** [secretKey] itself when it is a valid secp256k1 secret key, else an exception; a refused key is zeroed. */
internal fun requireChatSecretKey(secretKey: ByteArray): ByteArray {
    try {
        Schnorr.publicKey(secretKey)
    } catch (e: Exception) {
        secretKey.fill(0)
        throw IllegalArgumentException("not a valid secret key", e)
    }
    return secretKey
}

/** One stream of chat on the wire: its `d` tag and the key its content is sealed under. Holds its own copy of the key; [wipe] zeroes it. */
class ChatStream(val d: String, key: ByteArray) {
    val key: ByteArray = key.copyOf()
    fun wipe() = key.fill(0)
}

const val CONTROL_CHANNEL = "control"

/** The channels every client writes in: the main chat (`null`), `control` and `assignments`. */
val ROOM_CHAT_CHANNELS: List<String?> = listOf(null, CONTROL_CHANNEL, ASSIGNMENT_CHANNEL)

/** Every stream for these roots and channels, once each: the main chat and each named channel, under each root. */
fun chatStreamsOf(roots: Collection<EpochKeys>, channels: Collection<String?> = ROOM_CHAT_CHANNELS): List<ChatStream> {
    val out = LinkedHashMap<String, ChatStream>()
    for (root in roots) for (name in channels.distinct()) {
        val channel = deriveChatChannel(root.id, root.key, name)
        if (channel.id !in out) out[channel.id] = ChatStream(channel.id, channel.key)
    }
    return out.values.toList()
}

/** An envelope-2 event this device wrote, with the outer key that signed it. The caller zeroes [secretKey]. */
class OwnEnvelope2(val event: NostrEvent, val secretKey: ByteArray)

/**
 * The envelope-2 chat events among [events] that this device wrote, each with the outer key
 * that signed it, so the device can ask for its deletion (NIP-09 takes a deletion only from the
 * event's own author). See [ownEnvelope2Event] for what makes one this device's. Envelope-1
 * events are left out: the device key signed them, and is asked by author as before. Never
 * throws. Mirrors `ownEnvelope2Events` in src/chat.ts.
 */
fun ownEnvelope2Events(events: Collection<NostrEvent>, streams: Collection<ChatStream>, deviceSecretKey: ByteArray): List<OwnEnvelope2> {
    val device = Schnorr.publicKeyHex(deviceSecretKey)
    val byD = streams.associateBy { it.d.normaliseHex() }
    return events.mapNotNull { ownEnvelope2Of(it, byD, deviceSecretKey, device) }
}

/**
 * [event] as an envelope-2 chat event this device wrote, with the outer key that signed it, or
 * null. It is this device's when its stream (one of [streams]) opens it, its body names this
 * device, and the outer key derived from this device's key, the stream and the message id is
 * the event's author: nobody else can produce an event signed by that key, so the inner
 * signature need not be checked. The caller zeroes [OwnEnvelope2.secretKey]. Never throws.
 */
fun ownEnvelope2Event(event: NostrEvent, streams: Collection<ChatStream>, deviceSecretKey: ByteArray): OwnEnvelope2? =
    ownEnvelope2Of(event, streams.associateBy { it.d.normaliseHex() }, deviceSecretKey, Schnorr.publicKeyHex(deviceSecretKey))

private fun ownEnvelope2Of(event: NostrEvent, byD: Map<String, ChatStream>, deviceSecretKey: ByteArray, device: String): OwnEnvelope2? {
    var secretKey: ByteArray? = null
    try {
        if (event.kind != KIND_CHAT || event.pubkey.hexEquals(device)) return null
        val stream = event.tagValue("d")?.let { byD[it.normaliseHex()] } ?: return null
        val envelope = openChatEnvelope2(Json.parseToJsonElement(Nip44.decrypt(event.content, stream.key)).jsonObject) ?: return null
        val body = Json.parseToJsonElement(envelope.body).jsonObject
        val id = (body["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        val named = (body["device"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        if (!named.hexEquals(device)) return null
        val derived = chatOuterSecretKey(deviceSecretKey, stream.d, id)
        secretKey = derived
        if (!Schnorr.publicKeyHex(derived).hexEquals(event.pubkey)) return null
        secretKey = null
        return OwnEnvelope2(event, derived)
    } catch (_: Exception) {
        // Not ours, or not readable here: nothing to ask for.
        return null
    } finally {
        secretKey?.fill(0)
    }
}

/**
 * Whether [event] is this device's own chat event: signed by the device key (envelope 1), or an
 * envelope 2 that [ownEnvelope2Event] shows this device wrote, under one of [streams]. Every key
 * derived on the way is zeroed.
 */
internal fun isOwnChatEvent(event: NostrEvent, streams: Collection<ChatStream>, deviceSecretKey: ByteArray): Boolean {
    if (event.kind == KIND_CHAT && event.pubkey.hexEquals(Schnorr.publicKeyHex(deviceSecretKey))) return true
    val own = ownEnvelope2Event(event, streams, deviceSecretKey) ?: return false
    own.secretKey.fill(0)
    return true
}

/** The device's signature over this event's outer key, room, channel and time. */
private fun chatEnvelope2Signed(envelope: ChatEnvelope2, credentialRoomId: String, event: NostrEvent, device: String): Boolean {
    val d = event.tagValue("d") ?: return false
    return Schnorr.verify(envelope.sig.hexToBytes(), chatEnvelope2Digest(credentialRoomId, d, event.pubkey, event.createdAt, envelope.body), device.hexToBytes())
}

/**
 * Reads a chat line, or returns null. Like the roster decoder it never throws:
 * this runs on every event a relay hands us, including deliberate rubbish.
 *
 * Two envelopes are read. In envelope 1 the device signs the event. In envelope 2 a key made
 * for that one message signs it, and the device's own signature rides inside the ciphertext;
 * see [openChatEnvelope2] and [chatEnvelope2Digest]. Either way the credential must name the
 * device the message names, never the event's signer. Only envelope 1 is written yet.
 */
fun decodeChatEvent(
    event: NostrEvent,
    roomId: String,
    roomKey: ByteArray,
    now: Long,
    policy: RoomPolicy? = null,
    channel: String? = null,
    credentialRoomId: String = roomId,
    messageTimers: dev.forgesworn.kithmoot.protocol.RoomMessageTimers? = null,
): ChatMessage? = try {
    val address = deriveChatChannel(roomId,roomKey,channel)
    when {
        event.kind != KIND_CHAT -> null
        chatEventDeadline(event)?.let { it == 0L || it <= now } == true -> null
        event.tagValue("d")?.hexEquals(address.id) != true -> null
        !Events.verify(event) -> null
        else -> {
            val plaintext = Nip44.decrypt(event.content, address.key)
            val outer = Json.parseToJsonElement(plaintext).jsonObject
            val envelope2 = openChatEnvelope2(outer)
            val json = if (envelope2 != null) Json.parseToJsonElement(envelope2.body).jsonObject else outer
            val disappearsAt = if ("disappearsAt" in json) {
                val prim = json["disappearsAt"] as? JsonPrimitive
                val value = prim?.takeIf { !it.isString }?.content?.toLongOrNull()
                require(value != null)
                value
            } else null
            // This is a boundary: `participant` is a free-text JSON field
            // with nothing forcing lower case. Canonicalise it here, once,
            // same as `decodeRosterEvent` - see `normaliseHex`.
            val participant = json.getValue("participant").jsonPrimitive.content.normaliseHex()
            val device = json.getValue("device").jsonPrimitive.content.normaliseHex()
            val credential = NostrEvent.fromJson(json.getValue("credential").jsonObject)
            val id = json.getValue("id").jsonPrimitive.content
            val text = json.getValue("text").jsonPrimitive.content
            val body = if (LONG_TEXT_FIELD in json) {
                require(policy?.quiet != true)
                readLongText(json, channel, plaintext)
            } else text
            val sentAt = json.getValue("sentAt").jsonPrimitive.long
            // Order only, so one that is not an integer within sentAt's second is dropped and the message kept.
            val sentAtMs = (json["sentAtMs"] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toLongOrNull()
                ?.takeIf { Math.floorDiv(it, 1000L) == sentAt }
            val proof = (json["proof"] as? JsonObject)?.let { KindredProof.fromJson(it) }
            val reaction = json["reaction"]?.let(::parseReaction)
            val check = verifyDeviceCredential(credential, credentialRoomId, sentAt)
            // One statement per message, checked on the keys as they arrived:
            // a reaction, an edit, a retraction and an invitation each say one
            // thing about one other message, and a payload carrying two of
            // them, or one beside conversation it has no business carrying,
            // is refused whole. Mirrors `decodeChatEvent` in src/chat.ts.
            val rawAttachments = json["attachments"] as? kotlinx.serialization.json.JsonArray
            require(rawAttachments == null || rawAttachments.size <= 4)
            val attachments = rawAttachments?.mapNotNull(::parseAttachment).orEmpty()
            val rawArtwork = json["artwork"] as? JsonArray
            require(rawArtwork == null || rawArtwork.size <= MAX_CHAT_ARTWORK)
            val artwork = rawArtwork?.mapNotNull(::parseArtwork).orEmpty()
            val statements = listOf("reaction", "replaces", "retracts", "invite", "assignment", "roomLogo", "board", "poll").count { json.containsKey(it) }
            val conversationKeys = listOf("kind", "attachments", "artwork", "reply", "thread", "mentions")
            val hasStatementAlone = json.containsKey("reaction") || json.containsKey("retracts") || json.containsKey("invite") || json.containsKey("assignment") || json.containsKey("roomLogo") || json.containsKey("board") || json.containsKey("poll")
            val poll = parseChatPoll(json["poll"])
            val board = if (json.containsKey("board")) parseBoardPart(json["board"]) else null
            val roomLogo = if (json.containsKey("roomLogo")) roomLogoPayload(body, json["roomLogo"], channel) else null
            val assignment = (json["assignment"] as? JsonObject)?.let(NostrEvent::fromJson)
            val assignmentPayload = assignment?.let { assignmentPayload(it, credentialRoomId) }
            val invite = json["invite"]?.let(::parseInvite)
            val replaces = json["replaces"]?.let { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: "" }
            val retracts = json["retracts"]?.let { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: "" }
            val mentionsRaw = json["mentions"]
            val mentions = (mentionsRaw as? kotlinx.serialization.json.JsonArray)?.let(::normaliseMentions)?.takeIf { it.isNotEmpty() }
            val reserved = setOf("control", "assignments", "board", "boards", "minutes", "agents", "transcript")
            val validDisappearance = disappearsAt == null || (
                messageTimers != null &&
                    disappearsAt > sentAt &&
                    disappearsAt - sentAt <= 2_592_000L &&
                    sentAt == event.createdAt &&
                    chatEventDeadline(event) == disappearsAt &&
                    disappearsAt > now &&
                    (channel == null || channel.trim().lowercase() !in reserved) &&
                    artwork.isEmpty() && roomLogo == null && invite == null && poll == null && board == null && assignment == null
                )
            when {
                messageTimers != null && !messageTimers.accepts(credentialRoomId, sentAt, disappearsAt) -> null
                !validDisappearance -> null
                json.containsKey("poll") && (channel != null || poll == null || body != chatPollFallback(poll)) -> null
                json.containsKey("roomLogo") && roomLogo == null -> null
                // A board part outside the board channel, or out of shape, is not one to make the
                // best of: shown as conversation it would be noise. Mirrors src/chat.ts.
                json.containsKey("board") && (channel != ROOM_BOARD_CHANNEL || board == null) -> null
                json.containsKey("assignment") && (channel != ASSIGNMENT_CHANNEL || assignment == null || assignmentPayload == null || assignment.pubkey != participant || (assignmentPayload.device != null && assignmentPayload.device != device)) -> null
                statements > 1 -> null
                hasStatementAlone && conversationKeys.any { json.containsKey(it) } -> null
                json.containsKey("replaces") && listOf("kind", "reply", "thread").any { json.containsKey(it) } -> null
                json.containsKey("reaction") && reaction == null -> null
                json.containsKey("replaces") && !validMessageId(replaces) -> null
                json.containsKey("retracts") && !validMessageId(retracts) -> null
                json.containsKey("invite") && invite == null -> null
                mentionsRaw is kotlinx.serialization.json.JsonArray && mentionsRaw.size > MAX_MENTIONS -> null
                id.isEmpty() || id.length > 128 -> null
                text.isEmpty() || text.length > MAX_CHAT_TEXT_LENGTH -> null
                sentAt > now + MAX_CHAT_CLOCK_SKEW_SECONDS -> null
                check !is CredentialCheck.Valid -> null
                // The device that signed the message must be the device it names:
                // the event's own signer in envelope 1, the signature inside in
                // envelope 2 (over this event's outer key, room, channel and time,
                // with the same `sentAt` as the event).
                envelope2 == null && !device.hexEquals(event.pubkey) -> null
                envelope2 != null && (sentAt != event.createdAt || !chatEnvelope2Signed(envelope2, credentialRoomId, event, device)) -> null
                // And that credential must name that device and be signed by the
                // participant the message claims. Otherwise any member could put
                // words in anyone else's mouth.
                !check.device.hexEquals(device) -> null
                !check.participant.hexEquals(participant) -> null
                policy != null && !evaluateAccess(policy, participant, proof, sentAt, credentialRoomId).admitted -> null
                else -> ChatMessage(
                    id = id,
                    participant = participant,
                    device = device,
                    body = body,
                    sentAt = sentAt,
                    sentAtMs = sentAtMs,
                    name = dev.forgesworn.kithmoot.protocol.DisplayName.sanitise((json["name"] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content),
                    reaction = reaction,
                    // A reference that does not check out is dropped and the
                    // message stays, which is what an older client shows.
                    reply = parseMessageRef(json["reply"]),
                    thread = parseMessageRef(json["thread"]),
                    replaces = replaces,
                    retracts = retracts,
                    mentions = mentions,
                    invite = invite,
                    assignment = assignment,
                    attachments = attachments,
                    artwork = artwork,
                    roomLogo = roomLogo,
                    board = board,
                    poll = poll,
                    disappearsAt = disappearsAt,
                )
            }
        }
    }
} catch (_: Exception) {
    null
}
