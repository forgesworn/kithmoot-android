package dev.forgesworn.kithmoot.ui.room

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.forgesworn.kithmoot.protocol.CALL_STUDIO_MASTER
import dev.forgesworn.kithmoot.protocol.CallStudioControl
import dev.forgesworn.kithmoot.protocol.CallStudioMixScope
import dev.forgesworn.kithmoot.session.Roles
import dev.forgesworn.kithmoot.session.RoomMix
import dev.forgesworn.kithmoot.ui.BroadcastOutputState
import dev.forgesworn.kithmoot.ui.RoomState
import kotlin.math.roundToInt

data class BroadcastOutputActions(
    val prepare: (String) -> Unit = {},
    val start: (String, String, String) -> Unit = { _, _, _ -> },
    val cancel: (String) -> Unit = {},
    val stop: () -> Unit = {},
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RoomMixerSheet(
    state: RoomState,
    mix: RoomMix,
    close: () -> Unit,
    edit: (CallStudioMixScope, String, CallStudioControl, Int) -> Unit,
    broadcast: BroadcastOutputActions,
    answerBroadcast: (String, Boolean) -> Unit,
) {
    val people = state.currentCall?.participants.orEmpty()
    val sources = buildMap {
        put(CALL_STUDIO_MASTER, "Whole call")
        for (tile in state.tiles) {
            if (tile.participant !in people && !tile.isSelf) continue
            val name = callPersonName(state, tile.participant)
            if (tile.hasMic) put("${tile.participant}:${Roles.MIC}", "$name · microphone")
            if (tile.hasScreenAudio) put("${tile.participant}:${Roles.SCREEN_AUDIO}", "$name · screen audio")
        }
    }
    var selected by remember(mix.scope.call, mix.scope.epoch) { mutableStateOf(CALL_STUDIO_MASTER) }
    val source = selected.takeIf { it in sources } ?: CALL_STUDIO_MASTER
    var chooseSource by remember { mutableStateOf(false) }
    val canGain = CallStudioControl.GAIN in mix.editable
    val canMute = CallStudioControl.MUTE in mix.editable
    val currentGain = mix.value(source, CallStudioControl.GAIN)
    var gain by remember(source, mix.scope) { mutableFloatStateOf(currentGain.toFloat()) }
    var adjusting by remember(source, mix.scope) { mutableStateOf(false) }
    LaunchedEffect(currentGain, state.mixSaving, adjusting) {
        if (!adjusting && !state.mixSaving) gain = currentGain.toFloat()
    }
    val muted = mix.value(source, CallStudioControl.MUTE) == 1
    val shownGain = gain.roundToInt()
    val decibels = if (shownGain > 0) "+$shownGain dB" else "$shownGain dB"
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Mixer", style = MaterialTheme.typography.headlineSmall)
            Text(
                when {
                    canGain -> "Gain and mute are shared with everyone in this call."
                    canMute -> "Your role can mute sources in the shared mix."
                    else -> "You can view the shared mix. The room’s production roles control it."
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
            Box {
                OutlinedButton(onClick = { chooseSource = true }, enabled = sources.size > 1 && !state.mixSaving) {
                    Text(sources.getValue(source))
                }
                DropdownMenu(expanded = chooseSource, onDismissRequest = { chooseSource = false }) {
                    for ((id, name) in sources) {
                        DropdownMenuItem(text = { Text(name) }, onClick = { selected = id; chooseSource = false })
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Gain")
                Text(decibels)
            }
            Slider(
                value = gain,
                onValueChange = { gain = it; adjusting = true },
                onValueChangeFinished = {
                    val next = gain.roundToInt()
                    if (next != currentGain) edit(mix.scope, source, CallStudioControl.GAIN, next)
                    adjusting = false
                },
                modifier = Modifier.semantics { contentDescription = "Shared gain"; stateDescription = decibels },
                enabled = canGain && !state.mixSaving,
                valueRange = -24f..12f,
                steps = 35,
            )
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .toggleable(value = muted, enabled = canMute && !state.mixSaving, role = Role.Switch,
                        onValueChange = { edit(mix.scope, source, CallStudioControl.MUTE, if (it) 1 else 0) }),
                horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Mute in shared mix")
                Switch(checked = muted, onCheckedChange = null, enabled = canMute && !state.mixSaving)
            }
            val status = if (state.mixSaving) "Saving shared mix…" else state.mixError
            if (status != null) Text(
                status,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = if (state.mixSaving) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
            )
            if (state.canProduceBroadcast || state.broadcastOutput != null || state.broadcastError != null) {
                BroadcastProducerControls(state, mix.scope.call, broadcast, answerBroadcast)
            }
        }
    }
}


@Composable
private fun BroadcastProducerControls(
    state: RoomState,
    call: String,
    actions: BroadcastOutputActions,
    answer: (String, Boolean) -> Unit,
) {
    val prepared = state.broadcastProducerNotice
    val output = state.broadcastOutput
    var channel by remember(call) { mutableStateOf("") }
    var receiver by remember(call, prepared?.offer) { mutableStateOf("") }
    var ticket by remember(call, prepared?.offer) { mutableStateOf("") }
    HorizontalDivider()
    Text("YouTube broadcast", style = MaterialTheme.typography.titleMedium)
    when (output) {
        BroadcastOutputState.PREPARING -> Text("Waiting for the room…")
        BroadcastOutputState.CONNECTING, BroadcastOutputState.SENDING -> {
            val status = if (output == BroadcastOutputState.SENDING) "Sending to the programme receiver"
                else "Confirming permissions and connecting…"
            Text(status, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            OutlinedButton(onClick = actions.stop) { Text("Stop sending") }
        }
        null -> if (state.canProduceBroadcast) {
            if (prepared == null && state.broadcastNotice == null) {
                OutlinedTextField(channel, { if (it.length <= 64) channel = it }, Modifier.fillMaxWidth(),
                    label = { Text("YouTube channel ID") }, singleLine = true)
                Button(onClick = { actions.prepare(channel) }, enabled = channel.isNotBlank()) {
                    Text("Prepare YouTube broadcast")
                }
            } else if (prepared != null) {
                val count = prepared.allowedDevices
                Text(if (count == 1) "1 device has allowed its media" else "$count devices have allowed their media")
                BroadcastNotice(state.broadcastNotice?.takeIf { it.offer == prepared.offer }, answer)
                OutlinedTextField(receiver, { if (it.length <= 512) receiver = it }, Modifier.fillMaxWidth(),
                    label = { Text("Programme receiver WebSocket URL") }, singleLine = true)
                OutlinedTextField(ticket, { if (it.length <= 80) ticket = it }, Modifier.fillMaxWidth(),
                    label = { Text("Receiver ticket") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation())
                Button(onClick = { actions.start(prepared.offer, receiver, ticket); ticket = "" },
                    enabled = count > 0 && receiver.isNotBlank() && ticket.trim().length == 64) {
                    Text("Start sending to YouTube")
                }
                OutlinedButton(onClick = { actions.cancel(prepared.offer) }) { Text("Cancel broadcast request") }
            } else {
                BroadcastNotice(state.broadcastNotice, answer)
            }
        }
    }
    state.broadcastError?.let {
        Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
    }
}
