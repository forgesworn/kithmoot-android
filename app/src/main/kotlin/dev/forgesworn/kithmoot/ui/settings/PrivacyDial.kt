package dev.forgesworn.kithmoot.ui.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.forgesworn.kithmoot.BuildConfig
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

// Fixed artwork: the dial is an instrument with its own panel and lamps, the same in every theme (as on the web).
private val ampGold = Color(0xffffdba1)
private val ampGreen = Color(0xff8bdab0)
private val ampPanel = Color(0xff1b1611)
private val ampShape = RoundedCornerShape(16.dp)
private const val FIRST_MARK = 140f
private const val MARK_SPACING = 28f
private fun markAngle(level: Int) = FIRST_MARK + (level - 1) * MARK_SPACING

/** Ignore the spindle and the gap between the two hard stops. A continuous turn
 * through the gap stays at the stop rather than jumping from 11 back to 1. */
internal fun privacyDialLevel(x: Float, y: Float, last: Int? = null): Int? {
    if (x * x + y * y < .16f * .16f) return null
    val angle = Math.toDegrees(atan2(y.toDouble(), x.toDouble())).toFloat()
    val arc = (angle - FIRST_MARK + 360f) % 360f
    val candidate = when {
        arc <= MARK_SPACING * 10 + 14f -> (arc / MARK_SPACING).roundToInt().coerceAtMost(10) + 1
        arc >= 346f -> 1
        else -> return null
    }
    if (last != null && kotlin.math.abs(last - candidate) > 5) return null
    return candidate
}

private fun DrawScope.point(angle: Float, distance: Float): Offset {
    val radians = angle * PI / 180
    return center + Offset(cos(radians).toFloat(), sin(radians).toFloat()) * distance
}

/** The unopened room and navigation controls always show the earned level. */
@Composable
internal fun PrivacyScoreCircle(level: Int?) {
    val measure = rememberTextMeasurer()
    val tint = if (level == null) ampGold else Color.hsl(2f + (level - 1) * 12.6f, .8f, .7f)
    Canvas(Modifier.size(36.dp).clearAndSetSemantics {}) {
        val radius = size.minDimension / 2
        drawCircle(ampPanel, radius)
        for (mark in 1..11) {
            val angle = markAngle(mark)
            drawLine(if (level != null && mark <= level) tint else ampGold.copy(alpha = .57f),
                point(angle, radius * .79f), point(angle, radius * .91f), 1.dp.toPx(), StrokeCap.Round)
        }
        drawCircle(Brush.radialGradient(listOf(Color(0xff493926), ampPanel), center, radius * .7f), radius * .7f)
        drawCircle(tint, radius * .69f, style = Stroke(1.2.dp.toPx()))
        if (level != null) {
            val angle = markAngle(level)
            drawLine(tint, point(angle, radius * .56f), point(angle, radius * .94f), 2.2.dp.toPx(), StrokeCap.Round)
        }
        val label = measure.measure(level?.toString() ?: "…", TextStyle(
            color = Color.White, fontWeight = FontWeight.Bold, fontSize = (radius * .76f).toSp()))
        drawText(label, topLeft = center - Offset(label.size.width / 2f, label.size.height / 2f))
    }
}

@Composable
internal fun PrivacyDial(
    milestones: List<PrivacyMilestone>,
    room: Boolean = false,
    actions: Map<PrivacyAction, () -> Unit>,
    preview: MutableState<Int?> = rememberSaveable { mutableStateOf(null) },
    /** A step's own switch was turned towards the second argument. */
    onToggle: (StepSwitch, Boolean) -> Unit = { _, _ -> },
    setting: @Composable (PrivacyAction, pinLevel: () -> Unit) -> Unit = { _, _ -> },
) {
    val level = privacyLevel(milestones)
    val next = (level + 1).coerceAtMost(milestones.size)
    val selected = preview.value ?: next
    val milestone = milestones[selected - 1]
    val status = when {
        milestone.ready && selected > level -> "Configured ahead"
        milestone.ready -> "Configured"
        milestone.future -> "In development"
        selected == next -> "Your next step"
        else -> "Plan ahead"
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(
            Modifier.fillMaxWidth().border(1.dp, Color(0xff6e5436), ampShape)
                .background(ampPanel, ampShape).padding(vertical = 14.dp, horizontal = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(if (room) "ROOM PRIVACY" else "DEVICE PRIVACY", color = ampGold,
                style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace)
            AmpKnob(milestones, level, selected, status) { preview.value = it }
            Text("Current level $level of 11", Modifier.semantics { heading() }, color = ampGreen,
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text("Turn or tap to explore. Green means configured, even ahead of your current level.",
                color = ampGold, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall)
        }
        Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant, ampShape).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Level $selected · $status", Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text(milestone.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            Text(milestone.why, style = MaterialTheme.typography.bodyMedium)
            milestone.observed?.let { Text(it, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium) }
            when {
                !milestone.ready -> if (milestone.step.isNotBlank()) Text(milestone.step, style = MaterialTheme.typography.bodyMedium)
                selected > level -> Text("This step is ready. Finish level $next to keep moving.", style = MaterialTheme.typography.bodyMedium)
            }
            milestone.toggle?.let { toggle -> StepSwitchRow(toggle) { to -> preview.value = selected; onToggle(toggle, to) } }
            for ((label, ready) in milestone.requirements) {
                Text("${if (ready) "✓ Ready" else "○ To do"} · $label", style = MaterialTheme.typography.bodySmall)
            }
            if (milestone.observed != null || milestone.requirements.isNotEmpty()) {
                Text("Based on settings only. No connection test has run here.", style = MaterialTheme.typography.bodySmall)
            }
            milestone.action?.let { action ->
                setting(action) { preview.value = selected }
                actions[action]?.let { open ->
                    Button(onClick = { preview.value = selected; open() }) { Text(milestone.actionLabel) }
                }
            }
            if (milestone.agent != null) {
                PromptActions(privacyAgentPrompt(milestone, room, selected, BuildConfig.VERSION_NAME))
            }
            if (selected != next) {
                TextButton(onClick = { preview.value = null }) { Text("Go to level $next") }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(enabled = selected > 1, onClick = { preview.value = selected - 1 }, modifier = Modifier.weight(1f)) { Text("Previous level") }
            TextButton(enabled = selected < milestones.size, onClick = { preview.value = selected + 1 }, modifier = Modifier.weight(1f)) { Text("Next level") }
        }
    }
}

/** A dial step's own switch, and the one line under it. */
@Composable
private fun StepSwitchRow(toggle: StepSwitch, onChange: (Boolean) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        SettingsSwitchRow(toggle.label, checked = toggle.checked, enabled = toggle.enabled, onCheckedChange = onChange)
        toggle.note?.let { note ->
            Text(note, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodySmall,
                color = if (toggle.status == StepSwitchStatus.FAILED) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PromptActions(prompt: String) {
    val clipboard = LocalClipboardManager.current
    var shown by remember(prompt) { mutableStateOf(false) }
    var feedback by remember(prompt) { mutableStateOf<String?>(null) }
    OutlinedButton(onClick = {
        feedback = try {
            clipboard.setText(AnnotatedString(prompt))
            "Copied. Paste into your AI to get the steps. Your settings are unchanged."
        } catch (_: RuntimeException) {
            shown = true
            "Couldn’t copy. Select the prompt below to copy it manually."
        }
    }) { Text("Copy AI prompt") }
    feedback?.let {
        Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodySmall)
    }
    TextButton(onClick = { shown = !shown }) { Text(if (shown) "Hide prompt" else "Preview prompt") }
    if (shown) SelectionContainer { Text(prompt, style = MaterialTheme.typography.bodyMedium) }
}

@Composable
private fun AmpKnob(milestones: List<PrivacyMilestone>, level: Int, selected: Int, status: String, onSelect: (Int) -> Unit) {
    val measure = rememberTextMeasurer()
    val select by rememberUpdatedState(onSelect)
    Canvas(
        Modifier.widthIn(max = 248.dp).fillMaxWidth().aspectRatio(1f)
            .semantics {
                contentDescription = "Explore privacy levels"
                stateDescription = "Level $selected of 11 · $status · ${milestones[selected - 1].title}"
                progressBarRangeInfo = ProgressBarRangeInfo(selected.toFloat(), 1f..11f, 9)
                setProgress { value ->
                    val target = value.roundToInt().coerceIn(1, 11)
                    if (target != selected) select(target)
                    target != selected
                }
            }
            .onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (event.key) {
                    Key.DirectionRight, Key.DirectionUp -> select((selected + 1).coerceAtMost(11))
                    Key.DirectionLeft, Key.DirectionDown -> select((selected - 1).coerceAtLeast(1))
                    Key.MoveHome -> select(1)
                    Key.MoveEnd -> select(11)
                    else -> return@onKeyEvent false
                }
                true
            }
            .focusable()
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val radius = minOf(size.width, size.height) / 2f
                    val centre = Offset(size.width / 2f, size.height / 2f)
                    if ((down.position - centre).getDistance() > radius) return@awaitEachGesture
                    var last: Int? = null
                    fun turn(position: Offset) {
                        val p = (position - centre) / radius
                        val target = privacyDialLevel(p.x, p.y, last) ?: return
                        if (target != last) select(target)
                        last = target
                    }
                    down.consume()
                    turn(down.position)
                    while (true) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed || change.isConsumed) break
                        change.consume()
                        turn(change.position)
                    }
                }
            }
    ) {
        val radius = size.minDimension / 2
        val rail = radius * .71f
        drawArc(Color(0xff7c684a), FIRST_MARK, MARK_SPACING * 10, false,
            center - Offset(rail, rail), Size(rail * 2, rail * 2), style = Stroke(2.dp.toPx()))
        drawArc(ampGreen, FIRST_MARK, MARK_SPACING * (level - 1).coerceAtLeast(0), false,
            center - Offset(rail, rail), Size(rail * 2, rail * 2), style = Stroke(2.dp.toPx()))
        for ((index, milestone) in milestones.withIndex()) {
            val angle = markAngle(index + 1)
            val colour = if (milestone.ready) ampGreen else ampGold
            drawLine(colour, point(angle, radius * .70f), point(angle, radius * .77f), 1.5.dp.toPx())
            val label = measure.measure((index + 1).toString(), TextStyle(
                color = colour, fontSize = (radius * .105f).toSp(), fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold))
            val labelCentre = point(angle, radius * .9f)
            if (index + 1 == selected) drawCircle(colour, radius * .09f, labelCentre, style = Stroke(1.dp.toPx()))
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
        val pointer = markAngle(selected)
        drawLine(ampGold, point(pointer, knob * .45f), point(pointer, knob * .85f), 3.dp.toPx(), StrokeCap.Round)
        drawCircle(ampPanel, knob * .37f)
        val number = measure.measure(selected.toString(), TextStyle(
            color = if (milestones[selected - 1].ready) ampGreen else ampGold,
            fontSize = (knob * .43f).toSp(), fontWeight = FontWeight.Bold))
        drawText(number, topLeft = center - Offset(number.size.width / 2f, number.size.height / 2f))
    }
}

@Composable
internal fun PrivacyDetails(shown: Boolean, onChange: (Boolean) -> Unit) {
    TextButton(onClick = { onChange(!shown) }) { Text(if (shown) "Hide settings and privacy details" else "Show settings and privacy details") }
}
