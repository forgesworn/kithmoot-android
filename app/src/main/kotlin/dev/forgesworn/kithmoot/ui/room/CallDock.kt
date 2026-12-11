package dev.forgesworn.kithmoot.ui.room

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dev.forgesworn.kithmoot.ui.RoomState

/**
 * The call, docked above another room. Nothing a person navigates to ends a
 * call: this is the way back to it and the way off it. The web client's dock
 * says the same things; see app/src/call-dock.ts there.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CallDock(call: RoomState, onToggleMic: () -> Unit, onBack: () -> Unit, onLeave: () -> Unit,
    onStopRecording: () -> Unit = {}, onToggleRecordingPause: () -> Unit = {},
    videos: Map<String, org.webrtc.VideoTrack> = emptyMap(), eglBase: org.webrtc.EglBase? = null,
    onSetVolume: (String, Float) -> Unit = { _, _ -> },
    audioActivity: kotlinx.coroutines.flow.StateFlow<dev.forgesworn.kithmoot.media.CallAudioActivity>? = null,
    microphoneGate: dev.forgesworn.kithmoot.media.MicrophoneGateSettings? = null,
    onStopSharing: (() -> Unit)? = null,
    onAnswerBroadcast: (String, Boolean) -> Unit = { _, _ -> },
) {
    var galleryVisible by androidx.compose.runtime.saveable.rememberSaveable(call.roomId, call.liveAudio) { mutableStateOf(!call.liveAudio) }
    var micSetupOpen by remember(call.roomId, call.onCall) { mutableStateOf(false) }
    if (micSetupOpen && microphoneGate != null) {
        MicrophoneSetupDialog(call, microphoneGate, audioActivity,
            privateTestAvailable = !call.callJoinPending && !call.callChanging) { micSetupOpen = false }
    }
    val chrome = remember(call.roomId) { CallChrome() }
    val mic = microphoneAction(call.micOn, call.micMuted)
    val regular = !call.anonymous && !call.quiet && !call.privateConversation && !call.conferenceEnded
    val room = roomTitle(call)
    // "On a call in Release workshop · 12:03", the web dock's words; the time
    // ticks on screen and is never read out as it changes.
    val now = rememberNow()
    val summary = when {
        !call.onCall -> "Still in $room."
        else -> "On a call in $room" + (call.currentCall?.let { " · ${callElapsed(it.since, now)}" } ?: "")
    }
    Surface(color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer) {
        Column(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (regular)
                    PrivateLogo(call.logo ?: call.projectBrand?.image, room, Modifier.size(28.dp))
                Column(Modifier.weight(1f)) {
                    Text(summary, style = MaterialTheme.typography.titleSmall)
                    call.projectBrand?.takeIf { regular }?.let { Text(it.projectName, style = MaterialTheme.typography.labelSmall) }
                }
            }
            RecordingBanner(call.recording, description = recordingCaptureDescription(call))
            CallSharingStatus(call, onStopSharing)
            if (call.onCall) BroadcastNotice(call.broadcastNotice, onAnswerBroadcast)
            if (call.onCall && !galleryVisible) AudioActivityPanel(audioActivity, call, microphoneGate)
            if (call.onCall && galleryVisible) CallView(
                state = call, videos = videos, eglBase = eglBase, chrome = chrome,
                layout = CallLayoutChoice.AUTOMATIC, swapped = false, onSwap = {}, hideSelf = false,
                onExpandScreen = { onBack() }, onSetVolume = onSetVolume,
                alone = {}, modifier = Modifier.fillMaxWidth().height(180.dp)
                    .semantics { contentDescription = "Call gallery" },
                audioActivity = audioActivity,
                microphoneGate = microphoneGate,
                voiceRoster = false,
            )
            FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (call.onCall) TextButton(onClick = { galleryVisible = !galleryVisible }) {
                    Text(if (galleryVisible) "Hide gallery" else "Show gallery")
                }
                if (call.onCall) FilledTonalButton(
                    onClick = onToggleMic,
                    modifier = Modifier.heightIn(min = 48.dp).semantics {
                        contentDescription = "Microphone"
                        stateDescription = mic.status
                        onClick(label = mic.label, action = null)
                    },
                ) { Text(mic.label) }
                if (call.onCall && microphoneGate != null) TextButton(onClick = { micSetupOpen = true }) { Text("Mic setup") }
                Button(onClick = onBack, modifier = Modifier.heightIn(min = 48.dp)) { Text("Return") }
                if (call.onCall) OutlinedButton(
                    onClick = onLeave,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Leave call" },
                ) { Text("Leave") }
            }
        }
    }
}

/** Visible during a share, including when the call bar hides or chat is open. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CallSharingStatus(
    call: RoomState,
    onStop: (() -> Unit)?,
    modifier: Modifier = Modifier,
    includeRemote: Boolean = true,
    redactionShowing: Boolean? = null,
    onEditRedaction: (() -> Unit)? = null,
) {
    if (!call.onCall) return
    val share = if (includeRemote && !call.screenOn) stageableShare(call.tiles, call.selfDevice) else null
    val sharer = share?.let { item -> call.tiles.firstOrNull { it.participant == item.participant } }
    val text = when {
        call.screenOn && redactionShowing == false -> "Your screen share is covered"
        call.screenOn && redactionShowing == true -> "You’re sharing with redaction"
        call.screenOn -> "You’re sharing your screen"
        sharer?.isSelf == true -> "You’re sharing from another device"
        sharer != null -> "${ownName(sharer, if (call.profilesEnabled) call.profiles else emptyMap(), sharer.participant) ?: NAMELESS} is sharing their screen"
        else -> return
    }
    Surface(modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface) {
        FlowRow(Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(text, Modifier.align(Alignment.CenterVertically).padding(vertical = 6.dp),
                style = MaterialTheme.typography.bodyMedium)
            if (call.screenOn && onEditRedaction != null) TextButton(
                onClick = onEditRedaction, modifier = Modifier.heightIn(min = 48.dp),
            ) { Text("Edit redaction") }
            if (call.screenOn && onStop != null) TextButton(onClick = onStop, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Stop sharing")
            }
        }
    }
}
