package dev.forgesworn.kithmoot.ui.room

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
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
import dev.forgesworn.kithmoot.node.NodeModeratorHost
import dev.forgesworn.kithmoot.protocol.ModeratorEndorsements
import dev.forgesworn.kithmoot.ui.settings.VeilEnrolmentSettings
import dev.forgesworn.kithmoot.ui.share
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import java.text.DateFormat
import java.util.Date

@Composable
internal fun ModeratorEndorsementsDialog(host: NodeModeratorHost, onCall: Boolean, moderated: Boolean, dismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember(host) { mutableStateOf(false) }
    var message by remember(host) { mutableStateOf<String?>(null) }
    var ownerView by remember(host) { mutableStateOf(host.keeper) }
    var editKeys by remember(host) { mutableStateOf(false) }
    var newKey by remember(host) { mutableStateOf(false) }
    var replaceRequest by remember(host) { mutableStateOf(false) }
    var keys by remember(host) { mutableStateOf("") }
    var state by remember(host) { mutableStateOf<NodeModeratorHost.State?>(null) }
    var candidate by remember(host) { mutableStateOf("") }
    var revoke by remember(host) { mutableStateOf<Pair<ModeratorEndorsements.Call, String>?>(null) }
    var approver by remember(host) { mutableStateOf("") }
    var incoming by remember(host) { mutableStateOf("") }
    var reviewed by remember(host) { mutableStateOf<ModeratorEndorsements.Request?>(null) }
    var sealedReply by remember(host) { mutableStateOf<String?>(null) }
    var keyFile by remember(host) { mutableStateOf<Uri?>(null) }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            keyFile = uri
            reviewed = null
            sealedReply = null
        }
    }
    val currentCall = if (onCall && moderated) host.call() else null
    val candidates = if (currentCall != null) host.candidates() else emptyList()
    val moderators = if (currentCall != null && ownerView) host.moderators() else emptyList()
    val progress = state?.progress?.takeIf { it.request.call == currentCall }
    val members = state?.members.orEmpty()

    fun run(operation: suspend () -> Unit) {
        if (busy || !host.current()) return
        busy = true
        message = null
        scope.launch {
            try { operation() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                message = (error as? IllegalArgumentException)?.takeUnless { it is SerializationException }
                    ?.message?.takeUnless { it == "Failed requirement." }
                    ?: "The endorsement could not be checked. Check the file and sealed text."
            }
            finally { busy = false }
        }
    }

    suspend fun readKeyFile(): String = withContext(Dispatchers.IO) {
        val uri = requireNotNull(keyFile) { "Choose the private endorsement key file." }
        val input = requireNotNull(context.contentResolver.openInputStream(uri)) { "The private key file could not be opened." }
        val bytes = input.use { it.readNBytes(129) }
        try {
            require(bytes.size in 1..128) { "Choose a private Veil enrolment key file." }
            bytes.decodeToString(throwOnInvalidSequence = true)
        } finally { bytes.fill(0) }
    }

    LaunchedEffect(host, currentCall, ownerView) {
        if (ownerView && !busy && host.current()) {
            try { state = host.state() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message = "The endorsement policy could not be opened." }
        }
    }
    LaunchedEffect(host, progress?.request?.expires, reviewed?.expires) {
        val expires = listOfNotNull(progress?.request?.expires, reviewed?.expires).minOrNull() ?: return@LaunchedEffect
        delay((expires * 1000 - System.currentTimeMillis()).coerceAtLeast(0) + 25)
        if (!host.current()) return@LaunchedEffect
        if ((reviewed?.expires ?: Long.MAX_VALUE) <= expires) {
            reviewed = null
            sealedReply = null
        }
        if (ownerView && (progress?.request?.expires ?: Long.MAX_VALUE) <= expires) state = state?.copy(progress = null)
        message = "The moderator request expired."
    }

    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Moderator endorsements") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (ownerView) {
                    TextButton({
                        incoming = ""
                        ownerView = false
                        message = null
                    }, enabled = !busy) { Text("Endorse a candidate") }
                    if (state != null && (editKeys || members.isEmpty())) {
                        OutlinedTextField(keys, { if (it.length <= 2000) keys = it },
                            label = { Text("Approved endorsement keys") },
                            supportingText = { Text("Enter 2 to 16 public npubs, one per line.") },
                            enabled = !busy, modifier = Modifier.fillMaxWidth(), maxLines = 5)
                        TextButton({
                            run {
                                host.save(keys)
                                state = host.state()
                                editKeys = false
                                message = "Endorsement keys saved on this device."
                            }
                        }, enabled = !busy) { Text("Save endorsement keys") }
                    } else if (state != null) {
                        TextButton({ keys = members.joinToString("\n", transform = ::moderatorNpub); editKeys = true },
                            enabled = !busy) { Text("Edit endorsement keys") }
                        if (currentCall == null) Text("Join a moderated call to request endorsements.")
                        else if (progress == null || replaceRequest) {
                            ModeratorChoice("Choose a candidate", candidates, candidate, !busy) { candidate = it }
                            TextButton({
                                run {
                                    host.start(candidate)
                                    state = host.state()
                                    replaceRequest = false
                                    approver = ""
                                    incoming = ""
                                }
                            }, enabled = !busy && candidates.any { it.first == candidate }) { Text("Start moderator request") }
                            if (replaceRequest) TextButton({ replaceRequest = false }, enabled = !busy) { Text("Keep current request") }
                        } else {
                            val request = progress.request
                            Text(candidates.firstOrNull { it.first == request.candidate }?.second ?: moderatorNpub(request.candidate),
                                style = MaterialTheme.typography.titleSmall)
                            Text("${progress.count} endorsements received · 2 required")
                            Text("Expires ${moderatorExpiry(request.expires)}")
                            ModeratorChoice("Choose an approver", members.map { it to moderatorNpub(it) }, approver, !busy) { approver = it }
                            TextButton({
                                run {
                                    val envelope = host.request(approver)
                                    share(context, envelope, "Share sealed moderator request")
                                }
                            }, enabled = !busy && approver in members) { Text("Share sealed request") }
                            OutlinedTextField(incoming, { if (it.length <= ModeratorEndorsements.MAX_ENVELOPE) incoming = it },
                                label = { Text("Sealed endorsement") }, modifier = Modifier.fillMaxWidth(), enabled = !busy, maxLines = 3)
                            TextButton({
                                run {
                                    val added = host.collect(incoming)
                                    state = host.state()
                                    incoming = ""
                                    message = if (added) "Endorsement verified." else "That endorsement was already counted."
                                }
                            }, enabled = !busy && incoming.isNotBlank()) { Text("Verify and count endorsement") }
                            if (progress.count >= 2 && candidates.any { it.first == request.candidate }) {
                                TextButton({
                                    run {
                                        host.appoint()
                                        state = host.state()
                                        message = "Moderator appointed."
                                    }
                                }, enabled = !busy) { Text("Appoint moderator") }
                            }
                            TextButton({ replaceRequest = true; candidate = "" }, enabled = !busy) { Text("Start a new request") }
                        }
                    }
                    if (currentCall != null && moderators.isNotEmpty()) {
                        val removal = revoke?.takeIf { it.first == currentCall }
                        if (removal == null) {
                            ModeratorChoice("Remove a moderator", moderators, "", !busy) { revoke = currentCall to it }
                        } else {
                            val name = moderators.firstOrNull { it.first == removal.second }?.second ?: moderatorNpub(removal.second)
                            Text("Remove ${name}'s moderator role?")
                            TextButton({ run { host.revoke(removal.first, removal.second); revoke = null; message = "Moderator role removed." } },
                                enabled = !busy && moderators.any { it.first == removal.second }) { Text("Remove moderator role") }
                            TextButton({ revoke = null }, enabled = !busy) { Text("Keep moderator role") }
                        }
                    }
                } else {
                    if (host.keeper) TextButton({
                        incoming = ""
                        reviewed = null
                        sealedReply = null
                        keyFile = null
                        ownerView = true
                        message = null
                    }, enabled = !busy) { Text("Manage endorsement requests") }
                    OutlinedTextField(incoming, {
                        if (it.length <= ModeratorEndorsements.MAX_ENVELOPE) {
                            incoming = it
                            reviewed = null
                            sealedReply = null
                        }
                    }, label = { Text("Sealed moderator request") }, modifier = Modifier.fillMaxWidth(), enabled = !busy, maxLines = 3)
                    TextButton({ filePicker.launch(arrayOf("text/plain", "application/octet-stream")) }, enabled = !busy) {
                        Text(if (keyFile == null) "Choose private endorsement key file" else "Choose a different key file")
                    }
                    TextButton({ run { reviewed = host.review(incoming, readKeyFile()); sealedReply = null } },
                        enabled = !busy && keyFile != null && incoming.isNotBlank()) { Text("Review moderator request") }
                    reviewed?.let { request ->
                        Text("Candidate", style = MaterialTheme.typography.titleSmall)
                        Text(moderatorNpub(request.candidate))
                        Text("Expires ${moderatorExpiry(request.expires)}")
                        TextButton({ run { sealedReply = host.endorse(incoming, request, readKeyFile()) } }, enabled = !busy) {
                            Text("Endorse this candidate")
                        }
                    }
                    sealedReply?.let { reply ->
                        TextButton({ if (host.current()) share(context, reply, "Share anonymous endorsement") }) {
                            Text("Share anonymous endorsement")
                        }
                    }
                    TextButton({ newKey = !newKey }, enabled = !busy) {
                        Text(if (newKey) "Hide key creation" else "Create an endorsement key")
                    }
                    if (newKey) VeilEnrolmentSettings()
                }
                message?.let { Text(it) }
            }
        },
        confirmButton = { TextButton(dismiss) { Text("Done") } },
    )
}

@Composable
private fun ModeratorChoice(
    label: String, items: List<Pair<String, String>>, selected: String, enabled: Boolean, change: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    TextButton({ expanded = true }, enabled = enabled && items.isNotEmpty()) {
        Text(items.firstOrNull { it.first == selected }?.second ?: label)
    }
    DropdownMenu(expanded, { expanded = false }) {
        items.forEach { (key, name) ->
            DropdownMenuItem(text = { Text(name) }, onClick = { change(key); expanded = false })
        }
    }
}

private fun moderatorNpub(key: String): String = Bech32.encode("npub", key.hexToBytes())
private fun moderatorExpiry(seconds: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(seconds * 1000))
