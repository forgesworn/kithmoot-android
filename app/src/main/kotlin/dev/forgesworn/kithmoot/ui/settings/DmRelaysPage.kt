package dev.forgesworn.kithmoot.ui.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.forgesworn.kithmoot.account.dmRelaysCanSave
import dev.forgesworn.kithmoot.account.inboxRelaySwap
import dev.forgesworn.kithmoot.account.nostrInboxRelayDraft
import dev.forgesworn.kithmoot.ui.StartState
import dev.forgesworn.kithmoot.ui.start.AccountSettingsActions

/**
 * The account's list of relays for private conversations (NIP-17): where
 * one-to-one conversations with this person are kept. Mirrors the web
 * client's Settings, Relays. A body with no heading of its own.
 */
@Composable
internal fun DmRelaysPage(state: StartState, actions: AccountSettingsActions) {
    SettingsNote("Other Nostr apps use this inbox to send you encrypted messages and KithMoot invitations. " +
        "It also keeps your encrypted copy of messages you send. Choose one to three public Nostr relays that accept encrypted messages for your account.")
    val current = state.dmRelays
    if (state.profileBusy || current == null && !state.dmRelaysFailed) {
        LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp).semantics { contentDescription = "Loading your list" })
    }
    if (current != null) key(state.account?.pubkey, current) {
        var draft by remember { mutableStateOf(nostrInboxRelayDraft(current)) }
        if (current.isEmpty()) SettingsNote("Public defaults are ready. Save them to receive Nostr messages and invitations, or edit the list. The other person needs their own published inbox too.")
        OutlinedTextField(draft, { draft = it }, Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
            label = { Text("Relays, one per line") }, placeholder = { Text("wss://relay.example") }, minLines = 3, enabled = !state.profileBusy)
        inboxRelaySwap(draft)?.let { swap ->
            SettingsNote("${swap.text} Save the list after changing it.")
            TextButton({ draft = swap.draft }, Modifier.padding(horizontal = 16.dp).heightIn(min = 48.dp), enabled = !state.profileBusy) { Text(swap.label) }
        }
        Button({ actions.publishDmRelays(draft.split(Regex("[\\s,]+")).map { it.trim() }.filter { it.isNotEmpty() }) },
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp).heightIn(min = 48.dp),
            enabled = dmRelaysCanSave(current, state.profileBusy)) { Text("Save to your Nostr account") }
    }
    if (current == null && !state.profileBusy) Button(actions.loadDmRelays,
        Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) { Text("Retry lookup") }
    state.profileMessage?.let { SettingsNote(it, live = true) }
    SettingsNote("This list is public, as the Nostr standard for it requires. Anyone can see which relays you use for private conversations, but not what is said on them or with whom.")
}
