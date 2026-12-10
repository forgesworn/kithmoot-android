package dev.forgesworn.kithmoot.ui.room

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.forgesworn.kithmoot.account.Bech32
import dev.forgesworn.kithmoot.crypto.hexToBytes
import dev.forgesworn.kithmoot.node.NodeIntroduction
import dev.forgesworn.kithmoot.node.NodeIntroductionHost
import dev.forgesworn.kithmoot.node.NodeSponsorGroup
import dev.forgesworn.kithmoot.node.NodeSponsors
import dev.forgesworn.kithmoot.node.NodeVeilGroup
import dev.forgesworn.kithmoot.ui.settings.NodeVeilGroupsDialog
import dev.forgesworn.kithmoot.ui.share
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

@Composable
internal fun NodeIntroductionsDialog(host: NodeIntroductionHost, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember(host) { mutableStateOf(false) }
    var message by remember(host) { mutableStateOf<String?>(null) }
    var guest by remember(host) { mutableStateOf("") }
    var sealed by remember(host) { mutableStateOf<String?>(null) }
    var incoming by remember(host) { mutableStateOf("") }
    var policy by remember(host) { mutableStateOf<NodeSponsors?>(null) }
    var sponsors by remember(host) { mutableStateOf("") }
    var groups by remember(host) { mutableStateOf<List<NodeVeilGroup>>(emptyList()) }
    var reviewed by remember(host) { mutableStateOf<NodeSponsorGroup?>(null) }
    var entries by remember(host) { mutableStateOf<List<NodeIntroduction>>(emptyList()) }
    var manageGroups by remember(host) { mutableStateOf(false) }
    var chooseGroup by remember(host) { mutableStateOf(false) }

    fun run(operation: suspend () -> Unit) {
        if (busy || !host.current()) return
        busy = true
        message = null
        scope.launch {
            try { operation() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: IllegalArgumentException) { message = error.message ?: "Check the introduction and try again." }
            catch (_: Exception) { message = "The introduction settings could not be updated. Reopen the room and try again." }
            finally { busy = false }
        }
    }

    fun create(bot: Boolean) {
        sealed = null
        run {
            sealed = host.create(guest, bot)
            message = "Sealed for the keeper. Share it privately."
        }
    }

    LaunchedEffect(host) {
        if (host.keeper) run {
            val saved = host.policy()
            policy = saved
            sponsors = saved.direct.joinToString("\n", transform = ::accountNpub)
            reviewed = saved.group
            groups = host.groups()
            entries = host.entries()
        }
    }
    val pair = host.pair
    if (manageGroups && pair != null) {
        NodeVeilGroupsDialog(pair, host.current, {
            manageGroups = false
            run { groups = host.groups(); entries = host.entries() }
        }, sponsorship = true)
    } else AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Room introductions") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Introduce an account privately. The keeper still decides who can join.")
                OutlinedTextField(guest, { if (it.length <= 128) { guest = it; sealed = null } },
                    label = { Text("Guest account npub") }, enabled = !busy, singleLine = true)
                TextButton({ create(false) }, enabled = !busy && guest.isNotBlank()) { Text("Create introduction") }
                if (host.canSponsorBot) TextButton({ create(true) }, enabled = !busy && guest.isNotBlank()) { Text("Create bot sponsorship") }
                sealed?.let { envelope ->
                    TextButton({ if (host.current()) share(context, envelope, "Share the sealed introduction") }) { Text("Share sealed introduction") }
                }
                if (host.keeper && policy != null) {
                    Text("Approved sponsors", style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(sponsors, { if (it.length <= 5000) sponsors = it },
                        label = { Text("Sponsor account npubs") }, supportingText = { Text("One per line.") }, enabled = !busy, maxLines = 5)
                    if (pair != null) {
                        Row {
                            TextButton({ chooseGroup = true }, enabled = !busy) { Text("Choose sponsor group") }
                            TextButton({ manageGroups = true }, enabled = !busy) { Text("Edit groups") }
                        }
                        DropdownMenu(chooseGroup, { chooseGroup = false }) {
                            DropdownMenuItem({ Text("No group") }, { reviewed = null; chooseGroup = false })
                            for (group in groups) DropdownMenuItem({ Text(group.name) }, {
                                chooseGroup = false
                                run { reviewed = host.preview(group.id) }
                            })
                        }
                    }
                    reviewed?.let { group ->
                        val name = groups.find { it.id == group.id }?.name ?: "Previously reviewed group"
                        Text("$name · ${group.members.size} accounts")
                        SelectionContainer {
                            Text(group.members.joinToString("\n", transform = ::accountNpub), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    TextButton({
                        run {
                            host.save(checkNotNull(policy), sponsors, reviewed)
                            policy = host.policy()
                            entries = host.entries()
                            message = "Sponsor policy saved."
                        }
                    }, enabled = !busy) { Text("Save sponsor policy") }
                    OutlinedTextField(incoming, { if (it.length <= 4096) incoming = it }, label = { Text("Sealed introduction") },
                        enabled = !busy, maxLines = 3)
                    TextButton({
                        run {
                            message = if (host.add(incoming)) "Introduction saved." else "This introduction is already saved."
                            incoming = ""
                            entries = host.entries()
                        }
                    }, enabled = !busy && incoming.isNotBlank()) { Text("Check and save introduction") }
                    for (entry in entries) key(entry.id) {
                        Text(if (entry.bot) "Bot sponsorship" else "Introduction", style = MaterialTheme.typography.titleSmall)
                        SelectionContainer {
                            Column {
                                Text("Applicant ${accountNpub(entry.applicant)}")
                                Text("Sponsor ${accountNpub(entry.sponsor)}")
                                Text("Expires ${DateFormat.getDateTimeInstance().format(Date(entry.expiresAt * 1000))}")
                            }
                        }
                        TextButton({ run { host.remove(entry.id); entries = host.entries() } }, enabled = !busy) { Text("Remove introduction") }
                    }
                }
                message?.let { Text(it) }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text("Close") } },
    )
}

private fun accountNpub(key: String) = Bech32.encode("npub", key.hexToBytes())
