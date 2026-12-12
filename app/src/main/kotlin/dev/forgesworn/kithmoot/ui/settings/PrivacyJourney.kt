package dev.forgesworn.kithmoot.ui.settings

import dev.forgesworn.kithmoot.account.AccountNetworkMode
import dev.forgesworn.kithmoot.ui.StartState

internal enum class PrivacyAction {
    Profiles, Messages, Calls, Files, AccountNetwork, CallRelays, MessageRelays, Invitations, RoomRoutes, RoomFiles,
}

internal data class PrivacyMilestone(
    val title: String,
    val why: String,
    val step: String,
    val ready: Boolean = false,
    val action: PrivacyAction? = null,
    val actionLabel: String = "",
    val agent: String? = null,
    val future: Boolean = false,
    val requirements: List<Pair<String, Boolean>> = emptyList(),
    /** Local evidence may include service names. Never include it in an AI prompt. */
    val observed: String? = null,
)

/** Only fixed copy, level numbers and local booleans may leave the app via Copy. */
internal fun privacyAgentPrompt(milestone: PrivacyMilestone, room: Boolean, selected: Int, version: String): String = buildString {
    val scope = if (room) "room" else "device"
    appendLine("KithMoot for Android $version · $scope privacy · level $selected of 11 · ${milestone.title}")
    appendLine(milestone.agent)
    if (milestone.future) appendLine("This level is in development. Check what is released before suggesting any setup.")
    else {
        appendLine(if (milestone.ready) "The settings match. Help me verify them in use."
            else "The settings do not match yet. I may be setting up this level ahead of earlier ones.")
        for ((label, ready) in milestone.requirements) appendLine("- ${if (ready) "Configured" else "To do"} · $label")
    }
    if (room) appendLine("Distinguish changes for the room owner from changes affecting every room on this device.")
    append("Start with a read-only check. Give me the Android steps, what I should see and a test to confirm it works. ")
    append("Ask before making changes. Use example addresses. Keep credentials, keys and invitation links out of the chat.")
}

private val roadmap = listOf(
    PrivacyMilestone(
        "Give messages fresh keys",
        "Rotating group keys protects earlier messages if a device key is exposed and keeps removed members out of future messages.",
        "Look for released MLS room support with evidence for device removal and recovery after compromise.",
        agent = "Find evidence for device removal, forward secrecy and recovery after compromise in my KithMoot release. Explain what an MLS migration would involve.",
        future = true,
    ),
    PrivacyMilestone(
        "Reveal less about who talks to whom",
        "Connection timing, IP addresses and traffic sizes can reveal activity even when messages are encrypted.",
        "Look for supported Vennel routes and published evidence of what each operator can see, including during an outage.",
        agent = "Check whether Vennel is supported in my KithMoot release. Explain who sees IP addresses, timing and device connections on message, file and call routes, including during an outage.",
        future = true,
    ),
    PrivacyMilestone(
        "Verify the whole setup",
        "Published evidence lets you check what the app and the services you use actually do with your data.",
        "Earn 100/100 by meeting the full benchmark. Check the installed build against published source and independent review, and verify routes, recovery and outage behaviour.",
        agent = "Find published build provenance and independent review for my exact KithMoot release. Give me a checklist to verify my chosen services, metadata, outage behaviour and device recovery.",
        future = true,
    ),
)

internal fun privacyLevel(milestones: List<PrivacyMilestone>): Int =
    milestones.takeWhile { it.ready }.size

private val PrivacyRoute.chosen get() = trust in setOf(PrivacyTrust.CHOSEN, PrivacyTrust.CONTROLLED, PrivacyTrust.CONTROLLED_FALLBACK)
private val PrivacyRoute.controlled get() = trust == PrivacyTrust.CONTROLLED
private val PrivacyRoute.off get() = trust == PrivacyTrust.OFF
private val CallPrivacy.protectsPeerIp get() = hideIp && !turn.off && turn.trust != PrivacyTrust.UNKNOWN

internal fun devicePrivacyJourney(state: StartState, call: CallPrivacy): List<PrivacyMilestone> {
    val nostr = state.accountNetworkMode == AccountNetworkMode.NOSTR
    val relays = privacyAccountRelays(state)
    val files = privacyFiles(state.files.destination)
    val controlledRelays = relays.controlled || relays.off
    val controlledFiles = files.controlled || files.off
    val controlledCalls = call.turn.controlled
    return listOf(
        PrivacyMilestone("Start with encryption",
            "Encrypted chats and calls and a phone-free setup already protect your conversations and identity.",
            "These protections come with KithMoot.", true),
        PrivacyMilestone("Keep profile lookups local",
            "Public relays and picture hosts can see which profiles this device looks up.",
            "Turn off public profile lookups. You can still use saved names.",
            !nostr || !state.publicProfiles, PrivacyAction.Profiles, "Review profile lookups",
            "Show me how to turn off public profile lookups in KithMoot and keep local names for people I know."),
        deliveryMilestone(state.sendDeliveryReceipts),
        PrivacyMilestone("Keep your IP address from other callers",
            "A direct connection can reveal your IP address to callers. A call relay forwards encrypted media and can see when you connect.",
            "Turn on Hide my IP address on calls. Open a room again and try a call. If there is no working relay, the call cannot connect.",
            call.protectsPeerIp, PrivacyAction.Calls, "Open call settings",
            "Help me test relay-only KithMoot calls on Wi-Fi and mobile data. Explain who can see my IP and what happens if the relay fails.",
            observed = call.turn.service),
        PrivacyMilestone("Choose where files go",
            "Storage operators can see connections, upload timing and encrypted file sizes.",
            "Choose a Wildbloom or Blossom service you trust, or switch off uploads if you don’t need them.",
            files.chosen || files.off, PrivacyAction.Files, "Open file settings",
            "Help me choose a Wildbloom or Blossom server for KithMoot or switch uploads off. Explain who runs it, what it can log and how to test an encrypted upload.",
            observed = files.service),
        PrivacyMilestone("Choose how messages find you",
            "Public account networking helps people find you. Operators can see connection and lookup activity.",
            "Use Private invitations to pause public account discovery and sync, or choose message relays you trust.",
            !nostr || relays.chosen, PrivacyAction.AccountNetwork, "Review account networking",
            "Compare Private invitations and selected Nostr relays in KithMoot. Explain what changes in discovery and sync and how to test that my contacts can still reach me.",
            observed = relays.service),
        PrivacyMilestone("Choose a call relay you trust",
            "A TURN operator can see your IP address and call timing.",
            "Add a TURN server or pair a Spry relay. Check which service is listed in Calls and try a short call.",
            call.turn.chosen, PrivacyAction.CallRelays, "Review call relays",
            "Help me choose or run a Spry or TURN relay for KithMoot, including expiring credentials, fallback and a Wi-Fi-to-mobile call test.",
            observed = call.turn.service),
        PrivacyMilestone("Run the services you rely on",
            "Services you control let you decide who can connect and what gets logged.",
            when {
                !controlledRelays -> "Switch off Nostr account networking to use Private invitations."
                !controlledFiles -> "Switch off uploads. This build cannot verify who controls a custom storage server."
                else -> "Check the relay running on this device. A paired Spry with public fallback still leaves this step open."
            },
            controlledRelays && controlledFiles && controlledCalls,
            when {
                !controlledRelays -> PrivacyAction.AccountNetwork
                !controlledFiles -> PrivacyAction.Files
                else -> PrivacyAction.CallRelays
            },
            when {
                !controlledRelays -> "Review account networking"
                !controlledFiles -> "Open file settings"
                else -> "Review call relays"
            },
            "Plan a KithMoot setup with verified circle relays or Private invitations, controlled storage or uploads off and a managed TURN route. Check for public fallback during outages.",
            requirements = listOf(
                "Verified message relays or public networking paused" to controlledRelays,
                "Controlled storage or uploads off" to controlledFiles,
                "Managed call relay with no reported public fallback" to controlledCalls,
            )),
    ) + roadmap
}

private fun deliveryMilestone(receipts: Boolean, room: Boolean = false, quiet: Boolean = false) = PrivacyMilestone(
    if (room) "Share fewer activity signals" else "Keep delivery timing to yourself",
    if (quiet) "Quiet chat limits live activity signals and skips delivery confirmations."
    else "Delivery confirmations let other people see when a message reaches this device.",
    if (quiet) "Quiet chats skip delivery confirmations."
    else "Turn off delivery confirmations for all conversations on this device. You still receive confirmations from others.",
    quiet || !receipts, PrivacyAction.Messages.takeUnless { quiet }, "Open message settings",
    "Show me how to turn off delivery confirmations in KithMoot and what senders will still see.",
)

internal fun roomPrivacyJourney(
    approvedOrNamed: Boolean,
    quiet: Boolean,
    deliveryReceipts: Boolean,
    relays: PrivacyRoute,
    files: PrivacyRoute,
    call: CallPrivacy,
): List<PrivacyMilestone> {
    val textOnly = call.turn.off
    val controlledFiles = files.controlled || files.off
    val controlledCalls = textOnly || call.turn.controlled
    return listOf(
        PrivacyMilestone("Start with an encrypted room",
            "Messages are encrypted on the devices in this room.", "This protection is already active.", true),
        PrivacyMilestone("Decide who can join",
            "Forwarded links can travel further than intended. Named members or approval give you a say in who enters.",
            "Review invitations. Use join approval or restrict access to named members.",
            approvedOrNamed, PrivacyAction.Invitations, "Review invitations",
            "Help me check who can join my KithMoot room. Explain approval, named members and what to do about links already shared."),
        deliveryMilestone(deliveryReceipts, room = true, quiet = quiet),
        PrivacyMilestone("Choose this room’s message route",
            "Relay operators can see when devices connect and when encrypted traffic passes through.",
            "Review this room’s routes and who runs them.",
            relays.chosen || relays.off, PrivacyAction.RoomRoutes, "Review room routes",
            "Help me inspect this room’s relay, Bothy or KithMoot node routes. Explain who operates each and how to test them with another participant.",
            observed = relays.service),
        PrivacyMilestone("Agree where room files go",
            "A shared storage policy tells people who can see upload timing and encrypted file sizes.",
            "Review the room’s storage policy. Ask the owner to choose trusted storage or disable shared uploads where supported.",
            files.chosen || files.off, PrivacyAction.RoomFiles, "Review room storage",
            "Show me how to check whether this room uses shared storage or individual choices, and how the owner can choose trusted storage or switch uploads off.",
            observed = files.service),
        PrivacyMilestone("Keep call IPs off direct connections",
            if (textOnly) "Calls are unavailable on this room’s current route."
            else "Relay-only calls keep your IP address out of direct connections to other callers.",
            if (textOnly) "Check call privacy again if you move this room to a route with calls."
            else "For direct calls, enable Hide my IP address under Settings → Calls and test a connection.",
            textOnly || call.protectsPeerIp,
            agent = "Help me check whether this room allows direct calls and how my device can use and test relay-only calls.",
            observed = call.turn.service.takeUnless { textOnly }),
        PrivacyMilestone("Know who carries calls",
            if (textOnly) "This room uses no call relay on its current route."
            else "Choosing a relay tells you who can see call timing and connection addresses.",
            if (textOnly) "Review TURN if you move to a route with calls."
            else "Review the room node or choose a trusted TURN server under Settings → Calls. Try a call with another participant.",
            textOnly || call.turn.chosen,
            agent = "Help me identify what TURN relay my device uses in this KithMoot room and suggest a two-device test.",
            observed = call.turn.service.takeUnless { textOnly }),
        PrivacyMilestone("Bring the room’s services under your control",
            "Running the room’s services gives the people in it more control over access and logs.",
            "Check the message route, file storage and call fallback with the room owner.",
            (relays.controlled || relays.off) && controlledFiles && controlledCalls,
            if ((relays.controlled || relays.off) && !controlledFiles) PrivacyAction.RoomFiles else PrivacyAction.RoomRoutes,
            "Review room services",
            "Help the room owner plan a move to infrastructure we control. Check message relays, Wildbloom, TURN and public fallback. Propose a test before moving participants.",
            requirements = listOf(
                "Controlled or nearby-only message route" to (relays.controlled || relays.off),
                "Controlled room storage or uploads off" to controlledFiles,
            ) + if (textOnly) emptyList() else listOf("Managed call relay with no reported public fallback" to controlledCalls)),
    ) + roadmap
}
