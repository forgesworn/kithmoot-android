package dev.forgesworn.kithmoot.ui

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import dev.forgesworn.kithmoot.MainActivity
import dev.forgesworn.kithmoot.ui.room.ChatPane
import dev.forgesworn.kithmoot.ui.room.RoomScreen
import dev.forgesworn.kithmoot.ui.theme.KithMootTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class RoomEpochUiTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun recovery_is_specific_retryable_and_read_only() {
        var retries = 0
        val state = RoomState(
            roomId = "01".repeat(32), selfParticipant = "02".repeat(32), name = "Secure workshop",
            movedOn = 3, roomUpdate = "recovery", notice = "The room authority is currently unavailable.",
        )
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    KithMootTheme {
                        RoomScreen(
                            state, emptyMap(), null, {}, {}, {}, {}, {}, {}, {}, {},
                            chat = {
                                ChatPane(
                                    emptyList(), state.selfParticipant, { _, _ -> }, Modifier.fillMaxSize(),
                                    canSend = false, showTitle = false,
                                )
                            },
                            onRetryRoomUpdate = { retries++ },
                        )
                    }
                }
            }
            ui.onNodeWithText("Room update needs attention").assertIsDisplayed()
            ui.onNodeWithText("Retry secure update").performClick()
            ui.runOnIdle { assertEquals(1, retries) }
            // A room that has moved on offers no call at all.
            ui.onNodeWithContentDescription("Start call").assertDoesNotExist()
            ui.onAllNodesWithContentDescription("Microphone").assertCountEquals(0)
            ui.onNodeWithContentDescription("Send").assertIsNotEnabled()
        }
    }

    @Test fun waiting_to_be_let_in_asks_on_its_own_and_offers_ask_again_only_once_the_wait_runs_out() {
        var retries = 0
        var state by androidx.compose.runtime.mutableStateOf(RoomState(
            roomId = "01".repeat(32), selfParticipant = "02".repeat(32), name = "Secure workshop",
            movedOn = 1, roomUpdate = "letin",
        ))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    KithMootTheme {
                        RoomScreen(
                            state, emptyMap(), null, {}, {}, {}, {}, {}, {}, {}, {},
                            chat = { ChatPane(emptyList(), state.selfParticipant, { _, _ -> }, Modifier.fillMaxSize(), canSend = false, showTitle = false) },
                            onRetryRoomUpdate = { retries++ },
                        )
                    }
                }
            }
            ui.onNodeWithText("Waiting to be let in").assertIsDisplayed()
            ui.onNodeWithText(dev.forgesworn.kithmoot.ui.room.LET_IN_ASKING).assertIsDisplayed()
            // Still asking on its own: nothing to press.
            ui.onNodeWithText("Ask again").assertDoesNotExist()
            ui.onNodeWithText("Retry secure update").assertDoesNotExist()
            state = state.copy(roomUpdate = "letin-waited")
            ui.onNodeWithText(dev.forgesworn.kithmoot.ui.room.LET_IN_WAITED).assertIsDisplayed()
            ui.onNodeWithText("Ask again").performClick()
            ui.runOnIdle { assertEquals(1, retries) }
        }
    }
}
