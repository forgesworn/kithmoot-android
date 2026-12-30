package dev.forgesworn.kithmoot.protocol

import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.Nip44
import dev.forgesworn.kithmoot.crypto.hexEquals
import dev.forgesworn.kithmoot.crypto.normaliseHex
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

/** A roster entry: who is here, on what device, publishing what. */
const val KIND_ROSTER: Int = 20461

/**
 * How far ahead of our own clock a roster timestamp may be stamped.
 *
 * [RosterEntry.updatedAt] decides which of two entries for one device wins, and
 * a singular-role claim time decides which of a participant's devices holds the
 * microphone. Both are chosen by the device that publishes them, so a device
 * stamping the year 3000 pins itself into the roster for good and locks the mic
 * against its owner's other devices - neither can ever be superseded by a
 * genuine later value. The bound has to be loose enough that real clocks, which
 * disagree by seconds, are not refused.
 */
const val MAX_FUTURE_SKEW_SECONDS: Long = 60

/**
 * The call a device is on, when it is on one.
 *
 * A call is a thing people start, join, drop out of and rejoin, and until
 * this field existed there was no such thing on the wire: "a call is on"
 * meant "this device has a track", so nobody could start one for others to
 * join, and a device with everything switched off looked exactly like one
 * that was not on the call at all.
 *
 * It rides presence rather than a kind of its own. Presence is already
 * ephemeral, encrypted to the room key and refreshed on the heartbeat, which
 * is what a live call needs and nothing a relay should keep. So "a call is on
 * in this room" is "a present device says it is on one", who is on it is read
 * off the roster, and it ends when the last of them stops saying so.
 *
 * [id] is random, chosen by whoever started it and carried by everybody who
 * joins, so two calls started at once in one room are visibly two. [since] is
 * when THIS device joined. Mirrors the web client's `CallMembership`
 * (`src/types.ts`).
 */
data class CallMembership(val id: String, val since: Long) {

    fun toJson(): JsonObject = buildJsonObject {
        put("id", id)
        put("since", since)
    }

    companion object {
        private val ID = Regex("^[0-9a-fA-F]{32}$")

        /**
         * A membership as another implementation wrote it, or null.
         *
         * A call id is opaque to everything that reads it, but it is also a
         * string somebody else chose, so it is held to 32 hex characters and
         * nothing else, and a time to a whole non-negative number of seconds.
         * Malformed is dropped rather than carried: an entry with rubbish in
         * `call` is still that device's presence, and the rest of it is fine.
         * Matches `sanitiseCallMembership` in the web client's `roster.ts`.
         */
        fun sanitise(value: JsonElement?): CallMembership? {
            val json = value as? JsonObject ?: return null
            val id = (json["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            if (!ID.matches(id)) return null
            val since = (json["since"] as? JsonPrimitive)
                ?.takeIf { !it.isString }
                ?.content
                ?.toDoubleOrNull()
                ?.takeIf { it.isFinite() && it >= 0 }
                ?: return null
            return CallMembership(id.lowercase(), kotlin.math.floor(since).toLong())
        }
    }
}

/** One published media track, attributed to a participant rather than a device. */
data class TrackRef(
    val trackId: String,
    val role: String,
    /**
     * The device muted this track itself: `track.enabled = false` at the
     * source, not a listener's own volume choice.
     *
     * Only the literal `true` is the claim - ask `muted == true`, never
     * `muted != null`. Null is absence, which is what an unmuted advert
     * carries, so the wire stays byte-identical for a client that has never
     * heard of the field.
     *
     * `false` exists as a distinct value only because another implementation
     * may write it, and this type has to be able to carry a published entry
     * back out unchanged. [decodeRosterEvent] drops it to null on the way in,
     * so nothing downstream ever sees it. Mirrors the web client's
     * `TrackAdvert.muted`.
     */
    val muted: Boolean? = null,
)

/**
 * One device's presence in a room, carrying the credential that proves it may
 * speak for its participant, so any member can check it without asking a server.
 */
data class RosterEntry(
    val participant: String,
    val device: String,
    val credential: NostrEvent,
    /**
     * What this person would like to be called.
     *
     * Self-asserted, always: anybody can type anything, and nothing here or
     * anywhere else checks it. It is a label on a pubkey, never a substitute
     * for one - `DisplayName.sanitise` bounds what it can look like, and
     * every renderer is required to show a short pubkey beside it so two
     * people called "Robin" stay apart and an impersonation is visible.
     *
     * Null when nobody typed one, which keeps the wire byte-identical for
     * anyone who does not use this at all.
     */
    val name: String? = null,
    val tracks: List<TrackRef> = emptyList(),
    val claims: Map<String, Long> = emptyMap(),
    val updatedAt: Long,
    val proof: KindredProof? = null,
    /**
     * True when this entry is not an arrival: an answer to somebody else's
     * arrival, or a farewell. Neither provokes an answer, which is what stops
     * the room talking to itself for ever. Absent on a first announcement.
     */
    /**
     * True when this device is an automated participant: an agent that acts
     * for a person, or for itself, and is in the room to read, write and
     * listen rather than to be looked at.
     *
     * Self-declared, and a claim like every other field here - nothing stops
     * a person's client saying it and nothing stops an agent not saying it.
     * What it is FOR is consent: a member may choose not to send its media to
     * anything that says it is an agent, and a room may show which of its
     * members are people. An agent that hides the flag receives media it was
     * not meant to have, which is the same betrayal as a person recording a
     * call, and no protocol prevents either. Absent on every entry that is
     * not one, so the wire is byte-identical for a client that has never
     * heard of agents.
     */
    val agent: Boolean = false,
    /** Optional self-declared file types and byte ceiling an agent can process. Dropped unless [agent] is true. */
    val fileCapabilities: AgentFileCapabilities? = null,
    val reply: Boolean = false,
    /**
     * True on the last entry a device publishes: it has left the room.
     *
     * Departure is a stated fact rather than a guess from an empty track list,
     * because a device with everything switched off looks exactly like one on
     * its way out and only one of them should vanish. A receiver drops the
     * device at once instead of waiting out the presence timeout. Only a JSON
     * `true` is a farewell; anything else is an ordinary entry. Absent on
     * every entry that is not one, so the wire stays byte-identical.
     */
    val left: Boolean = false,
    /**
     * This device speaks fixed slots, reliable signalling and pair health
     * (`docs/protocol.md` "Profile 2 additions"). Absent means profile 1.
     * Only the exact number `2` counts - anything else is treated as absent.
     */
    val callProfile: Int? = null,
    /**
     * This device's Spry signing key for this room: the x-only public key of
     * [SpryKey.secret] of its device key, 64 lowercase hex. A claim like
     * [callProfile]: a malformed value is dropped, never the entry. A paired
     * member's app registers it with its Spry node so the room's relay grant
     * can be sealed to admitted devices. Absent on clients before the field.
     */
    val spryKey: String? = null,
    /** 2 explains capture details, 3 authority warnings, 4 participant warnings. */
    val recordingProfile: Int? = null,
    val liveRecording: LiveRecordingState? = null,
    /**
     * Page-session id: 8 lower-case hex, random per page session. Lets a
     * reader tell a second tab of the same device key apart from an
     * overwrite of the first (H3, `docs/protocol.md`). Absent means unknown,
     * treated as today.
     */
    val sid: String? = null,
    /**
     * This device is on a call, since when. See [CallMembership].
     *
     * Absent on every entry that is not on a call, and on a farewell, so the
     * wire stays byte-identical for a client that has never heard of calls.
     */
    val call: CallMembership? = null,
    /** Random for each uninterrupted attendance on this device. Broadcast
     * consent belongs to this attendance, even when rejoining the same call. */
    val callJoin: String? = null,
    val callAway: Boolean = false,
    val callDeclined: String? = null,
    val fleetwing: Int? = null,
    val pqSeal: String? = null,
    /** Ready to meet another device's requirement for this call join. */
    val fleetwingReady: Int? = null,
) {
    fun toJson(): JsonObject = buildJsonObject {
        put("participant", participant)
        put("device", device)
        put("credential", credential.toJson())
        // Sanitised on the way out as well as on the way in. Out, so this
        // client never publishes something another has to defuse; in (see
        // `fromJson`), because no other client is obliged to have bothered.
        DisplayName.sanitise(name)?.let { put("name", it) }
        proof?.let { put("proof", it.toJson()) }
        put(
            "tracks",
            buildJsonArray {
                for (track in tracks) {
                    add(
                        buildJsonObject {
                            put("trackId", track.trackId)
                            put("role", track.role)
                            track.muted?.let { put("muted", it) }
                        },
                    )
                }
            },
        )
        put("claims", buildJsonObject { for ((role, since) in claims) put(role, since) })
        put("updatedAt", updatedAt)
        if (reply) put("reply", true)
        if (agent) {
            put("agent", true)
            fileCapabilities?.let { put("fileCapabilities", it.toJson()) }
        }
        if (left) put("left", true)
        if (callProfile != null) put("callProfile", callProfile)
        if (callProfile == 2 && call != null && !left && sanitiseCallJoin(callJoin) != null && fleetwing == 1) put("fleetwing", 1)
        if (callProfile == 2 && call != null && !left && sanitiseCallJoin(callJoin) != null && fleetwingReady == 1) put("fleetwingReady", 1)
        SpryKey.sanitise(spryKey)?.let { put("spryKey", it) }
        if (recordingProfile in listOf(2, 3, 4)) put("recordingProfile", recordingProfile)
        if (recordingProfile in listOf(3, 4)) liveRecording?.let { put("liveRecording", it.toJson()) }
        if (sid != null) put("sid", sid)
        if (call != null) put("call", call.toJson())
        if (call != null && !left) sanitiseCallJoin(callJoin)?.let { put("callJoin", it) }
        if (call != null && !left && callAway) put("callAway", true)
        if (!left) sanitiseCallJoin(callDeclined)?.let { put("callDeclined", it) }
        val validPq = verifiedPqSealEk(pqSeal, credential, allowUncommitted = credentialPqSeal(credential) == null)
        if (validPq != null) put("pqSeal", base64UrlEncode(validPq))
    }

    companion object {
        fun fromJson(json: JsonObject): RosterEntry {
            val call = CallMembership.sanitise(json["call"])
            val left = json["left"].isHonestTrue()
            val isAgent = json["agent"].isHonestTrue()
            return RosterEntry(
                participant = json.getValue("participant").jsonPrimitive.content,
                device = json.getValue("device").jsonPrimitive.content,
                credential = NostrEvent.fromJson(json.getValue("credential").jsonObject),
                proof = (json["proof"] as? JsonObject)?.let { KindredProof.fromJson(it) },
                tracks = (json["tracks"] as? JsonArray).orEmptyArray().map {
                    val track = it.jsonObject
                    TrackRef(
                        trackId = track.getValue("trackId").jsonPrimitive.content,
                        role = track.getValue("role").jsonPrimitive.content,
                        // Preserved as written, so a published entry re-encodes
                        // to the same bytes. It is `decodeRosterEvent` that
                        // decides a non-`true` value is not a mute claim.
                        muted = (track["muted"] as? JsonPrimitive)
                            ?.takeIf { !it.isString }
                            ?.content
                            ?.toBooleanStrictOrNull(),
                    )
                },
                claims = (json["claims"] as? JsonObject)?.mapValues { it.value.jsonPrimitive.long }.orEmpty(),
                name = DisplayName.sanitise((json["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content),
                updatedAt = json.getValue("updatedAt").jsonPrimitive.long,
                reply = json["reply"].isHonestTrue(),
                // Only an honest `true` declares an agent, for the same reason
                // only an honest `true` is a farewell: the flag decides what a
                // member sends this device, so a looser client's `1` or `"yes"`
                // is a person.
                agent = isAgent,
                fileCapabilities = if (isAgent) sanitiseAgentFileCapabilities(json["fileCapabilities"]) else null,
                left = left,
                // Only the exact number 2 is the profile claim - anything else
                // (a string, a float, a future 3) is treated as absent rather
                // than guessed at.
                callProfile = (json["callProfile"] as? JsonPrimitive)
                    ?.takeIf { !it.isString }
                    ?.content
                    ?.toIntOrNull()
                    ?.takeIf { it == 2 },
                // A curve point in 64 hex, or nothing: a malformed claim costs the
                // claim, never the entry, as for the call profile.
                spryKey = SpryKey.sanitise(json["spryKey"]),
                sid = (json["sid"] as? JsonPrimitive)?.takeIf { it.isString }?.content,
                recordingProfile = (json["recordingProfile"] as? JsonPrimitive)
                    ?.takeIf { !it.isString }?.doubleOrNull?.takeIf { it == 2.0 || it == 3.0 || it == 4.0 }?.toInt(),
                liveRecording = if ((json["recordingProfile"] as? JsonPrimitive)
                    ?.takeIf { !it.isString }?.doubleOrNull in listOf(3.0, 4.0)) LiveRecordingState.fromJson(json["liveRecording"]) else null,
                // Sanitised on the way in, as the web client does: only a
                // well-formed membership counts, and a malformed one is dropped
                // rather than carried around as a value nothing can read.
                fleetwing = 1.takeIf {
                    !left && call != null && json["callProfile"] == JsonPrimitive(2) && json["fleetwing"] == JsonPrimitive(1) &&
                        sanitiseCallJoin((json["callJoin"] as? JsonPrimitive)?.takeIf { it.isString }?.content) != null
                },
                fleetwingReady = 1.takeIf {
                    !left && call != null && json["callProfile"] == JsonPrimitive(2) && json["fleetwingReady"] == JsonPrimitive(1) &&
                        sanitiseCallJoin((json["callJoin"] as? JsonPrimitive)?.takeIf { it.isString }?.content) != null
                },
                call = call,
                callAway = call != null && !left && json["callAway"].isHonestTrue(),
                callDeclined = if (!left) sanitiseCallJoin(
                    (json["callDeclined"] as? JsonPrimitive)?.takeIf { it.isString }?.content,
                ) else null,
                callJoin = if (call != null && !left) sanitiseCallJoin(
                    (json["callJoin"] as? JsonPrimitive)?.takeIf { it.isString }?.content,
                ) else null,
                pqSeal = (json["pqSeal"] as? JsonPrimitive)?.takeIf { it.isString }?.content,
            )
        }

        private val CALL_JOIN = Regex("[0-9a-f]{32}")
        private fun sanitiseCallJoin(value: String?): String? = value?.takeIf(CALL_JOIN::matches)

        /** A JSON `true` and nothing else: not `"true"`, not `1`, not `"yes"`. */
        internal fun JsonElement?.isHonestTrue(): Boolean =
            this is JsonPrimitive && !isString && content == "true"
    }
}

private fun JsonArray?.orEmptyArray(): List<kotlinx.serialization.json.JsonElement> = this ?: emptyList()

/**
 * Publishes a roster entry, encrypted to the **room key** and signed by the
 * device key.
 *
 * Encrypting to the room rather than gift-wrapping per member is what keeps a
 * 21-person room flat: one event, published once, that every member can read.
 * The relay sees an opaque blob tagged with an opaque room id.
 */
fun encodeRosterEvent(
    entry: RosterEntry,
    roomId: String,
    roomKey: ByteArray,
    deviceSecretKey: ByteArray,
    nonce: ByteArray = Entropy.bytes(32),
    auxRand: ByteArray = Entropy.bytes(32),
    /** A conference room's end; see [withRoomExpiration]. */
    roomEnds: Long? = null,
): NostrEvent = Events.sign(
    secretKey = deviceSecretKey,
    kind = KIND_ROSTER,
    createdAt = entry.updatedAt,
    tags = withRoomExpiration(listOf(listOf("d", roomId)), roomEnds),
    content = Nip44.encrypt(entry.toJson().toString(), roomKey, nonce),
    auxRand = auxRand,
)

/**
 * Reads a roster entry, verifying everything about it, and **returns null on
 * any failure rather than throwing**.
 *
 * That is not defensive habit: this runs inside a relay subscription callback,
 * where one malformed event from one hostile publisher would otherwise unwind
 * the subscription and take the whole room down with it. A bad event is simply
 * not a roster entry.
 */
fun decodeRosterEvent(
    event: NostrEvent,
    roomId: String,
    roomKey: ByteArray,
    now: Long,
    credentialRoomId: String = roomId,
): RosterEntry? = try {
    when {
        event.kind != KIND_ROSTER -> null
        event.tagValue("d")?.hexEquals(roomId) != true -> null
        !Events.verify(event) -> null
        else -> {
            val decoded = RosterEntry.fromJson(
                kotlinx.serialization.json.Json
                    .parseToJsonElement(Nip44.decrypt(event.content, roomKey))
                    .jsonObject,
            )
            // This is the boundary: a roster entry's device/participant
            // fields are attacker- or other-implementation-controlled JSON,
            // with nothing on the wire forcing lower case. Canonicalise
            // them here, once, so every later comparison downstream -
            // `PeerLink`'s politeness tiebreak, `RoleArbiter`'s device
            // tiebreak, every map/set keyed on a device or participant
            // string - is correct by construction. See `normaliseHex`.
            val entry = decoded.copy(
                device = decoded.device.normaliseHex(),
                participant = decoded.participant.normaliseHex(),
                // Only the literal `true` is a mute claim, for the same reason
                // only an honest `true` is a farewell: it decides what the room
                // shows about a person, so a looser client's `false` is not one
                // and is dropped here rather than carried around as a value
                // that means the same as absence.
                tracks = decoded.tracks.map { if (it.muted == true) it else it.copy(muted = null) },
            )
            // The device that signed must be the device the entry names, or a
            // room member could republish someone else's presence. Hex
            // identifiers compared case-insensitively throughout - see
            // `vectors/README.md`.
            val credential = verifyDeviceCredential(entry.credential, credentialRoomId, now)
            // A timestamp beyond clock skew is a pin, not a clock - see
            // [MAX_FUTURE_SKEW_SECONDS]. The entry goes; a claim only costs
            // the claim, because a device with one bad claim is still in the
            // room.
            val horizon = now + MAX_FUTURE_SKEW_SECONDS
            when {
                !entry.device.hexEquals(event.pubkey) -> null
                credential !is CredentialCheck.Valid -> null
                !credential.device.hexEquals(entry.device) -> null
                !credential.participant.hexEquals(entry.participant) -> null
                entry.updatedAt > horizon -> null
                else -> {
                    val validPq = entry.pqSeal?.let { verifiedPqSealEk(it, entry.credential) }?.let(::base64UrlEncode)
                    entry.copy(claims = entry.claims.filterValues { it <= horizon }, pqSeal = validPq)
                }
            }
        }
    }
} catch (_: Exception) {
    null
}
