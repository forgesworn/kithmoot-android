package dev.forgesworn.kithmoot.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.forgesworn.kithmoot.ui.room.ChatPane

@Composable
internal fun SavedConversationScreen(offline: OfflineRoomView, model: RoomViewModel, startState: StartState, modifier: Modifier) {
    BackHandler(onBack = model::closeOfflineReader)
    val online = dev.forgesworn.kithmoot.ui.start.rememberOnline()
    var wasOffline by remember(offline.room) { mutableStateOf(!online) }
    LaunchedEffect(online, startState.busy) {
        if (!online) wasOffline = true
        else if (wasOffline && !startState.busy) {
            wasOffline = false
            model.reopenRoom(offline.room)
        }
    }
    LaunchedEffect(offline.room, offline.expires) {
        kotlinx.coroutines.delay((offline.expires * 1000 - System.currentTimeMillis()).coerceAtLeast(0))
        model.closeOfflineReader()
    }
    Column(modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            TextButton(onClick = model::closeOfflineReader) { Text("Back") }
            Text(offline.name, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = { model.reopenRoom(offline.room) }, enabled = !startState.busy) { Text("Reconnect") }
        }
        Text(if (!online) "Offline" else if (startState.busy) "Connecting…" else startState.error ?: "Room connection unavailable",
            Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.labelMedium)
        androidx.compose.runtime.key(offline.room, offline.participant) {
            ChatPane(messages = emptyList(), selfParticipant = offline.participant, onSend = { _, _ -> },
                modifier = Modifier.weight(1f),
                canSend = false, internetAllowed = false, relaysUp = 0, historyOnly = true,
                history = offline.history, onPosition = { model.markConversationRead(offline.room, it) })
        }
    }
}
