package dev.forgesworn.kithmoot.account

import dev.forgesworn.kithmoot.protocol.ContactSource
import dev.forgesworn.kithmoot.protocol.DisplayName
import dev.forgesworn.kithmoot.protocol.KnownIdentityContact
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.util.Locale

/** One participant whose key this account has checked locally on this phone. */
data class LocalIdentityCheck(
    val participant: String,
    val name: String,
    /** Unix seconds when checked. */
    val verifiedAt: Long,
    /** Optional NIP-05 address known locally when checked. */
    val nip05: String? = null,
) {
    fun toKnownContact(): KnownIdentityContact = KnownIdentityContact(
        pubkey = participant,
        name = name.ifBlank { null },
        nip05 = nip05?.takeIf { it.isNotBlank() },
        source = ContactSource.VERIFIED,
        checked = true,
        checkedAt = verifiedAt,
    )
}

/** Matches web `MAX_VERIFIED`. */
const val MAX_LOCAL_CHECKS = 500

private val HEX64 = Regex("^[0-9a-f]{64}$")

/** Malformed entries are dropped rather than trusted, matching `verified-store.ts`. */
internal fun parseDeviceIdentityChecks(text: String?, account: String): List<LocalIdentityCheck> {
    if (text.isNullOrBlank()) return emptyList()
    val root = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return emptyList()
    if (root["account"]?.jsonPrimitive?.content != account) return emptyList()
    val entries = runCatching { root["checks"]!!.jsonArray }.getOrNull() ?: return emptyList()
    return entries.mapNotNull { entry ->
        val item = entry as? JsonObject ?: return@mapNotNull null
        val p = runCatching { item["p"]!!.jsonPrimitive.content.lowercase(Locale.ROOT) }.getOrNull() ?: return@mapNotNull null
        val name = runCatching { item["name"]!!.jsonPrimitive.content }.getOrNull() ?: return@mapNotNull null
        val at = runCatching { item["at"]!!.jsonPrimitive.longOrNull }.getOrNull() ?: return@mapNotNull null
        val nip05 = runCatching { item["nip05"]?.jsonPrimitive?.content?.trim()?.takeIf { it.isNotEmpty() } }.getOrNull()
        if (!HEX64.matches(p) || p == account || at < 0) null else LocalIdentityCheck(p, name, at, nip05)
    }.distinctBy { it.participant }.sortedByDescending { it.verifiedAt }.take(MAX_LOCAL_CHECKS)
}

internal fun encodeDeviceIdentityChecks(account: String, checks: List<LocalIdentityCheck>): String = buildJsonObject {
    put("v", 1)
    put("account", account)
    put(
        "checks",
        JsonArray(
            checks.map { entry ->
                buildJsonObject {
                    put("p", entry.participant)
                    put("name", entry.name)
                    put("at", entry.verifiedAt)
                    if (!entry.nip05.isNullOrBlank()) put("nip05", entry.nip05)
                }
            },
        ),
    )
}.toString()

/**
 * Persistent, per-account, locally encrypted identity-check memory on Android.
 *
 * Mirrors `app/src/verified-store.ts` on Web and Desktop: records are kept only
 * on this device in the account's own Keystore-backed vault, never published,
 * and never shared across accounts. Two genuine namesakes stay separate because
 * entries are keyed strictly by participant public key.
 */
class DeviceIdentityChecks(
    private val account: String,
    private val storage: ProjectStorage,
    private val now: () -> Long = { System.currentTimeMillis() / 1000 },
) {
    private val gate = Mutex()
    private var opened = false
    private val mutable = MutableStateFlow<List<LocalIdentityCheck>>(emptyList())
    /** Newest first. */
    val state: StateFlow<List<LocalIdentityCheck>> = mutable.asStateFlow()
    @Volatile private var byKey: Map<String, LocalIdentityCheck> = emptyMap()

    init { require(HEX64.matches(account)) { "An account key is 64 hex characters" } }

    fun checkFor(participant: String): LocalIdentityCheck? = byKey[participant.lowercase(Locale.ROOT)]

    suspend fun open() = gate.withLock {
        if (opened) return@withLock
        storage.acquire()
        opened = true
        publish(parseDeviceIdentityChecks(storage.load(), account))
    }

    suspend fun remember(participant: String, name: String?, nip05: String? = null) = gate.withLock {
        check(opened) { "Identity checks are not open" }
        val key = participant.lowercase(Locale.ROOT)
        require(HEX64.matches(key)) { "A participant key is 64 hex characters" }
        require(key != account) { "You cannot check your own key." }
        val cleanName = DisplayName.sanitise(name) ?: ""
        val cleanNip05 = nip05?.trim()?.takeIf { it.isNotEmpty() }
        val nextEntry = LocalIdentityCheck(key, cleanName, now(), cleanNip05)
        val next = (listOf(nextEntry) + mutable.value.filter { it.participant != key })
            .sortedByDescending { it.verifiedAt }
            .take(MAX_LOCAL_CHECKS)
        save(next)
    }

    suspend fun forget(participant: String) = gate.withLock {
        check(opened) { "Identity checks are not open" }
        val key = participant.lowercase(Locale.ROOT)
        if (key !in byKey) return@withLock
        save(mutable.value.filter { it.participant != key })
    }

    suspend fun close() = gate.withLock {
        if (opened) storage.release()
        opened = false
        publish(emptyList())
    }

    private suspend fun save(next: List<LocalIdentityCheck>) {
        storage.save(encodeDeviceIdentityChecks(account, next))
        publish(next)
    }

    private fun publish(next: List<LocalIdentityCheck>) {
        byKey = next.associateBy { it.participant }
        mutable.value = next
    }
}
