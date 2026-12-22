package dev.forgesworn.kithmoot.ui.room

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import dev.forgesworn.kithmoot.mls.ChatMoveReview
import dev.forgesworn.kithmoot.mls.VmlsBoxes
import dev.forgesworn.kithmoot.ui.RoomState
import dev.forgesworn.kithmoot.ui.RoomViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun MlsChatMove(model: RoomViewModel, state: RoomState, boxes: VmlsBoxes?, persona: String?, open: (String) -> Unit) {
    if (state.privateConversation || state.quiet || state.anonymous || state.destruct || state.endsAt != null ||
        state.movedOn != null || state.nodeHosted != null || state.roomId.isEmpty()) return
    if (boxes == null || persona == null || persona != state.selfParticipant) {
        if (state.mlsChatMoved) Text("Chat moved to MLS. Sign in and turn on Private groups to write.")
        return
    }
    var showing by remember(state.roomId, boxes, persona) { mutableStateOf(false) }
    TextButton(onClick = { showing = true }) { Text(if (state.mlsChatMoved) "Open MLS chat" else "Move chat to MLS") }
    if (!showing) return
    val scope = rememberCoroutineScope()
    val rooms by boxes.rooms.collectAsState()
    LaunchedEffect(boxes, persona) { boxes.open(persona) }
    var code by remember { mutableStateOf("") }
    var chosen by remember { mutableStateOf<ChatMoveReview?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    fun review(session: String, before: ChatMoveReview?) {
        if (busy) return
        busy = true
        error = ""
        scope.launch {
            try {
                val fresh = withContext(Dispatchers.IO) { boxes.chatMoveReview(persona, session) }
                if (fresh == null || before != null && before != fresh) {
                    chosen = null
                    error = "Membership or access changed. Check your home and review the group again."
                } else if (before == null && !state.mlsChatMoved) {
                    chosen = fresh
                    code = ""
                } else if (model.confirmChatMove(state.roomId, persona, fresh, code.trim())) {
                    showing = false
                    open(session)
                } else error = "Check the room, group and keeper code. Finish pending sends and save or clear drafts first."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = "Unable to confirm this move. Check your device and home connection."
            } finally { busy = false }
        }
    }
    AlertDialog(onDismissRequest = { showing = false },
        title = { Text(if (state.mlsChatMoved) "Open MLS chat" else "Move chat to MLS") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(state.name)
                Text("Earlier messages and files stay here. Calls keep their current protection. New chat uses MLS text. Attachments, polls and replies to older messages cannot move across.")
                Text("Create or join the private group from Chats, compare safety words and apply the keeper code on each device. Older devices can still write here.")
                val choices = rooms.filter { it.ownIdentity == persona && it.privateGroup && it.canSend && !it.held }
                if (choices.isEmpty()) Text("No active private group is available.")
                for (room in choices) {
                    TextButton(enabled = !busy, onClick = { review(room.session, null) }) { Text(room.name + " · " + room.boxName) }
                }
                chosen?.let { group ->
                    Text("Check every device with the keeper before moving. Send these two identifiers privately.")
                    SelectionContainer { Column {
                        Text("Room ID")
                        Text(state.roomId)
                        Text("Destination")
                        Text(group.destination)
                        Text("Group devices")
                        group.members.forEach { Text((if (it.identity == persona) "You" else it.identity) + " · " + it.device.take(12)) }
                    } }
                    OutlinedTextField(value = code, enabled = !busy, onValueChange = { code = it }, label = { Text("Signed keeper code") })
                    Text("This permanently closes the original chat composer on this phone, even with Private groups turned off.")
                }
                if (error.isNotBlank()) Text(error)
            }
        },
        confirmButton = {
            chosen?.let { group ->
                TextButton(enabled = !busy && code.isNotBlank(), onClick = { review(group.session, group) }) { Text("Move chat on this phone") }
            }
        },
        dismissButton = { TextButton(onClick = { showing = false }) { Text("Close") } },
    )
}
