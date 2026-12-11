package dev.forgesworn.kithmoot.ui

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import dev.forgesworn.kithmoot.MainActivity
import dev.forgesworn.kithmoot.session.ChatMessage
import dev.forgesworn.kithmoot.session.chatPollFallback
import dev.forgesworn.kithmoot.ui.room.ChatPane
import dev.forgesworn.kithmoot.ui.theme.KithMootTheme
import org.junit.Rule
import org.junit.Test

class ChatPollUiTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun create_inline_poll_with_editable_answers_then_change_your_vote() {
        val self = "01".repeat(32)
        val device = "02".repeat(32)
        var messages by mutableStateOf(emptyList<ChatMessage>())
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    KithMootTheme {
                        ChatPane(messages, self, { _, _ -> }, Modifier.fillMaxSize().systemBarsPadding(),
                            onPoll = { poll, retained ->
                                val sequence = messages.size + 1
                                messages = messages + ChatMessage(
                                    sequence.toString(16).padStart(64, '0'), self, device, chatPollFallback(poll),
                                    1_800_000_000L + sequence, "Ada", poll = poll,
                                )
                                retained()
                            },
                        )
                    }
                }
            }
            ui.onNodeWithContentDescription("Create a poll").performClick()
            fun field(label: String) = ui.onNode(hasSetTextAction() and hasText(label))
            field("Question").performTextInput("Where should we meet?")
            ui.onNodeWithText("Use Yes and No").performClick()
            ui.onNodeWithText("Yes").assertExists()
            ui.onNodeWithText("No").assertExists()
            field("Option 1").performTextReplacement("Library")
            field("Option 2").performTextReplacement("Park")
            ui.onNodeWithText("Post poll").performClick()

            ui.onNodeWithText("Where should we meet?", useUnmergedTree = true).assertIsDisplayed()
            ui.onNodeWithText("0 votes total", useUnmergedTree = true).assertIsDisplayed()
            fun choice(label: String, count: String) = ui.onNode(
                hasClickAction() and hasText(label) and hasText(count),
            )
            choice("Park", "0 votes").performClick()
            choice("Park", "1 vote").assertIsSelected()
            choice("Library", "0 votes").performClick()
            choice("Library", "1 vote").assertIsSelected()
            ui.onNodeWithText("1 vote total", useUnmergedTree = true).assertIsDisplayed()
            ui.onNodeWithText("Share results").assertHasClickAction()
            ui.onAllNodes(hasText("Voted in a room poll."), useUnmergedTree = true).assertCountEquals(0)
        }
    }
}
