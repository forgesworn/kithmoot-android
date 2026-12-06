package dev.forgesworn.kithmoot.ui.room

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.forgesworn.kithmoot.media.MICROPHONE_GATE_DEFAULT_DB
import dev.forgesworn.kithmoot.media.MICROPHONE_GATE_MAX_DB
import dev.forgesworn.kithmoot.media.MICROPHONE_GATE_MIN_DB
import dev.forgesworn.kithmoot.media.MicrophoneGateSettings
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.roundToInt

@Composable
internal fun MicrophoneGateControls(settings: MicrophoneGateSettings, waveform: List<Float>) {
    MicrophoneGateControls(settings, waveform.maxOfOrNull { abs(it) })
}

@Composable
internal fun MicrophoneGateControls(settings: MicrophoneGateSettings, peak: Float?) {
    val threshold = settings.thresholdDb.collectAsStateWithLifecycle().value
    val peakDb = peak?.let { (20 * log10(it.coerceAtLeast(.000032f))).roundToInt().coerceIn(-90, 0) }
    val colours = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.medium, color = colours.surfaceVariant) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth().toggleable(threshold != null, role = Role.Switch) { on ->
                settings.setThreshold(if (on) MICROPHONE_GATE_DEFAULT_DB else null)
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
                    onValueChange = { settings.setThreshold(it.roundToInt()) },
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
        }
    }
}
