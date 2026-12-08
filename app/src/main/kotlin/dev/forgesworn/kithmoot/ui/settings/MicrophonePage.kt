package dev.forgesworn.kithmoot.ui.settings

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.forgesworn.kithmoot.media.MicrophoneGateSettings
import dev.forgesworn.kithmoot.ui.GuestDeviceChecks
import dev.forgesworn.kithmoot.ui.isGranted
import dev.forgesworn.kithmoot.ui.room.MicrophoneGateControls
import kotlinx.coroutines.flow.MutableSharedFlow

@Composable
internal fun MicrophonePage(
    visible: Boolean,
    callUsesMicrophone: Boolean,
    modifier: Modifier = Modifier.padding(16.dp),
) {
    val context = LocalContext.current.applicationContext
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val devices = remember(context) { GuestDeviceChecks(context) }
    val settings = remember(context) { MicrophoneGateSettings.forDevice(context) }
    val readings = remember { MutableSharedFlow<Float>(extraBufferCapacity = 1) }
    val canTest = visible && !callUsesMicrophone
    var testing by remember { mutableStateOf(false) }
    var requesting by remember { mutableStateOf(false) }
    var peak by remember { mutableStateOf<Float?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    fun stop() {
        requesting = false
        devices.stopMicrophone()
        testing = false
        peak = null
    }

    fun start() {
        if (!canTest || !owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        error = null
        testing = true
        devices.startMicrophoneMeter(scope, onLevel = {
            peak = it
            readings.tryEmit(it)
        }, onFailure = {
            stop()
            error = "Couldn’t start the microphone. Check Android’s microphone access and try again."
        })
    }

    val permission = Manifest.permission.RECORD_AUDIO
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (requesting) {
            requesting = false
            if (granted) start() else error = "Allow microphone access in Android’s app permissions to run the test."
        }
    }
    DisposableEffect(devices) { onDispose { devices.close() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP, owner) { stop() }
    LaunchedEffect(canTest) { if (!canTest) stop() }

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Your noise gate applies in every room on this phone. This microphone test is private.",
            style = MaterialTheme.typography.bodyMedium)
        Button(
            enabled = canTest && !requesting,
            onClick = {
                when {
                    testing -> stop()
                    isGranted(context, permission) -> start()
                    else -> {
                        error = null
                        requesting = true
                        request.launch(permission)
                    }
                }
            },
        ) { Text(if (testing) "Stop test" else "Test microphone") }
        MicrophoneGateControls(settings, if (canTest) peak else null, readings,
            if (callUsesMicrophone) "Open your microphone settings in the call to calibrate."
            else "Tap Test microphone, then Calibrate automatically. You can also adjust the threshold manually.")
        val status = when {
            error != null -> error
            testing && peak == null -> "Starting microphone…"
            testing -> "Speak, then pause to see where the background noise sits."
            else -> null
        }
        status?.let {
            Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodySmall)
        }
    }
}
