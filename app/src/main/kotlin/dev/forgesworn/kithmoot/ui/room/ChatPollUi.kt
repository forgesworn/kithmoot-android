package dev.forgesworn.kithmoot.ui.room

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.forgesworn.kithmoot.session.ChatPoll
import dev.forgesworn.kithmoot.session.ChatPollResult
import dev.forgesworn.kithmoot.session.MAX_CHAT_POLL_OPTION_LENGTH
import dev.forgesworn.kithmoot.session.MAX_CHAT_POLL_OPTIONS
import dev.forgesworn.kithmoot.session.MAX_CHAT_POLL_QUESTION_LENGTH
import dev.forgesworn.kithmoot.session.trimPollText
import dev.forgesworn.kithmoot.ui.share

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

@Composable
internal fun InlineChatPoll(result: ChatPollResult, canVote: Boolean, onVote: ((Int) -> Unit)?) {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(result.poll.question, style = MaterialTheme.typography.titleMedium)
        result.poll.options.forEachIndexed { index, option ->
            val votes = result.counts[index]
            val count = "$votes ${if (votes == 1) "vote" else "votes"}"
            if (onVote != null) {
                FilterChip(
                    selected = result.selection == index,
                    onClick = { if (result.selection != index) onVote(index) },
                    enabled = canVote,
                    label = {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(option, Modifier.weight(1f))
                            Text(count)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                Text("$option · $count", style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (onVote != null) Text("Room members can see how you vote.", style = MaterialTheme.typography.labelSmall)
        TextButton({ share(context, result.shareText(), "Share poll results") }) { Text("Share results") }
    }
}
