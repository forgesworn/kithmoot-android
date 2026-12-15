package dev.forgesworn.kithmoot.ui

import android.content.ClipboardManager
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import dev.forgesworn.kithmoot.MainActivity
import dev.forgesworn.kithmoot.session.ChatAttachment
import dev.forgesworn.kithmoot.session.ChatMessage
import dev.forgesworn.kithmoot.session.longChatPreviewBody
import dev.forgesworn.kithmoot.session.sealLongChatDocument
import dev.forgesworn.kithmoot.ui.room.ChatPane
import dev.forgesworn.kithmoot.ui.theme.KithMootTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.time.Instant

/** Copy text on a long paste copies the paste, not the 600 characters the message shows. */
class LongPasteCopyUiTest {
    @get:Rule val ui = createEmptyComposeRule()

    // An @mention, an emoji across character 600, tabs and trailing spaces: all must survive the copy.
    private val full = "@Ada " + "a".repeat(594) + "🙂\n" +
        (1..700).joinToString("") { "Line $it\tof the plan, all of it needed.  \n" }
    private val sealed = sealLongChatDocument(full, Instant.parse("2026-12-15T10:11:12.345Z"))
    // The type arrives without its parameters, as parseAttachment keeps it.
    private val document = ChatAttachment("https://unused.invalid/${sealed.hash}", sealed.hash, sealed.key, sealed.name, "text/plain", sealed.envelope.size.toLong())
    private val message = ChatMessage("long", "01".repeat(32), "02".repeat(32), longChatPreviewBody(full), 1_800_000_000, "Ada", attachments = listOf(document))

    private fun copyText(fetch: suspend (ChatAttachment) -> ByteArray?, done: String): String? {
        var clip: String? = null
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { it.setContent { KithMootTheme { ChatPane(listOf(message), "03".repeat(32), { _, _ -> }, Modifier.fillMaxSize(), fetchGroupAttachment = fetch) } } }
            ui.onNodeWithText("Shared full text", substring = true, useUnmergedTree = true).performTouchInput { longClick() }
            ui.onNodeWithText("Copy text").performClick()
            ui.waitUntil(35_000) { ui.onAllNodesWithText(done).fetchSemanticsNodes().isNotEmpty() }
            scenario.onActivity { clip = it.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString() }
        }
        return clip
    }

    @Test fun copy_text_copies_the_whole_paste_from_its_document() {
        assertEquals(full, copyText({ sealed.envelope.copyOf() }, "Copied the whole text."))
    }

    @Test fun copy_text_copies_the_preview_and_says_so_when_the_document_is_gone() {
        assertEquals(message.body, copyText({ error("This file is no longer on files.example.") }, "Copied the preview only."))
    }
}
