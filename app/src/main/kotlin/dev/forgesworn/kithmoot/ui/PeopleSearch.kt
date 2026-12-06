package dev.forgesworn.kithmoot.ui

import dev.forgesworn.kithmoot.account.AccountNetworkPolicy
import dev.forgesworn.kithmoot.account.publicKeyFrom
import dev.forgesworn.kithmoot.lab.MetadataHttp
import dev.forgesworn.kithmoot.protocol.DisplayName
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.session.await
import dev.forgesworn.kithmoot.ui.room.PublicProfile
import dev.forgesworn.kithmoot.ui.room.decodePublicProfile
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl
import okhttp3.Request
import java.util.concurrent.TimeUnit

internal const val PEOPLE_SEARCH_RELAY = "wss://relay.ditto.pub/"
internal const val PEOPLE_PROFILE_RELAY = "wss://purplepag.es/"
internal const val PEOPLE_SEARCH_LIMIT = 16
internal const val PEOPLE_EXACT_PROFILE_LIMIT = 4
private val SearchSpaces = Regex("\\s+")
private val PrivateInput = Regex("nsec1|ncryptsec1|bunker:|nostrconnect:|://", RegexOption.IGNORE_CASE)
private val PublicAddress = Regex("^(?:-\\s*)?(?:nostr:)?n(?:pub|profile)1", RegexOption.IGNORE_CASE)
private val AddressPrefix = Regex("^(?:-\\s*)?(?:nostr:)?", RegexOption.IGNORE_CASE)
private val NostrAddress = Regex("([a-z0-9_.-]+)@((?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z][a-z0-9-]{0,61}[a-z0-9])", RegexOption.IGNORE_CASE)
private val AddressLike = Regex("[^@\\s]+@[^@\\s]+")
private val HexPublicKey = Regex("[a-f0-9]{64}")
private val addressHttp by lazy {
    MetadataHttp.builder().followRedirects(false).followSslRedirects(false).callTimeout(5, TimeUnit.SECONDS).build()
}

internal fun peopleSearchQuery(value: String): String? = value.trim().replace(SearchSpaces, " ")
    .takeUnless { PrivateInput.containsMatchIn(it) }
    ?.takeIf {
        peopleSearchAddress(it) != null || it.length in 2..120 && !AddressLike.matches(it) &&
            (!PublicAddress.containsMatchIn(it) || peopleSearchKey(it) != null)
    }

internal fun peopleSearchKey(query: String): String? = publicKeyFrom(AddressPrefix.replaceFirst(query, ""))

internal data class PeopleAddress(val name: String, val domain: String) {
    val value: String get() = "$name@$domain"
}

internal fun peopleSearchAddress(query: String): PeopleAddress? {
    if (query.length > 254) return null
    val (name, domain) = NostrAddress.matchEntire(query)?.destructured ?: return null
    return PeopleAddress(name.lowercase(), domain.lowercase())
}

internal suspend fun resolvePeopleAddress(address: PeopleAddress, policy: AccountNetworkPolicy, token: AccountNetworkPolicy.Snapshot): String? {
    val url = HttpUrl.Builder().scheme("https").host(address.domain)
        .addPathSegments(".well-known/nostr.json").addQueryParameter("name", address.name).build()
    val request = Request.Builder().url(url).build()
    return policy.resource(token, { addressHttp.newCall(request) }, { it.cancel() }).use { resource ->
        resource.value.await().use { response ->
            if (response.code == 404) return null
            check(response.isSuccessful)
            val json = response.peekBody(65_537).string()
            check(json.length <= 65_536)
            val names = Json.parseToJsonElement(json).jsonObject["names"] as? JsonObject
            (names?.get(address.name) as? JsonPrimitive)?.takeIf { it.isString && HexPublicKey.matches(it.content) }?.content
        }
    }
}

data class PeopleSearchResult(val pubkey: String, val profile: PublicProfile? = null, val about: String? = null)

internal data class PeopleSearchProfile(val event: NostrEvent, val profile: PublicProfile)

internal fun PeopleSearchProfile.searchResult(address: PeopleAddress?): PeopleSearchResult {
    val contents = Json.parseToJsonElement(event.content).jsonObject
    val about = (contents["about"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.take(1024)?.takeIf { it.isNotEmpty() }
    val checkedAddress = address?.value?.takeIf { profile.nip05?.let(::peopleSearchAddress) == address }
    return PeopleSearchResult(event.pubkey, profile.copy(nip05 = checkedAddress), about)
}

/** Exact searches bind the result to the pasted key, even if a relay ignores the filter. */
internal fun peopleSearchProfiles(events: List<NostrEvent>, query: String, now: Long, peer: String?): List<PeopleSearchProfile> {
    val newest = linkedMapOf<String, PeopleSearchProfile>()
    val limit = if (peer == null) PEOPLE_SEARCH_LIMIT else PEOPLE_EXACT_PROFILE_LIMIT
    for (event in events.take(limit)) {
        if (event.createdAt !in 0..now + 60) continue
        val profile = decodePublicProfile(event, setOf(peer ?: event.pubkey), now) ?: continue
        val previous = newest[event.pubkey]?.event
        if (previous == null || newerProfile(event.createdAt, event.id, previous.createdAt, previous.id)) {
            newest[event.pubkey] = PeopleSearchProfile(event, profile)
        }
    }
    if (peer != null) return newest.values.toList()
    val exact = mutableListOf<PeopleSearchProfile>()
    val partial = mutableListOf<PeopleSearchProfile>()
    for (result in newest.values) {
        val profile = Json.parseToJsonElement(result.event.content).jsonObject
        val names = listOfNotNull(profile["display_name"], profile["name"]).mapNotNull {
            DisplayName.sanitise((it as? JsonPrimitive)?.takeIf { value -> value.isString }?.content)
        }
        if (names.any { it.equals(query, ignoreCase = true) }) exact.add(result)
        else if (names.any { it.contains(query, ignoreCase = true) }) partial.add(result)
    }
    return exact + partial
}
