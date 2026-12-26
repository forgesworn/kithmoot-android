package dev.forgesworn.kithmoot.account

import dev.forgesworn.kithmoot.protocol.canonicalRoomRelayUrl

/** Public suggestions checked with expiring gift wraps: Primal and Ditto on 19
 * November 2026, data.haus on 26 December 2026, when it took the place of
 * nos.lol, which had stopped answering home lines. These are an editor draft
 * until the account publishes its own list. */
internal val DEFAULT_NOSTR_INBOX_RELAYS: List<String> = listOf(
    "wss://relay.primal.net/",
    "wss://relay.ditto.pub/",
    "wss://nostr.data.haus/",
)

/** Former suggestions that have stopped answering some connections: messages
 *  sent to them may never be collected. */
private val UNREACHED_INBOX_RELAYS = setOf("wss://nos.lol/", "wss://nostr.mom/")

internal data class InboxRelaySwap(val from: String, val to: String, val draft: String) {
    val text: String get() = "${host(from)} has stopped answering some internet connections, so messages sent to you there may not arrive."
    val label: String get() = "Use ${host(to)} instead"
    private fun host(url: String) = url.substringAfter("://").trimEnd('/')
}

/** A list with such a relay swapped for a suggestion it lacks, or null when
 *  there is nothing to swap. Offered, and saved by the person: the list is
 *  signed by their account. */
internal fun inboxRelaySwap(draft: String): InboxRelaySwap? {
    val list = draft.split(Regex("[\\s,]+")).filter { it.isNotBlank() }
    fun key(url: String) = runCatching { canonicalRoomRelayUrl(url) }.getOrDefault(url)
    val from = list.firstOrNull { key(it) in UNREACHED_INBOX_RELAYS } ?: return null
    val to = DEFAULT_NOSTR_INBOX_RELAYS.firstOrNull { url -> list.none { key(it) == url } } ?: return null
    return InboxRelaySwap(from, to, list.joinToString("\n") { if (it == from) to else it })
}

internal fun nostrInboxRelayDraft(published: List<String>?): String = when {
    published == null -> ""
    published.isEmpty() -> DEFAULT_NOSTR_INBOX_RELAYS.joinToString("\n")
    else -> published.joinToString("\n")
}

/** Missing discovery is not permission to send to guessed relays. Both a
 * message and a node invitation need an inbox and an encrypted sender copy. */
internal fun nostrInboxRelayProblem(own: List<String>, recipient: List<String>): String? = when {
    own.isEmpty() && recipient.isEmpty() -> "Neither of you has usable inbox relays published."
    own.isEmpty() -> "You need usable inbox relays published. Set up your Nostr inbox first."
    recipient.isEmpty() -> "This person needs usable inbox relays published in their Nostr app."
    else -> null
}
