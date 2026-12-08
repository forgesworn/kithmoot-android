package dev.forgesworn.kithmoot.ui.room

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.forgesworn.kithmoot.media.CallAudioActivity
import dev.forgesworn.kithmoot.media.MICROPHONE_GATE_CALIBRATION_MS
import dev.forgesworn.kithmoot.media.MICROPHONE_GATE_DEFAULT_DB
import dev.forgesworn.kithmoot.media.MICROPHONE_GATE_MAX_DB
import dev.forgesworn.kithmoot.media.MICROPHONE_GATE_MIN_DB
import dev.forgesworn.kithmoot.media.MICROPHONE_GATE_MIN_READINGS
import dev.forgesworn.kithmoot.media.MicrophoneGateSettings
import dev.forgesworn.kithmoot.media.calibratedGateThreshold
import dev.forgesworn.kithmoot.media.microphonePeakDb
import dev.forgesworn.kithmoot.ui.RoomState
import dev.forgesworn.kithmoot.ui.settings.MicrophonePage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
internal fun MicrophoneSetupDialog(
    call: RoomState,
    settings: MicrophoneGateSettings,
    activity: StateFlow<CallAudioActivity>?,
    privateTestAvailable: Boolean,
    onDone: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text("Microphone & background noise") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (call.onCall && call.micOn && !call.micMuted) {
                    Text("Your mic is live in this call. The noise gate applies in every room on this phone.",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(bottom = 14.dp))
                    LiveMicrophoneGateControls(settings, activity, call.roomId, micLive = true)
                } else {
                    MicrophonePage(visible = true, callUsesMicrophone = !privateTestAvailable, modifier = Modifier,
                        callRoomId = call.roomId.takeIf { call.onCall },
                        callActivity = activity.takeIf { call.onCall })
                }
            }
        },
        confirmButton = { TextButton(onDone) { Text("Done") } },
    )
}

@Composable
internal fun LiveMicrophoneGateControls(
    settings: MicrophoneGateSettings,
    activity: StateFlow<CallAudioActivity>?,
    roomId: String?,
    micLive: Boolean,
) {
    val levels = activity?.collectAsStateWithLifecycle()?.value
    val peak = levels?.takeIf { micLive && it.roomId == roomId }?.microphoneWaveform?.maxOfOrNull { abs(it) }
    val readings = remember(activity, roomId, micLive) {
        activity?.takeIf { micLive }?.drop(1)?.distinctUntilChangedBy { it.microphoneSample }?.mapNotNull { update ->
            update.takeIf { it.roomId == roomId && it.microphoneSample > 0 }?.microphoneWaveform?.maxOfOrNull { abs(it) }
        }
    }
    MicrophoneGateControls(settings, peak, readings, "Turn on your microphone to calibrate.")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MicrophoneGateControls(
    settings: MicrophoneGateSettings,
    peak: Float?,
    readings: Flow<Float>?,
    calibrationHint: String = "Test your microphone to calibrate.",
) {
    val threshold = settings.thresholdDb.collectAsStateWithLifecycle().value
    val peakDb = peak?.let(::microphonePeakDb)
    val canCalibrate = peak != null && readings != null
    var calibrating by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    fun setManually(db: Int?) {
        calibrating = false
        result = null
        settings.setThreshold(db)
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        if (calibrating) result = "Calibration stopped. Your threshold was kept."
        calibrating = false
    }
    LaunchedEffect(calibrating, canCalibrate, readings) {
        if (!calibrating) return@LaunchedEffect
        if (!canCalibrate) {
            calibrating = false
            result = "Calibration stopped. Your threshold was kept."
            return@LaunchedEffect
        }
        val peaks = mutableListOf<Int>()
        withTimeoutOrNull(MICROPHONE_GATE_CALIBRATION_MS) {
            readings.collect { if (it.isFinite()) peaks.add(microphonePeakDb(it)) }
        }
        if (!calibrating) return@LaunchedEffect
        val automatic = calibratedGateThreshold(peaks)
        calibrating = false
        result = when {
            peaks.size < MICROPHONE_GATE_MIN_READINGS -> "Couldn’t measure enough microphone input. Try again."
            automatic == null -> "It was too loud to calibrate. Try again when it’s quieter."
            else -> {
                settings.setThreshold(automatic)
                "Threshold set to $automatic dBFS."
            }
        }
    }
    val colours = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.medium, color = colours.surfaceVariant) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth().toggleable(threshold != null, role = Role.Switch) { on ->
                setManually(if (on) MICROPHONE_GATE_DEFAULT_DB else null)
            }, verticalAlignment = Alignment.CenterVertically) {
                Text("Noise gate", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                Switch(checked = threshold != null, onCheckedChange = null)
            }
            Text("Raise the threshold until background noise sits below it while you pause.",
                style = MaterialTheme.typography.bodySmall)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Input level", style = MaterialTheme.typography.labelMedium)
                Text(peakDb?.let { "$it dBFS" } ?: "—", style = MaterialTheme.typography.labelMedium)
            }
            Canvas(Modifier.fillMaxWidth().height(12.dp)) {
                val radius = CornerRadius(size.height / 2)
                drawRoundRect(colours.outlineVariant, cornerRadius = radius)
                if (peakDb != null) {
                    clipRect(right = size.width * (peakDb + 90) / 90) {
                        drawRoundRect(if (peakDb >= -1) colours.error else colours.primary,
                            size = Size(size.width, size.height), cornerRadius = radius)
                    }
                }
                for (tick in 1..8) {
                    val x = size.width * tick / 9
                    drawLine(colours.surfaceVariant, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
                }
                if (threshold != null) {
                    val marker = size.width * (threshold + 90) / 90
                    drawLine(colours.tertiary, Offset(marker, 0f), Offset(marker, size.height), 2.dp.toPx())
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                for (label in listOf("−90", "−60", "−30", "0 dBFS")) {
                    Text(label, style = MaterialTheme.typography.labelSmall, color = colours.onSurfaceVariant)
                }
            }
            if (threshold != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Threshold", style = MaterialTheme.typography.labelMedium)
                    Text("$threshold dBFS", style = MaterialTheme.typography.labelMedium)
                }
                Slider(
                    value = threshold.toFloat(),
                    onValueChange = { setManually(it.roundToInt()) },
                    valueRange = MICROPHONE_GATE_MIN_DB.toFloat()..MICROPHONE_GATE_MAX_DB.toFloat(),
                    steps = MICROPHONE_GATE_MAX_DB - MICROPHONE_GATE_MIN_DB - 1,
                    colors = SliderDefaults.colors(
                        thumbColor = colours.tertiary,
                        activeTrackColor = colours.tertiary,
                        activeTickColor = Color.Transparent,
                        inactiveTickColor = Color.Transparent,
                    ),
                    modifier = Modifier.semantics { contentDescription = "Noise gate threshold" },
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    enabled = canCalibrate,
                    onClick = {
                        result = if (calibrating) "Calibration cancelled. Your threshold was kept." else null
                        calibrating = !calibrating
                    },
                ) { Text(if (calibrating) "Cancel calibration" else "Calibrate automatically") }
                TextButton(
                    enabled = threshold != null && threshold != MICROPHONE_GATE_DEFAULT_DB,
                    onClick = {
                        setManually(MICROPHONE_GATE_DEFAULT_DB)
                        result = "Threshold reset to $MICROPHONE_GATE_DEFAULT_DB dBFS."
                    },
                ) { Text("Reset to default") }
            }
            val status = if (calibrating) "Stay quiet for 3 seconds while we measure background noise."
                else result ?: calibrationHint.takeUnless { canCalibrate }
            Box(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
                status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}
