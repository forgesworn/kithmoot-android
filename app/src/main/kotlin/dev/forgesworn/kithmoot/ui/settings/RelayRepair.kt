package dev.forgesworn.kithmoot.ui.settings

import dev.forgesworn.kithmoot.relay.RelayHealth
import dev.forgesworn.kithmoot.relay.RoomRelays

/** Who this device is in a room whose relays can be added to. */
enum class RoomRelayRole { MAKER, MEMBER }

/** What is wrong with the open room's relays and the fix for it. [relay] is
 *  what the button adds for everybody; null where only its maker can. */
data class RelayRepairOffer(val text: String, val relay: String? = null) {
    val label: String? get() = relay?.let { "Add ${relayHost(it)} for everyone" }
}

internal fun relayHost(url: String): String = url.substringAfter("://").substringBefore('/')

internal fun joinedHosts(urls: List<String>): String = urls.joinToString(" and ", transform = ::relayHost)

/**
 * Offered in the room's Relays sheet when one of the room's own relays isn't
 * answering this phone. The same rule and words as the web client's
 * `#offerRepair`. [pool] is every relay this phone uses for the room.
 */
internal fun relayRepairOffer(role: RoomRelayRole?, shared: List<String>, pool: List<String>, health: Map<String, RelayHealth>): RelayRepairOffer? {
    if (role == null) return null
    val silent = shared.filter { url ->
        val state = health.entries.firstOrNull { it.key.removeSuffix("/") == url.removeSuffix("/") }?.value?.connection.orEmpty()
        state.contains("failed", true) || state == "Reconnecting"
    }
    val next = RoomRelays.nextToAdd(shared)
    if (silent.isEmpty() || next == null) return null
    val problem = "${joinedHosts(silent)} ${if (silent.size == 1) "isn't" else "aren't"} answering this phone."
    return when (role) {
        RoomRelayRole.MAKER -> RelayRepairOffer("$problem Add a working relay so everyone in the room can still reach each other.", next)
        // Already used here as one of today's defaults: nothing to fix.
        RoomRelayRole.MEMBER -> if (RoomRelays.missing(pool, listOf(next)).isEmpty()) null
            else RelayRepairOffer("$problem Only the person who made this room can add a relay for everyone. They can do it in Relays, in the room's menu.")
    }
}
