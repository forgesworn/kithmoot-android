package dev.forgesworn.kithmoot.ui

import android.Manifest
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.forgesworn.kithmoot.media.VoiceMaskPreset
import dev.forgesworn.kithmoot.ui.VoiceNoteDraft.Phase
import kotlinx.coroutines.delay

internal fun RoomState.voiceNoteBlocked() = onCall || callJoinPending || callChanging || callRelayPending ||
    currentCall != null || callOtherDevices > 0 || micOn || cameraOn || screenOn || chatOnly ||
    anonymous || !route.internet || mediaBusy || fileNotice != null || chatAttachments.size + waitingFiles.size >= 4

@Composable
internal fun VoiceNoteComposer(model: RoomViewModel, roomId: String, upload: (ByteArray) -> Unit) {
    var open by remember(model, roomId) { mutableStateOf(false) }
    TextButton(onClick = { open = true }) { Text("Voice note") }
    if (!open) return
    val mask by model.microphoneGate.voiceMask.collectAsState()
    val ring by model.callRingBanner.collectAsState()
    if (ring != null) {
        LaunchedEffect(Unit) { open = false }
        return
    }
    if (mask != VoiceMaskPreset.OFF) {
        AlertDialog(onDismissRequest = { open = false }, title = { Text("Voice mask is on") },
            text = { Text("Voice notes cannot apply your mask. The microphone is off.") },
            confirmButton = { TextButton(onClick = { open = false }) { Text("Close") } })
        return
    }
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val permission = Manifest.permission.RECORD_AUDIO
    var granted by remember { mutableStateOf(isGranted(context, permission)) }
    var refused by remember { mutableStateOf(false) }
    // Permission results only update the button. Recording needs a fresh press in this room.
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        granted = it
        refused = !it
    }
    var phase by remember { mutableStateOf(Phase.IDLE) }
    // A note being recorded, or waiting to be uploaded, is lost if an update replaces the app.
    val updateIdle = dev.forgesworn.kithmoot.update.LocalUpdateIdle.current
    val voiceToken = remember { Any() }
    val noteHeld = phase == Phase.RECORDING || phase == Phase.READY
    DisposableEffect(updateIdle, noteHeld) {
        updateIdle?.report(voiceToken, if (noteHeld) setOf(dev.forgesworn.kithmoot.update.Busy.VOICE_NOTE) else emptySet())
        onDispose { updateIdle?.report(voiceToken, emptySet()) }
    }
    val draft = remember(model, roomId, owner) {
        VoiceNoteDraft(VoiceNoteRecorder(context), allowed = {
            val state = model.room.value
            owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && isGranted(context, permission) &&
                model.stage.value == Stage.ROOM && model.callRoomId == null && state.roomId == roomId && !state.voiceNoteBlocked() &&
                model.callRingBanner.value == null && model.microphoneGate.voiceMask.value == VoiceMaskPreset.OFF
        }, changed = { phase = it })
    }
    fun discard() { draft.close(); open = false }
    DisposableEffect(draft) { onDispose { draft.close() } }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE, owner) { if (phase != Phase.IDLE) discard() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP, owner) { discard() }
    var seconds by remember { mutableIntStateOf(0) }
    LaunchedEffect(phase) {
        if (phase == Phase.CLOSED) open = false
        if (phase == Phase.RECORDING) {
            val start = SystemClock.elapsedRealtime()
            // Finalise before MediaRecorder's hard cap, which can stop it asynchronously.
            val stopAt = start + VOICE_NOTE_MAX_MS - 500
            while (phase == Phase.RECORDING) {
                delay(minOf(1_000L, stopAt - SystemClock.elapsedRealtime()))
                val now = SystemClock.elapsedRealtime()
                seconds = ((now - start) / 1_000).toInt()
                if (now >= stopAt) draft.stop()
            }
        }
    }
    AlertDialog(
        onDismissRequest = ::discard,
        title = { Text("Voice note") },
        text = {
            Column {
                when (phase) {
                    Phase.IDLE -> Text(if (refused) "Microphone access was declined. Allow it to record a voice note."
                        else "Use the microphone to record up to two minutes. Listen back here before uploading.")
                    Phase.RECORDING -> Text("Recording on this device · ${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')} / 2:00")
                    Phase.READY -> {
                        Text("Only on this device. Upload the encrypted file to attach it, then press Send.")
                        TextButton(onClick = draft::listen) { Text("Listen back") }
                    }
                    Phase.FAILED -> Text("The note could not be recorded or played. Nothing was uploaded.")
                    Phase.CLOSED -> Unit
                }
            }
        },
        confirmButton = {
            when (phase) {
                Phase.IDLE -> if (granted) TextButton(onClick = draft::record) { Text("Record") }
                    else TextButton(onClick = { ask.launch(permission) }) { Text("Allow microphone") }
                Phase.RECORDING -> TextButton(onClick = draft::stop) { Text("Stop") }
                Phase.READY -> TextButton(onClick = { draft.take()?.let(upload) }) { Text("Upload and attach") }
                else -> Unit
            }
        },
        dismissButton = { TextButton(onClick = ::discard) { Text(if (phase == Phase.IDLE) "Cancel" else "Discard") } },
    )
}
