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
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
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
    val threshold = settings.thresholdDb.collectAsStateWithLifecycle().value
    val peak = waveform.maxOfOrNull { abs(it) }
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
            Canvas(Modifier.fillMaxWidth().height(8.dp)) {
                val radius = CornerRadius(size.height / 2)
                drawRoundRect(colours.outlineVariant, cornerRadius = radius)
                if (peakDb != null) {
                    drawRoundRect(colours.primary, size = Size(size.width * (peakDb + 90) / 90, size.height), cornerRadius = radius)
                }
                if (threshold != null) {
                    val marker = size.width * (threshold + 90) / 90
                    drawLine(colours.onSurface, Offset(marker, 0f), Offset(marker, size.height), 2.dp.toPx())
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
                    modifier = Modifier.semantics { contentDescription = "Noise gate threshold" },
                )
            }
        }
    }
}
