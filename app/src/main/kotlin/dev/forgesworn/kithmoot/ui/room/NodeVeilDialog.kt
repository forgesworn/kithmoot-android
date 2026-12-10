package dev.forgesworn.kithmoot.ui.room

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.PersistableBundle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.forgesworn.kithmoot.node.NodeVeilView
import dev.forgesworn.kithmoot.protocol.VeilDeviceRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun NodeVeilDialog(view: NodeVeilView, onSubmit: (String) -> Unit, onRefresh: () -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    var proof by remember(view.request) { mutableStateOf("") }
    var copied by remember(view.request) { mutableStateOf(false) }
    var now by remember(view.request) { mutableLongStateOf(System.currentTimeMillis() / 1000) }
    LaunchedEffect(view.request) {
        while (now < view.request.expiresAt) { delay(1000); now = System.currentTimeMillis() / 1000 }
    }
    val remaining = (view.request.expiresAt - now).coerceAtLeast(0)
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Veil membership", Modifier.semantics { heading() }) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Give the signed request to your Veil enrolment signer, then paste the completed proof here.")
                view.roster?.let { roster ->
                    Text("Use this private roster to prove membership. Share it privately with people you want to invite.")
                    key(view.request) { CopyVeilRosterButton { roster.toString() } }
                }
                if (remaining > 0) {
                    TextButton(enabled = !view.busy, onClick = {
                        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return@TextButton
                        val clip = ClipData.newPlainText("Veil admission request", view.request.wire.toString())
                        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
                        clipboard.setPrimaryClip(clip)
                        copied = true
                    }) { Text(if (copied) "Request copied" else "Copy signed request") }
                    Text("Expires in ${remaining}s", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(value = proof, onValueChange = { proof = it.take(VeilDeviceRequest.MAX_PROOF_LENGTH) },
                        label = { Text("Membership proof") }, enabled = !view.busy, maxLines = 4, modifier = Modifier.fillMaxWidth())
                } else Text("This request expired. Get a new request to continue.")
                view.message?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
            }
        },
        confirmButton = {
            if (remaining == 0L) TextButton(onClick = onRefresh, enabled = !view.busy) { Text("Get a new request") }
            else TextButton(onClick = { onSubmit(proof) }, enabled = !view.busy && proof.isNotBlank()) {
                Text(if (view.busy) "Checking…" else "Check proof")
            }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}

@Composable
internal fun CopyVeilRosterButton(read: suspend () -> String?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var feedback by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    TextButton(enabled = !busy, onClick = {
        busy = true
        scope.launch {
            try {
                val clipboard = context.getSystemService(ClipboardManager::class.java)
                val roster = read()
                if (clipboard == null || roster == null) {
                    feedback = "The private roster is unavailable."
                } else {
                    val clip = ClipData.newPlainText("Private Veil roster", roster)
                    clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
                    clipboard.setPrimaryClip(clip)
                    feedback = "Private roster copied"
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                feedback = "The private roster could not be copied."
            } finally {
                busy = false
            }
        }
    }) { Text("Copy private roster") }
    feedback?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
}
