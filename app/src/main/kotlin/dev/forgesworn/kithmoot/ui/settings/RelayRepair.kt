package dev.forgesworn.kithmoot.ui.settings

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

/** `RelayPool` says "Connected", or "Connected; relay asked to slow down". */
private fun answering(connection: String): Boolean = connection.startsWith("Connected")

/**
 * Offered in the room's Relays sheet when one of the room's own relays isn't
 * answering this phone. The same rule and words as the web client's
 * `roomRelayRepair`: nothing while no relay answers at all, since then it is
 * the phone's connection that is down, and never a relay that is failing here
 * too. [connections] is how each relay of the open room's own pool is doing.
 */
internal fun relayRepairOffer(role: RoomRelayRole?, shared: List<String>, connections: Map<String, String>): RelayRepairOffer? {
    if (role == null || connections.values.none(::answering)) return null
    fun state(url: String) = connections.entries.firstOrNull { it.key.removeSuffix("/") == url.removeSuffix("/") }?.value.orEmpty()
    fun failing(url: String) = state(url).let { it == "Reconnecting" || it.endsWith("retrying") && !it.contains("authentication", true) }
    val silent = shared.filter(::failing)
    val candidates = RoomRelays.toAdd(shared).filterNot(::failing)
    val next = candidates.firstOrNull { answering(state(it)) } ?: candidates.firstOrNull()
    if (silent.isEmpty() || next == null) return null
    val problem = "${joinedHosts(silent)} ${if (silent.size == 1) "isn't" else "aren't"} answering this phone."
    return when (role) {
        RoomRelayRole.MAKER -> RelayRepairOffer("$problem Add another relay so everyone in the room can still reach each other.", next)
        // Already used here as one of today's defaults: nothing to fix.
        RoomRelayRole.MEMBER -> if (state(next).isNotEmpty()) null
            else RelayRepairOffer("$problem Only the person who made this room can add a relay for everyone. They can do it in Relays, in the room's menu.")
    }
}
