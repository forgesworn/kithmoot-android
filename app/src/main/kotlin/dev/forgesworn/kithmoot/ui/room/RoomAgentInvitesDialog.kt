package dev.forgesworn.kithmoot.ui.room

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.forgesworn.kithmoot.session.RoomAgentOffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun RoomAgentInvitesDialog(
    offers: List<RoomAgentOffer>,
    refresh: suspend () -> Unit,
    request: suspend (RoomAgentOffer) -> Unit,
    onUseRoomLink: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    fun run(action: suspend () -> String) {
        if (busy) return
        busy = true
        scope.launch {
            try { status = action() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { status = error.message ?: "The request could not be confirmed." }
            finally { busy = false }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add an agent") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (offers.isEmpty()) Text("Nobody in this room is offering an agent right now.")
                LazyColumn(Modifier.heightIn(max = 260.dp)) {
                    items(offers, key = { it.host + ":" + it.id }) { offer ->
                        TextButton(enabled = !busy, onClick = {
                            run {
                                request(offer)
                                if (offer.running) "Asked ${offer.hostName} to stop ${offer.name}."
                                else "Asked ${offer.hostName} to start ${offer.name}."
                            }
                        }) {
                            Column {
                                Text(if (offer.running) "Dismiss ${offer.name}" else "Invite ${offer.name}")
                                Text("Via ${offer.hostName}", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                TextButton(enabled = !busy, onClick = { run { refresh(); "Asked in-room hosts for their agents." } }) {
                    Text("Refresh agents")
                }
                if (onUseRoomLink != null) {
                    Text("To run your own agent, pass the room link to kithmoot-agent join on its computer.")
                    TextButton(onClick = onUseRoomLink) { Text("Open room link") }
                }
                status?.let { Text(it) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}
