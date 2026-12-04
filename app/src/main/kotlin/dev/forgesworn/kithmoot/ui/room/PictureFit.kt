package dev.forgesworn.kithmoot.ui.room

/**
 * The largest picture of [aspect] (width over height) that fits inside
 * [maxWidth] by [maxHeight], as width and height in the same units.
 *
 * A shared screen is letterboxed in its tile, so anything drawn over it (the
 * marks people make on a share) has to be laid out on this box, not on the
 * tile: marks are zero to one in the shared image, and a tile of another shape
 * would stretch and shift them. An aspect that is not a positive number falls
 * back to 16:9, the shape a tile assumes before its first frame.
 */
fun fitPicture(maxWidth: Float, maxHeight: Float, aspect: Float): Pair<Float, Float> {
    val ratio = if (aspect.isFinite() && aspect > 0f) aspect else 16f / 9f
    val width = minOf(maxWidth, maxHeight * ratio)
    return width to width / ratio
}
