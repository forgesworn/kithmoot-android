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
import dev.forgesworn.kithmoot.session.MAX_INLINE_CHAT_BYTES
import dev.forgesworn.kithmoot.session.formatCharacterCount
import dev.forgesworn.kithmoot.session.longChatPreviewBody
import dev.forgesworn.kithmoot.session.sealLongChatDocument
import dev.forgesworn.kithmoot.ui.room.ChatPane
import dev.forgesworn.kithmoot.ui.room.ComposerDelivery
import dev.forgesworn.kithmoot.session.PendingChat
import dev.forgesworn.kithmoot.session.PendingChatState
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

    @Test fun inline_long_message_collapses_expands_and_copies_complete_text_with_whitespace() {
        val tailMarker = "TAIL_MARKER_COMPLETE_TEXT"
        val inlineFull = "   Lead with spaces\t" + "b".repeat(2_200) + " 🙂\n$tailMarker   "
        val inlineMessage = ChatMessage("inline-long", "01".repeat(32), "02".repeat(32), inlineFull, 1_800_000_000, "Ada")
        var copiedDirect: String? = null
        var copiedFromDialog: String? = null
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity {
                it.setContent {
                    KithMootTheme {
                        ChatPane(listOf(inlineMessage), "03".repeat(32), { _, _ -> }, Modifier.fillMaxSize())
                    }
                }
            }
            ui.onNodeWithText("Read more").assertIsDisplayed()
            ui.onNodeWithText(tailMarker, substring = true).assertDoesNotExist()

            ui.onNodeWithText("Copy").performClick()
            ui.waitForIdle()
            scenario.onActivity { copiedDirect = it.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString() }
            assertEquals(inlineFull, copiedDirect)

            ui.onNodeWithText("Read more").performClick()
            ui.onNodeWithText("Show less").assertIsDisplayed()
            ui.onNodeWithText(tailMarker, substring = true).assertIsDisplayed()

            ui.onNodeWithText("Show less").performClick()
            ui.onNodeWithText("Read more").assertIsDisplayed()
            ui.onNodeWithText(tailMarker, substring = true).assertDoesNotExist()

            ui.onNodeWithText("Lead with spaces", substring = true, useUnmergedTree = true).performTouchInput { longClick() }
            ui.onNodeWithText("Copy text").performClick()
            ui.waitForIdle()
            scenario.onActivity { copiedFromDialog = it.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString() }
            assertEquals(inlineFull, copiedFromDialog)
        }
    }

    @Test fun aKeptReplyCanBeCopiedWholeEvenWhenItCannotBeEdited() {
        val prompt = "  A kept reply\n".repeat(900) + "Last line  "
        val kept = PendingChat("held", prompt, "reply", PendingChatState.MOVED, editable = false, sentAt = 1_800_000_000)
        var copied: String? = null
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity {
                it.setContent {
                    KithMootTheme {
                        ChatPane(emptyList(), "03".repeat(32), { _, _ -> }, Modifier.fillMaxSize(),
                            delivery = ComposerDelivery(pending = listOf(kept)))
                    }
                }
            }
            ui.onNodeWithText("Edit").assertDoesNotExist()
            ui.onNodeWithText("Last line", substring = true).assertDoesNotExist()
            ui.onNodeWithText("Copy").assertIsDisplayed().performClick()
            ui.waitForIdle()
            scenario.onActivity { copied = it.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString() }
            assertEquals(prompt, copied)
        }
    }

    @Test fun inline_long_draft_shows_inline_note_and_submits_untrimmed_while_over_32k_shows_document_note() {
        val inlineDraft = "  " + "p".repeat(2_500) + "  \n"
        val overInlineDraft = "q".repeat(MAX_INLINE_CHAT_BYTES + 1)
        val submissions = mutableListOf<String>()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity {
                it.setContent {
                    KithMootTheme {
                        ChatPane(emptyList(), "03".repeat(32), { body, retained ->
                            submissions += body
                            retained()
                        }, Modifier.fillMaxSize())
                    }
                }
            }
            ui.onNode(hasSetTextAction()).performTextReplacement(inlineDraft)
            ui.onNodeWithText("${formatCharacterCount(inlineDraft.length)} characters pasted. Send as one encrypted message. Older versions show a preview.")
                .assertIsDisplayed()
            ui.onNodeWithContentDescription("Send").performClick()
            ui.waitUntil(5_000) { submissions.size == 1 }
            assertEquals(listOf(inlineDraft), submissions)

            ui.onNode(hasSetTextAction()).performTextReplacement(overInlineDraft)
            ui.onNodeWithText("${formatCharacterCount(overInlineDraft.length)} characters pasted. Send will share a short preview and the complete encrypted text document.")
                .assertIsDisplayed()
        }
    }
}
