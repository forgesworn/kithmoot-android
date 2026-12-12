package dev.forgesworn.kithmoot.ui.room

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp

@Composable
internal fun MessageBlocks(blocks: List<MessageBlock>, modifier: Modifier, style: TextStyle, ink: Color, links: Color) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (block in blocks) when (block) {
            is MessageBlock.Words -> InlineMessageText(block.text, Modifier, style, ink, links)
            is MessageBlock.Table -> MessageTable(block, ink, links)
            is MessageBlock.Grid -> InlineMessageText(
                block.text, Modifier.horizontalScroll(rememberScrollState()),
                MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), ink, links,
            )
        }
    }
}

@Composable
private fun MessageTable(table: MessageBlock.Table, ink: Color, links: Color) = key(table) {
    var limit by remember { mutableIntStateOf(10) }
    val rows = remember(table, limit) { listOfNotNull(table.header) + table.rows.take(limit) }
    val style = MaterialTheme.typography.bodyMedium
    val bold = style.copy(fontWeight = FontWeight.SemiBold)
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    // Use the same widths for all rows. Short columns stay compact and long cells wrap.
    val widths = remember(rows, bold, measurer, density) {
        table.alignment.indices.map { col ->
            // Measure the widest rendered value, including units and proportional digits.
            val samples = rows.joinToString("\n") { it[col].take(48) }
            val pixels = measurer.measure(samples, bold, softWrap = false).size.width
            with(density) { (pixels.toDp() + 20.dp).coerceIn(48.dp, 184.dp) }
        }
    }
    val scroll = rememberScrollState()
    val shape = RoundedCornerShape(8.dp)
    Column(Modifier.clip(shape).border(1.dp, ink.copy(alpha = 0.22f), shape)
        .drawWithContent {
            drawContent()
            val overflow = scroll.maxValue
            if (overflow > 0 && overflow != Int.MAX_VALUE) {
                val inset = 8.dp.toPx()
                val track = (size.width - 2 * inset).coerceAtLeast(0f)
                val thumb = track * size.width / (size.width + overflow)
                val progress = scroll.value.toFloat() / overflow
                val fraction = if (layoutDirection == LayoutDirection.Rtl) 1f - progress else progress
                val x = inset + (track - thumb) * fraction
                val y = size.height - 2.dp.toPx()
                drawLine(ink.copy(alpha = 0.5f), Offset(x, y), Offset(x + thumb, y),
                    strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
            }
        }
        .horizontalScroll(scroll)
        .semantics { collectionInfo = CollectionInfo(rows.size, widths.size) }) {
        rows.forEachIndexed { index, row ->
            val header = index == 0 && table.header != null
            val shade = when {
                header -> 0.13f
                index % 2 == 0 -> 0.05f
                else -> 0f
            }
            Row(Modifier.background(ink.copy(alpha = shade))) {
                row.forEachIndexed { col, cell ->
                    InlineMessageText(cell, Modifier.width(widths[col]).padding(horizontal = 8.dp, vertical = 6.dp)
                        .semantics {
                            collectionItemInfo = CollectionItemInfo(index, 1, col, 1)
                            if (header) heading()
                        },
                        (if (header) bold else style).copy(textAlign = table.alignment[col]), ink, links)
                }
            }
        }
    }
    if (table.rows.size > 10) {
        val remaining = table.rows.size - limit
        TextButton(onClick = { limit = if (remaining > 0) limit + 10 else 10 }) {
            val label = when {
                remaining <= 0 -> "Show fewer rows"
                remaining == 1 -> "Show last row"
                else -> "Show ${minOf(remaining, 10)} more rows"
            }
            Text(label, color = links)
        }
    }
}
