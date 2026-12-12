package dev.forgesworn.kithmoot.ui

import androidx.compose.runtime.*
import androidx.compose.material3.*
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import android.graphics.Bitmap
import java.io.File
import dev.forgesworn.kithmoot.MainActivity
import dev.forgesworn.kithmoot.session.ChatMessage
import dev.forgesworn.kithmoot.ui.room.ChatPane
import dev.forgesworn.kithmoot.ui.room.RoomScreen
import dev.forgesworn.kithmoot.ui.settings.CallPrivacy
import dev.forgesworn.kithmoot.ui.theme.KithMootTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Switching views must not start media or discard an unfinished conversation. */
class RoomWorkspaceUiTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun chat_is_primary_and_draft_survives_call_controls() {
        var mediaRequests = 0
        var sent = ""
        var searchOpen by mutableStateOf(false)
        var state by mutableStateOf(RoomState(roomId = "01".repeat(32), selfParticipant = "02".repeat(32), name = "Workshop", relaysUp = 2, relaysTotal = 2, privateConversation = true, nip77 = Nip77ViewState()))
        val latest = listOf("Morning! Have you had a chance to try the room on your phone?", "Yes, the messages came through.",
            "Great. I have added the notes to the project too.", "I will read them before our call.", "Shall we catch up at half past?", "Sounds good 👍")
        val messages = (1..40).map {
            val mine = it > 34 && it % 2 == 0
            ChatMessage("message-$it", if (mine) state.selfParticipant else "03".repeat(32), "04".repeat(32),
                if (it > 34) latest[it - 35] else "Update $it", 1800000000L + it * 90, if (mine) "Alex" else "Rowan",
                lane = dev.forgesworn.kithmoot.protocol.Lane.PUBLIC)
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    KithMootTheme {
                        RoomScreen(
                            state = state, videos = emptyMap(), eglBase = null, callPrivacy = CallPrivacy(hideIp = true),
                            onToggleMic = { mediaRequests++ }, onToggleAgentsMayHear = { mediaRequests++ },
                            onToggleCamera = { mediaRequests++ }, onSwitchCamera = {},
                            onToggleScreenShare = { mediaRequests++ }, onAddDevice = {},
                            onRotateInvitation = {}, onLeave = {},
                            onSearch = { searchOpen = !searchOpen },
                            // Joining is not media for this test's count: the controls are.
                            onJoinCall = { state = state.copy(onCall = true, mediaRunning = true) },
                            chat = { ChatPane(messages, state.selfParticipant, { body, retained -> sent = body; retained() }, Modifier.fillMaxSize(), onReply = { _, _, retained -> retained() }, showTitle = false, lane = dev.forgesworn.kithmoot.protocol.Lane.PUBLIC, searchOpen = searchOpen, onCloseSearch = { searchOpen = false }) },
                        )
                    }
                }
            }
            ui.onNodeWithText("Sounds good 👍").assertIsDisplayed()
            ui.onNodeWithContentDescription("Jump to the latest message").assertDoesNotExist()
            ui.onNodeWithText("Private history check").assertDoesNotExist()
            ui.onNodeWithText("Search messages or people").assertDoesNotExist()
            val messageList = ui.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            val viewport = messageList.fetchSemanticsNode().boundsInRoot
            val screen = ui.onRoot().fetchSemanticsNode().boundsInRoot
            assertTrue("Conversation should occupy most of the room screen", viewport.height > screen.height * 0.60f)
            // Encrypted messages (30), restricted membership (15), hidden peer
            // IP (6) and no separate STUN discovery (3) score 54 on this route.
            ui.onNodeWithContentDescription("Room privacy level 2 of 11").performClick()
            ui.onNodeWithText("Current level 2 of 11").assertIsDisplayed()
            ui.onNodeWithText("Show settings and privacy details").performScrollTo().performClick()
            ui.onNodeWithText("Room privacy score · 54 / 100").performScrollTo().assertIsDisplayed()
            ui.onNodeWithText("Private history check").performScrollTo().assertIsDisplayed()
            ui.onNodeWithContentDescription("Back").performClick()
            ui.onNodeWithText("Room privacy level 2 of 11", substring = true).assertIsDisplayed()
            ui.onNodeWithContentDescription("Close room info").performClick()
            ui.onNodeWithTag(dev.forgesworn.kithmoot.ui.room.ROOM_TITLE_TAG).performClick()
            ui.onNodeWithText("Privacy and connection").performClick()
            ui.onNodeWithText("Show settings and privacy details").performScrollTo().performClick()
            ui.onNodeWithText("Private history check").performScrollTo().assertIsDisplayed()
            ui.onNodeWithContentDescription("Back").performClick()
            ui.onNodeWithContentDescription("Close room info").performClick()
            ui.onNodeWithText("Say something").assertIsDisplayed().performTextInput("Keep this thought while I check the call")
            if (InstrumentationRegistry.getInstrumentation().targetContext.resources.configuration.screenWidthDp < 600) {
                ui.onNodeWithContentDescription("Search in room").assertDoesNotExist()
                ui.onNodeWithContentDescription("More for this room").performClick()
                ui.onNodeWithText("Search in room").performClick()
            } else ui.onNodeWithContentDescription("Search in room").performClick()
            ui.onNodeWithText("Search messages or people").performTextInput("release")
            ui.onNodeWithContentDescription("Start call").performClick()
            ui.onNodeWithText("Say something").assertDoesNotExist()
            ui.runOnIdle { assertEquals(0, mediaRequests) }
            ui.onNodeWithText("Chat").performClick()
            ui.onNodeWithText("Keep this thought while I check the call").assertIsDisplayed()
            ui.onNodeWithText("release").assertIsDisplayed()
            ui.onNodeWithContentDescription("Send").performClick()
            ui.runOnIdle {
                assertEquals("Keep this thought while I check the call", sent)
                assertEquals(0, mediaRequests)
            }
            ui.onNodeWithText("Clear").performClick()
            scenario.onActivity { activity ->
                WindowCompat.getInsetsController(activity.window, activity.window.decorView).hide(WindowInsetsCompat.Type.ime())
            }
            messageList.performScrollToNode(hasText("Update 5"))
            ui.onNodeWithText("Update 5").assertIsDisplayed()
            ui.onNodeWithText("Return").performClick()
            ui.onNodeWithText("Chat").performClick()
            ui.onNodeWithText("Update 5").assertIsDisplayed()
            ui.onNodeWithContentDescription("Close search").performClick()
            messageList.performScrollToNode(hasText("Sounds good 👍"))
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val image = instrumentation.uiAutomation.takeScreenshot()
            val file = File(instrumentation.targetContext.getExternalFilesDir("ui-proof"), "room-workspace.png")
            file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            image.recycle()

            ui.onNodeWithText("Sounds good 👍").performTouchInput { longClick() }
            ui.onNodeWithText("Reply").performClick()
            ui.onNodeWithText("Say something").performTextInput("Only for this visit")
            scenario.onActivity { activity ->
                WindowCompat.getInsetsController(activity.window, activity.window.decorView).hide(WindowInsetsCompat.Type.ime())
            }
            ui.onNodeWithText("Return").performClick()
            ui.onNodeWithText("Chat").performClick()
            ui.onNodeWithContentDescription("Stop replying").assertIsDisplayed()
            ui.onNodeWithText("Only for this visit").assertIsDisplayed()

            ui.runOnIdle { state = state.copy(roomId = "05".repeat(32)) }
            ui.onNodeWithText("Only for this visit").assertDoesNotExist()
            ui.onNodeWithContentDescription("Stop replying").assertDoesNotExist()
            ui.onNodeWithText("Say something").performTextInput("Only for this identity")
            ui.runOnIdle { state = state.copy(selfParticipant = "06".repeat(32)) }
            ui.onNodeWithText("Only for this identity").assertDoesNotExist()
        }
    }
}
