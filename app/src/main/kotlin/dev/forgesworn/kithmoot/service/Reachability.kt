package dev.forgesworn.kithmoot.service

import dev.forgesworn.kithmoot.ui.start.roomLabel

/** A Ring me room whose credential has lapsed or is about to, by the name the person sees. */
data class AtRiskRoom(val id: String, val name: String) {
    companion object {
        fun of(id: String, name: String?) = AtRiskRoom(id, roomLabel(name, id))
    }
}

/** "Untitled test", or "2 rooms": what the notice and the banner call the rooms where calls cannot be answered yet. */
fun roomsPhrase(names: List<String>): String = when (names.size) {
    0 -> "your rooms"
    1 -> names.single()
    else -> "${names.size} rooms"
}

/** The notification that asks the person to confirm this phone with their signer. */
data class ReachabilityNoticeText(val title: String, val text: String)

fun reachabilityNoticeText(names: List<String>) = ReachabilityNoticeText(
    title = "You can't answer KithMoot calls yet",
    text = "Tap to confirm with your signer so you can answer calls in ${roomsPhrase(names)}.",
)

/** What the banner says and its one button. [problem] is why the last try failed, for as long as that is so. */
data class ReachabilityBanner(val message: String, val detail: String, val action: String, val problem: String? = null)

/** Why [account]'s last renewal left rooms that cannot answer calls, in the signer's words where it gave any. */
data class RenewalProblem(val account: String, val words: String) {
    companion object {
        /** A bunker writes its own refusal, and the banner stays up: one paragraph of it, no longer. */
        private const val MAX_WORDS = 300

        /** Null when there is nothing to say. */
        fun of(account: String, words: String?): RenewalProblem? {
            val line = words?.replace(Regex("[\\s\\p{Cntrl}]+"), " ")?.trim().orEmpty()
            if (line.isEmpty()) return null
            return RenewalProblem(account, if (line.length <= MAX_WORDS) line else line.take(MAX_WORDS - 1).trimEnd() + "…")
        }
    }
}

/**
 * The signer app's name when it is a name. The account keeps the phone's label
 * for a NIP-55 app, or its package name when the phone would not say; a bunker
 * has neither. Those read as "your signer".
 */
fun signerDisplayName(label: String?): String {
    val name = label?.trim().orEmpty()
    val looksLikePackage = '.' in name && ' ' !in name
    return if (name.isEmpty() || looksLikePackage) "your signer" else name
}

/**
 * The banner for [atRisk] rooms, or null when there is nothing to say. On the
 * rooms list [inRoom] is null and every room is named; inside a room it is
 * that room's id, and the banner appears only if that room is one of them.
 * Pure, so the wording and the condition are unit-tested.
 */
fun reachabilityBanner(atRisk: List<AtRiskRoom>, signerLabel: String?, inRoom: String? = null): ReachabilityBanner? {
    val rooms = if (inRoom == null) atRisk else atRisk.filter { it.id == inRoom }
    if (rooms.isEmpty()) return null
    return ReachabilityBanner(
        message = "You can't answer calls in ${roomsPhrase(rooms.map { it.name })} yet.",
        detail = "${signerDisplayName(signerLabel).replaceFirstChar { it.uppercase() }} has to confirm this phone again.",
        action = "Confirm with ${signerDisplayName(signerLabel)}",
    )
}

/**
 * What to tell the person after the banner's button: told from the rooms [stillAtRisk]
 * afterwards, not from what was signed, so success is said only once the banner has cleared.
 * Otherwise the signer's own reason, which is often one that pressing again would not change.
 * Null when nothing was at risk and nothing needed renewing.
 */
fun renewalNotice(outcome: RenewalOutcome, stillAtRisk: List<AtRiskRoom>): String? = when {
    stillAtRisk.isEmpty() -> if (outcome.renewed > 0) "You can answer calls in your rooms again." else null
    else -> outcome.signerRefusal ?: "This phone still can't answer calls in ${roomsPhrase(stillAtRisk.map { it.name })}. Try again."
}

/** A banner, or a settings row, with the one button that puts it right, and whether pressing it is under way. */
class ReachabilityPrompt(val banner: ReachabilityBanner, val busy: Boolean, val onAction: () -> Unit)
