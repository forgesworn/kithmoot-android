package dev.forgesworn.kithmoot.ui

import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import dev.forgesworn.kithmoot.account.npubOf
import dev.forgesworn.kithmoot.account.shortNpub
import dev.forgesworn.kithmoot.storage.SavedRoomSummary
import dev.forgesworn.kithmoot.ui.room.PublicProfile
import dev.forgesworn.kithmoot.ui.room.ROOM_TITLE_TAG
import dev.forgesworn.kithmoot.ui.room.RoomScreen
import dev.forgesworn.kithmoot.ui.start.StartScreen
import dev.forgesworn.kithmoot.ui.theme.KithMootTheme
import org.junit.Rule
import org.junit.Test

/** The actual name controls keep the counterpart title when the personal label resets. */
class DirectChatNameUiTest {
    @get:Rule val ui = createComposeRule()

    private val accountKey = "01".repeat(32)
    private val oldPeer = "02".repeat(32)
    private val newPeer = "03".repeat(32)
    private val otherPeer = "04".repeat(32)
    private val oldRoom = "10".repeat(32)
    private val newRoom = "20".repeat(32)

    private fun showChats(onReopen: (String) -> Unit = {}) {
        val state = StartState(
            loadingRooms = false,
            account = AccountView(accountKey, npubOf(accountKey), shortNpub(accountKey), "local", name = "Ada"),
            publicProfiles = true,
            privateChatProfiles = mapOf(newPeer to PublicProfile("Ellis Moore", null, 10, "new-profile")),
            savedRooms = listOf(
                SavedRoomSummary(oldRoom, "Private with Ellis Moore", false, 1, account = accountKey, privatePeer = oldPeer),
                SavedRoomSummary(newRoom, "Private with Former name", false, 2, account = accountKey, privatePeer = newPeer),
                SavedRoomSummary("30".repeat(32), "Private with Rowan", false, 3, account = accountKey, privatePeer = otherPeer),
            ),
        )
        ui.setContent { KithMootTheme {
            StartScreen(
                state = state, onRoomNameChanged = {}, onJoinUrlChanged = {}, onRelaysChanged = {}, onAnonymousModeChanged = {},
                onPersistentGroupChanged = {}, onStartRoom = {}, onJoin = {}, onReopen = onReopen, onForget = {},
                onProject = { _, _ -> }, onRetryStorage = {}, onResetStorage = {},
            )
        } }
    }

    @Test fun same_name_chats_put_their_short_npub_in_the_clickable_row() {
        showChats()
        ui.onNode(hasText("Ellis Moore") and hasText(shortNpub(oldPeer)) and hasClickAction()).assertIsDisplayed()
        ui.onNode(hasText("Ellis Moore") and hasText(shortNpub(newPeer)) and hasClickAction()).assertIsDisplayed()
        ui.onNodeWithText("Rowan").assertIsDisplayed()
        ui.onNodeWithText(shortNpub(otherPeer)).assertDoesNotExist()
    }

    @Test fun full_and_short_npubs_reopen_the_right_saved_chat() {
        var reopened: String? = null
        showChats { reopened = it }
        ui.onNodeWithContentDescription("Search chats").performClick()
        val field = ui.onNode(hasText("Find a chat or room") and hasSetTextAction())
        field.performTextReplacement(npubOf(newPeer).uppercase())
        ui.onNodeWithText("1 chat found").assertIsDisplayed()
        ui.onNodeWithText(shortNpub(oldPeer)).assertDoesNotExist()
        ui.onNode(hasText("Ellis Moore") and hasText(shortNpub(newPeer)) and hasClickAction()).performClick()
        ui.runOnIdle { check(reopened == newRoom) }

        field.performTextReplacement(shortNpub(oldPeer))
        ui.onNodeWithText("1 chat found").assertIsDisplayed()
        ui.onNodeWithText(shortNpub(newPeer)).assertDoesNotExist()
        ui.onNode(hasText("Ellis Moore") and hasText(shortNpub(oldPeer)) and hasClickAction()).performClick()
        ui.runOnIdle { check(reopened == oldRoom) }
    }

    @Test fun personal_label_can_be_saved_and_reset_without_a_group_rename() {
        val peer = "03".repeat(32)
        var state by mutableStateOf(RoomState(roomId = "01".repeat(32), selfParticipant = "02".repeat(32),
            name = "Rowan", privateConversation = true, privatePeer = peer,
            profiles = mapOf(peer to PublicProfile("Taylor", null, 1, "profile"))))
        ui.setContent { KithMootTheme {
            RoomScreen(state, emptyMap(), null, {}, {}, {}, {}, {}, {}, {}, {},
                onRenameRoom = { state = state.copy(chatLabel = it.ifBlank { null }) }, chat = {})
        } }
        ui.onNodeWithTag(ROOM_TITLE_TAG).assertTextContains("Taylor").performClick()
        ui.onNodeWithText("Name and picture").performClick()
        ui.onNodeWithText("Your chat name").performTextInput("Taylor from work")
        ui.onNodeWithText("Save name for me").performClick()
        ui.onNodeWithText("Use their name").assertIsDisplayed()
        ui.onNodeWithText("Rename for everyone").assertDoesNotExist()
        ui.onNodeWithText("Choose room logo").assertDoesNotExist()
        ui.onNodeWithText("Use their name").performClick()
        ui.onNodeWithText("Use their name").assertDoesNotExist()
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithContentDescription("Close room info").performClick()
        ui.onNodeWithTag(ROOM_TITLE_TAG).assertTextContains("Taylor")
    }
}
