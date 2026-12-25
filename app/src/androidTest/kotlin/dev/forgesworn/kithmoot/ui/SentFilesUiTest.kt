package dev.forgesworn.kithmoot.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import dev.forgesworn.kithmoot.storage.SavedRoomSummary
import dev.forgesworn.kithmoot.ui.room.RoomScreen
import dev.forgesworn.kithmoot.ui.start.StartScreen
import dev.forgesworn.kithmoot.ui.theme.KithMootTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Leave and Remove offer to delete this phone's files, only when it sent some, and only do it when ticked. */
class SentFilesUiTest {
    @get:Rule val ui = createComposeRule()
    private val id = "77".repeat(32)
    private val done = mutableListOf<String>()
    private fun files(count: Int) = SentFileActions({ count }, { done += "left, files deleted" }, { done += "removed, files deleted" })

    private fun leaveDialog(count: Int) {
        ui.setContent { KithMootTheme { Room(files(count)) } }
        ui.onNodeWithContentDescription("More for this room").performClick()
        ui.onNodeWithText("Leave room…").performClick()
        ui.onNodeWithText("You stop getting its messages. You can come back with the link.").assertIsDisplayed()
    }

    @Composable private fun Room(files: SentFileActions) = RoomScreen(RoomState(roomId = id, selfParticipant = "11".repeat(32), name = "Garden"),
        emptyMap(), null, {}, {}, {}, {}, {}, {}, {}, {}, onLeaveRoom = { done += "left" }, sentFiles = files,
        modifier = Modifier.fillMaxSize(), chat = { Text("Chat") })

    private fun removeDialog(count: Int) {
        ui.setContent { KithMootTheme { StartScreen(
            state = StartState(loadingRooms = false, savedRooms = listOf(SavedRoomSummary(id, "Garden", false, 0))),
            onRoomNameChanged = {}, onJoinUrlChanged = {}, onRelaysChanged = {}, onAnonymousModeChanged = {}, onPersistentGroupChanged = {},
            onStartRoom = {}, onJoin = {}, onReopen = {}, onForget = { done += "removed" }, onProject = { _, _ -> },
            onRetryStorage = {}, onResetStorage = {}, sentFiles = files(count)) } }
        ui.onNodeWithText("Garden").performTouchInput { longClick() }
        ui.onNodeWithText("Remove from this phone").performClick()
        ui.onNodeWithText("Remove Garden from this phone?").assertIsDisplayed()
    }

    @Test fun leaving_deletes_files_only_when_ticked() {
        leaveDialog(2)
        ui.onNodeWithText("Also delete the 2 files this phone sent here").assertIsDisplayed().assertIsOff().performClick().assertIsOn()
        ui.onNodeWithText("Leave").performClick()
        ui.runOnIdle { assertEquals(listOf("left, files deleted"), done) }
    }

    @Test fun leaving_unticked_just_leaves_and_the_tick_is_not_remembered() {
        leaveDialog(1)
        ui.onNodeWithText("Also delete the file this phone sent here").performClick().assertIsOn()
        ui.onNodeWithText("Cancel").performClick()
        ui.onNodeWithContentDescription("More for this room").performClick()
        ui.onNodeWithText("Leave room…").performClick()
        ui.onNodeWithText("Also delete the file this phone sent here").assertIsOff()
        ui.onNodeWithText("Leave").performClick()
        ui.runOnIdle { assertEquals(listOf("left"), done) }
    }

    @Test fun a_room_this_phone_sent_no_files_to_has_no_box() {
        leaveDialog(0)
        ui.onNodeWithText("Also delete", substring = true).assertDoesNotExist()
    }

    @Test fun removing_deletes_files_only_when_ticked() {
        removeDialog(3)
        ui.onNodeWithText("Also delete the 3 files this phone sent here").assertIsDisplayed().assertIsOff().performClick().assertIsOn()
        ui.onNodeWithText("Remove from this phone").performClick()
        ui.runOnIdle { assertEquals(listOf("removed, files deleted"), done) }
    }

    @Test fun removing_unticked_just_removes() {
        removeDialog(3)
        ui.onNodeWithText("Remove from this phone").performClick()
        ui.runOnIdle { assertEquals(listOf("removed"), done) }
    }
}
