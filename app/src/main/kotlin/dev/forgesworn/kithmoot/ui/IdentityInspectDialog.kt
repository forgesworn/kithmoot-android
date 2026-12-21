package dev.forgesworn.kithmoot.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.forgesworn.kithmoot.account.shortNpub
import dev.forgesworn.kithmoot.protocol.ContactSource
import dev.forgesworn.kithmoot.protocol.LookalikeStatus

/**
 * Compact pre-decision identity context lines rendered inside join-request
 * cards (in-room, away knocks, node rooms, invitation admission) and incoming
 * private-chat invitations.
 *
 * Explicitly separates chosen name, proof of control of a key, previous
 * identity check, lookalike comparison, prior interactions, mutual rooms and
 * verified introductions. Performs zero network requests.
 */
@Composable
internal fun PreDecisionSummaryLines(
    context: PreDecisionContext,
    showChosenName: Boolean = true,
    showKeyProof: Boolean = true,
) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        if (showChosenName) {
            val chosen = if (
                context.authorisedContactName != null &&
                context.chosenName != null &&
                !context.authorisedContactName.equals(context.chosenName, ignoreCase = true)
            ) {
                "${context.chosenNameLine} · Saved contact: ${context.authorisedContactName}"
            } else {
                context.chosenNameLine
            }
            Text(chosen, style = MaterialTheme.typography.bodySmall)
        }
        if (showKeyProof) {
            Text(context.keyProofLine, style = MaterialTheme.typography.bodySmall)
        }
        Text(context.previousCheckLine, style = MaterialTheme.typography.bodySmall)
        listOfNotNull(context.priorInteractionLine, context.mutualRoomsLine, context.introductionLine)
            .forEach { line ->
                Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        if (context.lookalike.status == LookalikeStatus.WARNING || context.lookalike.status == LookalikeStatus.KNOWN_RENAMED) {
            val warn = context.lookalike.status == LookalikeStatus.WARNING
            Surface(
                color = if (warn) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = if (warn) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
            ) {
                Column(
                    Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    context.lookalike.summary?.let {
                        Text(it, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                    }
                    context.lookalike.matches.firstOrNull()?.difference?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

/**
 * Local lookalike banner shown above a composer before sending the first
 * message to a new key whose name or NIP-05 resembles an authorised contact.
 */
@Composable
internal fun NewKeyLookalikeBanner(
    context: PreDecisionContext,
    onInspect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (context.lookalike.status != LookalikeStatus.WARNING &&
        !(context.lookalike.status == LookalikeStatus.KNOWN_RENAMED && context.lookalike.matches.isNotEmpty())
    ) return
    val warn = context.lookalike.status == LookalikeStatus.WARNING
    Surface(
        color = if (warn) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = if (warn) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface,
        shape = MaterialTheme.shapes.small,
        modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    context.lookalike.summary ?: "Check this key before messaging.",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                context.lookalike.matches.firstOrNull()?.difference?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall)
                }
            }
            TextButton(onInspect, Modifier.heightIn(min = 48.dp)) { Text("Check identity") }
        }
    }
}

/**
 * Pre-decision identity inspection and verification dialog.
 *
 * Allows hosts, invitees and senders to review chosen name, proof of key
 * control, full npub, previous checks, exact lookalike differences, authorised
 * prior interactions/mutual rooms/introductions, and to mark a proved key as
 * locally checked before deciding.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun IdentityInspectDialog(
    context: PreDecisionContext,
    title: String = "Check identity before deciding",
    onDismiss: () -> Unit,
    onMarkChecked: ((pubkey: String, name: String) -> Unit)? = null,
    onForgetCheck: ((pubkey: String) -> Unit)? = null,
    proceedLabel: String? = null,
    onProceed: (() -> Unit)? = null,
) {
    val androidContext = LocalContext.current
    var copied by remember(context.fullNpub) { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, Modifier.semantics { heading() }) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (context.expired) {
                    Text("This request has expired.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
                }
                FactRow("Chosen name", context.chosenNameLine.removePrefix("Chosen name: "))
                context.authorisedContactName?.let { FactRow("Saved contact name", it) }
                FactRow("Proof of key control", context.keyProofLine.removePrefix("Key proof: "))
                FactRow("Previous identity check", context.previousCheckLine.removePrefix("Previous identity check: "))
                context.fullNpub?.let { npub ->
                    FactRow("Full account key", npub)
                    TextButton(
                        onClick = {
                            (androidContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                                .setPrimaryClip(ClipData.newPlainText("npub", npub))
                            copied = true
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(if (copied) "Copied npub" else "Copy npub") }
                }
                context.deviceKey?.takeIf { it.isNotBlank() }?.let { dev ->
                    FactRow("Request device", "${dev.take(8)}…${dev.takeLast(8)}")
                }
                context.priorInteractionLine?.let { FactRow("Prior interactions", it.removePrefix("Prior interactions: ")) }
                context.mutualRoomsLine?.let { FactRow("Mutual rooms", it.removePrefix("Mutual rooms: ")) }
                context.introductionLine?.let { FactRow("Introduction", it.removePrefix("Introduction: ")) }

                if (context.lookalike.status == LookalikeStatus.WARNING || context.lookalike.status == LookalikeStatus.KNOWN_RENAMED) {
                    val warn = context.lookalike.status == LookalikeStatus.WARNING
                    Surface(
                        color = if (warn) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = if (warn) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            context.lookalike.summary?.let {
                                Text(it, style = MaterialTheme.typography.titleSmall)
                            }
                            for (match in context.lookalike.matches) {
                                Text(match.difference, style = MaterialTheme.typography.bodySmall)
                                val sourceLabel = when (match.contactSource) {
                                    ContactSource.VERIFIED -> "Checked on this device"
                                    ContactSource.SIGNET -> if (match.contactChecked) "Signet checked contact" else "Signet contact"
                                    ContactSource.CARD -> "Saved contact card"
                                    ContactSource.FOLLOW -> "Followed account"
                                }
                                val who = match.contactName ?: match.contactNip05 ?: shortNpub(match.contactPubkey)
                                Text(
                                    "$sourceLabel · $who (${shortNpub(match.contactPubkey)})",
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                            context.lookalike.verifyHint?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }

                if (context.canMarkCheckedLocally && context.provedPubkey != null) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (context.locallyChecked && onForgetCheck != null) {
                            TextButton(
                                onClick = { onForgetCheck(context.provedPubkey); onDismiss() },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text("Remove local check") }
                        } else if (onMarkChecked != null) {
                            TextButton(
                                onClick = {
                                    onMarkChecked(context.provedPubkey, context.authorisedContactName ?: context.chosenName.orEmpty())
                                    onDismiss()
                                },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text("Mark key checked here") }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (proceedLabel != null && onProceed != null && !context.expired && !context.blocked) {
                Button(onClick = { onDismiss(); onProceed() }) { Text(proceedLabel) }
            } else {
                TextButton(onClick = onDismiss) { Text("Close") }
            }
        },
        dismissButton = if (proceedLabel != null && onProceed != null && !context.expired && !context.blocked) {
            { TextButton(onClick = onDismiss) { Text("Cancel") } }
        } else null,
    )
}

@Composable
private fun FactRow(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodySmall)
    }
}
