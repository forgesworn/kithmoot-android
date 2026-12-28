package dev.forgesworn.kithmoot.ui.room

import android.text.format.DateFormat
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Badge
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.ViewKanban
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.forgesworn.kithmoot.epoch.NativeHostingLifecycle
import dev.forgesworn.kithmoot.account.shortNpub
import dev.forgesworn.kithmoot.protocol.Lane
import dev.forgesworn.kithmoot.relay.LinkRelayAddress
import dev.forgesworn.kithmoot.session.GROUP_NO_STORAGE
import dev.forgesworn.kithmoot.ui.RoomState
import dev.forgesworn.kithmoot.ui.settings.CallPrivacy
import dev.forgesworn.kithmoot.ui.settings.FILE_METADATA
import dev.forgesworn.kithmoot.ui.settings.PrivacyAction
import dev.forgesworn.kithmoot.ui.settings.PrivacyDetails
import dev.forgesworn.kithmoot.ui.settings.PrivacyDial
import dev.forgesworn.kithmoot.ui.settings.PrivacyMilestone
import dev.forgesworn.kithmoot.ui.settings.PrivacyRoute
import dev.forgesworn.kithmoot.ui.settings.PrivacyTrust
import dev.forgesworn.kithmoot.ui.settings.RELAY_METADATA
import dev.forgesworn.kithmoot.ui.settings.RoomDoor
import dev.forgesworn.kithmoot.ui.settings.RoomPrivacyPowers
import dev.forgesworn.kithmoot.ui.settings.callPrivacyChecks
import dev.forgesworn.kithmoot.ui.settings.privacyLevel
import dev.forgesworn.kithmoot.ui.settings.privacyRelayRoute
import dev.forgesworn.kithmoot.ui.settings.privacyRoomFiles
import dev.forgesworn.kithmoot.ui.settings.roomEncryptionCredit
import dev.forgesworn.kithmoot.ui.settings.sharedKeyCredit
import java.util.Date

/*
 * Room info (design-calm-shell 5.4, 9.5): one full-screen page in place of
 * the long details sheet, with its rows opening subpages in the same place.
 * The order and the words are the web's. What each subpage holds is the
 * room screen's own controls, passed in, so they keep their behaviour.
 */

internal enum class RoomInfoPage(val title: String) {
    MAIN("Room info"), INVITE("Invite link"), PRIVACY("Privacy and connection"), NAME("Name and picture"),
}

/** The line under the room's name in Room info, as the web writes it. */
internal fun roomInfoWho(state: RoomState): String {
    if (state.privateConversation) return if (state.quiet) "Quiet chat · Only members can join" else "Private chat · Only members can join"
    val agents = state.tiles.count { it.participant in state.agentParticipants }
    val people = state.tiles.size - agents
    val who = if (state.tiles.isEmpty()) "" else "$people ${if (people == 1) "person" else "people"}" +
        if (agents > 0) ", $agents agent${if (agents == 1) "" else "s"}" else ""
    val admits = when {
        nearbyMemberOnly(state) -> "Joining over Bluetooth needs a nearby code"
        // A retired link lets nobody new in, and an ended room has no door.
        state.nativeHosting?.lifecycle in setOf(NativeHostingLifecycle.RETIRED, NativeHostingLifecycle.CLOSED) -> "Only members can join"
        // The phone that keeps a room asks its owner about everybody new.
        state.asksBeforeLettingIn || state.nativeHosting != null -> "People ask to join"
        state.membersOnly -> "Only members can join"
        else -> "Anyone with the link can join"
    }
    return listOf(who, admits).filter { it.isNotEmpty() }.joinToString(" · ")
}

/** "Ends in 3 days · Self-destructs", or empty for a room that does not end. */
internal fun roomInfoEnds(endsAt: Long?, destruct: Boolean, endsLine: (Long) -> String = { dev.forgesworn.kithmoot.session.conferenceEndsLine(it) }): String {
    val ends = endsAt?.let(endsLine).orEmpty()
    if (ends.isEmpty()) return if (destruct) "Self-destructs if it is ended for everyone" else ""
    return listOf(ends, if (destruct) "Self-destructs" else "").filter { it.isNotEmpty() }.joinToString(" · ")
}

internal fun roomInfoDisappearingNotice(seconds: Long): String? =
    if (seconds > 0L) dev.forgesworn.kithmoot.protocol.disappearingRoomNotice(seconds) else null

/** How the room's messages travel, for the Privacy and connection row. */
internal fun roomInfoRoute(state: RoomState): String = "Encrypted · " + when {
    state.nodeHosted!=null -> "KithMoot node"
    state.anonymous -> "onion relays"
    state.route.nearby && !state.route.internet -> "nearby Bluetooth"
    else -> "public relays"
}

internal data class RoomPrivacyCheck(val label: String, val points: Int, val max: Int, val detail: String)

internal data class RoomPrivacyRoutes(val relays: PrivacyRoute, val files: PrivacyRoute, val call: CallPrivacy)

/** The Settings page that holds a room dial step's fix, where the fix lives in Settings. */
internal fun privacySettingsPage(action: PrivacyAction): dev.forgesworn.kithmoot.ui.settings.SettingsPage? = when (action) {
    PrivacyAction.PairNode -> dev.forgesworn.kithmoot.ui.settings.SettingsPage.NODE
    PrivacyAction.Calls, PrivacyAction.CallRelays -> dev.forgesworn.kithmoot.ui.settings.SettingsPage.CALLS
    else -> null
}

/** The room's messages go over its selected Bothy. */
internal fun usesBothyRoute(state: RoomState, privateFileRoute: Boolean): Boolean =
    privateFileRoute && state.roomRelayUrls.isNotEmpty() && state.roomRelayUrls.all { LinkRelayAddress.canonical(it) != null } && state.lane != Lane.SHELTERED

/** What this person can change in this room, for the privacy dial: in step with the web's `roomPrivacyPowers`. */
internal fun roomPrivacyPowers(state: RoomState, privateFileRoute: Boolean): RoomPrivacyPowers {
    val keeper = state.roomKeeper != null
    return RoomPrivacyPowers(
        door = when {
            keeper -> RoomDoor.KEEPER
            state.nativeHosting != null -> RoomDoor.NATIVE
            usesBothyRoute(state, privateFileRoute) -> RoomDoor.BOTHY
            else -> state.linkDoor
        },
        // The room's own authority, not whoever made a link: only it can move the room.
        maker = state.roomMaker || state.canMoveRoomToNode,
        move = state.canMoveRoomToNode && !state.movingRoomToNode,
        recover = state.canRecoverExposedLink,
        keeper = keeper,
        node = state.nodeHosted != null,
        askFirst = state.askFirst.takeIf { keeper },
        browserAskFirst = state.browserAskFirst?.takeIf { !keeper && state.nodeHosted == null && !usesBothyRoute(state, privateFileRoute) }
            ?.let { dev.forgesworn.kithmoot.ui.settings.browserAskFirstSwitch(it) },
    )
}

internal fun roomPrivacyRoutes(
    state: RoomState, deviceCall: CallPrivacy, deviceFiles: String?, privateFileRoute: Boolean,
): RoomPrivacyRoutes {
    val node = state.nodeHosted
    val nodeRoute = node?.let { PrivacyRoute(if (it.pairedNode) PrivacyTrust.CONTROLLED else PrivacyTrust.CHOSEN,
        "${if (it.pairedNode) "Your paired KithMoot node" else "This room’s KithMoot node"} · ${it.host}.") }
    val relays = nodeRoute ?: when {
        !state.route.internet -> PrivacyRoute(PrivacyTrust.OFF, "This room sends messages over nearby Bluetooth.")
        usesBothyRoute(state, privateFileRoute) -> PrivacyRoute(PrivacyTrust.CHOSEN, "This room uses its selected Bothy.")
        else -> privacyRelayRoute(state.roomRelayUrls, state.lane == Lane.SHELTERED)
    }
    val files = when {
        state.anonymous || !state.route.internet ->
            PrivacyRoute(PrivacyTrust.OFF, "File uploads are unavailable on this room’s route.")
        state.roomStorageNodes != null -> privacyRoomFiles(state.roomStorageNodes)
        node?.existingRoom == false || state.roomFilesLine == GROUP_NO_STORAGE ->
            PrivacyRoute(PrivacyTrust.OFF, "File uploads are off for this room.")
        state.roomFilesLine != null -> PrivacyRoute(PrivacyTrust.CHOSEN, "Files go to the storage nodes named by this room.")
        privateFileRoute -> PrivacyRoute(PrivacyTrust.CHOSEN, "Files go to this room’s selected Bothy when permitted.")
        else -> PrivacyRoute(PrivacyTrust.UNKNOWN, "Members choose where uploads go." +
            (deviceFiles?.let { " On this device: $it" } ?: ""))
    }
    val call = when {
        state.anonymous || state.route.nearby -> {
            val off = PrivacyRoute(PrivacyTrust.OFF, "Calls are unavailable on this room’s route.")
            CallPrivacy(true, off, off, off.service)
        }
        state.chatOnly -> {
            val off = PrivacyRoute(PrivacyTrust.OFF, "This room is open for text only.")
            CallPrivacy(true, off, off, off.service)
        }
        nodeRoute != null -> CallPrivacy(true,
            PrivacyRoute(PrivacyTrust.OFF, "Calls use the room’s node without separate STUN discovery."), nodeRoute)
        else -> deviceCall.copy(hideIp = state.callRelayOnly ?: deviceCall.hideIp)
    }
    return RoomPrivacyRoutes(relays, files, call)
}

internal fun roomPrivacyChecks(
    state: RoomState,
    deviceCall: CallPrivacy = CallPrivacy(),
    deviceFiles: String? = null,
    privateFileRoute: Boolean = false,
): List<RoomPrivacyCheck> = roomPrivacyChecks(state, roomPrivacyRoutes(state, deviceCall, deviceFiles, privateFileRoute))

internal fun roomPrivacyChecks(state: RoomState, routes: RoomPrivacyRoutes): List<RoomPrivacyCheck> {
    val (relays, files, call) = routes
    val approved = state.asksBeforeLettingIn
    val members = state.membersOnly || state.privateConversation
    val messageRoute = if (state.anonymous && state.roomRelayUrls.isNotEmpty()) {
        RoomPrivacyCheck("Room message relays", 3, 15,
            "Orbot routes messages to onion relays and hides this device’s public IP from them. Relay operators can still see traffic timing. Operator control is unconfirmed.")
    } else RoomPrivacyCheck("Room message relays", relays.points(15), 15, relays.detail(RELAY_METADATA))
    return listOf(
        RoomPrivacyCheck("Who can join", if (approved || members) 15 else 0, 15,
            when {
                approved -> "New devices need approval to join."
                members -> "The room restricts access to listed members."
                else -> "Anyone with a valid shared link can join. Use a member-restricted room or an invitation that needs approval."
            }),
        RoomPrivacyCheck("Activity signals", if (state.quiet) 9 else 0, 9,
            if (state.quiet) "Quiet mode limits the room’s live activity signals."
            else "This room uses normal activity signals. Use a Quiet chat for a conversation with fewer live signals."),
        RoomPrivacyCheck(roomEncryptionCredit.label, roomEncryptionCredit.points, roomEncryptionCredit.max, roomEncryptionCredit.detail),
        RoomPrivacyCheck(sharedKeyCredit.label, sharedKeyCredit.points, sharedKeyCredit.max, sharedKeyCredit.detail),
        messageRoute,
        RoomPrivacyCheck("Room file storage", files.points(9, storage = true), 9, files.detail(FILE_METADATA)),
    ) + callPrivacyChecks(call, peers = 6, stun = 3, turn = 3).map {
        RoomPrivacyCheck(it.label, it.points, it.max, it.detail)
    }
}

@Composable
private fun RoomPrivacyScore(score: Int) {
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Room privacy score · $score / 100", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        LinearProgressIndicator(progress = { score / 100f }, modifier = Modifier.fillMaxWidth(),
            color = Color.hsl(4f + score * 1.26f, .68f, .45f))
    }
}

@Composable
private fun RoomPrivacyBreakdown(checks: List<RoomPrivacyCheck>) {
    InfoHeading("How this room is scored")
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (check in checks) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(check.label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                Text("${check.points} / ${check.max}", style = MaterialTheme.typography.labelLarge)
            }
            Text(check.detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** A member's name as their tile shows it, and "Ada (you)" for this person. */
internal fun memberName(state: RoomState, tile: ParticipantTile): String {
    val name = ownName(tile, state.profiles, tile.participant)
    if (tile.isSelf) return if (name != null) "$name (you)" else "You"
    // Never a key for somebody with no name (design-calm-shell C7); a key only tells two of the same name apart.
    return name?.let { keyedName(it, tile.participant, sameNamed(state.tiles, state.profiles)) } ?: NAMELESS
}

/** The people whom the room's owner can remove, by the names that the room
 * shows. A key takes the place of a name that nobody has given, and tells two
 * of the same name apart, whether they are here now or not. */
internal fun removable(state: RoomState, members: List<Pair<String, String>>): List<Pair<String, String>> {
    val tiles = state.tiles.associateBy { it.participant }
    val names = members.mapNotNull { (person, _) -> ownName(tiles[person], state.profiles, person)?.let { person to it } }.toMap()
    val alike = sameNamed(state.tiles, state.profiles) +
        names.entries.groupBy({ it.value.trim().lowercase() }, { it.key }).values.filter { it.size > 1 }.flatten()
    return members.map { (person, otherwise) -> person to (names[person]?.let { keyedName(it, person, alike) } ?: otherwise) }
}

/**
 * Room info. [page] is where it is open to; back goes to the first page,
 * then closes. The slots are the room screen's existing controls for each
 * subpage, and [authority] the room authority's own tools at the foot.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun RoomInfo(
    state: RoomState,
    page: RoomInfoPage,
    onPage: (RoomInfoPage) -> Unit,
    onClose: () -> Unit,
    callLabel: String?,
    onCall: () -> Unit,
    onInvite: (() -> Unit)?,
    onSearch: () -> Unit,
    onBoard: (() -> Unit)?,
    boardNeedsYou: Int,
    canRename: Boolean,
    onMessagePrivately: ((String) -> Unit)?,
    onAddDevice: (() -> Unit)?,
    onRenewRoomAccess: (() -> Unit)?,
    onOpenCards: (() -> Unit)?,
    onAllBoards: (() -> Unit)?,
    onLeave: () -> Unit,
    invite: @Composable () -> Unit,
    privacy: @Composable () -> Unit,
    name: @Composable () -> Unit,
    authority: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    privacyChecks: List<RoomPrivacyCheck>,
    milestones: List<PrivacyMilestone>,
    deliveryReceipts: Boolean,
    onDeliveryReceipts: ((Boolean) -> Unit)?,
    /** Opens a page of the app's Settings, leaving the room running; null where there is no way there. */
    onOpenSettings: ((dev.forgesworn.kithmoot.ui.settings.SettingsPage) -> Unit)? = null,
    /** An admin turned a keeper room's "Ask before letting people in". */
    onAskFirst: (Boolean) -> Unit = {},
) {
    val preview = rememberSaveable(state.roomId) { mutableStateOf<Int?>(null) }
    var confirmAskFirst by rememberSaveable(state.roomId) { mutableStateOf(false) }
    if (confirmAskFirst) AskFirstConfirm(maker = state.browserAskFirst != null,
        onDismiss = { confirmAskFirst = false }, onConfirm = { confirmAskFirst = false; onAskFirst(true) })
    val level = privacyLevel(milestones)
    var details by remember { mutableStateOf(false) }
    val detailAnchor = remember { BringIntoViewRequester() }
    var revealDetails by remember { mutableStateOf(false) }
    LaunchedEffect(revealDetails) {
        if (revealDetails) {
            detailAnchor.bringIntoView()
            revealDetails = false
        }
    }
    val showDetails: () -> Unit = { details = true; revealDetails = true }
    val scrollState = key(page) { rememberScrollState() }
    Column(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().heightIn(min = 64.dp).padding(end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { if (page == RoomInfoPage.MAIN) onClose() else onPage(RoomInfoPage.MAIN) }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, if (page == RoomInfoPage.MAIN) "Close room info" else "Back")
            }
            Text(page.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        }
        // The invite page scrolls itself, so it takes the space as it is.
        if (page == RoomInfoPage.INVITE) Box(Modifier.fillMaxWidth().weight(1f).navigationBarsPadding()) { invite() }
        else Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(scrollState).navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            when (page) {
                RoomInfoPage.INVITE -> Unit
                RoomInfoPage.PRIVACY -> {
                    // Only real controls: Move room to your node sits at the top of the details,
                    // Replace this room's shared key on the invite page, and the rest in Settings.
                    val actions = buildMap {
                        if (state.canMoveRoomToNode) put(PrivacyAction.MoveRoom, showDetails)
                        if (onInvite != null && state.canRecoverExposedLink) put(PrivacyAction.ReplaceKey, onInvite)
                        if (onOpenSettings != null) for (action in PrivacyAction.entries) {
                            privacySettingsPage(action)?.let { settings -> put(action) { onOpenSettings(settings) } }
                        }
                    }
                    PrivacyDial(milestones, room = true, actions = actions, preview = preview, onToggle = { _, to ->
                        // The first turn on changes the room's link for good, so it says what changes first.
                        // Off, and on again in a room whose link already knocks, are plain switches.
                        // A browser room mid-recording says why it cannot change before asking anything.
                        val blocked = state.browserAskFirst != null && askFirstRecordingBlock(state) != null
                        if (to && !state.ownerApprovedAccess && !blocked) confirmAskFirst = true else onAskFirst(to)
                    }) { action, pin ->
                        if (action == PrivacyAction.Messages && onDeliveryReceipts != null) {
                            dev.forgesworn.kithmoot.ui.settings.SettingsSwitchRow(
                                dev.forgesworn.kithmoot.ui.DeliveryWords.SETTING_LABEL,
                                "Applies to every conversation on this device.", checked = deliveryReceipts,
                            ) { pin(); onDeliveryReceipts(it) }
                        }
                    }
                    roomInfoDisappearingNotice(state.disappearingSeconds)?.let { notice ->
                        Text(notice, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 4.dp))
                    }
                    PrivacyDetails(details) { details = it }
                    if (details) Column(Modifier.bringIntoViewRequester(detailAnchor),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        RoomPrivacyScore(privacyChecks.sumOf { it.points })
                        state.pqProtection?.let { pq ->
                            val label = when (pq.mode) {
                                "active" -> "Post-quantum hybrid (ML-KEM-768 + secp256k1 · ${pq.pqDevices}/${pq.totalDevices} devices)"
                                "mixed" -> "Post-quantum hybrid mixed (${pq.pqDevices}/${pq.totalDevices} devices)"
                                else -> "Classical key agreement"
                            }
                            Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        privacy()
                        RoomPrivacyBreakdown(privacyChecks)
                    }
                }
                RoomInfoPage.NAME -> name()
                RoomInfoPage.MAIN -> MainPage(state, onPage, callLabel, onCall, onInvite, onSearch, onBoard, onAllBoards, boardNeedsYou, canRename,
                    onMessagePrivately, onAddDevice, onRenewRoomAccess, onOpenCards, onLeave, level, authority)
            }
        }
    }
}

@Composable
private fun MainPage(
    state: RoomState,
    onPage: (RoomInfoPage) -> Unit,
    callLabel: String?,
    onCall: () -> Unit,
    onInvite: (() -> Unit)?,
    onSearch: () -> Unit,
    onBoard: (() -> Unit)?,
    onAllBoards: (() -> Unit)?,
    boardNeedsYou: Int,
    canRename: Boolean,
    onMessagePrivately: ((String) -> Unit)?,
    onAddDevice: (() -> Unit)?,
    onRenewRoomAccess: (() -> Unit)?,
    onOpenCards: (() -> Unit)?,
    onLeave: () -> Unit,
    privacyLevel: Int,
    authority: @Composable () -> Unit,
) {
    // Who: the room's picture, name, who is here and who may join.
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (!state.privateConversation && !state.quiet && !state.anonymous) PrivateLogo(state.logo ?: state.projectBrand?.image, roomTitle(state), Modifier.size(72.dp))
        Text(roomTitle(state), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Text(roomInfoWho(state), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        val ends = roomInfoEnds(state.endsAt?.takeIf { !state.conferenceEnded }, state.destruct)
        if (ends.isNotEmpty()) Text(ends, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (callLabel != null) QuickAction(Icons.Outlined.Call, callLabel, onCall)
        if (onInvite != null) QuickAction(Icons.Outlined.PersonAdd, "Invite", onInvite)
        QuickAction(Icons.Filled.Search, "Search", onSearch)
    }

    InfoHeading("Members")
    // People first, then agents, as the web lists them.
    val ordered = state.tiles.filter { it.participant !in state.agentParticipants } + state.tiles.filter { it.participant in state.agentParticipants }
    for (tile in ordered) {
        val name = memberName(state, tile)
        val agent = tile.participant in state.agentParticipants
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ProfileAvatar(tile.participant, name, state.profiles[tile.participant], Modifier.size(40.dp))
            // The name and its badge share one weighted slot. A weighted name beside a weighted
            // spacer got half the spare width, so "TheCryptoDonkey (you)" broke mid-word.
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(name, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyLarge)
                if (agent) Text("Agent", Modifier.border(1.dp, MaterialTheme.colorScheme.tertiary, RoundedCornerShape(50)).padding(horizontal = 8.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.tertiary)
            }
            if (onMessagePrivately != null && tile.participant in state.privateConversationPeers) IconButton(onClick = { onMessagePrivately(tile.participant) }, enabled = !state.privateConversationBusy) {
                Icon(Icons.AutoMirrored.Outlined.Chat, "Message $name privately")
            }
        }
    }

    InfoHeading("This room")
    if (onBoard != null) InfoRow(Icons.Outlined.ViewKanban, "Board", if (boardNeedsYou > 0) "$boardNeedsYou need${if (boardNeedsYou == 1) "s" else ""} you" else "", onBoard)
    if (onAllBoards != null) InfoRow(Icons.Outlined.ViewKanban, if (onBoard != null) "All boards" else "Boards", "Every room's tasks, in one place", onAllBoards)
    if (onInvite != null) InfoRow(Icons.Outlined.Link, RoomInfoPage.INVITE.title, "") { onPage(RoomInfoPage.INVITE) }
    InfoRow(Icons.Outlined.Lock, RoomInfoPage.PRIVACY.title, "${roomInfoRoute(state)}\nRoom privacy level $privacyLevel of 11") {
        onPage(RoomInfoPage.PRIVACY)
    }
    if (canRename) InfoRow(Icons.Outlined.Edit, RoomInfoPage.NAME.title, if (state.privateConversation) "Your name for this chat" else "Anyone here can change them") { onPage(RoomInfoPage.NAME) }

    val accessExpiry = state.roomAccessExpiresAt.takeIf { !state.conferenceEnded && state.movedOn == null }
    if (onAddDevice != null || onOpenCards != null || state.secondary || accessExpiry != null) {
        InfoHeading("You")
        if (state.secondary) Text("You are here as another of your own devices.", style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 4.dp))
        if (accessExpiry != null) PhoneRoomAccess(accessExpiry, state.renewingRoomAccess, onRenewRoomAccess)
        if (onAddDevice != null) InfoRow(Icons.Outlined.Devices, "Use another device here too", if (state.pairingWaiting) "Waiting for your signer…" else "", onAddDevice)
        if (onOpenCards != null) InfoRow(Icons.Outlined.Badge, "Contact cards", "", onOpenCards)
    }

    HorizontalDivider(Modifier.padding(vertical = 8.dp))
    TextButton(onClick = onLeave, modifier = Modifier.heightIn(min = 48.dp)) {
        Text(if (state.privateConversation) "Leave private chat…" else "Leave room…", color = MaterialTheme.colorScheme.error)
    }
    authority()

    val uri = LocalUriHandler.current
    Row(Modifier.fillMaxWidth().padding(vertical = 16.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        Text("Something unsafe or illegal?", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick = { uri.openUri(REPORT_ABUSE_URL) }) { Text("Report abuse") }
    }
}

@Composable
private fun PhoneRoomAccess(expiresAt: Long, renewing: Boolean, onRenew: (() -> Unit)?) {
    val context = LocalContext.current
    val expiry = remember(context, expiresAt) {
        val instant = Date(expiresAt * 1000)
        val date = DateFormat.getMediumDateFormat(context).format(instant)
        val time = DateFormat.getTimeFormat(context).format(instant)
        "$date at $time"
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Access on this phone", style = MaterialTheme.typography.bodyLarge)
        Text("Valid until $expiry", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (onRenew != null) {
            TextButton(onClick = onRenew, enabled = !renewing, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(if (renewing) "Renewing access…" else "Renew access")
            }
        } else {
            Text("Reopen with Internet to renew access.", style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
internal fun InvitationCloseRow(
    room: String,
    keeper: String,
    present: Boolean,
    busy: Boolean,
    onClose: (String, String) -> Unit,
) {
    var confirming by remember(room, keeper, present) { mutableStateOf(false) }
    TextButton(
        onClick = { confirming = true },
        enabled = present && !busy,
        modifier = Modifier.heightIn(min = 48.dp),
    ) {
        Text(if (busy) "Asking the keeper…" else "Close room for everyone…",
            color = if (present && !busy) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (!present) Text("The keeper must be in the room to close it.", style = MaterialTheme.typography.bodySmall)
    if (confirming && present && !busy) AlertDialog(
        onDismissRequest = { confirming = false },
        title = { Text("Close this room for everyone?") },
        text = { Text("The invite link will stop working and the keeper will leave the room.") },
        confirmButton = {
            TextButton(onClick = { confirming = false; onClose(room, keeper) }) {
                Text("Close room", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = { confirming = false }) { Text("Cancel") } },
    )
}

internal const val ASK_FIRST_CONFIRM_TITLE = "Ask before letting people in?"
internal const val ASK_FIRST_CONFIRM_TEXT = "This room gets a new link, and the old one stops letting people in. " +
    "Everyone already here stays in. Anyone who had the old link can still read messages from before the switch."
/** A browser maker's warning, the web's word for word: the maker's own devices are the only door. */
internal const val ASK_FIRST_MAKER_CONFIRM_TEXT = "Only you can let people in, from this device and any of yours that had the room open " +
    "when it changed. Nobody new can join while none of them has it open. $ASK_FIRST_CONFIRM_TEXT"
internal const val ASK_FIRST_RECORDING = "Somebody is recording this call. Try again once the recording stops."

/**
 * Why a browser room cannot change to asking first yet: a recording runs, this phone's or a
 * member's, and a new key mid-recording would cut it. Only the first turn; once the link
 * knocks, turning the switch changes no key. As the web's `askFirstBlocked`.
 */
internal fun askFirstRecordingBlock(state: RoomState): String? =
    ASK_FIRST_RECORDING.takeIf {
        state.browserAskFirst?.knocks != true && (state.nativeRecording ||
            state.recording !is dev.forgesworn.kithmoot.protocol.RecordingView.Off ||
            state.recordingWarnings.any { warning -> warning.view !is dev.forgesworn.kithmoot.protocol.RecordingView.Off })
    }

/** Said before a room's link changes for good: a browser room's [maker] also hears that only their devices let people in. */
@Composable
private fun AskFirstConfirm(maker: Boolean, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(ASK_FIRST_CONFIRM_TITLE) },
        text = { Text(if (maker) ASK_FIRST_MAKER_CONFIRM_TEXT else ASK_FIRST_CONFIRM_TEXT) },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Ask first") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Where a report goes, the same page the web and the site link to. */
internal const val REPORT_ABUSE_URL = "https://kithmoot.forgesworn.dev/report/"

/** One of Room info's quick actions: a tile, its picture over its word. */
@Composable
private fun RowScope.QuickAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    Surface(onClick = onClick, modifier = Modifier.weight(1f).heightIn(min = 64.dp), shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(vertical = 10.dp, horizontal = 4.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(icon, null, Modifier.size(22.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun InfoHeading(text: String) {
    Text(text, Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 4.dp).semantics { heading() },
        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** A row that opens a subpage or does one thing: its title, a line under it, and ›. */
@Composable
private fun InfoRow(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(onClick = onClick).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle.isNotEmpty()) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Box { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}
