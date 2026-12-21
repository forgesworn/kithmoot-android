package dev.forgesworn.kithmoot.ui.room

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.forgesworn.kithmoot.session.AdmissionDecisionPhase
import dev.forgesworn.kithmoot.session.AdmissionDecision
import dev.forgesworn.kithmoot.session.PendingInvitationAdmission
import dev.forgesworn.kithmoot.ui.IdentityInspectDialog
import dev.forgesworn.kithmoot.ui.PreDecisionContext
import dev.forgesworn.kithmoot.ui.PreDecisionSummaryLines

@Composable
internal fun InvitationAdmissionPanel(
    request: PendingInvitationAdmission,
    onDismiss: (String) -> Unit = {},
    context: PreDecisionContext? = null,
    onMarkChecked: ((pubkey: String, name: String) -> Unit)? = null,
    onForgetCheck: ((pubkey: String) -> Unit)? = null,
    onAnswer: (String, Boolean) -> Unit,
) {
    val sending = request.phase == AdmissionDecisionPhase.SENDING
    val retry = request.phase == AdmissionDecisionPhase.RETRY
    val declining = request.decision == AdmissionDecision.DECLINE
    var inspecting by remember { mutableStateOf<Boolean?>(null) }
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.medium) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("${request.name ?: "A guest"} wants to join", style = MaterialTheme.typography.titleSmall)
            Text("Request device · ${request.device.take(8)}…${request.device.takeLast(8)}",
                style = MaterialTheme.typography.bodySmall)
            val verified = request.verifiedParticipant
            val claimed = request.claimedParticipant
            Text(when {
                verified != null -> "Signed account proof · ${verified.take(8)}…${verified.takeLast(8)}"
                claimed != null -> "Unverified account claim · ${claimed.take(8)}…${claimed.takeLast(8)}"
                else -> "Guest-provided name. No signed account proof."
            }, style = MaterialTheme.typography.bodySmall)
            if (context != null) {
                PreDecisionSummaryLines(context, showKeyProof = false)
            }
            request.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            if (sending) Text(if (declining) "Sending the refusal… Waiting for relay confirmation." else "Sending the admission grant… Waiting for relay confirmation.",
                style = MaterialTheme.typography.bodySmall)
            if (context != null) {
                TextButton(onClick = { inspecting = false }, enabled = !sending, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("Check identity")
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { if (retry) onDismiss(request.requestId) else onAnswer(request.requestId, false) }, enabled = !sending,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text(if (retry) "Dismiss" else "Decline") }
                Button(onClick = {
                    val admitting = if (retry) !declining else true
                    if (admitting && context?.requiresConfirmation == true) inspecting = true
                    else onAnswer(request.requestId, admitting)
                }, enabled = !sending,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                    Text(if (retry) if (declining) "Retry decline" else "Retry grant" else "Let in")
                }
            }
        }
    }
    inspecting?.let { confirming ->
        if (context != null) {
            IdentityInspectDialog(
                context = context,
                title = "Check identity before letting in",
                onDismiss = { inspecting = null },
                onMarkChecked = onMarkChecked,
                onForgetCheck = onForgetCheck,
                proceedLabel = if (confirming) "Let in anyway" else null,
                onProceed = if (confirming) ({ onAnswer(request.requestId, true) }) else null,
            )
        } else inspecting = null
    }
}
