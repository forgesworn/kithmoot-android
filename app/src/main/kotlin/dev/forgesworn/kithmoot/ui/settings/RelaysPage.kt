package dev.forgesworn.kithmoot.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import dev.forgesworn.kithmoot.account.RelayListCheck
import dev.forgesworn.kithmoot.relay.RelayChoice
import dev.forgesworn.kithmoot.relay.RelaySelection
import dev.forgesworn.kithmoot.relay.RoomRelays
import dev.forgesworn.kithmoot.ui.RELAY_LIST_NOT_CHECKED
import dev.forgesworn.kithmoot.ui.StartState
import dev.forgesworn.kithmoot.ui.start.AccountSettingsActions

private const val MAX_RELAYS = 16
const val RELAYS_SAVED = "Saved on this phone. Account sync is reconnecting."

/** The dialog's line when a published relay list is about to be replaced. */
internal fun replacesPublishedListNotice(count: Int) = "This replaces your published list of $count ${if (count == 1) "relay" else "relays"}."

internal fun keptEntriesNotice(count: Int) = "$count other ${if (count == 1) "entry" else "entries"} in it ${if (count == 1) "is" else "are"} kept."

/**
 * The relay list being edited, held above the page so the bar's Save and the
 * discard question on the way out can see it, and kept across rotation.
 * [dirty] is whether it differs from what was last saved, so putting a change
 * back is not an unsaved edit.
 */
@Stable
class RelayEditorState(initial: List<RelayChoice>, draft: List<RelayChoice> = initial, message: String? = null, failed: Boolean = false) {
    var committed by mutableStateOf(initial)
        private set
    var draft by mutableStateOf(draft)
    /** The last save's result: confirmation, or the reason it was refused. */
    var message by mutableStateOf(message)
    var failed by mutableStateOf(failed)
    val dirty: Boolean get() = draft != committed

    fun edit(next: List<RelayChoice>) { draft = next; message = null; failed = false }

    fun save(actions: AccountSettingsActions) {
        val refusal = actions.saveRelays(draft)
        if (refusal == null) { committed = draft; message = RELAYS_SAVED; failed = false } else { message = refusal; failed = true }
    }

    fun discard() { draft = committed; message = null; failed = false }

    companion object {
        val Saver: Saver<RelayEditorState, Any> = listSaver(
            save = { listOf(encode(it.committed), encode(it.draft), it.message.orEmpty(), it.failed.toString()) },
            restore = { RelayEditorState(decode(it[0]), decode(it[1]), (it[2] as String).ifEmpty { null }, (it[3] as String).toBoolean()) },
        )
        private fun encode(list: List<RelayChoice>) = list.joinToString("\n") { "${it.read}|${it.write}|${it.url}" }
        private fun decode(text: String) = text.lines().filter { it.isNotEmpty() }.map {
            val (read, write, url) = it.split('|', limit = 3)
            RelayChoice(url, read.toBoolean(), write.toBoolean())
        }
    }
}

/** An editor for [choices]; a different account's list starts afresh. */
@Composable
fun rememberRelayEditor(choices: List<RelayChoice>, account: String?): RelayEditorState =
    rememberSaveable(account, saver = RelayEditorState.Saver) { RelayEditorState(choices) }

/**
 * Relays, from inside a room: the ones this room uses and how each is doing,
 * and the fix when one isn't answering. Nothing here changes this phone's own
 * list, which Settings holds.
 */
@Composable
internal fun RoomRelaysPage(room: RoomRelaysView, actions: AccountSettingsActions) {
    var confirmAdd by rememberSaveable { mutableStateOf<String?>(null) }
    var answer by rememberSaveable { mutableStateOf<String?>(null) }
    var failed by rememberSaveable { mutableStateOf(false) }
    var asking by remember { mutableStateOf(false) }

    SettingsNote("These relays pass on this room's messages, encrypted. To change the ones this phone uses, leave the room and open Settings, then Relays.")
    // Said where the button was: the list below is long enough to hide it.
    (if (asking) "Telling everyone in the room…" else answer)?.let { message ->
        Text(message, style = MaterialTheme.typography.bodyMedium,
            color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite })
    }
    if (!asking) room.repair?.let { offer ->
        SettingsNote(offer.text, live = true)
        offer.relay?.let { relay ->
            Button({ confirmAdd = relay }, Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp).heightIn(min = 48.dp)) { Text(offer.label.orEmpty()) }
        }
    }
    Column(Modifier.fillMaxWidth()) {
        for ((index, relay) in room.rows.withIndex()) {
            if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 24.dp), color = MaterialTheme.colorScheme.outlineVariant)
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                val muted = MaterialTheme.colorScheme.onSurfaceVariant
                Text(relayHost(relay.url), style = MaterialTheme.typography.bodyLarge)
                Text(relay.connection, style = MaterialTheme.typography.bodyMedium, color = muted, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                Text(if (relay.everyone) "Everyone in this room uses it" else "Used by this phone", style = MaterialTheme.typography.bodyMedium, color = muted)
            }
        }
    }

    confirmAdd?.let { relay ->
        AlertDialog(onDismissRequest = { confirmAdd = null }, title = { Text("Add this relay for everyone?") },
            text = { Text("Everyone in this room will also connect to ${relayHost(relay)}. Whoever runs it will carry this room's messages and call setup, encrypted, and can see when people are active. Nobody loses a relay they already use.") },
            confirmButton = { TextButton({
                confirmAdd = null
                asking = true; failed = false; answer = null
                actions.addRoomRelay(relay) { message, wrong -> asking = false; answer = message; failed = wrong }
            }) { Text("Add for everyone") } },
            dismissButton = { TextButton({ confirmAdd = null }) { Text("Cancel") } })
    }
}

/**
 * Relays: which servers pass on your rooms' messages. A page body with no
 * heading of its own, for Settings. Inside a room, see [RoomRelaysPage].
 */
@Composable
internal fun RelaysPage(state: StartState, editor: RelayEditorState, actions: AccountSettingsActions) {
    var adding by rememberSaveable { mutableStateOf("") }
    var identify by remember(state.account?.pubkey, state.relayAuthenticationEpoch) { mutableStateOf<String?>(null) }
    val editable = !state.busy && !state.profileBusy
    val draft = editor.draft
    val candidate = adding.trim()
    val candidateValid = candidate.isNotEmpty() && runCatching { RelaySelection.validate(listOf(RelayChoice(candidate))) }.isSuccess
    val atLimit = draft.size >= MAX_RELAYS

    SettingsNote("Relays pass on your rooms' messages, encrypted. Read means KithMoot fetches from a relay; Write means it sends to it. Untick both to stop using a relay on this phone.")
    RoomRelays.withTodaysDefaults(draft)?.let { swap ->
        SettingsNote("KithMoot now starts new rooms on ${joinedHosts(swap.to)} instead of ${joinedHosts(swap.from)}, which some internet connections can't reach.")
        TextButton({
            editor.edit(swap.choices)
            editor.message = "List changed. Save relay choices to use it."
        }, Modifier.padding(horizontal = 16.dp).heightIn(min = 48.dp), enabled = editable) { Text("Switch to ${joinedHosts(swap.to)}") }
    }

    Column(Modifier.fillMaxWidth()) {
        for ((index, relay) in draft.withIndex()) {
            if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 24.dp), color = MaterialTheme.colorScheme.outlineVariant)
            val health = state.relayHealth.entries.firstOrNull { it.key.removeSuffix("/") == relay.url.removeSuffix("/") }?.value
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(relay.url, style = MaterialTheme.typography.bodyLarge)
                val muted = MaterialTheme.colorScheme.onSurfaceVariant
                Text(if (!relay.read && !relay.write) "Disabled" else health?.connection ?: "Not connected",
                    style = MaterialTheme.typography.bodyMedium, color = muted, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                if (relay.read) Text("Read: ${health?.read ?: "Not checked"}", style = MaterialTheme.typography.bodyMedium, color = muted)
                if (relay.write) Text("Write: ${health?.write ?: "Not checked"}", style = MaterialTheme.typography.bodyMedium, color = muted)
                if (state.account != null && !state.anonymousMode) {
                    val granted = relay.url.removeSuffix("/") in state.roomRelayAuthentication
                    TextButton({
                        if (granted) {
                            val refusal = actions.roomRelayAuthentication(relay.url, state.relayAuthenticationEpoch, false)
                            editor.message = refusal ?: "Identity permission withdrawn for this relay."
                            editor.failed = refusal != null
                        } else identify = relay.url
                    }, enabled = editable && !editor.dirty && (relay.read || relay.write),
                        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "${if (granted) "Stop identifying" else "Use signed-in account"} with ${relay.url}" }) {
                        Text(if (granted) "Stop identifying" else "Use signed-in account")
                    }
                    if (granted) Text("Your account identifies here when opening a room. Until sign-out or the app closes.",
                        style = MaterialTheme.typography.bodyMedium, color = muted)
                }
                health?.unreturned?.takeIf { it.isNotEmpty() }?.let { kinds ->
                    Text(if (1460 in kinds) "Does not keep chat: accepted a message, then did not return it" else "Accepted an event, then did not return it",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RelayToggle("Read", "Read from ${relay.url}", relay.read, editable) { editor.edit(draft.toMutableList().also { list -> list[index] = relay.copy(read = it) }) }
                    RelayToggle("Write", "Write to ${relay.url}", relay.write, editable) { editor.edit(draft.toMutableList().also { list -> list[index] = relay.copy(write = it) }) }
                    Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End) {
                        TextButton({ editor.edit(draft.filterIndexed { i, _ -> i != index }) }, enabled = editable,
                            modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Remove relay ${relay.url}" }) { Text("Remove") }
                    }
                }
                // On a line of its own, as on the web client, so a narrow phone never squeezes Remove out.
                // Order decides which of these relays a link carries when it can name only some.
                if (draft.size > 1) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Order ${index + 1}", style = MaterialTheme.typography.bodyMedium, color = muted, modifier = Modifier.weight(1f))
                    IconButton({ editor.edit(RelaySelection.moved(draft, index, -1)) }, enabled = editable && index > 0) {
                        Icon(Icons.Outlined.KeyboardArrowUp, "Move ${relay.url} up")
                    }
                    IconButton({ editor.edit(RelaySelection.moved(draft, index, 1)) }, enabled = editable && index < draft.lastIndex) {
                        Icon(Icons.Outlined.KeyboardArrowDown, "Move ${relay.url} down")
                    }
                }
            }
        }
    }

    OutlinedTextField(
        adding, { adding = it }, Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
        label = { Text("Add a relay") }, placeholder = { Text("wss://relay.example") }, singleLine = true,
        enabled = editable && !atLimit, isError = candidate.isNotEmpty() && !candidateValid,
        supportingText = if (candidate.isNotEmpty() && !candidateValid) { { Text("Use a relay address that starts with wss://") } } else null,
    )
    if (atLimit) SettingsNote("You can use up to $MAX_RELAYS relays.")
    TextButton({ editor.edit(draft + RelayChoice(candidate)); adding = "" },
        Modifier.padding(horizontal = 16.dp).heightIn(min = 48.dp), enabled = editable && candidateValid && !atLimit) { Text("Add") }
    Button({ editor.save(actions) }, Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp).heightIn(min = 48.dp),
        enabled = editable && editor.dirty) { Text("Save relay choices") }
    editor.message?.let { message ->
        Text(message, style = MaterialTheme.typography.bodyMedium,
            color = if (editor.failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite })
    }

    if (state.account != null) {
        SettingsSection("Your public relay list") {
            SettingsNote("Optional. Publishes these relays as your public Nostr relay list, so other Nostr apps can use them. Relays you have disabled are left out.")
            SettingsActionRow("Publish public relay list", enabled = editable && !editor.dirty, onClick = actions.checkRelays)
            if (state.relayListCheck == RelayListCheck.Checking) SettingsNote("Checking your published relay list…", live = true)
            if (state.relayListCheck == RelayListCheck.Failed) {
                SettingsNote(RELAY_LIST_NOT_CHECKED, live = true)
                SettingsActionRow("Retry", enabled = editable && !editor.dirty, onClick = actions.checkRelays)
            }
            state.profileMessage?.let { SettingsNote(it, live = true) }
        }
        SettingsSection("Account sync") {
            SettingsNote("Account sync uses these relays. Saved rooms keep the relays their invitations name; your read and write choices apply to matching relays when you reopen a room.")
            SettingsActionRow("Reconnect and retry sync", enabled = editable && !editor.dirty, onClick = actions.retrySync)
        }
    }

    SettingsSection("Advanced") {
        SettingsDisclosure("Circle relays") {
            OutlinedTextField(state.circleBoxes, actions.circleBoxes, Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), enabled = editable,
                label = { Text("Your circle's relays, one per line") }, minLines = 2)
            SettingsNote("Only add relays that you or people in your circle run. Messages that travel only through them are labelled “circle relays” in the chat.")
        }
    }

    (state.relayListCheck as? RelayListCheck.Ready)?.let { ready ->
        val published = ready.published
        val chosen = draft.filter { it.read || it.write }
        AlertDialog(onDismissRequest = actions.dismissRelayCheck,
            title = { Text(if (published == null) "Publish your relay list?" else "Replace your published relay list?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (published != null) {
                        Text(replacesPublishedListNotice(published.relays.size))
                        Text("Published now:", style = MaterialTheme.typography.titleSmall)
                        published.relays.forEach { Text(it) }
                        if (published.otherTags.isNotEmpty()) Text(keptEntriesNotice(published.otherTags.size))
                        Text("Published instead:", style = MaterialTheme.typography.titleSmall)
                        chosen.forEach { Text(it.url + if (it.read && it.write) "" else if (it.read) " (read only)" else " (write only)") }
                    }
                    Text("These relay addresses and your read and write choices will be public on Nostr.")
                }
            },
            confirmButton = { TextButton(actions.publishRelays) { Text(if (published == null) "Publish relay list" else "Replace relay list") } },
            dismissButton = { TextButton(actions.dismissRelayCheck) { Text("Cancel") } })
    }

    identify?.let { url ->
        val account = state.account ?: return@let
        AlertDialog(onDismissRequest = { identify = null }, title = { Text("Identify to this relay?") },
            text = { Text("$url will learn your public account identity, ${account.npub}, when you open rooms using it. This permission applies to open rooms on this relay, until you sign out or the app closes.") },
            confirmButton = { TextButton({
                val refusal = actions.roomRelayAuthentication(url, state.relayAuthenticationEpoch, true)
                editor.message = refusal ?: "Identity permitted here. Reopen the room and approve authentication in your signer."
                editor.failed = refusal != null
                identify = null
            }) { Text("Use this account") } },
            dismissButton = { TextButton({ identify = null }) { Text("Cancel") } })
    }
}

/** One of a relay's Read and Write boxes: the whole row, label included, is the target. */
@Composable
private fun RelayToggle(label: String, description: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange)
            .minimumInteractiveComponentSize().semantics { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked, onCheckedChange = null, enabled = enabled)
        Text(label, Modifier.padding(start = 8.dp, end = 8.dp), style = MaterialTheme.typography.bodyLarge)
    }
}

/** Asked when leaving the relay list with changes that are not saved. */
@Composable
internal fun DiscardRelayChangesDialog(onKeep: () -> Unit, onDiscard: () -> Unit) {
    AlertDialog(onDismissRequest = onKeep, title = { Text("Discard your relay changes?") },
        text = { Text("Your changes to this list haven't been saved.") },
        confirmButton = { TextButton(onDiscard) { Text("Discard") } },
        dismissButton = { TextButton(onKeep) { Text("Keep editing") } })
}
