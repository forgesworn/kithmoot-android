package dev.forgesworn.kithmoot.media

import kotlin.math.ceil
import kotlin.math.floor

/** Even pixel edges keep each 4:2:0 sample inside the selected source area. */
internal data class ScreenPixels(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top

    fun inFrame(width: Int, height: Int, rotation: Int): ScreenPixels = when (rotation) {
        0 -> this
        90 -> ScreenPixels(top, height - right, bottom, height - left)
        180 -> ScreenPixels(width - right, height - bottom, width - left, height - top)
        270 -> ScreenPixels(width - bottom, left, width - top, right)
        else -> error("Unsupported screen rotation")
    }
}

internal data class ScreenTile(val source: ScreenPixels, val destination: ScreenPixels)

internal const val MAX_COMPOSED_AREAS = 4

/** Both the editor and the outgoing track use this layout in upright coordinates. */
internal fun screenComposition(width: Int, height: Int, areas: List<ScreenMask>): List<ScreenTile> {
    if (width <= 0 || height <= 0 || width % 2 != 0 || height % 2 != 0 ||
        areas.size !in 2..MAX_COMPOSED_AREAS || areas.any { !it.valid }) return emptyList()
    val columns = if (areas.size > 2 || width > height) 2 else 1
    val rows = (areas.size + columns - 1) / columns
    val cellWidth = (width / columns) and -2
    val cellHeight = (height / rows) and -2
    return areas.mapIndexed { index, area ->
        // Round inwards in both planes. Never take colour from a pixel
        // outside this area, including a partially selected chroma sample.
        val source = ScreenPixels(
            (ceil(area.left.toDouble() * width).toInt() + 1) and -2,
            (ceil(area.top.toDouble() * height).toInt() + 1) and -2,
            floor(area.right.toDouble() * width).toInt() and -2,
            floor(area.bottom.toDouble() * height).toInt() and -2,
        )
        if (source.width <= 0 || source.height <= 0) return emptyList()
        val scale = minOf(cellWidth.toDouble() / source.width, cellHeight.toDouble() / source.height)
        val tileWidth = (source.width * scale).toInt() and -2
        val tileHeight = (source.height * scale).toInt() and -2
        if (tileWidth <= 0 || tileHeight <= 0) return emptyList()
        val cellLeft = if (columns == 2 && index == areas.lastIndex && index % 2 == 0) (width - cellWidth) / 2
            else index % columns * cellWidth
        val left = (cellLeft + (cellWidth - tileWidth) / 2) and -2
        val top = (index / columns * cellHeight + (cellHeight - tileHeight) / 2) and -2
        ScreenTile(source, ScreenPixels(left, top, left + tileWidth, top + tileHeight))
    }
}
