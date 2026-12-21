package dev.forgesworn.kithmoot.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import dev.forgesworn.kithmoot.KithMootApplication
import dev.forgesworn.kithmoot.relay.ReflectiveLinkTransportRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun LinkDeviceAccessRow() {
    val app = LocalContext.current.applicationContext as? KithMootApplication ?: return
    val supported = remember { ReflectiveLinkTransportRuntime.supportsAdmission() }
    var show by remember { mutableStateOf(false) }
    var changed by remember { mutableStateOf(false) }
    SettingsNavRow("Private Link relay", if (changed) "Restart KithMoot to reconnect all sessions."
        else "Use a device grant to reach a private relay from any network.", onClick = { show = true })
    if (!show) return
    val access = app.linkDeviceAccess
    val scope = rememberCoroutineScope()
    var relay by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var saved by remember { mutableStateOf(false) }
    var remove by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    LaunchedEffect(access) {
        val current = withContext(Dispatchers.IO) { runCatching { access.relay() } }
        saved = current.isFailure || current.getOrNull() != null
        if (current.isFailure) error = "Could not read device access. New connections are blocked."
        relay = current.getOrNull().orEmpty()
        busy = false
    }
    fun applyChange() {
        val grant = code
        code = ""
        busy = true
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { if (remove) access.remove() else access.install(relay.trim(), grant) }.isSuccess
            }
            if (ok) { changed = true; show = false }
            else error = "Could not save. Check the WSS address and 64 lowercase hexadecimal characters."
            busy = false
        }
    }
    AlertDialog(
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        onDismissRequest = { if (!busy) show = false },
        title = { Text("Private Link relay") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (remove) {
                    Text("Use ordinary relay selection again for new Link connections? Ask the operator to revoke the old grant too.")
                } else {
                    Text("This restricts every new Link connection on this phone, including the restore witness, to one relay. Other homes may stop working. Restart the app after changing it.")
                    if (!supported) Text("Update KithMoot to a build with Link device access before saving a grant.")
                    OutlinedTextField(relay, { if (it.length <= 2048) relay = it }, enabled = supported && !busy,
                        label = { Text("Relay address (wss://host/link)") }, singleLine = true)
                    OutlinedTextField(code, { if (it.length <= 64) code = it }, enabled = supported && !busy,
                        label = { Text("Device grant (64 hex digits)") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                    if (saved) TextButton(onClick = { code = ""; remove = true }, enabled = !busy) { Text("Remove grant…") }
                }
                if (error.isNotBlank()) Text(error)
            }
        },
        confirmButton = {
            TextButton(onClick = ::applyChange, enabled = !busy && (remove || (supported && code.length == 64 && relay.isNotBlank()))) {
                Text(if (remove) "Remove grant" else if (saved) "Replace grant" else "Save grant")
            }
        },
        dismissButton = { TextButton(onClick = { show = false }, enabled = !busy) { Text("Cancel") } },
    )
}
