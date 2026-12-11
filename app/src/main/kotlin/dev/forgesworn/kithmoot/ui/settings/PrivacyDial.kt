package dev.forgesworn.kithmoot.ui.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private val ampGold = Color(0xffffdba1)
private val ampGreen = Color(0xff8bdab0)
private val ampPanel = Color(0xff1b1611)
private val ampShape = RoundedCornerShape(16.dp)
private const val FIRST_MARK = 140f
private const val MARK_SPACING = 28f

@Composable
internal fun PrivacyDial(
    milestones: List<PrivacyMilestone>,
    room: Boolean = false,
    actions: Map<PrivacyAction, () -> Unit>,
) {
    val level = privacyLevel(milestones)
    var preview by remember { mutableStateOf<Int?>(null) }
    val next = (level + 1).coerceAtMost(milestones.size)
    val selected = preview ?: next
    val milestone = milestones[selected - 1]
    val clipboard = LocalClipboardManager.current
    var copied by remember(selected) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(
            Modifier.fillMaxWidth().border(1.dp, Color(0xff6e5436), ampShape)
                .background(ampPanel, ampShape).padding(vertical = 14.dp, horizontal = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(if (room) "ROOM PRIVACY" else "DEVICE PRIVACY", color = ampGold,
                style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace)
            AmpKnob(milestones, level, selected) { preview = it }
            Text("Level $level of 11", Modifier.semantics { heading() }, color = ampGreen,
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text("Green levels are configured", color = ampGold, textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodySmall)
        }
        Box(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant, ampShape)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val status = when {
                    milestone.ready -> "Configured"
                    milestone.future -> "In development"
                    selected == next -> "Your next step"
                    else -> "Plan ahead"
                }
                Text("Level $selected · $status", style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary)
                Text(milestone.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                Text(milestone.why, style = MaterialTheme.typography.bodyMedium)
                Text(milestone.step, style = MaterialTheme.typography.bodyMedium)
                for ((label, ready) in milestone.requirements) {
                    Text("${if (ready) "✓ Ready" else "○ To do"} · $label", style = MaterialTheme.typography.bodySmall)
                }
                milestone.action?.let(actions::get)?.let { action ->
                    Button(onClick = action) { Text(milestone.actionLabel) }
                }
                milestone.agent?.let { agent ->
                    TextButton(onClick = {
                        val target = if (room) "one room" else "one device"
                        clipboard.setText(AnnotatedString(
                            "$agent This is for $target. Use example addresses. Keep real credentials and invitation links out of the chat. Start with a read-only check and tell me before changing anything."
                        ))
                        copied = true
                    }) { Text(if (copied) "Prompt copied" else "Copy prompt for your AI") }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(enabled = selected > 1, onClick = { preview = selected - 1 }) { Text("Previous level") }
            TextButton(enabled = selected < milestones.size, onClick = { preview = selected + 1 }) { Text("Next level") }
        }
    }
}

@Composable
private fun AmpKnob(milestones: List<PrivacyMilestone>, level: Int, selected: Int, onSelect: (Int) -> Unit) {
    val measure = rememberTextMeasurer()
    Canvas(
        Modifier.widthIn(max = 248.dp).fillMaxWidth().aspectRatio(1f)
            .semantics {
                contentDescription = "Explore privacy levels"
                progressBarRangeInfo = ProgressBarRangeInfo(selected.toFloat(), 1f..11f, 9)
                setProgress { onSelect(it.roundToInt().coerceIn(1, 11)); true }
            }
            .pointerInput(onSelect) {
                detectTapGestures { position ->
                    val x = position.x - size.width / 2f
                    val y = position.y - size.height / 2f
                    val angle = Math.toDegrees(atan2(y.toDouble(), x.toDouble())).toFloat()
                    val arc = (angle - FIRST_MARK + 360f) % 360f
                    if (arc <= MARK_SPACING * 10 + 12f) onSelect((arc / MARK_SPACING).roundToInt().coerceIn(0, 10) + 1)
                    else if (arc >= 348f) onSelect(1)
                }
            }
    ) {
        val radius = size.minDimension / 2
        fun point(angle: Float, distance: Float): Offset {
            val radians = angle * PI / 180
            return center + Offset(cos(radians).toFloat(), sin(radians).toFloat()) * distance
        }
        val rail = radius * .71f
        drawArc(Color(0xff7c684a), FIRST_MARK, MARK_SPACING * 10, false,
            center - Offset(rail, rail), Size(rail * 2, rail * 2), style = Stroke(2.dp.toPx()))
        drawArc(ampGreen, FIRST_MARK, MARK_SPACING * (level - 1).coerceAtLeast(0), false,
            center - Offset(rail, rail), Size(rail * 2, rail * 2), style = Stroke(2.dp.toPx()))
        for ((index, milestone) in milestones.withIndex()) {
            val angle = FIRST_MARK + index * MARK_SPACING
            val colour = if (milestone.ready) ampGreen else ampGold
            drawLine(colour, point(angle, radius * .70f), point(angle, radius * .77f), 1.5.dp.toPx())
            val label = measure.measure((index + 1).toString(), TextStyle(
                color = colour, fontSize = 13.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold))
            val labelCentre = point(angle, radius * .91f)
            if (index + 1 == selected) drawCircle(colour, radius * .086f, labelCentre, style = Stroke(1.dp.toPx()))
            drawText(label, topLeft = labelCentre - Offset(label.size.width / 2f, label.size.height / 2f))
        }
        val knob = radius * .59f
        drawCircle(Color(0xff0f0c09), knob * 1.05f)
        drawCircle(Brush.sweepGradient(listOf(Color(0xff5a4228), Color(0xffb19164), Color(0xff483623),
            Color(0xffa4875b), Color(0xff5a4228)), center), knob)
        for (angle in 0 until 360 step 6) {
            drawLine(Color(0xffe1c089).copy(alpha = .52f), point(angle.toFloat(), knob * .92f),
                point(angle.toFloat(), knob * .99f), .8.dp.toPx())
        }
        drawCircle(Brush.radialGradient(listOf(Color(0xffad8a5e), Color(0xff4b3727)), center, knob * .9f), knob * .9f)
        drawCircle(Color(0xffc1a37a).copy(alpha = .44f), knob * .80f, style = Stroke(.8.dp.toPx()))
        val pointer = FIRST_MARK + (selected - 1) * MARK_SPACING
        drawLine(ampGold, point(pointer, knob * .45f), point(pointer, knob * .85f), 3.dp.toPx(), StrokeCap.Round)
    }
}

@Composable
internal fun PrivacyDetails(shown: Boolean, onChange: (Boolean) -> Unit) {
    TextButton(onClick = { onChange(!shown) }) { Text(if (shown) "Hide settings and privacy details" else "Show settings and privacy details") }
}
