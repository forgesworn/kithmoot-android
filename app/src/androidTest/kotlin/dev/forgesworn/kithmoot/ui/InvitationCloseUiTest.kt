package dev.forgesworn.kithmoot.ui

import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import dev.forgesworn.kithmoot.MainActivity
import dev.forgesworn.kithmoot.ui.room.ROOM_TITLE_TAG
import dev.forgesworn.kithmoot.ui.room.RoomScreen
import dev.forgesworn.kithmoot.ui.theme.KithMootTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class InvitationCloseUiTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun closeRequiresADeclaredAdminALiveKeeperAndAnExplicitConfirmation() {
        val room = "12".repeat(32)
        val keeper = "34".repeat(32)
        val initial = RoomState(roomId = room, selfParticipant = "ab".repeat(32), name = "Workshop")
        val state = mutableStateOf(initial)
        val sent = mutableListOf<Pair<String, String>>()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    KithMootTheme {
                        RoomScreen(state.value, emptyMap(), null, {}, {}, {}, {}, {}, {}, {}, {},
                            chat = { Text("Workshop chat") },
                            onCloseInvitationRoom = { roomId, keeperId -> sent.add(roomId to keeperId) })
                    }
                }
            }
            compose.onNodeWithTag(ROOM_TITLE_TAG).performClick()
            val close = compose.onNodeWithText("Close room for everyone…")
            close.assertDoesNotExist()
            compose.runOnIdle { state.value = initial.copy(invitationCloseKeeper = keeper) }
            close.assertIsNotEnabled()
            val present = initial.copy(invitationCloseKeeper = keeper, agentParticipants = setOf(keeper))
            compose.runOnIdle { state.value = present }
            close.assertIsEnabled().performClick()
            compose.onNodeWithText("Cancel").performClick()
            compose.runOnIdle { assertTrue(sent.isEmpty()) }
            close.performClick()
            compose.runOnIdle { state.value = present.copy(agentParticipants = emptySet()) }
            compose.onNodeWithText("Close this room for everyone?").assertDoesNotExist()
            compose.runOnIdle { state.value = present }
            close.performClick()
            compose.onNodeWithText("Close room", substring = false).performClick()
            compose.runOnIdle { assertEquals(listOf(room to keeper), sent) }
        }
    }
}
