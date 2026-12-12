package dev.forgesworn.kithmoot.ui.room

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import dev.forgesworn.kithmoot.session.ChatPoll
import dev.forgesworn.kithmoot.session.ChatPollResult
import dev.forgesworn.kithmoot.session.MAX_CHAT_POLL_OPTION_LENGTH
import dev.forgesworn.kithmoot.session.MAX_CHAT_POLL_OPTIONS
import dev.forgesworn.kithmoot.session.MAX_CHAT_POLL_QUESTION_LENGTH
import dev.forgesworn.kithmoot.session.trimPollText
import dev.forgesworn.kithmoot.ui.share
import dev.forgesworn.kithmoot.ui.theme.kithMoot

@Composable
internal fun CreateChatPollDialog(
    canPost: Boolean,
    sending: Boolean,
    sendError: String?,
    onDismiss: () -> Unit,
    onPost: (ChatPoll.Open) -> Unit,
) {
    var question by remember { mutableStateOf("") }
    val options = remember { mutableStateListOf("", "") }
    val labels = options.map(::trimPollText).filter(String::isNotEmpty)
    val enabled = canPost && !sending
    AlertDialog(
        onDismissRequest = { if (!sending) onDismiss() },
        // Keep the actions above the keyboard while the editable choices scroll.
        modifier = Modifier.safeDrawingPadding(),
        properties = DialogProperties(decorFitsSystemWindows = false),
        title = { Text("Create a poll") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Votes are visible to room members and are linked to your room identity.")
                OutlinedTextField(
                    question, { if (it.length <= MAX_CHAT_POLL_QUESTION_LENGTH) question = it },
                    label = { Text("Question") }, enabled = enabled, singleLine = true,
                )
                options.forEachIndexed { index, option ->
                    OutlinedTextField(
                        option, { if (it.length <= MAX_CHAT_POLL_OPTION_LENGTH) options[index] = it },
                        label = { Text("Option ${index + 1}") }, enabled = enabled, singleLine = true,
                    )
                }
                TextButton(onClick = { options.add("") }, enabled = enabled && options.size < MAX_CHAT_POLL_OPTIONS) {
                    Text("Add option")
                }
                TextButton(onClick = { options[0] = "Yes"; options[1] = "No" }, enabled = enabled) {
                    Text("Use Yes and No")
                }
                sendError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onPost(ChatPoll.Open(trimPollText(question), labels)) },
                enabled = enabled && trimPollText(question).isNotEmpty() && labels.size >= 2 && labels.toSet().size == labels.size,
            ) { Text(if (sending) "Posting…" else "Post poll") }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !sending) { Text("Cancel") } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun InlineChatPoll(result: ChatPollResult, canVote: Boolean, onVote: ((Int) -> Unit)?) {
    val context = LocalContext.current
    val colours = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val total = result.counts.sum()
    val highContrast = MaterialTheme.kithMoot.highContrast
    val outline = if (highContrast) colours.outline else colours.outlineVariant
    val countStyle = type.labelMedium.copy(fontFeatureSettings = "tnum")
    val shape = RoundedCornerShape(12.dp)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Text(result.poll.question, style = type.titleMedium, fontWeight = FontWeight.Bold)
        Column(
            if (onVote != null) Modifier.selectableGroup() else Modifier,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            result.poll.options.forEachIndexed { index, option ->
                val votes = result.counts[index]
                val selected = result.selection == index
                val interaction = if (onVote == null) Modifier else Modifier.selectable(
                    selected = selected,
                    enabled = canVote,
                    role = Role.RadioButton,
                    onClick = { if (!selected) onVote(index) },
                )
                Surface(
                    shape = shape,
                    color = if (selected) lerp(colours.surface, colours.primary, 0.10f) else colours.surfaceContainer,
                    contentColor = colours.onSurface,
                    border = BorderStroke(1.dp, if (selected) colours.primary else outline),
                    modifier = Modifier.fillMaxWidth().clip(shape).then(interaction),
                ) {
                    Row(
                        Modifier.heightIn(min = 48.dp).padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (onVote != null || selected) {
                            Box(
                                Modifier.size(19.dp).clip(CircleShape).then(
                                    if (selected) Modifier.background(colours.primary)
                                    else Modifier.border(1.dp, colours.outline, CircleShape),
                                ),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (selected) {
                                    Icon(
                                        Icons.Filled.Check,
                                        contentDescription = null,
                                        tint = colours.onPrimary,
                                        modifier = Modifier.size(13.dp),
                                    )
                                }
                            }
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(option, Modifier.weight(1f), style = type.bodyMedium, fontWeight = FontWeight.Medium)
                                Text(pollVoteCount(votes), style = countStyle, color = colours.onSurfaceVariant)
                            }
                            Box(Modifier.fillMaxWidth().height(4.dp).background(outline, CircleShape)) {
                                if (votes > 0) {
                                    Box(
                                        Modifier.fillMaxWidth(votes.toFloat() / total).height(4.dp)
                                            .background(colours.primary, CircleShape),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        if (onVote != null) Text("Room members can see how you vote.", style = type.labelSmall, color = colours.onSurfaceVariant)
        HorizontalDivider(color = colours.outlineVariant)
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                pollVoteCount(total) + " total",
                modifier = Modifier.align(Alignment.CenterVertically),
                style = type.labelMedium,
                color = colours.onSurfaceVariant,
            )
            TextButton({ share(context, result.shareText(), "Share poll results") }) {
                Icon(Icons.Filled.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                Text("Share results", Modifier.padding(start = 6.dp))
            }
        }
    }
}

private fun pollVoteCount(count: Int): String = if (count == 1) "1 vote" else "$count votes"
