package dev.forgesworn.kithmoot.ui.room

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.forgesworn.kithmoot.node.NodeHostedRoomView
import dev.forgesworn.kithmoot.protocol.NodeJoinRequest
import dev.forgesworn.kithmoot.ui.IdentityInspectDialog
import dev.forgesworn.kithmoot.ui.PreDecisionContext
import dev.forgesworn.kithmoot.ui.PreDecisionSummaryLines

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NodeAdmissionPanel(
    view: NodeHostedRoomView,
    modifier: Modifier = Modifier,
    maxHeight: Dp = 260.dp,
    onAnswer: (String, Boolean) -> Unit,
    introductionHints: Map<String, Boolean> = emptyMap(),
    contextFor: ((NodeJoinRequest) -> PreDecisionContext)? = null,
    onMarkChecked: ((pubkey: String, name: String) -> Unit)? = null,
    onForgetCheck: ((pubkey: String) -> Unit)? = null,
) {
    if (!view.keeper || view.requests.isEmpty()) return
    var inspecting by remember { mutableStateOf<Pair<NodeJoinRequest, Boolean>?>(null) }
    Column(modifier.fillMaxWidth().heightIn(max = maxHeight).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Waiting to join (${view.requests.size})", Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.titleSmall)
        for (request in view.requests) key(request.id) {
            val ctx = contextFor?.invoke(request)
            Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.secondaryContainer) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("${request.name ?: "Guest"} wants to join", style = MaterialTheme.typography.titleSmall)
                    if (ctx != null) {
                        PreDecisionSummaryLines(ctx)
                    } else {
                        introductionHints[request.id]?.let { bot ->
                            Text(if (bot) "Has a verified bot sponsorship." else "Has a verified introduction.", style = MaterialTheme.typography.bodySmall)
                        }
                        Text("Check who this is before admitting them.", style = MaterialTheme.typography.bodySmall)
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = {
                            if (ctx?.requiresConfirmation == true) inspecting = request to true
                            else onAnswer(request.id, true)
                        }, enabled = !view.busy && !view.pendingClose) { Text("Admit") }
                        TextButton(onClick = { onAnswer(request.id, false) }, enabled = !view.busy) { Text("Decline") }
                        if (ctx != null) {
                            TextButton(onClick = { inspecting = request to false }, enabled = !view.busy) { Text("Check identity") }
                        }
                    }
                }
            }
        }
    }
    inspecting?.let { (request, confirming) ->
        val ctx = contextFor?.invoke(request)
        if (ctx != null) {
            IdentityInspectDialog(
                context = ctx,
                title = "Check identity before admitting",
                onDismiss = { inspecting = null },
                onMarkChecked = onMarkChecked,
                onForgetCheck = onForgetCheck,
                proceedLabel = if (confirming) "Admit anyway" else null,
                onProceed = if (confirming) ({ onAnswer(request.id, true) }) else null,
            )
        } else inspecting = null
    }
}

@Composable
internal fun NodeJoinDialog(waiting: Boolean, busy: Boolean, host: String, message: String?, onAsk: () -> Unit, onCancel: () -> Unit,
    onDiagnostics: () -> Unit = {}, ownerRecovery: Boolean = false) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = {
            Text(when {
                ownerRecovery -> "Couldn’t open your room"
                waiting -> "Waiting for the room host"
                busy -> "Opening the room…"
                else -> "Ask to join this room?"
            }, Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite })
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    ownerRecovery -> Text("Room setup on $host needs checking.")
                    waiting -> {
                        Text("Hosted on $host.")
                        Text("Ask the host to open this room in KithMoot and look for your request.")
                        Text("Keep this open for their reply. The request expires after ten minutes.")
                    }
                    busy -> Text("Checking room access.")
                    else -> {
                        Text("$host carries this room's messages and calls.")
                        Text("The room host can approve your request.")
                        Text("Files are off. Your room data self-destructs if you are removed or the room closes.")
                    }
                }
                message?.let { Text(it) }
                if (waiting || message != null) TextButton(onDiagnostics) { Text("Run diagnostics") }
            }
        },
        confirmButton = { if (!busy && !waiting && !ownerRecovery) TextButton(onClick = onAsk) { Text("Ask to join") } },
        dismissButton = { TextButton(onClick = onCancel) { Text(if (ownerRecovery) "Close" else if (waiting) "Stop asking" else "Cancel") } },
    )
}

@Composable
internal fun NodeRoomPanel(view: NodeHostedRoomView, onRemove: (String) -> Unit, onClose: () -> Unit,
    onReadVeilRoster: suspend () -> String? = { null }) {
    var removing by remember { mutableStateOf<Pair<String, String>?>(null) }
    var closing by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Hosted on", style = MaterialTheme.typography.titleSmall)
        Text(view.host)
        Text(if(view.existingRoom)"Messages and calls go through this node. This room keeps its existing file settings. Room keys stay on the devices." else "Messages and calls go through this node. Files are off. Room keys stay on the devices.", style = MaterialTheme.typography.bodySmall)
        view.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        if (view.keeper) {
            if (view.hasVeilRoster && !view.pendingClose) CopyVeilRosterButton(onReadVeilRoster)
            for ((participant, label) in view.members) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.weight(1f))
                TextButton(onClick = { removing = participant to label }, enabled = !view.busy && !view.pendingClose) { Text("Remove") }
            }
            TextButton(onClick = { closing = true }, enabled = !view.busy) { Text(if (view.pendingClose) "Retry room closure" else "Close room and delete everything") }
        }
    }
    removing?.let { person -> AlertDialog(onDismissRequest = { removing = null }, title = { Text("Remove ${person.second}?") },
        text = { Text(if(view.destruct)"Their devices lose message and call access and erase this room. The remaining members receive a new room key." else "Their devices lose message and call access. Their saved history remains. The remaining members receive a new room key.") },
        confirmButton = { TextButton(onClick = { removing = null; onRemove(person.first) }) { Text("Remove") } },
        dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } }) }
    if (closing) AlertDialog(onDismissRequest = { closing = false }, title = { Text("Close this room?") },
        text = { Text("The node revokes access, ends calls and deletes the room's stored messages. Every device erases its copy. This cannot be undone.") },
        confirmButton = { TextButton(onClick = { closing = false; onClose() }) { Text("Close and delete") } },
        dismissButton = { TextButton(onClick = { closing = false }) { Text("Cancel") } })
}
