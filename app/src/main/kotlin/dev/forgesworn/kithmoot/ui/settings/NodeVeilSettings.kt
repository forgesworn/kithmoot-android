package dev.forgesworn.kithmoot.ui.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.forgesworn.kithmoot.account.Bech32
import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.node.NodePair
import dev.forgesworn.kithmoot.node.NodeVeilGroup
import dev.forgesworn.kithmoot.node.NodeVeilGroupBackup
import dev.forgesworn.kithmoot.node.NodeVeilGroups
import dev.forgesworn.kithmoot.ui.share
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

@Composable
internal fun VeilEnrolmentSettings() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var publicKey by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) scope.launch {
            saving = true
            try {
                publicKey = withContext(Dispatchers.IO) {
                    val secret = Entropy.bytes(32)
                    try {
                        val npub = Bech32.encode("npub", Schnorr.publicKey(secret))
                        val file = (Bech32.encode("nsec", secret) + "\n").encodeToByteArray()
                        try {
                            checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(file) }
                        } finally { file.fill(0) }
                        npub
                    } finally { secret.fill(0) }
                }
                message = "Keep the private key file. Share the public enrolment key with the organiser."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = "The private key file could not be saved."
            } finally { saving = false }
        }
    }
    SettingsSection("Veil enrolment") {
        SettingsActionRow("Save a new enrolment key", enabled = !saving) {
            publicKey = null
            message = null
            save.launch("veil-enrolment-key.txt")
        }
        publicKey?.let { key ->
            SettingsStaticRow("Public enrolment key", key)
            SettingsActionRow("Share public enrolment key") { share(context, key, "Share public enrolment key") }
        }
        message?.let { SettingsNote(it, live = true) }
    }
}

@Composable
internal fun NodeVeilGroupsDialog(pair: NodePair, isCurrent: () -> Boolean, onDismiss: () -> Unit, sponsorship: Boolean = false) {
    val context = LocalContext.current
    val store = remember(pair, sponsorship) { NodeVeilGroups.android(context, pair, sponsorship) }
    val current by rememberUpdatedState(isCurrent)
    val scope = rememberCoroutineScope()
    var groups by remember(pair) { mutableStateOf<List<NodeVeilGroup>?>(null) }
    var selected by remember(pair) { mutableStateOf("") }
    var name by remember(pair) { mutableStateOf("") }
    var keys by remember(pair) { mutableStateOf("") }
    var included by remember(pair) { mutableStateOf<Set<String>>(emptySet()) }
    var busy by remember(pair) { mutableStateOf(false) }
    var status by remember(pair) { mutableStateOf<String?>(null) }
    var choosing by remember(pair) { mutableStateOf(false) }
    var deleting by remember(pair) { mutableStateOf(false) }
    var backupMode by remember(pair) { mutableStateOf<Boolean?>(null) }
    var passphrase by remember(pair) { mutableStateOf("") }
    var restored by remember(pair) { mutableStateOf<List<NodeVeilGroup>?>(null) }

    fun select(group: NodeVeilGroup?) {
        selected = group?.id.orEmpty()
        name = group?.name.orEmpty()
        keys = group?.members?.joinToString("\n").orEmpty()
        included = group?.groups?.toSet().orEmpty()
    }
    fun run(defaultError: String, showValidation: Boolean = false, operation: suspend () -> Unit): Boolean {
        if (busy || !current()) return false
        busy = true
        status = null
        scope.launch {
            try { operation() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: IllegalArgumentException) {
                status = if (showValidation) error.message ?: defaultError else defaultError
            }
            catch (_: Exception) { status = defaultError }
            finally { busy = false }
        }
        return true
    }
    suspend fun replace(next: List<NodeVeilGroup>) {
        val expected = checkNotNull(groups)
        val result = withContext(Dispatchers.IO) { store.replace(expected, next, current) }
        if (current()) groups = result
    }
    fun takePassphrase(): CharArray = passphrase.toCharArray().also { passphrase = ""; backupMode = null }

    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
        val secret = takePassphrase()
        val snapshot = groups
        if (uri == null || snapshot == null || !current()) secret.fill('\u0000')
        else if (!run("The group backup could not be saved.") {
            try {
                withContext(Dispatchers.IO) {
                    val backup = NodeVeilGroupBackup.encrypt(pair, snapshot, secret)
                    try {
                        check(current())
                        checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(backup) }
                    } finally { backup.fill(0) }
                }
                status = "Encrypted group backup saved."
            } finally { secret.fill('\u0000') }
        }) secret.fill('\u0000')
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        val secret = takePassphrase()
        if (uri == null || !current()) secret.fill('\u0000')
        else if (!run("Could not unlock this backup. Check the passphrase and the paired account and node.") {
            try {
                restored = withContext(Dispatchers.IO) {
                    val bytes = checkNotNull(context.contentResolver.openInputStream(uri)).use {
                        it.readNBytes(NodeVeilGroupBackup.MAX_BYTES + 1)
                    }
                    try { NodeVeilGroupBackup.decrypt(pair, bytes, secret) } finally { bytes.fill(0) }
                }
            } finally { secret.fill('\u0000') }
        }) secret.fill('\u0000')
    }
    LaunchedEffect(store) {
        run("The saved groups could not be read.") { groups = withContext(Dispatchers.IO) { store.read() } }
    }
    val snapshot = groups
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (sponsorship) "Sponsor groups" else "Veil groups") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { choosing = true }, enabled = snapshot != null && !busy) {
                    Text(snapshot?.find { it.id == selected }?.name ?: "New group")
                }
                DropdownMenu(choosing, { choosing = false }) {
                    DropdownMenuItem({ Text("New group") }, { select(null); choosing = false })
                    for (group in snapshot.orEmpty()) DropdownMenuItem({ Text(group.name) }, { select(group); choosing = false })
                }
                OutlinedTextField(name, { if (it.length <= 120) name = it }, label = { Text("Group name") },
                    enabled = snapshot != null && !busy, singleLine = true)
                OutlinedTextField(keys, { if (it.length <= 300_000) keys = it }, label = { Text(if (sponsorship) "Account public keys" else "Public enrolment keys") },
                    supportingText = { Text("Use one npub or hex public key per line.") }, maxLines = 5,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii),
                    enabled = snapshot != null && !busy)
                for (group in snapshot.orEmpty().filter { it.id != selected }) {
                    Row {
                        Checkbox(group.id in included, enabled = !busy, onCheckedChange = {
                            included = if (it) included + group.id else included - group.id
                        })
                        Text(group.name)
                    }
                }
                Row {
                    if (!sponsorship) {
                        TextButton(onClick = { backupMode = true }, enabled = !snapshot.isNullOrEmpty() && !busy) { Text("Back up") }
                        TextButton(onClick = { backupMode = false }, enabled = snapshot != null && !busy) { Text("Restore") }
                    }
                    if (selected.isNotEmpty()) TextButton(onClick = { deleting = true }, enabled = !busy) { Text("Delete group") }
                }
                status?.let { Text(it) }
            }
        },
        confirmButton = {
            TextButton(enabled = snapshot != null && name.isNotBlank() && !busy, onClick = {
                val id = selected.ifEmpty { UUID.randomUUID().toString() }
                run("The group could not be saved.", showValidation = true) {
                    val inputs = keys.lineSequence().map(String::trim).filter(String::isNotEmpty).take(4097).toList()
                    val group = NodeVeilGroup(id, name, inputs, included.toList())
                    replace(checkNotNull(groups).filter { it.id != id } + group)
                    select(groups?.find { it.id == id })
                    status = "Group saved on this device."
                }
            }) { Text("Save group") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
    backupMode?.let { saving ->
        AlertDialog(
            onDismissRequest = { passphrase = ""; backupMode = null },
            title = { Text(if (saving) "Back up Veil groups" else "Restore Veil groups") },
            text = { OutlinedTextField(passphrase, { if (it.length <= 256) passphrase = it }, label = { Text("Backup passphrase") },
                supportingText = { Text("Use 16 to 256 characters.") }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)) },
            confirmButton = {
                TextButton(enabled = passphrase.trim().length >= 16, onClick = {
                    if (saving) export.launch("kithmoot-veil-groups.json") else importer.launch(arrayOf("application/json", "text/plain"))
                }) { Text(if (saving) "Choose where to save" else "Choose backup") }
            },
            dismissButton = { TextButton(onClick = { passphrase = ""; backupMode = null }) { Text("Cancel") } },
        )
    }
    if (deleting) AlertDialog(
        onDismissRequest = { deleting = false }, title = { Text("Delete this group?") },
        text = { Text(if (sponsorship) "Accounts lose this source of sponsorship in rooms using the group." else "This also removes it from groups that include it. Existing rooms and polls keep their issued rosters.") },
        confirmButton = { TextButton(onClick = {
            deleting = false
            val id = selected
            run("The group could not be deleted.") {
                replace(checkNotNull(groups).filter { it.id != id }.map { it.copy(groups = it.groups.filter { child -> child != id }) })
                select(null)
                status = "Group deleted."
            }
        }) { Text("Delete group") } },
        dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } },
    )
    restored?.let { imported ->
        AlertDialog(
            onDismissRequest = { restored = null }, title = { Text("Restore these Veil groups?") },
            text = { Text("This will replace this node’s saved groups with ${imported.size} from the backup.") },
            confirmButton = { TextButton(onClick = {
                restored = null
                run("The groups changed while the backup was open. Open it again.") {
                    replace(imported)
                    select(null)
                    status = "Veil groups restored."
                }
            }) { Text("Restore groups") } },
            dismissButton = { TextButton(onClick = { restored = null }) { Text("Cancel") } },
        )
    }
}
