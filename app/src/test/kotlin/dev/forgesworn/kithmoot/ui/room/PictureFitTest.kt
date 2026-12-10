package dev.forgesworn.kithmoot.ui.room

import org.junit.Assert.assertEquals
import org.junit.Test

class PictureFitTest {
    private fun assertFit(expectedWidth: Float, expectedHeight: Float, actual: Pair<Float, Float>) {
        assertEquals(expectedWidth, actual.first, 0.01f)
        assertEquals(expectedHeight, actual.second, 0.01f)
    }

    @Test fun `a wide share in a square tile is letterboxed top and bottom`() =
        assertFit(300f, 168.75f, fitPicture(300f, 300f, 16f / 9f))

    @Test fun `a tall window in a wide tile is pillarboxed left and right`() =
        assertFit(150f, 200f, fitPicture(400f, 200f, 0.75f))

    @Test fun `an upright gallery camera keeps three quarters of its source height`() =
        assertFit(120f, 160f, frameCamera(240f, 160f, 9f / 16f, compactCamera = true))

    @Test fun `an extra-tall gallery camera keeps the whole picture when the name fits`() {
        assertFit(108f, 240f, frameGalleryCamera(240f, 240f, 9f / 20f))
        assertFit(96f, 160f, frameGalleryCamera(240f, 160f, 9f / 20f))
    }

    @Test fun `a share of the tile's own shape fills it`() =
        assertFit(320f, 180f, fitPicture(320f, 180f, 16f / 9f))

    @Test fun `a stroke corner to corner lands on the picture's corners, not the tile's`() {
        // A 700 by 450 window shown in a 360 by 360 tile: the picture is 360
        // by 231.4, centred, so a mark at (1, 1) is 64.3 above the tile's
        // bottom edge. Scaling marks to the tile put it on that edge.
        val (width, height) = fitPicture(360f, 360f, 700f / 450f)
        assertFit(360f, 231.43f, width to height)
        val top = (360f - height) / 2f
        assertEquals(295.71f, top + 1f * height, 0.01f)
    }

    @Test fun `no frame yet falls back to sixteen by nine`() {
        assertFit(160f, 90f, fitPicture(160f, 160f, 0f))
        assertFit(160f, 90f, fitPicture(160f, 160f, Float.NaN))
    }

    @Test fun `an unbounded height fits to the width`() =
        assertFit(200f, 112.5f, fitPicture(200f, Float.POSITIVE_INFINITY, 16f / 9f))
}
