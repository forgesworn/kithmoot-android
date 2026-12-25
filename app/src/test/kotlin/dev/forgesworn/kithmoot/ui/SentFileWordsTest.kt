package dev.forgesworn.kithmoot.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SentFileWordsTest {
    @Test fun `says what was asked for and what was kept`() {
        assertEquals("There were no files left to delete.", SentFileWords.asked(0))
        assertEquals("1 file was kept, because its message hasn’t been sent yet. Open the room to send it.", SentFileWords.asked(0, kept = 1))
        val both = SentFileWords.asked(3, kept = 2)
        assertTrue(both.startsWith("Asking the server to delete 3 files this phone sent. ") && "2 files were kept" in both, both)
    }

    @Test fun `never says a file has been deleted`() {
        for (files in 0..3) for (kept in 0..2) assertFalse("deleted" in SentFileWords.asked(files, kept) + SentFileWords.detail(files) + SentFileWords.box(files))
    }
}
