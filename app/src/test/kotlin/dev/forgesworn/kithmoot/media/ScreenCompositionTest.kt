package dev.forgesworn.kithmoot.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenCompositionTest {
    private val first = ScreenMask(.011f, .031f, .465f, .614f)
    private val second = ScreenMask(.514f, .132f, .976f, .823f)

    @Test fun sourceCropsStayInsideTheSelectionAtEveryRotation() {
        for (rotation in listOf(0, 90, 180, 270)) {
            val sideways = rotation % 180 != 0
            val width = if (sideways) 180 else 320
            val height = if (sideways) 320 else 180
            val tiles = screenComposition(width, height, listOf(first, second))
            assertEquals(2, tiles.size)
            for ((tile, area) in tiles.zip(listOf(first, second))) {
                assertTrue(tile.source.left >= area.left * width)
                assertTrue(tile.source.top >= area.top * height)
                assertTrue(tile.source.right <= area.right * width)
                assertTrue(tile.source.bottom <= area.bottom * height)
                for (rectangle in listOf(tile.source, tile.destination)) {
                    val raw = rectangle.inFrame(320, 180, rotation)
                    assertTrue(raw.left >= 0 && raw.right <= 320 && raw.top >= 0 && raw.bottom <= 180)
                    assertTrue(listOf(raw.left, raw.right, raw.top, raw.bottom).all { it % 2 == 0 })
                }
            }
        }
    }

    @Test fun presentationKeepsAreasInOrderAndRefusesAnIncompleteSelection() {
        val landscape = screenComposition(320, 180, listOf(first, second))
        assertTrue(landscape[0].destination.right <= landscape[1].destination.left)
        val portrait = screenComposition(180, 320, listOf(first, second))
        assertTrue(portrait[0].destination.bottom <= portrait[1].destination.top)
        assertTrue(screenComposition(320, 180, listOf(first)).isEmpty())
        assertTrue(screenComposition(320, 180, listOf(first, ScreenMask(.01f, .03f, .011f, .032f))).isEmpty())
        assertTrue(screenComposition(320, 180, List(5) { first }).isEmpty())
    }
}
