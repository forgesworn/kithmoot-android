package dev.forgesworn.kithmoot.ui.theme

import dev.forgesworn.kithmoot.ui.room.MARK_COLOURS
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * What other people see must never follow the look chosen on this phone: the
 * colours of marks on a shared screen and the frames the compositor publishes.
 */
class NeverThemedTest {
    @Test fun `share mark colours are the seven fixed literals`() {
        assertEquals(listOf("#ffd447", "#5ec8ff", "#ff6b9d", "#7ee787", "#c792ea", "#ff9f5b", "#8fa6ff"), MARK_COLOURS)
    }

    @Test fun `neither file reaches for the theme`() {
        val forbidden = listOf("MaterialTheme", "KithMootTokens", "LocalKithMoot", "Palette.", "kithMoot")
        for (path in listOf("ui/room/ShareMarks.kt", "media/effects/FrameCompositor.kt")) {
            val file = File("src/main/kotlin/dev/forgesworn/kithmoot/$path")
            assertTrue(file.isFile, "${file.path} is read relative to the module directory")
            val source = file.readText()
            for (word in forbidden) assertFalse(word in source, "$path must not mention $word")
        }
    }
}
