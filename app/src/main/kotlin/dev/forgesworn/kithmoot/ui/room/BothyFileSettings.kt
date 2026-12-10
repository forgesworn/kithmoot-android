package dev.forgesworn.kithmoot.ui.room

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import dev.forgesworn.kithmoot.storage.PrivateBothyFileVault
import dev.forgesworn.kithmoot.ui.RoomViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun BothyFileSettings(model: RoomViewModel, roomId: String) {
    var settings by remember(model, roomId) { mutableStateOf<RoomViewModel.BothyFileSettings?>(null) }
    var pending by remember(model, roomId) { mutableStateOf<PrivateBothyFileVault.Upload?>(null) }
    var showingUploads by remember(model, roomId) { mutableStateOf(false) }
    var busy by remember(model, roomId) { mutableStateOf(false) }
    var feedback by remember(model, roomId) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun change(action: suspend () -> String?) {
        busy = true
        feedback = null
        scope.launch {
            try {
                feedback = action()
                settings = model.bothyFileSettings(roomId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                feedback = error.message ?: "Bothy file settings could not be changed."
            } finally {
                busy = false
            }
        }
    }
    LaunchedEffect(model, roomId) {
        try {
            settings = model.bothyFileSettings(roomId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            feedback = error.message ?: "Bothy file settings could not be opened."
        }
    }
    val current = settings
    current?.allowed?.let { allowed ->
        Text(
            if (allowed) "Encrypted room files go through this room's paired Bothy."
            else "Allow this phone to send and open encrypted room files on its paired Bothy.",
            style = MaterialTheme.typography.bodyMedium,
        )
        TextButton(enabled = !busy, onClick = {
            change {
                model.setBothyFilePermission(roomId, !allowed)
                null
            }
        }) { Text(if (allowed) "Turn off Bothy files" else "Allow Bothy files") }
    }
    if (current != null && current.uploads.isNotEmpty()) {
        TextButton(onClick = { showingUploads = !showingUploads }) {
            Text(if (showingUploads) "Hide private uploads" else "Manage private uploads")
        }
        if (showingUploads) {
            for (upload in current.uploads.asReversed()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (upload.stored) "File ${upload.hash.take(12)}" else "Unconfirmed file ${upload.hash.take(12)}")
                    Spacer(Modifier.weight(1f))
                    TextButton(enabled = !busy, onClick = { pending = upload }) { Text("Remove") }
                }
            }
        }
    }
    feedback?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    pending?.let { upload ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("Remove private upload?") },
            text = { Text("Remove this account's copy from the paired Bothy. People with this file in chat or on a board may lose access.") },
            confirmButton = { TextButton(onClick = {
                pending = null
                change {
                    when (model.removeBothyUpload(roomId, upload)) {
                        "deleted" -> "Bothy removed the file."
                        "claim-removed" -> "Bothy removed your claim. It still holds a copy for another owner."
                        else -> "Bothy confirmed the file is already gone."
                    }
                }
            }) { Text("Remove upload") } },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("Cancel") } },
        )
    }
}
