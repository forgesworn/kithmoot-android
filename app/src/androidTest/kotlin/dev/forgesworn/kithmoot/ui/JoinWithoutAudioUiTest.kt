package dev.forgesworn.kithmoot.ui

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dev.forgesworn.kithmoot.MainActivity
import dev.forgesworn.kithmoot.notifications.IncomingCallActionReceiver
import dev.forgesworn.kithmoot.notifications.IncomingCallBanner
import dev.forgesworn.kithmoot.ui.room.CallRoleChoice
import dev.forgesworn.kithmoot.ui.room.ParticipantTile
import dev.forgesworn.kithmoot.ui.room.RoomScreen
import dev.forgesworn.kithmoot.ui.theme.KithMootTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class JoinWithoutAudioUiTest {
    @get:Rule val ui = createEmptyComposeRule()

    private val self = "11".repeat(32)
    private val other = "22".repeat(32)
    private var state by mutableStateOf(RoomState(
        roomId = "77".repeat(32), selfParticipant = self, selfDevice = "33".repeat(32),
        name = "Workshop", relaysUp = 2, relaysTotal = 2,
        callOtherDevices = 1, mediaRunning = true,
        currentCall = CallSummary(other, 1, System.currentTimeMillis() / 1000 - 43, listOf(other)),
        tiles = listOf(
            ParticipantTile(self, true, 1, emptyList(), null, false, name = "Alex"),
            ParticipantTile(other, false, 1, emptyList(), "44".repeat(32), false, name = "Rowan"),
        ),
    ))
    private var regularJoins = 0
    private var quietJoins = 0
    private var micPresses = 0
    private val handovers = mutableListOf<CallRoleChoice>()

    private fun withRoom(largeText: Boolean = false, check: () -> Unit) {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent {
                KithMootTheme(textScale = if (largeText) 1.5f else 1f) {
                    RoomScreen(
                        state, emptyMap(), null,
                        onToggleMic = { micPresses++; state = state.copy(micOn = !state.micOn) },
                        onToggleAgentsMayHear = {}, onToggleCamera = {}, onSwitchCamera = {},
                        onToggleScreenShare = {}, onAddDevice = {}, onRotateInvitation = {}, onLeave = {},
                        modifier = Modifier.systemBarsPadding().then(if (largeText) Modifier.width(280.dp) else Modifier).fillMaxSize(),
                        chat = { Text("Room chat") },
                        onJoinCall = { regularJoins++; state = state.copy(onCall = true, mediaRunning = true) },
                        onJoinWithoutAudio = { quietJoins++; state = state.copy(pendingCallAudio = CallJoinAudio.WITHOUT_AUDIO) },
                        onLeaveCall = { state = state.copy(onCall = false, mediaRunning = false) },
                        onUseHere = { choice ->
                            handovers.add(choice)
                            state = state.copy(callSoundOff = false, listeningHere = true)
                        },
                    )
                }
            } }
            check()
        }
    }

    private fun completeJoin() {
        ui.onNodeWithText("Join without audio").assertDoesNotExist()
        ui.runOnIdle {
            assertEquals(1, quietJoins)
            assertEquals(0, regularJoins)
            assertEquals(0, micPresses)
            assertTrue(handovers.isEmpty())
            state = state.withCallMedia().copy(onCall = true)
        }
    }

    private fun capture(name: String) {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        File(cache, name).outputStream().use {
            ui.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Test fun incomingCallKeepsQuietAndNormalAnswersDistinct() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        for (quiet in listOf(false, true)) {
            val intent = IncomingCallActionReceiver.answerIntent(context, state.roomId, "Workshop", "call", withoutAudio = quiet)
            assertEquals(quiet, intent.getBooleanExtra(IncomingCallActionReceiver.EXTRA_WITHOUT_AUDIO, false))
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent {
                KithMootTheme {
                    IncomingCallBanner("Rowan", onAnswer = { regularJoins++ }, onDismiss = { error("declined") },
                        onJoinWithoutAudio = { quietJoins++ })
                }
            } }
            ui.onNodeWithText("Answer").assertIsDisplayed()
            ui.onNodeWithText("Join without audio").assertIsDisplayed().performClick()
            ui.runOnIdle {
                assertEquals(1, quietJoins)
                assertEquals(0, regularJoins)
            }
        }
    }

    @Test fun bannerOffersBothChoicesAndListeningDoesNotRequestTheMicrophone() = withRoom {
        ui.onNodeWithText("Join").assertIsDisplayed()
        ui.onNodeWithText("Join without audio").assertIsDisplayed().assertHasClickAction()
        capture("quiet-join.png")
        ui.onNodeWithText("Join without audio").performClick()
        completeJoin()
        ui.onNodeWithText("Mic and sound off here").assertIsDisplayed()
        ui.onNodeWithText("Call audio is on another of your devices").assertDoesNotExist()
        ui.onNodeWithText("Use mic and sound here").assertDoesNotExist()
        capture("quiet-stage.png")
        ui.onAllNodesWithText("Chat").onFirst().performClick()
        ui.onNodeWithText("Sound off here", substring = true).assertIsDisplayed()
        ui.onNodeWithText("Return").performClick()
        ui.onNodeWithText("Listen here").assertIsDisplayed().performClick()
        ui.onNodeWithText("Listen here").assertDoesNotExist()
        ui.runOnIdle {
            assertEquals(listOf(CallRoleChoice.SOUND_ONLY), handovers)
            assertEquals(0, micPresses)
            assertFalse(state.micOn)
        }
        ui.onNodeWithContentDescription("Leave call").performClick()
        ui.onNodeWithText("Join").performClick()
        ui.runOnIdle { assertEquals(1, regularJoins) }
    }

    @Test fun narrowPrejoinWrapsBothChoicesAndMicrophoneDoesNotRequestSound() {
        state = state.copy(callViewRequest = 1, mediaStarting = true, mediaRunning = false)
        withRoom(largeText = true) {
            ui.onNodeWithText("Join call").assertIsDisplayed()
            ui.onNodeWithText("Join without audio").assertIsDisplayed()
            ui.onNodeWithText("Using another device for sound?", substring = true).assertIsDisplayed()
            capture("quiet-join-large.png")
            ui.onNodeWithText("Join without audio").performClick()
            completeJoin()
            ui.onNodeWithContentDescription("Microphone").performClick()
            ui.onNodeWithText("Sound off here").assertIsDisplayed()
            ui.onNodeWithText("Listen here").assertIsDisplayed()
            ui.runOnIdle {
                assertEquals(1, micPresses)
                assertTrue(state.micOn)
                assertTrue(state.callSoundOff)
                assertTrue(handovers.isEmpty())
            }
        }
    }
}
