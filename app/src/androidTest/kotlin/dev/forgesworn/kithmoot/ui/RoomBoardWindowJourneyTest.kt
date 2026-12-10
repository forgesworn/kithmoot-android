package dev.forgesworn.kithmoot.ui

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dev.forgesworn.kithmoot.MainActivity
import dev.forgesworn.kithmoot.projects.ProjectTestRelay
import dev.forgesworn.kithmoot.ui.room.RoomBoardWindowActivity
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class RoomBoardWindowJourneyTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun roomKeepsItsEditorWhenMovingBetweenAndroidWindows() {
        assumeTrue("Disposable Android emulator only", android.os.Build.HARDWARE in setOf("ranchu", "goldfish"))
        ProjectTestRelay().use { relay ->
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                lateinit var model: RoomViewModel
                activity.onActivity {
                    model = ViewModelProvider(it)[RoomViewModel::class.java]
                    model.onRelaysChanged(relay.url)
                    model.onRoomNameChanged("Board window lab")
                    model.startRoom()
                }
                compose.waitUntil(40_000) {
                    model.stage.value == Stage.ROOM && model.roomBoard.value?.view?.value != null
                }
                val board = requireNotNull(model.roomBoard.value)
                val page = requireNotNull(board.view.value)
                compose.onNodeWithContentDescription("Room board").performClick()
                compose.onNodeWithTag("roomBoard").assertIsDisplayed()
                compose.onNodeWithContentDescription("Open board in a window").performClick()
                compose.waitUntil(20_000) {
                    compose.onAllNodesWithText("Close board").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithTag("roomBoard").assertIsDisplayed()
                compose.runOnIdle {
                    val screen = requireNotNull(boardScreen(page.context))
                    assertTrue("The editor and chat should share the display", screen.isInMultiWindowMode)
                    assertSame(page, board.view.value)
                }
                compose.onNodeWithText("Close board").performClick()
                compose.waitUntil(15_000) { !board.separateWindow.value }
                compose.onNodeWithContentDescription("Room board").performClick()
                compose.onNodeWithTag("roomBoard").assertIsDisplayed()
                assertSame(page, board.view.value)
                compose.onNodeWithContentDescription("Open board in a window").performClick()
                compose.waitUntil(20_000) {
                    compose.onAllNodesWithText("Close board").fetchSemanticsNodes().isNotEmpty()
                }
                InstrumentationRegistry.getInstrumentation().runOnMainSync { model.leave() }
                compose.waitUntil(15_000) { !board.separateWindow.value && model.roomBoard.value == null }
                compose.onNodeWithText("Close board").assertDoesNotExist()
            }
        }
    }

    private tailrec fun boardScreen(context: Context): RoomBoardWindowActivity? = when (context) {
        is RoomBoardWindowActivity -> context
        is ContextWrapper -> boardScreen(context.baseContext)
        else -> null
    }
}
