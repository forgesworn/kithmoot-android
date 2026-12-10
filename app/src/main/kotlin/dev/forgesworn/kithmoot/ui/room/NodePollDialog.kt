package dev.forgesworn.kithmoot.ui.room

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.forgesworn.kithmoot.node.NodePollHost
import dev.forgesworn.kithmoot.node.NodePollPhase
import dev.forgesworn.kithmoot.node.NodePollRow
import dev.forgesworn.kithmoot.node.NodeRequestException
import dev.forgesworn.kithmoot.protocol.VeilRoomPoll
import dev.forgesworn.kithmoot.ui.share
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NodePollDialog(host: NodePollHost, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var polls by remember(host) { mutableStateOf<List<NodePollRow>>(emptyList()) }
    var selectedId by remember(host) { mutableStateOf<String?>(null) }
    var loaded by remember(host) { mutableStateOf(false) }
    var busy by remember(host) { mutableStateOf(false) }
    var status by remember(host) { mutableStateOf<String?>(null) }
    var question by remember(host) { mutableStateOf("") }
    var roster by remember(host) { mutableStateOf("") }
    var selectedGroup by remember(host) { mutableStateOf<String?>(null) }
    var groupOptions by remember(host) { mutableStateOf<List<Pair<dev.forgesworn.kithmoot.node.NodeVeilGroup, List<String>>>>(emptyList()) }
    var choosingGroup by remember(host) { mutableStateOf(false) }
    var minutes by remember(host) { mutableIntStateOf(3) }
    var quorum by remember(host) { mutableStateOf("2") }
    val row = polls.find { it.id == selectedId }

    suspend fun reload(select: String? = selectedId) {
        polls = host.list()
        selectedId = polls.find { it.id == select }?.id ?: polls.firstOrNull()?.id
        loaded = true
    }
    fun run(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        status = null
        scope.launch {
            try { action() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (invalid: NodePollHost.Input) { status = invalid.message }
            catch (failure: NodeRequestException) {
                status = when (failure.code) {
                    "invalid-poll-window" -> "The voting window expired. Refresh polls and try again."
                    "poll-already-counted" -> "The result was published on another device. Refresh polls to see it."
                    "poll-tally-unavailable" -> "The result is available after voting closes and minimum turnout is met."
                    "poll-limit" -> "This room has reached the poll limit."
                    "not-found" -> "This node does not support Veil polls."
                    else -> failure.message
                }
            } catch (_: Exception) { status = "The node did not confirm this poll action or its proof could not be verified." }
            finally { busy = false }
        }
    }
    DisposableEffect(host) { onDispose { host.close() } }
    LaunchedEffect(host) { run { reload() } }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Veil polls") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TextButton(onClick = { run { reload() } }, enabled = !busy) { Text("Refresh polls") }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                status?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                if (polls.size > 1) {
                    var choosing by remember { mutableStateOf(false) }
                    Box {
                        TextButton(onClick = { choosing = true }, enabled = !busy) { Text("Choose a poll") }
                        DropdownMenu(choosing, { choosing = false }) {
                            for (poll in polls) key(poll.id) {
                                DropdownMenuItem({ Text(poll.question) }, { selectedId = poll.id; choosing = false })
                            }
                        }
                    }
                }
                row?.let { current ->
                    Text(current.question, style = MaterialTheme.typography.titleSmall)
                    Text(when (current.phase) {
                        NodePollPhase.OPEN -> "Voting closes at ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(current.closesAt * 1000))}."
                        NodePollPhase.CLOSED -> "Voting closed. The result is ready to publish."
                        NodePollPhase.NO_QUORUM -> "Voting closed without enough ballots for a result."
                        NodePollPhase.COUNTED -> "Result published."
                    })
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { host.link(current, false)?.let { share(context, it, "Share poll viewer link") } }, enabled = !busy) {
                            Text("Share viewer link")
                        }
                        if (current.phase == NodePollPhase.OPEN) {
                            TextButton(onClick = { host.link(current, true)?.let { share(context, it, "Share private voter link") } }, enabled = !busy) {
                                Text("Share voter link")
                            }
                        }
                        if (current.phase == NodePollPhase.CLOSED) {
                            TextButton(onClick = { run { host.publish(current); reload(current.id) } }, enabled = !busy) { Text("Publish result") }
                        }
                        if (current.phase == NodePollPhase.COUNTED) {
                            TextButton(onClick = { run {
                                val result = host.result(current)
                                status = "Verified result. Yes ${result.yes}, no ${result.no}, eligible ${result.eligible}."
                            } }, enabled = !busy) { Text("Verify result") }
                            TextButton(onClick = { run {
                                host.resultLink(current)?.let { share(context, it, "Share poll result") }
                            } }, enabled = !busy) { Text("Share result") }
                        }
                    }
                    HorizontalDivider()
                }
                Text("Open a poll", style = MaterialTheme.typography.titleSmall)
                OutlinedTextField(question, { if (it.length <= VeilRoomPoll.MAX_QUESTION) question = it }, Modifier.fillMaxWidth(),
                    label = { Text("Question") }, enabled = !busy, maxLines = 3)
                Box {
                    TextButton(onClick = { run {
                        groupOptions = host.groups()
                        if (groupOptions.isEmpty()) status = "No saved group has 2 to 16 enrolment keys. Manage groups in node settings."
                        else choosingGroup = true
                    } }, enabled = !busy) { Text("Choose a saved group") }
                    DropdownMenu(choosingGroup, { choosingGroup = false }) {
                        for ((group, keys) in groupOptions) key(group.id) {
                            DropdownMenuItem({ Text("${group.name} · ${keys.size} keys") }, {
                                selectedGroup = group.id
                                roster = keys.joinToString("\n")
                                choosingGroup = false
                            })
                        }
                    }
                }
                OutlinedTextField(roster, {
                    if (it.length <= 2048) {
                        selectedGroup = null
                        roster = it
                    }
                }, Modifier.fillMaxWidth(),
                    label = { Text("Enrolment public keys") }, supportingText = { Text("Enter 2 to 16 keys, one per line.") },
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii), enabled = !busy, maxLines = 4)
                OutlinedTextField(quorum, { if (it.length <= 2 && it.all(Char::isDigit)) quorum = it }, Modifier.fillMaxWidth(),
                    label = { Text("Minimum turnout") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    enabled = !busy, singleLine = true)
                Text("Voting time")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (duration in listOf(1, 3, 5, 15, 30)) {
                        FilterChip(minutes == duration, { minutes = duration }, { Text("$duration min") }, enabled = !busy)
                    }
                }
            }
        },
        confirmButton = {
            val minimum = quorum.toIntOrNull()
            TextButton(
                onClick = { run {
                    val id = host.open(question, roster, minutes * 60, requireNotNull(minimum), selectedGroup)
                    question = ""; roster = ""; selectedGroup = null
                    reload(id)
                } },
                enabled = loaded && !busy && question.isNotBlank() && roster.isNotBlank() && minimum != null && minimum in 1..VeilRoomPoll.MAX_VOTERS,
            ) { Text("Open poll") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
