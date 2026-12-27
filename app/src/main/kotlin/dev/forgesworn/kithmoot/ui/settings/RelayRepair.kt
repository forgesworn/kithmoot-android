package dev.forgesworn.kithmoot.ui.settings

import dev.forgesworn.kithmoot.relay.RoomRelays
import dev.forgesworn.kithmoot.session.RoomRelaysAsked

/** Who this device is in a room whose relays can be added to. */
enum class RoomRelayRole { MAKER, MEMBER }

/** What is wrong with the open room's relays and the fix for it. [relay] is
 *  what the button adds for everybody; null where only its maker can. */
data class RelayRepairOffer(val text: String, val relay: String? = null) {
    val label: String? get() = relay?.let { "Add ${relayHost(it)} for everyone" }
}

internal fun relayHost(url: String): String = url.substringAfter("://").substringBefore('/')

internal fun joinedHosts(urls: List<String>): String = urls.joinToString(" and ", transform = ::relayHost)

/** An open room's own connections, for its Relays sheet: each relay it uses
 *  and how that is doing, which of them everyone in it uses, and any fix. */
data class RoomRelaysView(val connections: Map<String, String>, val shared: List<String>, val repair: RelayRepairOffer? = null) {
    data class Row(val url: String, val connection: String, val everyone: Boolean)

    /** The relays everyone uses first, whether or not they answer; then this phone's own. */
    val rows: List<Row> get() {
        fun key(url: String) = url.removeSuffix("/")
        val everyone = shared.distinctBy(::key)
        return everyone.map { Row(it, connectionOf(it, connections).ifEmpty { "Not connected" }, true) } +
            connections.filterKeys { url -> everyone.none { key(it) == key(url) } }.map { (url, connection) -> Row(url, connection, false) }
    }
    val issues: Int get() = rows.count { notAnswering(it.connection) }
}

private fun connectionOf(url: String, connections: Map<String, String>): String =
    connections.entries.firstOrNull { it.key.removeSuffix("/") == url.removeSuffix("/") }?.value.orEmpty()

private fun notAnswering(connection: String): Boolean =
    connection == "Reconnecting" || connection.endsWith("retrying") && !connection.contains("authentication", true)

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
    fun state(url: String) = connectionOf(url, connections)
    fun failing(url: String) = notAnswering(state(url))
    val silent = shared.filter(::failing)
    val candidates = RoomRelays.toAdd(shared).filterNot(::failing)
    val next = candidates.firstOrNull { answering(state(it)) } ?: candidates.firstOrNull()
    if (silent.isEmpty() || next == null) return null
    val problem = "${joinedHosts(silent)} ${if (silent.size == 1) "isn't" else "aren't"} answering this phone."
    return when (role) {
        RoomRelayRole.MAKER -> RelayRepairOffer("$problem Add another relay so everyone in the room can still reach each other.", next)
        // Already used here as one of today's defaults: nothing to fix.
        RoomRelayRole.MEMBER -> if (state(next).isNotEmpty()) null
            else RelayRepairOffer("$problem Only the person who made this room can add a relay for everyone. They can do it in this room's relay settings.")
    }
}

/** What asking everybody to use another relay came to, in the web client's
 *  words, and whether it failed. [shared] is the relays the room used before. */
internal fun roomRelaysAskedNotice(asked: RoomRelaysAsked, shared: List<String>): Pair<String, Boolean> {
    val done = "Everyone in this room will add this relay the next time their app hears from it."
    return when (asked) {
        RoomRelaysAsked.EVERYONE -> done to false
        RoomRelaysAsked.SOME -> "$done ${joinedHosts(shared)} didn't confirm, so anyone who can only reach ${if (shared.size == 1) "that relay" else "those relays"} won't hear yet." to false
        RoomRelaysAsked.NOBODY -> "No relay confirmed this yet. KithMoot will ask everyone again the next time you open this room." to true
    }
}
