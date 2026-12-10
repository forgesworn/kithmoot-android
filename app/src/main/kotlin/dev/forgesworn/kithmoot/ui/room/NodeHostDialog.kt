package dev.forgesworn.kithmoot.ui.room

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.forgesworn.kithmoot.node.NodeHostChoice
import dev.forgesworn.kithmoot.session.NewRoomCallMode
import java.net.URI

@Composable
internal fun NodeHostDialog(choice: NodeHostChoice, onChoose: (String?) -> Unit, onOrdinary: () -> Unit, onCancel: () -> Unit) {
    var groupId by remember(choice) { mutableStateOf<String?>(null) }
    var chooseGroup by remember(choice) { mutableStateOf(false) }
    val resuming = choice.pendingRoom != null
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(when {
            !resuming -> "Where should this room live?"
            choice.pendingMode == NewRoomCallMode.LIVE_AUDIO -> "Resume your Live audio room?"
            choice.pendingMode == NewRoomCallMode.MODERATED -> "Resume your moderated room?"
            else -> "Resume your node room?"
        }) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${URI(choice.origin).host} carries this room’s messages and calls. You approve new people. Files are off, and the room self-destructs on removal or closure.")
                if (choice.groups.isNotEmpty()) {
                    FilterChip(selected = chooseGroup, onClick = {
                        chooseGroup = !chooseGroup
                        if (!chooseGroup) groupId = null
                    }, label = { Text("Restrict requests to a Veil group") })
                    if (chooseGroup) {
                        Text(if (choice.finite) "Choose the group whose members may ask to join."
                        else "Choose the group whose members may ask to join. This room will end in one hour.")
                        for (group in choice.groups) {
                            FilterChip(selected = groupId == group.id, onClick = { groupId = group.id },
                                label = { Text("${group.name} · ${group.members.size} enrolment keys") })
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onChoose(groupId) }, enabled = !chooseGroup || groupId != null) {
            Text(when {
                resuming -> "Resume room"
                groupId != null -> "Create Veil room"
                else -> "Use my node"
            })
        } },
        dismissButton = { TextButton(onClick = onOrdinary) { Text("Use ordinary relays") } },
    )
}
