package dev.forgesworn.kithmoot.ui.settings

import dev.forgesworn.kithmoot.account.AccountNetworkMode
import dev.forgesworn.kithmoot.ui.StartState

internal enum class PrivacyAction {
    Profiles, Messages, Calls, Files, AccountNetwork, CallRelays, MessageRelays,
    /** Room info's Move room to your node, for the room's maker with a paired node. */
    MoveRoom,
    /** The invite page's Replace this room's shared key, where it can run. */
    ReplaceKey,
    /** Settings › Your KithMoot node, for the room's own authority with no node paired. */
    PairNode,
}

/**
 * Who answers a room's link, as this phone sees it, for a room anyone with the
 * link can enter. Whether level 2 is met is the admission's alone, or in a keeper
 * room its keeper's signed word; the door decides what the dial says and offers.
 * In step with the web's `RoomDoor`.
 */
enum class RoomDoor {
    /** A keeper answers the link; only whoever runs it can change that. */
    KEEPER,
    /** This phone runs the room's own keeper and asks about each newcomer while it does. */
    NATIVE,
    /** A Bothy text route, which has no invitations of its own. */
    BOTHY,
    /** This phone answers the temporary link, queuing each request for Let in or Decline. */
    THIS_DEVICE,
    /** Other members' devices answer the temporary link; this phone does not. */
    OTHERS,
    /** A group link that lets anyone in by itself. */
    WALK_IN,
    /** A link that knocks (version 8): only the device that made the room answers it. */
    OWNER,
    /** An older link that carries the room's key. */
    LEGACY,
}

/** How a switch on a dial step stands: the web's `StepSwitch` status. */
internal enum class StepSwitchStatus {
    /** This person can turn it. */
    READY,
    /** A change is under way; the switch shows where it is going and cannot be turned meanwhile. */
    PENDING,
    /** The last change did not happen; the note says what to do, and it can be tried again. */
    FAILED,
    /** This person cannot change it; the note says who can. */
    LOCKED,
}

/**
 * A setting a dial step changes in place: a switch on the step itself, shown whether the
 * step is met or not, never a button to another page. The caller owns every fact.
 */
internal data class StepSwitch(
    val label: String,
    /** On, by the facts the caller holds now. */
    val on: Boolean,
    val status: StepSwitchStatus,
    /** Where a pending change is going. */
    val to: Boolean? = null,
    /** One plain line under the switch: what is happening, what to do next, or who can change it. */
    val note: String? = null,
) {
    val checked: Boolean get() = if (status == StepSwitchStatus.PENDING) to ?: on else on
    val enabled: Boolean get() = status == StepSwitchStatus.READY || status == StepSwitchStatus.FAILED
}

/**
 * A keeper room's "Ask before letting people in", as this person's app knows it: the
 * keeper's signed state ([state], null until heard), whether the keeper is plainly running at
 * this key without ever saying anything about its door ([silent]: it needs an update), whether this
 * person is one of the room's admins, and a switch this person turned that the keeper has
 * not yet confirmed ([pendingTo]) or that did not happen ([failed]).
 */
data class KeeperAskFirst(
    val state: dev.forgesworn.kithmoot.protocol.AskFirstState?,
    val silent: Boolean = false,
    val admin: Boolean = false,
    val pendingTo: Boolean? = null,
    val failed: String? = null,
)

/**
 * A room made in a browser and its "Ask before letting people in", as this phone knows it, in
 * step with the web's `AskFirstSwitchFacts`: whether this phone holds the room's own key
 * ([maker]), whether its link knocks (version 8), the newest signed state's `on` (null until
 * heard: a room that knocks and has said nothing asks), and a change this phone started
 * ([pendingTo]) or that did not happen ([failed]).
 */
data class BrowserAskFirst(
    val maker: Boolean,
    val knocks: Boolean,
    val on: Boolean? = null,
    val pendingTo: Boolean? = null,
    val failed: String? = null,
)

internal const val ONLY_MAKER_CAN = "Only the person who made this room can change this."
internal const val CHANGING = "Changing…"

/** The switch, from the facts alone: the web's `askFirstSwitch`. */
internal fun browserAskFirstSwitch(facts: BrowserAskFirst): StepSwitch {
    val on = facts.knocks && (facts.on ?: true)
    return when {
        !facts.maker -> StepSwitch(ASK_FIRST_LABEL, on, StepSwitchStatus.LOCKED, note = ONLY_MAKER_CAN)
        facts.failed != null -> StepSwitch(ASK_FIRST_LABEL, on, StepSwitchStatus.FAILED, note = facts.failed)
        facts.pendingTo != null -> StepSwitch(ASK_FIRST_LABEL, on, StepSwitchStatus.PENDING, facts.pendingTo, CHANGING)
        else -> StepSwitch(ASK_FIRST_LABEL, on, StepSwitchStatus.READY)
    }
}

/** What this person can change in the room. Every open step offers one of these
 *  or says, in a fixed sentence, who can; never a button to a page with nothing
 *  this person can change. */
internal data class RoomPrivacyPowers(
    val door: RoomDoor = RoomDoor.THIS_DEVICE,
    /** This phone holds the room's own authority, so could move it to a node. */
    val maker: Boolean = false,
    /** Move room to your node can run now. */
    val move: Boolean = false,
    /** Replace this room's shared key can run now. */
    val recover: Boolean = false,
    /** The room has a keeper, which alone can name shared storage. */
    val keeper: Boolean = false,
    /** The room is hosted on a KithMoot node, whose host runs its routes. */
    val node: Boolean = false,
    /** A keeper room's ask-first switch, as the room's facts have it. */
    val askFirst: KeeperAskFirst? = null,
    /** A browser room's ask-first switch ([browserAskFirstSwitch]): on the join step of a room
     *  whose link a device answers, never a keeper's, node's or Bothy's. */
    val browserAskFirst: StepSwitch? = null,
)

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
    /** A switch on the step itself, shown whether the step is met or not. */
    val toggle: StepSwitch? = null,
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

private const val ONLY_MAKER = "Only the person who made this room can change who can join."

private data class JoinStep(val step: String, val evidence: String? = null, val action: PrivacyAction? = null, val label: String = "",
    val toggle: StepSwitch? = null)

private fun makerJoinStep(powers: RoomPrivacyPowers, evidence: String): JoinStep = when {
    !powers.maker -> JoinStep(ONLY_MAKER, evidence)
    powers.move -> JoinStep("To approve everyone who joins, move this room to your KithMoot node.", evidence,
        PrivacyAction.MoveRoom, MOVE_ROOM)
    else -> JoinStep("To approve everyone who joins, pair your KithMoot node, then move this room to it.", evidence,
        PrivacyAction.PairNode, PAIR_NODE)
}

private const val PAIR_NODE = "Pair your node"
private const val MOVE_ROOM = "Move room to your node"

internal const val ASK_FIRST_LABEL = "Ask before letting people in"
internal const val ONLY_ROOM_ADMINS = "Only this room’s admins can change this."
internal const val KEEPER_NEEDS_UPDATE = "This room’s keeper needs an update to ask first."
internal const val KEEPER_CANNOT_ASK = "This room’s keeper can’t ask first. Whoever runs it can change that."
internal const val WAITING_FOR_KEEPER = "Waiting for this room’s keeper…"
internal const val KEEPER_DID_NOT_ANSWER = "This room’s keeper didn’t answer. It may be offline. Try again in a few minutes."
internal const val KEEPER_DID_NOT_CHANGE = "This room’s keeper didn’t make the change. Try again, or ask whoever runs it to check its log."
private const val KEEPER_LETS_IN = "Anyone with the link can join. This room’s keeper lets them in."
private const val KEEPER_ASKS = "Joining needs approval. This room’s keeper asks its admins about everyone new."

/** A keeper room whose keeper has said nothing about its door, or not yet. */
private fun keeperJoinStep() = JoinStep(
    "Only whoever runs this room’s keeper can change who can join.",
    KEEPER_LETS_IN,
)

/** A keeper room's join step: the switch, met or not, for whoever can turn it. */
private fun keeperAskFirstStep(askFirst: KeeperAskFirst): JoinStep {
    val state = askFirst.state
        // Running at this key with no word on its door: it predates asking first. Not heard
        // yet: nothing to say, since every keeper that asks first says its door straight away.
        ?: return if (askFirst.silent) JoinStep(KEEPER_NEEDS_UPDATE, KEEPER_LETS_IN) else JoinStep("")
    val evidence = if (state.on) KEEPER_ASKS else KEEPER_LETS_IN
    val toggle = when {
        !state.can -> StepSwitch(ASK_FIRST_LABEL, state.on, StepSwitchStatus.LOCKED, note = KEEPER_CANNOT_ASK)
        !askFirst.admin -> StepSwitch(ASK_FIRST_LABEL, state.on, StepSwitchStatus.LOCKED, note = ONLY_ROOM_ADMINS)
        askFirst.pendingTo != null -> StepSwitch(ASK_FIRST_LABEL, state.on, StepSwitchStatus.PENDING, askFirst.pendingTo, WAITING_FOR_KEEPER)
        askFirst.failed != null -> StepSwitch(ASK_FIRST_LABEL, state.on, StepSwitchStatus.FAILED, note = askFirst.failed)
        else -> StepSwitch(ASK_FIRST_LABEL, state.on, StepSwitchStatus.READY)
    }
    return JoinStep(if (toggle.status == StepSwitchStatus.LOCKED) "" else "Turn it on to approve everyone who joins.", evidence, toggle = toggle)
}

/** What a browser room's link does now, as this phone sees it: the web's `doorEvidence`. */
private fun doorEvidence(asks: Boolean, powers: RoomPrivacyPowers): String? = when (powers.door) {
    RoomDoor.THIS_DEVICE -> "This phone asks you before letting anyone in. Other members’ devices answer the link too and may let people straight in."
    RoomDoor.OTHERS -> "Anyone with the link can ask to join. Other members’ devices let them in."
    RoomDoor.WALK_IN -> "Anyone with the link can join without asking."
    RoomDoor.OWNER -> when {
        asks && powers.maker -> "Joining needs your approval. Only this phone can let people in."
        asks -> "Joining needs approval from the person who made this room."
        powers.maker -> "Anyone with the link can join. This phone lets them straight in."
        else -> "Anyone with the link can join. The person who made this room lets them straight in."
    }
    else -> null
}

private val SWITCH_DOORS = setOf(RoomDoor.THIS_DEVICE, RoomDoor.OTHERS, RoomDoor.WALK_IN, RoomDoor.OWNER)

private fun joinStep(approvedOrNamed: Boolean, powers: RoomPrivacyPowers): JoinStep = if (powers.door == RoomDoor.KEEPER && powers.askFirst != null)
    keeperAskFirstStep(powers.askFirst)
// The switch is the fix, on the step itself, met or not.
else if (powers.browserAskFirst != null && powers.door in SWITCH_DOORS) JoinStep(
    if (powers.browserAskFirst.status == StepSwitchStatus.LOCKED) "" else "Turn it on to approve everyone who joins.",
    doorEvidence(approvedOrNamed, powers), toggle = powers.browserAskFirst)
else if (approvedOrNamed)
    JoinStep("Joining needs approval or a place on the member list.")
else when (powers.door) {
    RoomDoor.KEEPER -> keeperJoinStep()
    RoomDoor.NATIVE -> JoinStep("This phone already asks you before anyone new joins. Keep the room open here so it can answer.",
        "Anyone with the link can ask to join. This phone asks you about each newcomer while it runs this room.")
    RoomDoor.BOTHY -> JoinStep("Invitations are off on this Bothy route. $ONLY_MAKER", "Anyone with the link can join.")
    RoomDoor.THIS_DEVICE -> makerJoinStep(powers, "This phone asks you before letting anyone in. Other members’ devices answer the link too and may let people straight in.")
    RoomDoor.OTHERS -> makerJoinStep(powers, "Anyone with the link can ask to join. Other members’ devices let them in.")
    RoomDoor.WALK_IN -> makerJoinStep(powers, "Anyone with the link can join without asking.")
    RoomDoor.OWNER -> makerJoinStep(powers, requireNotNull(doorEvidence(false, powers)))
    RoomDoor.LEGACY -> if (powers.recover)
        JoinStep("Replace the shared key, then approve each device as it returns.",
            "Anyone with the link can join. The link carries this room’s key.", PrivacyAction.ReplaceKey, "Replace this room’s shared key")
    else JoinStep("This older link cannot ask first. Start a new room to choose who can join.",
        "Anyone with the link can join. The link carries this room’s key.")
}

/** Nobody in the room can name shared storage from here; say who can. */
private fun roomFilesWho(powers: RoomPrivacyPowers): String = if (powers.keeper)
    "Only whoever runs this room’s keeper can choose shared storage for everyone. You choose where your own files go in Settings."
else "Each person here chooses where their own files go, in Settings. Only a room with a keeper can share one place for everyone."

private fun routeWho(powers: RoomPrivacyPowers, what: String): String = when {
    powers.node -> "Only whoever runs this room’s node controls its $what."
    powers.door == RoomDoor.BOTHY -> "Only whoever runs this room’s Bothy controls its $what."
    powers.maker && powers.move -> "Move this room to your KithMoot node to choose its $what yourself."
    powers.maker -> "Pair your KithMoot node, then move this room to it to choose its $what yourself."
    else -> "Only the person who made this room can change its $what."
}

/** The control behind [routeWho]'s sentence for the room's own authority: move now, or pair a node first. */
private fun routeAction(powers: RoomPrivacyPowers): Pair<PrivacyAction, String>? = when {
    powers.node || powers.door == RoomDoor.BOTHY || !powers.maker -> null
    powers.move -> PrivacyAction.MoveRoom to MOVE_ROOM
    else -> PrivacyAction.PairNode to PAIR_NODE
}

internal fun roomPrivacyJourney(
    approvedOrNamed: Boolean,
    quiet: Boolean,
    deliveryReceipts: Boolean,
    relays: PrivacyRoute,
    files: PrivacyRoute,
    call: CallPrivacy,
    powers: RoomPrivacyPowers = RoomPrivacyPowers(),
): List<PrivacyMilestone> {
    val textOnly = call.turn.off
    val controlledRoute = relays.controlled || relays.off
    val controlledFiles = files.controlled || files.off
    val controlledCalls = textOnly || call.turn.controlled
    // A phone chooses no relays of its own for a room: the maker's node is the way to change its route.
    val route = routeAction(powers)
    // Calls on a node or a Bothy go its way; elsewhere this phone's call settings decide.
    val callSettings = !textOnly && !powers.node && powers.door != RoomDoor.BOTHY
    val join = joinStep(approvedOrNamed, powers)
    // A keeper room that has said where its door stands is met by that word alone: a link
    // that knocks lets people straight in once the keeper stops asking.
    val joinReady = powers.askFirst?.state?.takeIf { powers.door == RoomDoor.KEEPER }?.on ?: approvedOrNamed
    val servicesStep = when {
        !controlledRoute -> routeWho(powers, "route")
        !controlledFiles -> roomFilesWho(powers)
        !controlledCalls -> if (callSettings) "Pair a Spry call relay with no public fallback, or run one on this phone."
            else routeWho(powers, "call relay")
        else -> "Check the message route, file storage and call fallback with the room owner."
    }
    val servicesAction = when {
        !controlledRoute -> route
        !controlledFiles -> null
        !controlledCalls && callSettings -> PrivacyAction.CallRelays to "Review call relays"
        else -> null
    }
    return listOf(
        PrivacyMilestone("Start with an encrypted room",
            "Messages are encrypted on the devices in this room.", "This protection is already active.", true),
        PrivacyMilestone("Decide who can join",
            "Forwarded links can travel further than intended. Named members or approval give you a say in who enters.",
            join.step, joinReady, join.action, join.label,
            "Help me check who can join my KithMoot room. Explain approval, named members and what to do about links already shared.",
            observed = join.evidence, toggle = join.toggle),
        deliveryMilestone(deliveryReceipts, room = true, quiet = quiet),
        PrivacyMilestone("Choose this room’s message route",
            "Relay operators can see when devices connect and when encrypted traffic passes through.",
            routeWho(powers, "route"),
            relays.chosen || relays.off, route?.first, route?.second.orEmpty(),
            "Help me inspect this room’s relay, Bothy or KithMoot node routes. Explain who operates each and how to test them with another participant.",
            observed = relays.service),
        PrivacyMilestone("Agree where room files go",
            "A shared storage policy tells people who can see upload timing and encrypted file sizes.",
            roomFilesWho(powers),
            files.chosen || files.off,
            agent = "Show me how to check whether this room uses shared storage or individual choices, and how the owner can choose trusted storage or switch uploads off.",
            observed = files.service),
        PrivacyMilestone("Keep call IPs off direct connections",
            if (textOnly) "Calls are unavailable on this room’s current route."
            else "Relay-only calls keep your IP address out of direct connections to other callers.",
            when {
                textOnly -> "Check call privacy again if you move this room to a route with calls."
                powers.node -> "Calls in this room go through its node, so other callers do not see your IP address."
                else -> "For direct calls, turn on Hide my IP address and test a connection."
            },
            textOnly || call.protectsPeerIp, PrivacyAction.Calls.takeIf { callSettings }, "Open call settings",
            agent = "Help me check whether this room allows direct calls and how my device can use and test relay-only calls.",
            observed = call.turn.service.takeUnless { textOnly }),
        PrivacyMilestone("Know who carries calls",
            if (textOnly) "This room uses no call relay on its current route."
            else "Choosing a relay tells you who can see call timing and connection addresses.",
            when {
                textOnly -> "Review TURN if you move to a route with calls."
                !callSettings -> routeWho(powers, "call relay")
                else -> "Choose a trusted call relay, or use a room on a trusted node. Try a call with another participant."
            },
            textOnly || call.turn.chosen, PrivacyAction.CallRelays.takeIf { callSettings }, "Review call relays",
            agent = "Help me identify what TURN relay my device uses in this KithMoot room and suggest a two-device test.",
            observed = call.turn.service.takeUnless { textOnly }),
        PrivacyMilestone("Bring the room’s services under your control",
            "Running the room’s services gives the people in it more control over access and logs.",
            servicesStep,
            controlledRoute && controlledFiles && controlledCalls,
            servicesAction?.first,
            servicesAction?.second.orEmpty(),
            "Help the room owner plan a move to infrastructure we control. Check message relays, Wildbloom, TURN and public fallback. Propose a test before moving participants.",
            requirements = listOf(
                "Controlled or nearby-only message route" to controlledRoute,
                "Controlled room storage or uploads off" to controlledFiles,
            ) + if (textOnly) emptyList() else listOf("Managed call relay with no reported public fallback" to controlledCalls)),
    ) + roadmap
}
