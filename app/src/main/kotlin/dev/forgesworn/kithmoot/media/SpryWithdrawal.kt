package dev.forgesworn.kithmoot.media

import dev.forgesworn.kithmoot.protocol.SpryOffer
import dev.forgesworn.kithmoot.protocol.spryEndpoint
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

/*
 * Ending Spry sharing the node has not confirmed: the record, its codec, the
 * room's gates, settle() and the backoff. Pure Kotlin with no Android
 * dependency, so it can move into a plain JVM module unchanged. The store
 * (SpryWithdrawalStore.kt), the app-wide worker (SpryWithdrawals.kt) and the
 * room (SpryRoomAccess.kt) are the Android side.
 */

/** Old nodes' refusal texts, matched byte for byte, each at the one status it is sent with. */
internal enum class SpryLegacyRefusal(val text: String, val status: Int) {
    /** L1 */ APPROVAL_REQUIRED("Approval required.", 403),
    /** L2 */ NOT_PAIRED("Spry is no longer paired. Pair it again.", 403),
    /** L3 */ TOO_MANY_CALLS("Spry is already helping too many calls.", 429),
}

/** What a trusted refusal body said: a node's `code`, and which old text it
 *  matched. Never the text itself. */
internal data class SpryRefusal(val code: String?, val legacy: SpryLegacyRefusal?) {
    companion object {
        val NONE = SpryRefusal(null, null)
        private val CODE = Regex("^[a-z][a-z-]{0,39}$")
        /** At most this many bytes of an HTTPS refusal are read. */
        const val HTTPS_BODY_LIMIT = 512

        /** A body the node signed (`spry:`), or one read under the HTTPS rule. */
        fun of(status: Int, body: JsonObject?): SpryRefusal {
            if (body == null) return NONE
            val code = (body["code"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf(CODE::matches)
            val text = (body["error"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val legacy = SpryLegacyRefusal.entries.firstOrNull { it.text == text && it.status == status }
            return SpryRefusal(code, legacy)
        }

        /** An HTTPS refusal is trusted only with content type exactly
         *  `application/json` and at most [HTTPS_BODY_LIMIT] bytes; [bytes]
         *  holds what was read, up to one byte more. Anything else, such as a
         *  proxy's page, says nothing. */
        fun https(status: Int, contentType: String?, bytes: ByteArray?): SpryRefusal {
            if (contentType != "application/json" || bytes == null || bytes.size > HTTPS_BODY_LIMIT) return NONE
            val body = runCatching { Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? JsonObject }.getOrNull()
            return of(status, body)
        }
    }
}

internal const val SPRY_CODE_PAIRING_UNKNOWN = "pairing-unknown"
internal const val SPRY_CODE_GRANT_OTHER_PAIRING = "grant-other-pairing"
internal const val SPRY_CODE_GRANTS_FULL = "grants-full"

/** `/v1/grants`: the node holds no such pairing (a new node's code, or L2). */
internal fun SpryRequestException.notPaired(): Boolean =
    status == 403 && (code == SPRY_CODE_PAIRING_UNKNOWN || legacy == SpryLegacyRefusal.NOT_PAIRED)

/** `/v1/grants`: the node is full, and since renewal precedes the cap check, holds no grant for this scope. */
internal fun SpryRequestException.grantsFull(): Boolean =
    status == 429 && (code == SPRY_CODE_GRANTS_FULL || legacy == SpryLegacyRefusal.TOO_MANY_CALLS)

/** `/v1/pairings/remove-self`: the node holds no such pairing. Only here is L1 "none held". */
internal fun SpryRequestException.noPairingHeld(): Boolean =
    status == 403 && (code == SPRY_CODE_PAIRING_UNKNOWN || legacy == SpryLegacyRefusal.APPROVAL_REQUIRED)

internal enum class SpryWithdrawalReason(val wire: String) { STOP("stop"), LEAVE("leave") }

internal enum class SpryWithdrawalState(val wire: String) {
    /** Removal not yet confirmed; retried. */
    PENDING("pending"),
    /** An old `spry:` node sealed out every key KithMoot knew; removal retried daily. */
    WITHHELD("withheld"),
    /** Thirty days passed with the pairing still current: no more asking, but the room's gates stay. */
    EXPIRED("expired"),
}

internal const val SPRY_WITHDRAWAL_LIFETIME_MS = 30L * 24 * 60 * 60 * 1000
/** Live (pending and withheld) records; the next is refused, never evicted. */
internal const val SPRY_WITHDRAWAL_LIVE_CAP = 64
/** Expired records, the oldest dropped first. */
internal const val SPRY_WITHDRAWAL_EXPIRED_CAP = 256
internal const val SPRY_WITHDRAWAL_KEYS = 64
private val SPRY_WITHDRAWAL_BACKOFF_MS = longArrayOf(30_000, 60_000, 120_000, 300_000, 600_000)
private const val SPRY_WITHDRAWAL_PENDING_MS = 30L * 60 * 1000
internal const val SPRY_WITHDRAWAL_WITHHELD_MS = 24L * 60 * 60 * 1000

/**
 * One request to end sharing: per participant, room and pairing. Never
 * synced. [secret] is a copy of the pairing secret, so the record outlives a
 * change of pairing; [offer] the full saved offer from this pairing's own
 * `/v1/grants` answer, or null when there was none; [keys] (`spry:` only) the
 * room keys to seal out of an old node's grant. Times are epoch milliseconds.
 */
internal data class SpryWithdrawal(
    val participant: String,
    val room: String,
    val endpoint: String,
    val pairing: String,
    val secret: String?,
    val offer: SpryOffer?,
    val reason: SpryWithdrawalReason,
    val share: Boolean = false,
    val state: SpryWithdrawalState = SpryWithdrawalState.PENDING,
    val keys: List<String> = emptyList(),
    val revision: Long = 0,
    val createdAt: Long,
    val attempts: Int = 0,
    val nextAt: Long = 0,
) {
    val id: String get() = "$participant:$room:$pairing"
    val live: Boolean get() = state != SpryWithdrawalState.EXPIRED
    val expiresAt: Long get() = createdAt + SPRY_WITHDRAWAL_LIFETIME_MS
    fun inRoom(participant: String, room: String) = this.participant == participant && this.room == room
    /** At thirty days with its pairing still current: the secret and keys go, the gates stay. */
    fun expire() = copy(state = SpryWithdrawalState.EXPIRED, secret = null, keys = emptyList(), attempts = 0, nextAt = 0)
    override fun toString() = "SpryWithdrawal(redacted)"

    fun toJson(): JsonObject = buildJsonObject {
        put("v", 1); put("participant", participant); put("room", room); put("endpoint", endpoint); put("pairing", pairing)
        if (secret != null) put("secret", secret)
        // The node card is not needed to redeem or remove this device's own grant, and is checked fresh anyway.
        put("offer", offer?.copy(node = null, relayed = false)?.toJson() ?: JsonNull)
        put("reason", reason.wire); put("share", share); put("state", state.wire)
        put("keys", JsonArray(keys.map(::JsonPrimitive))); put("revision", revision)
        put("createdAt", createdAt); put("attempts", attempts); put("nextAt", nextAt)
    }

    companion object {
        private val HEX64 = Regex("^[0-9a-f]{64}$")
        private val TOKEN = Regex("^[A-Za-z0-9_-]{43}$")
        private const val MAX_SAFE_INTEGER = 9_007_199_254_740_991L

        fun parse(value: JsonElement?): SpryWithdrawal? = runCatching {
            val raw = value as JsonObject
            require(raw.getValue("v").jsonPrimitive.int == 1)
            fun text(name: String) = raw.getValue(name).jsonPrimitive.also { require(it.isString) }.content
            fun number(name: String) = raw.getValue(name).jsonPrimitive.also { require(!it.isString) }.long.also { require(it in 0..MAX_SAFE_INTEGER) }
            val endpoint = spryEndpoint(text("endpoint"))
            val state = SpryWithdrawalState.entries.single { it.wire == text("state") }
            val secret = (raw["secret"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val keys = raw.getValue("keys").jsonArray.map { it.jsonPrimitive.also { p -> require(p.isString) }.content }
            val offer = raw["offer"]?.takeIf { it !is JsonNull }?.let { element ->
                val expiresAt = element.jsonObject.getValue("expiresAt").jsonPrimitive.long
                // A recorded offer may be past its expiry; it is read as of just before it.
                requireNotNull(SpryOffer.parse(element, expiresAt - 1))
            }
            val record = SpryWithdrawal(
                participant = text("participant"), room = text("room"), endpoint = endpoint, pairing = text("pairing"),
                secret = secret, offer = offer, reason = SpryWithdrawalReason.entries.single { it.wire == text("reason") },
                share = raw.getValue("share").jsonPrimitive.boolean, state = state, keys = keys, revision = number("revision"),
                createdAt = number("createdAt"), attempts = number("attempts").toInt(), nextAt = number("nextAt"),
            )
            require(HEX64.matches(record.participant) && HEX64.matches(record.room) && TOKEN.matches(record.pairing))
            require(offer == null || offer.endpoint == endpoint && !offer.relayed)
            require(keys.size <= SPRY_WITHDRAWAL_KEYS && keys.all(HEX64::matches) && keys.distinct().size == keys.size)
            if (state == SpryWithdrawalState.EXPIRED) require(secret == null && keys.isEmpty())
            else require(secret != null && HEX64.matches(secret))
            if (state == SpryWithdrawalState.WITHHELD) require(keys.isEmpty())
            record
        }.getOrNull()

        /** The store's bytes. Unreadable bytes throw, since a lost record would lift a room's gates. */
        fun decode(bytes: ByteArray?): List<SpryWithdrawal> = book(bytes).records

        /** Every record, and every entry that did not parse, kept as it was and never overwritten. */
        fun book(bytes: ByteArray?): SpryWithdrawalBook {
            if (bytes == null) return SpryWithdrawalBook(emptyList(), emptyList())
            val raw = Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject
            require(raw.getValue("v").jsonPrimitive.int == 1)
            val records = mutableListOf<SpryWithdrawal>()
            val damaged = mutableListOf<JsonElement>()
            for (entry in raw.getValue("records").jsonArray) {
                val record = parse(entry)
                if (record == null) damaged += entry else if (records.none { it.id == record.id }) records += record
            }
            return SpryWithdrawalBook(records, damaged)
        }

        fun encode(records: List<SpryWithdrawal>, damaged: List<JsonElement> = emptyList()): ByteArray =
            buildJsonObject { put("v", 1); put("records", JsonArray(records.map { it.toJson() } + damaged)) }.toString().toByteArray(Charsets.UTF_8)
    }
}

/**
 * The store's contents: the records, and the entries that did not parse. A
 * damaged entry is kept as an expired record with no token would be: its
 * room, when it can still be read, is gated as an unreadable store would gate
 * it; when it cannot, every room is. It goes when share is turned on in its
 * readable room, or on a confirmed unpair or Forget of the current pairing,
 * or when the current pairing changes. It counts under the expired cap, never
 * the live one.
 */
internal data class SpryWithdrawalBook(val records: List<SpryWithdrawal>, val damaged: List<JsonElement>) {
    /** Whether a damaged entry may belong to this room. */
    fun damages(participant: String, room: String): Boolean = damaged.any { spryDamagedRoom(it).let { at -> at == null || at == participant to room } }
    /** Without the damaged entries of this readable room: share was turned on there. */
    fun withoutRoom(participant: String, room: String) = copy(damaged = damaged.filterNot { spryDamagedRoom(it) == participant to room })
}

/** A damaged entry's participant and room, when both can still be read. */
internal fun spryDamagedRoom(entry: JsonElement): Pair<String, String>? {
    fun text(name: String) = runCatching { (entry as JsonObject)[name]?.jsonPrimitive?.takeIf { it.isString }?.content }.getOrNull()
    val who = text("participant") ?: return null
    val where = text("room") ?: return null
    return who to where
}

/** The store already holds [SPRY_WITHDRAWAL_LIVE_CAP] live records: the new one is refused and sharing continues. */
internal class SpryWithdrawalFull : Exception("Too many unconfirmed requests to stop sharing.")

/** The records after adding or replacing [next]. A new live record past the cap is refused, never evicting another. */
internal fun spryWithdrawalAdmit(records: List<SpryWithdrawal>, next: SpryWithdrawal): List<SpryWithdrawal> {
    val others = records.filter { it.id != next.id }
    val replacing = records.any { it.id == next.id && it.live }
    if (next.live && !replacing && others.count { it.live } >= SPRY_WITHDRAWAL_LIVE_CAP) throw SpryWithdrawalFull()
    return spryWithdrawalCapExpired(others + next)
}

/** At most [cap] expired records, the oldest dropped first. */
internal fun spryWithdrawalCapExpired(records: List<SpryWithdrawal>, cap: Int = SPRY_WITHDRAWAL_EXPIRED_CAP): List<SpryWithdrawal> {
    val expired = records.filter { !it.live }
    if (expired.size <= cap) return records
    val dropped = expired.sortedBy { it.createdAt }.take(expired.size - maxOf(0, cap)).map { it.id }.toSet()
    return records.filter { it.id !in dropped }
}

/** When to ask again after [attempts] failures: 30 s, 1, 2, 5 and 10 minutes, then every 30 minutes; daily once withheld. */
internal fun spryWithdrawalBackoff(attempts: Int, state: SpryWithdrawalState): Long = when {
    state == SpryWithdrawalState.WITHHELD -> SPRY_WITHDRAWAL_WITHHELD_MS
    attempts < SPRY_WITHDRAWAL_BACKOFF_MS.size -> SPRY_WITHDRAWAL_BACKOFF_MS[maxOf(0, attempts)]
    else -> SPRY_WITHDRAWAL_PENDING_MS
}

/** The three requests settle() makes, each signed with the record's own pairing secret. */
internal interface SpryWithdrawalNode {
    /** `/v1/grants` for the record's room scope. */
    suspend fun grant(record: SpryWithdrawal): SpryOffer
    /** `/v1/grants/remove`; returns only on `removed: true`. */
    suspend fun remove(record: SpryWithdrawal, offer: SpryOffer)
    /** `/v1/grants/devices`. */
    suspend fun devices(record: SpryWithdrawal, offer: SpryOffer, change: SpryDevicesChange, revision: Long): SpryDevicesAnswer
}

internal sealed interface SpryWithdrawalOutcome {
    /** Confirmed: delete the record; [tokens] join the room's withdrawn tokens. */
    data class Settled(val tokens: Set<String>, val share: Boolean = false) : SpryWithdrawalOutcome
    /** Not confirmed; asked again later. [record] is as last written. */
    data class Waiting(val record: SpryWithdrawal) : SpryWithdrawalOutcome
    /** An old `spry:` node sealed out every key named. [enforced] as the node answered the seal. */
    data class Withheld(val record: SpryWithdrawal, val enforced: Boolean, val named: Int = 0) : SpryWithdrawalOutcome
    /** Thirty days have passed: the worker expires or deletes it. */
    data object Expired : SpryWithdrawalOutcome
    /** Deleted while it ran (Forget, unpair): nothing more. */
    data object Gone : SpryWithdrawalOutcome
}

private sealed interface SpryLearned {
    data class Token(val offer: SpryOffer) : SpryLearned
    data object None : SpryLearned
    data object Retry : SpryLearned
}

/**
 * One settle pass over [start], with one request at a time. [persist] writes
 * the record, and returns false when it no longer exists, which ends the
 * pass. [revisions] is an open room's registrar counter; without one, each
 * seal-out request takes `max(now, revision + 1)`. Never wrap this in a
 * timeout: an outer timeout would read as the node not answering.
 */
internal suspend fun spryWithdrawalSettle(
    start: SpryWithdrawal,
    node: SpryWithdrawalNode,
    now: () -> Long,
    revisions: (() -> Long)?,
    persist: suspend (SpryWithdrawal) -> Boolean,
): SpryWithdrawalOutcome {
    var record = start
    if (!record.live) return SpryWithdrawalOutcome.Gone
    if (now() >= record.expiresAt) return SpryWithdrawalOutcome.Expired
    val tokens = mutableSetOf<String>()

    suspend fun learn(): SpryLearned = try { SpryLearned.Token(node.grant(record)) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (refused: SpryRequestException) { if (refused.notPaired() || refused.grantsFull()) SpryLearned.None else SpryLearned.Retry }
        catch (_: Exception) { SpryLearned.Retry }

    suspend fun adopt(offer: SpryOffer): Boolean {
        record = record.copy(offer = offer)
        tokens += offer.token
        return persist(record)
    }

    var offer = record.offer ?: when (val learned = learn()) {
        is SpryLearned.Token -> { if (!adopt(learned.offer)) return SpryWithdrawalOutcome.Gone; learned.offer }
        SpryLearned.None -> return SpryWithdrawalOutcome.Settled(tokens)
        SpryLearned.Retry -> return SpryWithdrawalOutcome.Waiting(record)
    }
    tokens += offer.token
    var repeated = false
    while (true) {
        try {
            node.remove(record, offer)
            return SpryWithdrawalOutcome.Settled(tokens)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (refused: SpryRequestException) {
            if (refused.status == 403 && refused.code == SPRY_CODE_PAIRING_UNKNOWN) return SpryWithdrawalOutcome.Settled(tokens)
            // A grant-removal 403 is never "done": it may name another pairing's grant. Ask which grant is this pairing's.
            if (refused.status == 403 && (refused.code == SPRY_CODE_GRANT_OTHER_PAIRING || refused.code == null && refused.legacy == SpryLegacyRefusal.APPROVAL_REQUIRED)) {
                when (val learned = learn()) {
                    SpryLearned.None -> return SpryWithdrawalOutcome.Settled(tokens)
                    SpryLearned.Retry -> return SpryWithdrawalOutcome.Waiting(record)
                    is SpryLearned.Token -> {
                        if (learned.offer.token == offer.token || repeated) return SpryWithdrawalOutcome.Waiting(record)
                        if (!adopt(learned.offer)) return SpryWithdrawalOutcome.Gone
                        offer = learned.offer
                        repeated = true
                        continue
                    }
                }
            }
            // An old `spry:` node does not know a grant removal (404), or leaves it unanswered: seal its grant against
            // every key named. No answer may be a new node's passing failure, so only after a failed pass before this one.
            if (record.endpoint.startsWith("spry:") && record.state == SpryWithdrawalState.PENDING &&
                (refused.status == 404 || refused.status == 0 && record.attempts > 0))
                return sealOut(record, offer, now, revisions, node, persist)
            return SpryWithdrawalOutcome.Waiting(record)
        } catch (_: Exception) { return SpryWithdrawalOutcome.Waiting(record) }
    }
}

private suspend fun sealOut(
    start: SpryWithdrawal, offer: SpryOffer, now: () -> Long, revisions: (() -> Long)?,
    node: SpryWithdrawalNode, persist: suspend (SpryWithdrawal) -> Boolean,
): SpryWithdrawalOutcome {
    var record = start
    class Deleted : Exception()
    suspend fun send(change: SpryDevicesChange): SpryDevicesAnswer {
        var retried = false
        while (true) {
            // Each request takes the next revision, written before it is sent, so no replay reuses one.
            val revision = maxOf(revisions?.invoke() ?: now(), record.revision + 1)
            record = record.copy(revision = revision)
            if (!persist(record)) throw Deleted()
            try { return node.devices(record, offer, change, revision) }
            catch (refused: SpryRequestException) { if (refused.status == 409 && !retried) { retried = true; continue }; throw refused }
        }
    }
    val named = record.keys.size
    val answer = try {
        for (chunk in record.keys.chunked(SPRY_KEYS_PER_REQUEST)) send(SpryDevicesChange(remove = chunk))
        send(SpryDevicesChange(seal = true))
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Deleted) { return SpryWithdrawalOutcome.Gone }
    catch (_: Exception) { return SpryWithdrawalOutcome.Waiting(record) }
    record = record.copy(keys = emptyList(), state = SpryWithdrawalState.WITHHELD)
    if (!persist(record)) return SpryWithdrawalOutcome.Gone
    return SpryWithdrawalOutcome.Withheld(record, answer.enforced, named)
}

/**
 * The room's view of its records, pending, withheld or expired. While it has
 * any: no `/v1/grants` call; no publishing, registering or vouching on a
 * recorded token, nor any offer from the own endpoint when a record has no
 * token; a shared descriptor carrying a recorded token is ignored. The
 * recorded token is still redeemed for this device's own calls.
 * [unreadable] (the store could not be read) gates as a tokenless record on
 * [ownEndpoint] would: a withdrawn relay is never re-shared by mistake, and
 * other members' relays are untouched.
 */
internal class SpryRoomGate(
    val records: List<SpryWithdrawal>,
    val unreadable: Boolean = false,
    private val ownEndpoint: String? = null,
    /** This device's current pairing: only its records stop `/v1/grants`; other pairings' keep retrying with their own secret. */
    private val currentPairing: String? = null,
) {
    val active: Boolean get() = unreadable || records.isNotEmpty()
    /** Whether this pairing may ask `/v1/grants` here: never while one of its own records, or an unreadable one, waits. */
    fun mayRequestGrant(): Boolean = !unreadable && records.none { it.pairing == currentPairing }
    fun tokenBlocked(token: String): Boolean = records.any { it.offer?.token == token }
    /**
     * A tokenless record blocks its endpoint. One of another pairing (re-paired on the same node) never
     * blocks [ownToken], the current pairing's own grant; the current pairing's own tokenless records,
     * an unreadable store and damaged entries block the endpoint whatever the token.
     */
    fun endpointBlocked(endpoint: String, token: String? = null, ownToken: String? = null): Boolean =
        unreadable && endpoint == ownEndpoint || records.any { record ->
            record.offer == null && record.endpoint == endpoint && (record.pairing == currentPairing || ownToken == null || token != ownToken)
        }
    /** Never published, registered on, vouched on or taken from a shared descriptor. [ownToken]: see [endpointBlocked]. */
    fun blocks(offer: SpryOffer, ownToken: String? = null): Boolean = tokenBlocked(offer.token) || endpointBlocked(offer.endpoint, offer.token, ownToken)
    /** The token to keep redeeming: the newest record's. */
    fun recorded(): SpryOffer? = records.filter { it.offer != null && it.pairing == currentPairing }.maxByOrNull { it.createdAt }?.offer
    /** With a stop's record held in memory, before it is written (stop step 1). */
    operator fun plus(record: SpryWithdrawal) = SpryRoomGate(records.filter { it.id != record.id } + record, unreadable, ownEndpoint, currentPairing)
    /** The share row's note: pending first. */
    fun state(): SpryWithdrawalState? = records.map { it.state }.minByOrNull { it.ordinal }
}

/**
 * After [settled] records of a room were confirmed removed: share a fresh
 * grant only when one of them was marked `share` by turning share on while
 * it was pending. The stored choice is never asked: a stop whose choice save
 * failed, or was cut off by process death, would otherwise re-share.
 */
internal fun spryReshareAfterSettle(settled: Collection<SpryWithdrawalOutcome.Settled>): Boolean = settled.any { it.share }

/**
 * A stop or leave in a room: every live record there, whatever its pairing,
 * is marked `share:false`, as share-on marks every pending one `share:true`.
 * The share choice is the room's, so no record of another pairing can
 * re-share after a stop made with this one.
 */
internal fun spryStopMarks(records: List<SpryWithdrawal>): List<SpryWithdrawal> = records.filter { it.live && it.share }

/**
 * At room open, whether the share choice must be saved off again: a record
 * marked `share:false` means a stop or leave whose own choice save may not
 * have happened.
 */
internal fun spryChoiceMustBeOff(records: List<SpryWithdrawal>): Boolean = records.any { !it.share }

/** What turning share on does to a room's records. */
internal data class SpryShareOn(
    /** Pending: kept, marked `share`, so the room shares a fresh grant once it settles. */
    val marked: List<SpryWithdrawal>,
    /** Withheld or expired: deleted. */
    val deleted: List<SpryWithdrawal>,
    /** The recorded token to share again, when nothing pending is left and it is this pairing's. */
    val reshare: SpryOffer?,
)

/** Turning share on: the switch, or opening a room whose share resolves on while it holds a `leave` record. */
internal fun spryShareOn(records: List<SpryWithdrawal>, currentPairing: String?): SpryShareOn {
    val marked = records.filter { it.state == SpryWithdrawalState.PENDING }.map { it.copy(share = true) }
    val deleted = records.filter { it.state != SpryWithdrawalState.PENDING }
    val reshare = if (marked.isEmpty()) deleted.filter { it.pairing == currentPairing }.maxByOrNull { it.createdAt }?.offer else null
    return SpryShareOn(marked, deleted, reshare)
}

/**
 * The `leave` record for a room this device is leaving or forgetting, or null
 * when it did not share there. [entry] is the room's saved offer with its
 * stored pairing id. A closed room has no registrar or roster, so no keys.
 */
internal fun spryLeaveRecord(
    participant: String, room: String, endpoint: String, pairing: String, secret: String,
    sharedHere: Boolean, own: SpryOffer?, saved: SpryOffer?, savedPairing: String?, keys: List<String>, revision: Long, now: Long,
): SpryWithdrawal? = if (!sharedHere) null else SpryWithdrawal(
    participant = participant, room = room, endpoint = endpoint, pairing = pairing, secret = secret,
    offer = spryRecordableOffer(own, saved, savedPairing, pairing, endpoint), reason = SpryWithdrawalReason.LEAVE,
    keys = keys, revision = revision, createdAt = now, nextAt = now,
)

/**
 * The token a stop or leave may record: only one from this pairing's own
 * `/v1/grants` answer, [own] or the saved offer when its stored pairing id is
 * this pairing's. Never another member's offer, and never by endpoint alone.
 */
internal fun spryRecordableOffer(own: SpryOffer?, saved: SpryOffer?, savedPairing: String?, pairing: String, endpoint: String): SpryOffer? =
    own?.takeIf { it.endpoint == endpoint } ?: saved?.takeIf { savedPairing == pairing && it.endpoint == endpoint && !it.relayed }

/** The keys to seal out (`spry:` only): those registered plus the roster's, never this device's own, at most 64. */
internal fun spryWithdrawalKeys(endpoint: String, registered: Collection<String>, roster: Collection<String>, ownKey: String): List<String> =
    if (!endpoint.startsWith("spry:")) emptyList()
    else (registered + roster).filter { it != ownKey && Regex("^[0-9a-f]{64}$").matches(it) }.distinct().take(SPRY_WITHDRAWAL_KEYS)

/** The steps of a stop, in the only order that is safe. */
internal interface SpryStopSteps {
    /** 1. Stop publishing the token, in memory. */
    fun block()
    /** 2. Write the record durably. Throws [SpryWithdrawalFull] or a storage error. */
    suspend fun write()
    /** Undo step 1: the record could not be kept, so sharing continues. */
    fun unblock()
    /** 3. Save the share choice off. */
    suspend fun saveChoiceOff()
    /** 4. Move `own` into the `recorded` slot and reset the registrar. */
    fun moveOwn()
    /** 5. Wake the worker. */
    fun wake()
}

internal sealed interface SpryStopResult {
    data object Recorded : SpryStopResult
    data object Full : SpryStopResult
    data object Unsaved : SpryStopResult
}

/** Runs a stop's steps. Callers run it under NonCancellable: a stop cut short between steps would re-share. */
internal suspend fun spryStop(steps: SpryStopSteps): SpryStopResult {
    steps.block()
    try { steps.write() }
    catch (_: SpryWithdrawalFull) { steps.unblock(); return SpryStopResult.Full }
    catch (cancelled: CancellationException) { steps.unblock(); throw cancelled }
    catch (_: Exception) { steps.unblock(); return SpryStopResult.Unsaved }
    // A failed save leaves the choice on, but the record says share:false; that, never the stored choice, decides re-sharing.
    try { steps.saveChoiceOff() } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { /* Saved off again at the next room open. */ }
    steps.moveOwn()
    steps.wake()
    return SpryStopResult.Recorded
}

/** Which pairing a message's remedy names. */
internal enum class SpryPairingKind { HAND, BUILT_IN }

/** The withdrawal wording, verbatim on both platforms ("on this phone" where the web says "in this browser"). */
internal object SpryWithdrawalWords {
    const val R1 = "Unpairing Spry ends access in every room, your own calls included."
    const val R2 = "Removing your built-in relay ends access in every room, your own calls included."
    fun remedy(kind: SpryPairingKind) = if (kind == SpryPairingKind.BUILT_IN) R2 else R1

    const val S1 = "Your call relay is no longer shared in this room from this device. Anyone using it loses it within five minutes, " +
        "unless another of your devices still shares it here."
    fun s2(kind: SpryPairingKind) = "You have stopped sharing your call relay here, but Spry has not yet confirmed that access already given has ended. " +
        "Until it does, people in this room who have it can keep using it. KithMoot asks again while the app is open, for up to 30 days, then stops. " + remedy(kind)
    const val S3 = "You have stopped sharing your call relay here. Spry removed every device KithMoot knew of. " +
        "Any other device that has it may keep using it until Spry is updated and confirms. KithMoot asks again daily for up to 30 days."
    fun s4(kind: SpryPairingKind) = s2(kind)
    const val S5 = "Waiting for Spry to confirm. People in this room who had your relay can still use it."
    const val S6 = "Not offered here. People in this room who had your relay may still use it."
    fun s7(kind: SpryPairingKind) = "KithMoot is already waiting for Spry to confirm 64 requests to stop sharing, so your call relay is still shared here. " + remedy(kind)
    fun s8(kind: SpryPairingKind) = "You left, but KithMoot could not keep a request to stop sharing your call relay there. " +
        "People in that room who have it can keep using it. " + remedy(kind)
    const val S9 = "Spry unpaired. Existing relay access expires within five minutes."
    const val S10 = "Spry no longer had this pairing, so it is removed here."
    /** After S9 or S10, when the account's copy could not be cleared: the sync keeps the removal and sends it when the account next connects. */
    const val UNPAIRED_UNSYNCED = "Spry unpaired, but your other devices could not be told yet. They will stop when they next try it. " +
        "KithMoot tells them when your account next connects."
    /** Unpair here with a pairing that could not be read: removed on this phone, the node never asked. */
    const val UNREADABLE_REMOVED = "The Spry pairing on this phone could not be read, so it is removed here, but Spry was not told. " +
        "Until you remove this phone's pairing in Spry, people in rooms where you shared it may keep using it."
    /** Unpair here with no pairing kept for this account. */
    const val NOT_PAIRED_HERE = "No Spry pairing is kept on this phone for this account, so there was nothing to unpair."
    /** Forget failed before anything changed on this phone. */
    const val FORGET_UNSYNCED = "Your Nostr account could not be updated, so nothing has been forgotten yet. " +
        "If the update goes through later, your other devices and this phone may forget the pairing then. Check your signer and relays, then try again."
    /** Forget's account copy was cleared, but this phone's pairing could not be removed. */
    const val FORGET_LOCAL_FAILED = "Your other devices will forget Spry, but this phone could not remove its pairing. Try again."
    const val S11 = "Spry could not be reached, so the pairing is kept. Try again when connected. If the node is gone for good, you can forget it without telling Spry."
    const val S12 = "This revokes this pairing for every device that loaded it from your Nostr account. Once Spry confirms, existing call access ends within five minutes."
    const val S13 = "Spry is not told. Until the pairing is removed on the node, it may keep it, and people in rooms where you shared this relay may keep using it. " +
        "KithMoot stops asking it to end sharing you turned off."
    const val S14 = "Your other devices forget it too."
    const val FORGET_HERE = "Forget on this phone"
    const val FORGET_ALL = "Forget on all your devices"
    /** Not in the shared table: the record could not be written for a reason other than the cap. */
    const val UNSAVED = "KithMoot could not keep a request to stop sharing, so your call relay is still shared here. Try again."

    /** What a stop says once its first settle pass has run. */
    fun afterStop(outcome: SpryWithdrawalOutcome?, kind: SpryPairingKind): String = when (outcome) {
        is SpryWithdrawalOutcome.Settled -> S1
        // S3 names the devices removed: only when some were.
        is SpryWithdrawalOutcome.Withheld -> if (outcome.enforced && outcome.named > 0) S3 else s4(kind)
        else -> s2(kind)
    }

    /** The share row's note for the room's records. */
    fun shareNote(state: SpryWithdrawalState?): String? = when (state) {
        SpryWithdrawalState.PENDING -> S5
        SpryWithdrawalState.WITHHELD, SpryWithdrawalState.EXPIRED -> S6
        null -> null
    }
}
