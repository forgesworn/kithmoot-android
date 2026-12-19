package dev.forgesworn.kithmoot.ui.start

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.forgesworn.kithmoot.mls.PrivateGroupTransfer
import dev.forgesworn.kithmoot.mls.invitationQrFrames
import dev.forgesworn.kithmoot.ui.qr.QrCode
import dev.forgesworn.kithmoot.ui.qr.QrScanner
import kotlinx.coroutines.delay

/** The caller still obtains consent and validates every scanned value. */
@Composable
internal fun AdminTransferCodes(value: String, invitation: String?, enabled: Boolean, canScan: Boolean, kind: PrivateGroupTransfer.Kind? = null, receive: (String) -> Unit) {
    val label = if (kind == PrivateGroupTransfer.Kind.JOIN) "join" else if (invitation == null) "invitation" else "response"
    var showing by remember(kind, value, invitation, enabled) { mutableStateOf<Boolean?>(null) }
    var problem by remember(kind, value, invitation, enabled, canScan) { mutableStateOf<String?>(null) }
    Row {
        TextButton({
            problem = null
            showing = true
        }, enabled = enabled && value.isNotBlank() && invitation?.isBlank() != true) { Text("Show $label codes") }
        TextButton({
            problem = null
            showing = false
        }, enabled = enabled && canScan) { Text("Scan $label codes") }
    }
    problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    val display = showing ?: return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) showing = null }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    Dialog(onDismissRequest = { showing = null }, properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)) {
        Surface(shape = MaterialTheme.shapes.large) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Private $label", style = MaterialTheme.typography.titleLarge)
                Text("Check the other person and device in person. Keep both screens private. A scan alone cannot confirm identity.")
                if (display) {
                    val frames = remember(kind, value, invitation) {
                        runCatching {
                            if (kind == null) invitationQrFrames(value, invitation)
                            else PrivateGroupTransfer.frames(kind, value, invitation)
                        }.getOrNull()
                    }
                    if (frames == null) Text("Check the private bytes. This transfer may be too large for codes.")
                    else {
                        var index by remember { mutableIntStateOf(0) }
                        var playing by remember { mutableStateOf(true) }
                        LaunchedEffect(playing, frames) {
                            while (playing && frames.size > 1) {
                                delay(850)
                                index = (index + 1) % frames.size
                            }
                        }
                        QrCode(frames[index], "Private $label code")
                        Text("Code ${index + 1} of ${frames.size}")
                        if (frames.size > 1) Row {
                            TextButton({ playing = !playing }) { Text(if (playing) "Pause" else "Play") }
                            TextButton({ playing = false; index = (index + 1) % frames.size }) { Text("Next code") }
                        }
                    }
                } else {
                    val scan = remember(kind, invitation) { runCatching { PrivateGroupTransfer.Scan(kind, invitation) }.getOrNull() }
                    if (scan == null) Text("Check the original invitation before scanning.")
                    else {
                        DisposableEffect(scan) { onDispose { scan.close() } }
                        var progress by remember { mutableStateOf("Point the camera at the other screen.") }
                        Text(progress)
                        QrScanner(accept = { it.startsWith("VMI2:") || (kind != null && it.startsWith("PG1:")) }, continuous = true,
                            prompt = "Use your camera to read this private $label on this device.",
                            onDecoded = { text ->
                                if (showing == false && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                                    try {
                                        val complete = scan.read(text)
                                        if (complete == null) progress = "Read ${scan.received} of ${scan.total} codes"
                                        else { showing = null; receive(complete) }
                                    } catch (_: IllegalArgumentException) {
                                        showing = null
                                        problem = "Codes do not match. Start a new scan with the intended person."
                                    }
                                }
                            })
                    }
                }
                OutlinedButton({ showing = null }) { Text("Close") }
            }
        }
    }
}
