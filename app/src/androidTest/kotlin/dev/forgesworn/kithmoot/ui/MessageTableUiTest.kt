package dev.forgesworn.kithmoot.ui

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import dev.forgesworn.kithmoot.MainActivity
import dev.forgesworn.kithmoot.session.ChatMessage
import dev.forgesworn.kithmoot.ui.room.ChatPane
import dev.forgesworn.kithmoot.ui.room.PackMessageText
import dev.forgesworn.kithmoot.ui.theme.KithMootTheme
import org.junit.Rule
import org.junit.Test

class MessageTableUiTest {
    @get:Rule val ui = createEmptyComposeRule()

    private fun capture(name: String) {
        val file = java.io.File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, name)
        file.outputStream().use {
            ui.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Test fun tableInConversationKeepsItsSourceAndScrollsAsOnePiece() {
        val source = "Test calls\n\n| Network | Delay | Result | First phone | Second phone |\n" +
            "|---|---:|---|---|---|\n| Wi-Fi | 23 ms | Clear | Pixel | Galaxy |\n" +
            "| Mobile | 91 ms | Clear | Pixel | Galaxy |\n\nAfter the call"
        val message = ChatMessage("01".repeat(32), "02".repeat(32), "03".repeat(32), source, 1_800_000_000L, "Ada")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    KithMootTheme {
                        ChatPane(listOf(message), "04".repeat(32), { _, _ -> },
                            Modifier.fillMaxSize().systemBarsPadding())
                    }
                }
            }
            fun cell(value: String) = ui.onNodeWithText(value, useUnmergedTree = true)
            cell("Test calls").assertIsDisplayed()
            cell("Network").assertIsDisplayed()
            cell("23 ms").assertIsDisplayed()
            val delay = cell("23 ms").fetchSemanticsNode().boundsInRoot
            val network = cell("Wi-Fi").fetchSemanticsNode().boundsInRoot
            org.junit.Assert.assertEquals(network.height, delay.height, 1f)
            cell("After the call").assertIsDisplayed()
            val table = ui.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange)
                and hasAnyDescendant(hasText("Network")), useUnmergedTree = true)
            capture("table-start.png")
            table.performTouchInput { swipeLeft() }
            cell("Second phone").assertIsDisplayed()
            capture("table-end.png")
            cell("After the call").performTouchInput { longClick() }
            ui.onNodeWithText(source).assertExists()
            ui.onNodeWithText("Copy text").assertHasClickAction()
        }
    }

    @Test fun drawnTablesAndLongTablesOnANarrowPhone() {
        val grid = "┌────┬───┐\n│ City │ People │\n├────┼───┤\n│ York │ 12 │\n└────┴───┘"
        val rows = (1..11).joinToString("\n") { "| Group $it | $it |" }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    KithMootTheme {
                        Surface(Modifier.systemBarsPadding().width(280.dp)) {
                            PackMessageText("$grid\n\nRooms\n\n| Name | Guests |\n|---|---:|\n$rows")
                        }
                    }
                }
            }
            ui.onNodeWithText("York").assertIsDisplayed()
            capture("table-narrow.png")
            ui.onNodeWithText("Group 11").assertDoesNotExist()
            ui.onNodeWithText("Show last row").performClick()
            ui.onNodeWithText("Group 11").assertIsDisplayed()
            ui.onNodeWithText("Show fewer rows").performClick()
            ui.onNodeWithText("Group 11").assertDoesNotExist()
        }
    }
}
