package dev.forgesworn.kithmoot.account

import dev.forgesworn.kithmoot.protocol.Events
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.protocol.dmRelayListTags
import dev.forgesworn.kithmoot.protocol.latestDmRelayList
import dev.forgesworn.kithmoot.relay.RelayChoice
import dev.forgesworn.kithmoot.relay.RelaySelection
import dev.forgesworn.kithmoot.relay.StoredEvidence
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * What a read of one of the account's own replaceable lists (kind 0, 10002, 10050) established.
 *
 * - [Found]: a valid, signature-checked event by the account; the newest wins.
 * - [Absent]: at least two relays answered EOSE with nothing, and none timed out or errored.
 *   A relay that sent CLOSED (auth-required, restricted) counts as neither.
 * - [Unknown]: anything else. Unknown never signs, publishes or offers an empty base.
 */
sealed interface ListLookup {
    data class Found(val event: NostrEvent) : ListLookup
    data object Absent : ListLookup
    data class Unknown(val reason: String) : ListLookup
}

/** Newest first, lowest id on a tie, as every other reader of these lists orders them. */
private val newestFirst = compareByDescending<NostrEvent> { it.createdAt }.thenBy { it.id }

fun classifyList(kind: Int, author: String, now: Long, evidence: StoredEvidence): ListLookup {
    val valid = evidence.events.filter { it.kind == kind && it.pubkey.equals(author, ignoreCase = true) && Events.verify(it) }
    val usable = valid.filter { it.createdAt <= now + 60 }.sortedWith(newestFirst)
    usable.firstOrNull()?.let { return ListLookup.Found(it) }
    // A signed list that is only dated in the future is not an empty account: leave it alone.
    if (valid.isNotEmpty()) return ListLookup.Unknown("the only list found is dated in the future")
    if (evidence.answered.size < 2) return ListLookup.Unknown("fewer than two relays answered")
    if (evidence.failed.isNotEmpty()) return ListLookup.Unknown("a relay did not answer in time")
    return ListLookup.Absent
}

// ---------------------------------------------------------------- relay list (kind 10002)

/** The account's published kind 10002 as found, for showing and for carrying its other tags. */
data class PublishedRelayList(val eventId: String, val createdAt: Long, val relays: List<String>, val otherTags: List<List<String>>)

fun publishedRelayList(event: NostrEvent): PublishedRelayList {
    val named = event.tags.filter { it.size >= 2 && it[0] == "r" && it[1].isNotBlank() }
    return PublishedRelayList(event.id, event.createdAt,
        named.map { tag -> tag[1] + (tag.getOrNull(2)?.takeIf { it == "read" || it == "write" }?.let { " ($it only)" } ?: "") }.distinct(),
        event.tags.filter { it.firstOrNull() != "r" })
}

/** Where the Settings > Relays > Publish check stands; the dialog opens only on [Ready]. */
sealed interface RelayListCheck {
    data object Idle : RelayListCheck
    data object Checking : RelayListCheck
    data object Failed : RelayListCheck
    /** [published] is null when the account has none (confirmed absent). */
    data class Ready(val published: PublishedRelayList?) : RelayListCheck
}

/** The tags of the list to publish: exactly the device's relay choices as `r` tags, then every
 *  tag of the published list that is not an `r` tag, untouched and in order. */
fun mergedRelayListTags(choices: List<RelayChoice>, published: PublishedRelayList?): List<List<String>> =
    RelaySelection.tags(choices) + published?.otherTags.orEmpty()

sealed interface RelayListOutcome {
    data class Published(val event: NostrEvent) : RelayListOutcome
    /** The published list could not be checked; nothing was signed or sent. */
    data object Unchecked : RelayListOutcome
    /** The published list is not the one the person confirmed; nothing was signed or sent. */
    data object Changed : RelayListOutcome
    data object NotAccepted : RelayListOutcome
}

/**
 * Publishes the device's relay choices as the account's kind 10002, only after looking at what is
 * published now. [confirmed] is what the person was shown (null for none). Unknown, or a list that
 * is not the confirmed one, signs and sends nothing. [pending] is an earlier signed event that was
 * never confirmed: it is sent again, not re-signed, while it is still the right event.
 */
suspend fun publishRelayList(
    choices: List<RelayChoice>, confirmed: PublishedRelayList?, pending: NostrEvent?, now: () -> Long,
    lookup: suspend () -> ListLookup,
    sign: suspend (tags: List<List<String>>, at: Long) -> NostrEvent,
    remember: (NostrEvent) -> Unit,
    send: suspend (NostrEvent) -> Boolean,
): RelayListOutcome {
    val current = when (val found = lookup()) {
        is ListLookup.Unknown -> return RelayListOutcome.Unchecked
        ListLookup.Absent -> { if (confirmed != null) return RelayListOutcome.Changed; null }
        is ListLookup.Found -> {
            if (found.event.id != confirmed?.eventId && found.event.id != pending?.id) return RelayListOutcome.Changed
            publishedRelayList(found.event)
        }
    }
    val tags = mergedRelayListTags(choices, current)
    val event = pending?.takeIf { it.tags == tags } ?: sign(tags, maxOf(now(), (current?.createdAt ?: 0) + 1))
    remember(event)
    return if (send(event)) RelayListOutcome.Published(event) else RelayListOutcome.NotAccepted
}

// ---------------------------------------------------------------- DM relays (kind 10050)

/** What the Nostr inbox relays page may show: a list (possibly confirmed empty) or a failed lookup. */
sealed interface DmRelayLoad {
    /** [otherTags] are the found list's tags that are not `relay` tags, kept when it is replaced. */
    data class Loaded(val relays: List<String>, val otherTags: List<List<String>>, val createdAt: Long) : DmRelayLoad
    data object Failed : DmRelayLoad
}

fun dmRelayLoad(lookup: ListLookup): DmRelayLoad = when (lookup) {
    is ListLookup.Unknown -> DmRelayLoad.Failed
    ListLookup.Absent -> DmRelayLoad.Loaded(emptyList(), emptyList(), 0)
    is ListLookup.Found -> DmRelayLoad.Loaded(latestDmRelayList(listOf(lookup.event), lookup.event.pubkey),
        lookup.event.tags.filter { it.firstOrNull() != "relay" }, lookup.event.createdAt)
}

/** Whether the inbox relays page offers Save: only once the list is known, empty or not, and not while busy. */
fun dmRelaysCanSave(dmRelays: List<String>?, busy: Boolean): Boolean = dmRelays != null && !busy

/** The tags of the replacement kind 10050: the chosen relays, then the found list's other tags. */
fun mergedDmRelayTags(relays: List<String>, otherTags: List<List<String>>): List<List<String>> =
    dmRelayListTags(relays) + otherTags

// ---------------------------------------------------------------- profile (kind 0)

/** The profile an edit starts from, its event id and time (null and 0 when confirmed absent), and the tags to carry. */
data class ProfileBase(val metadata: JsonObject, val eventId: String?, val createdAt: Long, val tags: List<List<String>>)

sealed interface ProfileBaseResult {
    data class Ready(val base: ProfileBase) : ProfileBaseResult
    data class Refused(val message: String) : ProfileBaseResult
}

const val PROFILE_NOT_CONFIRMED = "Could not load your current profile. Check the read relays and retry before editing."
const val PROFILE_UNREADABLE = "Your published profile could not be read, so it is left as it is. Nothing was changed."
private const val PROFILE_MAX_BYTES = 16_384

/**
 * The base for editing the profile. [known] is the newest profile already shown (time, id): a relay
 * answer older than it is not the current profile. An empty base is allowed only when the profile is
 * confirmed absent; a lookup that is unknown is repeated once with [attempt] asked to be patient.
 */
suspend fun resolveProfileBase(known: Pair<Long, String>?, attempt: suspend (patient: Boolean) -> ListLookup): ProfileBaseResult {
    var lookup = attempt(false)
    if (lookup is ListLookup.Unknown) lookup = attempt(true)
    return when (lookup) {
        is ListLookup.Unknown -> ProfileBaseResult.Refused(PROFILE_NOT_CONFIRMED)
        ListLookup.Absent ->
            if (known == null) ProfileBaseResult.Ready(ProfileBase(JsonObject(emptyMap()), null, 0, emptyList()))
            else ProfileBaseResult.Refused(PROFILE_NOT_CONFIRMED)
        is ListLookup.Found -> {
            val event = lookup.event
            if (known != null && !(event.createdAt > known.first || event.createdAt == known.first && event.id <= known.second)) {
                ProfileBaseResult.Refused(PROFILE_NOT_CONFIRMED)
            } else {
                val metadata = if (event.content.length > PROFILE_MAX_BYTES) null
                    else runCatching { Json.parseToJsonElement(event.content).jsonObject }.getOrNull()
                if (metadata == null) ProfileBaseResult.Refused(PROFILE_UNREADABLE)
                else ProfileBaseResult.Ready(ProfileBase(metadata, event.id, event.createdAt, event.tags))
            }
        }
    }
}

/** Null when it is safe to sign the edit, otherwise what to tell the person. Sign nothing on a message. */
fun profilePublishRefusal(lookup: ListLookup, baseId: String?, pendingId: String?): String? = when (lookup) {
    is ListLookup.Unknown -> "Couldn't check your published profile, so nothing was sent. Try again."
    ListLookup.Absent -> if (baseId == null) null else "Your profile changed on another device. Reload it before publishing."
    is ListLookup.Found ->
        if (lookup.event.id == baseId || pendingId != null && lookup.event.id == pendingId) null
        else "Your profile changed on another device. Reload it before publishing."
}
