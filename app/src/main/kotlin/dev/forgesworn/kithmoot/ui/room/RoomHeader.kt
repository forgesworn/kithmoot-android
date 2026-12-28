package dev.forgesworn.kithmoot.ui.room

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.HowToVote
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.forgesworn.kithmoot.ui.RoomState

/*
 * The room screen's header pieces (design-calm-shell 5.2, 5.3): the line
 * under the name, the ⋮ menu, the call banner that replaced the Call tab,
 * the bar for reading the chat while on a call, and the empty room's one
 * way in. Words match the web app's, less what Android cannot honour yet.
 */

/** Who is here, under the room's name: "3 here", or "2 people, 1 agent"
 *  when agents are among them. The web says the same after its
 *  conversation's name, which Android, with one conversation, leaves off. */
internal fun presenceLine(participants: Collection<String>, agents: Set<String>): String {
    if (participants.isEmpty()) return ""
    val agentCount = participants.count { it in agents }
    if (agentCount == 0) return "${participants.size} here"
    val people = participants.size - agentCount
    return "$people ${if (people == 1) "person" else "people"}, $agentCount agent${if (agentCount == 1) "" else "s"}"
}

/** The ⋮ menu's items, in its three groups, as the web's room menu has them. */
internal enum class RoomMenuItem(val label: String) {
    ROOM_INFO("Room info"), SEARCH("Search in room"), ACCOUNT("Account…"), INVITE("Invite people…"), AGENTS("Add an agent…"), VEIL_POLLS("Veil polls…"), INTRODUCTIONS("Room introductions…"), MODERATOR_ENDORSEMENTS("Moderator endorsements…"),
    NOTIFICATIONS("Notifications"), NEW_TASK("New task…"), PIN("Pin"), UNPIN("Unpin"), ADD_TO_PROJECT("Add to project…"),
    LEAVE_ROOM("Leave room…"), LEAVE_PRIVATE("Leave private chat…"),
}

/**
 * What the ⋮ menu offers here, grouped as the dividers fall. An item shows
 * only when it applies.
 *
 * @param pinned null when the room is not saved on this phone, so cannot be pinned.
 */
internal fun roomMenuGroups(
    privateChat: Boolean,
    canInvite: Boolean,
    narrow: Boolean,
    board: Boolean,
    pinned: Boolean?,
    canAddToProject: Boolean,
    /** The room's Notifications sheet can be opened here. */
    notifications: Boolean = true,
    account: Boolean = false,
    veilPolls: Boolean = false,
    introductions: Boolean = false,
    agents: Boolean = false,
    moderatorEndorsements: Boolean = false,
): List<List<RoomMenuItem>> = listOf(
    buildList {
        add(RoomMenuItem.ROOM_INFO)
        if (narrow) add(RoomMenuItem.SEARCH)
        if (account) add(RoomMenuItem.ACCOUNT)
        if (canInvite && !privateChat) add(RoomMenuItem.INVITE)
        if (agents && !privateChat) add(RoomMenuItem.AGENTS)
        if (veilPolls && !privateChat) add(RoomMenuItem.VEIL_POLLS)
        if (introductions && !privateChat) add(RoomMenuItem.INTRODUCTIONS)
        if (moderatorEndorsements && !privateChat) add(RoomMenuItem.MODERATOR_ENDORSEMENTS)
    },
    buildList {
        if (notifications) add(RoomMenuItem.NOTIFICATIONS)
        if (board) add(RoomMenuItem.NEW_TASK)
        if (pinned != null) add(if (pinned) RoomMenuItem.UNPIN else RoomMenuItem.PIN)
        if (canAddToProject && !privateChat) add(RoomMenuItem.ADD_TO_PROJECT)
    },
    listOf(if (privateChat) RoomMenuItem.LEAVE_PRIVATE else RoomMenuItem.LEAVE_ROOM),
).filter { it.isNotEmpty() }

private fun RoomMenuItem.icon(muted: Boolean): ImageVector = when (this) {
    RoomMenuItem.ROOM_INFO -> Icons.Outlined.Info
    RoomMenuItem.ACCOUNT -> Icons.Outlined.AccountCircle
    RoomMenuItem.NOTIFICATIONS -> if (muted) Icons.Outlined.NotificationsOff else Icons.Outlined.Notifications
    RoomMenuItem.SEARCH -> Icons.Filled.Search
    RoomMenuItem.INVITE, RoomMenuItem.AGENTS, RoomMenuItem.INTRODUCTIONS -> Icons.Filled.PersonAdd
    RoomMenuItem.VEIL_POLLS, RoomMenuItem.MODERATOR_ENDORSEMENTS -> Icons.Outlined.HowToVote
    RoomMenuItem.NEW_TASK -> Icons.Outlined.TaskAlt
    RoomMenuItem.PIN, RoomMenuItem.UNPIN -> Icons.Outlined.PushPin
    RoomMenuItem.ADD_TO_PROJECT -> Icons.Outlined.CreateNewFolder
    RoomMenuItem.LEAVE_ROOM, RoomMenuItem.LEAVE_PRIVATE -> Icons.AutoMirrored.Filled.Logout
}

/** ⋮ and its menu. Leave is said in the danger colour, as on the web; a
 *  muted room's Notifications shows the bell-off glyph. */
@Composable
internal fun RoomMoreMenu(groups: List<List<RoomMenuItem>>, muted: Boolean = false, onChoose: (RoomMenuItem) -> Unit) {
    var open by remember { mutableStateOf(false) }
    // In its own box, so the menu drops from ⋮ rather than from the bar's start.
    Box {
    IconButton(onClick = { open = true }) { Icon(Icons.Filled.MoreVert, "More for this room") }
    DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.widthIn(min = 220.dp)) {
        groups.forEachIndexed { index, group ->
            if (index > 0) HorizontalDivider()
            for (item in group) {
                val danger = item == RoomMenuItem.LEAVE_ROOM || item == RoomMenuItem.LEAVE_PRIVATE
                val colour = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                DropdownMenuItem(
                    text = { Text(item.label, color = colour, style = MaterialTheme.typography.bodyLarge) },
                    leadingIcon = { Icon(item.icon(muted), null, tint = if (danger) colour else MaterialTheme.colorScheme.onSurfaceVariant) },
                    onClick = { open = false; onChoose(item) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }
    }
    }
}

/** Somebody on the call, named the way their tile names them. */
internal fun callPersonName(state: RoomState, participant: String): String {
    val tile = state.tiles.firstOrNull { it.participant == participant }
    val name = ownName(tile, state.profiles, participant) ?: return NAMELESS
    return if (participant == state.selfParticipant) name else keyedName(name, participant, sameNamed(state.tiles, state.profiles))
}

/** Names in a line: "Rowan", "Rowan and Priya", "Rowan, Priya and Sam", "Rowan, Priya and 2 more". */
internal fun namesLine(names: List<String>): String = when {
    names.isEmpty() -> ""
    names.size == 1 -> names[0]
    names.size <= 3 -> names.dropLast(1).joinToString(", ") + " and " + names.last()
    else -> names.take(2).joinToString(", ") + " and ${names.size - 2} more"
}

/** The banner for a call this device is not on: "Call on · Rowan and Priya". */
internal fun callOnText(state: RoomState): String {
    val names = state.currentCall?.participants.orEmpty().filter { it != state.selfParticipant }.map { callPersonName(state, it) }
    return if (names.isEmpty()) "Call on" else "Call on · ${namesLine(names)}"
}

/** How long the call has run: "4:07", or "1:02:09" past the hour. */
internal fun callElapsed(since: Long, now: Long): String {
    val seconds = (now - since).coerceAtLeast(0)
    val hours = seconds / 3600
    val minutes = (seconds % 3600) / 60
    val rest = seconds % 60
    return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, rest) else "%d:%02d".format(minutes, rest)
}

/** Keep the join choices together under the names on narrow screens. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CallBanner(
    text: String,
    joinEnabled: Boolean,
    onJoin: () -> Unit,
    onJoinWithoutAudio: (() -> Unit)? = null,
    joinLabel: String = "Join",
) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
        FlowRow(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(text, Modifier.align(Alignment.CenterVertically).padding(end = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                if (onJoinWithoutAudio != null) {
                    TextButton(onClick = onJoinWithoutAudio, enabled = joinEnabled,
                        modifier = Modifier.heightIn(min = 48.dp).semantics {
                            onClick(label = "Keep the microphone and sound off on this device", action = null)
                        }) {
                        Icon(Icons.AutoMirrored.Filled.VolumeOff, null, Modifier.size(18.dp))
                        Text("Join without audio", Modifier.padding(start = 6.dp))
                    }
                }
                Button(onClick = onJoin, enabled = joinEnabled, modifier = Modifier.heightIn(min = 48.dp)) { Text(joinLabel) }
            }
        }
    }
}

/** The current call and its controls while reading chat. The controls wrap
 *  when the available width or text size leaves too little space. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OnCallBar(text: String, mic: MicrophoneAction, leaving: Boolean, onMic: () -> Unit,
    onMicSetup: (() -> Unit)?, onReturn: () -> Unit, onLeave: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
        FlowRow(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(text, Modifier.align(Alignment.CenterVertically).padding(end = 8.dp),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onMic, enabled = !leaving, modifier = Modifier.heightIn(min = 48.dp).semantics {
                    contentDescription = "Microphone"
                    stateDescription = mic.status
                    onClick(label = mic.label, action = null)
                }) { Text(mic.label) }
                if (onMicSetup != null) TextButton(
                    onClick = onMicSetup, enabled = !leaving, modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("Mic setup") }
                FilledTonalButton(onClick = onReturn, enabled = !leaving, modifier = Modifier.heightIn(min = 48.dp)) { Text("Return") }
                Button(onClick = onLeave, enabled = !leaving, modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Leave call" },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError)) {
                    Text("Leave")
                }
            }
        }
    }
}

/** "Tally is an agent on this call." or "2 agents are on this call." */
internal fun agentsConsentLine(names: List<String>, count: Int): String =
    if (names.size == 1 && count <= 1) "${names[0]} is an agent on this call." else "${maxOf(count, names.size)} agents are on this call."

/**
 * Asked once a call, the first time this person unmutes with an agent here
 * (design-calm-shell 11): agents cannot hear them unless they say so. In
 * the flow of the call, not a dialog over it; the default stays off.
 */
@Composable
internal fun AgentsConsent(line: String, onNotNow: () -> Unit, onLet: () -> Unit, modifier: Modifier = Modifier) {
    Surface(modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp)) {
        Column(Modifier.padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(line, style = MaterialTheme.typography.bodyLarge)
            Text("Agents cannot hear you unless you say so.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                TextButton(onClick = onNotNow, modifier = Modifier.heightIn(min = 48.dp)) { Text("Not now") }
                Button(onClick = onLet, modifier = Modifier.heightIn(min = 48.dp)) { Text("Let agents hear me") }
            }
        }
    }
}

/** Said for as long as it is true: this person has let the call's agents hear them. */
@Composable
internal fun AgentsHearChip(modifier: Modifier = Modifier) {
    Surface(modifier, color = MaterialTheme.colorScheme.tertiaryContainer, contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(50)) {
        Text("Agents hear you", Modifier.padding(horizontal = 12.dp, vertical = 6.dp), style = MaterialTheme.typography.labelLarge)
    }
}

/** Nobody else is here and nobody has said anything: the one thing to do is get somebody in. */
@Composable
internal fun EmptyRoom(onShare: () -> Unit, onShowQr: () -> Unit, modifier: Modifier = Modifier, note: String = emptyRoomNote(RoomState()),
    onShareNearbyCode: (() -> Unit)? = null) {
    // It scrolls: large text on a small phone is taller than the pane.
    Column(modifier.widthIn(max = 360.dp).verticalScroll(rememberScrollState()).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Nobody else is here yet.", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Button(onClick = onShare, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Share invite link") }
        if (onShareNearbyCode != null) OutlinedButton(onClick = onShareNearbyCode,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Send nearby code") }
        OutlinedButton(onClick = onShowQr, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Show QR code") }
        Text(note, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center)
    }
}

/** Who the link lets in, under the empty room's buttons. A room on a node, or
 *  kept by this phone, lets nobody in on the link alone: they ask, and its
 *  keeper lets them in. On Bluetooth alone they need the nearby code too. */
internal fun emptyRoomNote(state: RoomState): String = when {
    nearbyMemberOnly(state) -> INVITE_NOTE_NEARBY_MEMBER
    state.nativeHosting != null && !state.route.internet -> "People nearby need the link and the nearby code to join, and you let them in."
    state.nativeHosting != null && state.route.nearby ->
        "People with the link ask to join, and you let them in. To join over Bluetooth, they need the nearby code too."
    state.nodeHosted != null || state.nativeHosting != null -> "People with the link ask to join, and you let them in."
    else -> "Anyone with the link can join."
}

/**
 * What the room on screen is called, the way Chats calls it: "Untitled room"
 * for a room nobody has named (not its stored "Room d0559f3c"), and a private
 * chat by the person, or "Private chat" (design-calm-shell 6.2 and C7).
 */
internal fun roomTitle(state: dev.forgesworn.kithmoot.ui.RoomState): String =
    if (state.privateConversation) dev.forgesworn.kithmoot.ui.directChatName(
        chatLabel = state.chatLabel, peerName = state.profiles[state.privatePeer]?.name,
        rosterName = state.tiles.firstOrNull { it.participant == state.privatePeer }?.name,
        rememberedName = dev.forgesworn.kithmoot.ui.start.roomLabel(state.name, state.roomId),
        selfName = state.profiles[state.selfParticipant]?.name,
    ) else dev.forgesworn.kithmoot.ui.start.roomLabel(state.name, state.roomId)
