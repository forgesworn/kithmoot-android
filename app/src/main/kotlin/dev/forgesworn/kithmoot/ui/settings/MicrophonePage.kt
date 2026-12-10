package dev.forgesworn.kithmoot.ui.settings

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.forgesworn.kithmoot.media.CallAudioActivity
import dev.forgesworn.kithmoot.media.MicrophoneGateSettings
import dev.forgesworn.kithmoot.ui.GuestDeviceChecks
import dev.forgesworn.kithmoot.ui.isGranted
import dev.forgesworn.kithmoot.ui.room.MicrophoneGateControls
import dev.forgesworn.kithmoot.ui.room.PrivateMicrophoneCalibration
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.mapNotNull

@Composable
internal fun MicrophonePage(
    visible: Boolean,
    callUsesMicrophone: Boolean,
    modifier: Modifier = Modifier.padding(16.dp),
    callRoomId: String? = null,
    callActivity: StateFlow<CallAudioActivity>? = null,
) {
    val context = LocalContext.current.applicationContext
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val devices = remember(context) { GuestDeviceChecks(context) }
    val settings = remember(context) { MicrophoneGateSettings.forDevice(context) }
    val canTest = visible && !callUsesMicrophone
    val callLevels = callActivity?.collectAsStateWithLifecycle()
    val usingCallInput by remember(callLevels, callRoomId) {
        derivedStateOf {
            val levels = callLevels?.value
            callRoomId != null && levels?.takeIf { it.roomId == callRoomId }?.privateMicrophone != null
        }
    }
    val readings = remember(usingCallInput) { MutableSharedFlow<Float>(extraBufferCapacity = 1) }
    var testing by remember { mutableStateOf(false) }
    var requesting by remember { mutableStateOf(false) }
    var automaticTest by remember { mutableStateOf(false) }
    var peak by remember(usingCallInput) { mutableStateOf<Float?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    fun stop() {
        requesting = false
        automaticTest = false
        devices.stopMicrophone()
        testing = false
        peak = null
    }

    fun start() {
        if (!canTest || !owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        error = null
        testing = true
    }

    fun inputUnavailable() {
        stop()
        error = "Couldn’t get a microphone reading. Check Android’s microphone access and try again."
    }

    fun showLevel(level: Float) {
        peak = level
        readings.tryEmit(level)
    }

    val permission = Manifest.permission.RECORD_AUDIO
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (requesting) {
            requesting = false
            if (granted) start() else {
                automaticTest = false
                error = "Allow microphone access in Android’s app permissions, then try again."
            }
        }
    }
    fun requestInput(forCalibration: Boolean) {
        if (!canTest || testing || requesting || !owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        error = null
        automaticTest = forCalibration
        if (usingCallInput || isGranted(context, permission)) {
            start()
        } else {
            requesting = true
            request.launch(permission)
        }
    }
    DisposableEffect(devices) { onDispose { devices.close() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP, owner) { stop() }
    LaunchedEffect(canTest) { if (!canTest) stop() }
    DisposableEffect(testing, canTest, usingCallInput) {
        // A muted connected call can still have an Android recorder. Only open the
        // preview recorder when the call has no input, and release it if that changes.
        if (testing && canTest && !usingCallInput) {
            devices.startMicrophoneMeter(scope, ::showLevel, ::inputUnavailable)
        }
        onDispose { devices.stopMicrophone() }
    }
    LaunchedEffect(testing, canTest, usingCallInput, callActivity, callRoomId) {
        if (!testing || !canTest || !usingCallInput || callActivity == null) return@LaunchedEffect
        callActivity.mapNotNull { levels -> levels.privateMicrophone.takeIf { levels.roomId == callRoomId } }
            .distinctUntilChangedBy { it.sample }.collect { sample -> sample.peak?.let(::showLevel) }
    }
    val waitingForInput = testing && canTest && peak == null
    LaunchedEffect(waitingForInput, usingCallInput) {
        if (waitingForInput) {
            delay(2_500)
            if (testing && peak == null) inputUnavailable()
        }
    }

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        val privacy = if (callRoomId != null) "The test is private. Your call mic stays off on this phone."
            else "This microphone test is private."
        Text("Your noise gate applies in every room on this phone. $privacy",
            style = MaterialTheme.typography.bodyMedium)
        val privateInput = if (canTest) PrivateMicrophoneCalibration(
            start = { requestInput(forCalibration = true) },
            release = { if (automaticTest) stop() },
            starting = requesting || waitingForInput,
            error = error,
        ) else null
        MicrophoneGateControls(settings, if (canTest) peak else null, readings,
            privateInput = privateInput,
            calibrationHint = "Open your microphone settings in the call to calibrate.")
        TextButton(
            enabled = canTest && !requesting && !automaticTest,
            onClick = { if (testing) stop() else requestInput(forCalibration = false) },
        ) { Text(if (testing && !automaticTest) "Stop test" else "Test microphone") }
    }
}
