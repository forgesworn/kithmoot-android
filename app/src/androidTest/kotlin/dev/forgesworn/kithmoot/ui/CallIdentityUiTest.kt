package dev.forgesworn.kithmoot.ui

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dev.forgesworn.kithmoot.MainActivity
import dev.forgesworn.kithmoot.account.npubOf
import dev.forgesworn.kithmoot.account.shortNpub
import dev.forgesworn.kithmoot.session.Roles
import dev.forgesworn.kithmoot.ui.room.*
import dev.forgesworn.kithmoot.ui.theme.KithMootTheme
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertEquals
import org.webrtc.EglBase
import org.webrtc.JavaI420Buffer
import org.webrtc.PeerConnectionFactory
import org.webrtc.VideoFrame
import java.io.File

class CallIdentityUiTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun replacingACameraTrackKeepsThePictureWithoutShowingConnectingAgain() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(instrumentation.targetContext).createInitializationOptions())
        val egl = EglBase.create()
        val factory = PeerConnectionFactory.builder().createPeerConnectionFactory()
        val source = factory.createVideoSource(false)
        val spare = factory.createVideoSource(false)
        val original = factory.createVideoTrack("original-camera", source)
        val replacement = factory.createVideoTrack("reconnected-camera", spare)
        val participant = "22".repeat(32)
        val device = "33".repeat(32)
        var active by mutableStateOf(original)
        val pane = TileTrack(device, original.id(), Roles.CAMERA)
        val tile = ParticipantTile(participant, false, 1, listOf(pane), null, false)
        source.capturerObserver.onCapturerStarted(true)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity -> activity.setContent { KithMootTheme {
                    CallTile(tile, CallItem(participant), CallTileContext(
                        mapOf("$device|${Roles.CAMERA}" to active), egl, emptyMap(), emptyMap(),
                        false, "self", emptySet(), emptyMap(),
                    ), Modifier.fillMaxSize(), large = true)
                } } }
                ui.onNodeWithText("Connecting video…").assertIsDisplayed()
                val frame = VideoFrame(JavaI420Buffer.allocate(320, 240), 0, System.nanoTime())
                try { source.capturerObserver.onFrameCaptured(frame) } finally { frame.release() }
                ui.waitUntil(5_000) { ui.onAllNodesWithText("Connecting video…").fetchSemanticsNodes().isEmpty() }

                // The replacement has no frames yet. The existing camera
                // tile has a picture and must not flash its startup avatar.
                ui.runOnIdle { active = replacement }
                ui.onNodeWithText("Connecting video…").assertDoesNotExist()
            }
        } finally {
            source.capturerObserver.onCapturerStopped()
            original.dispose()
            replacement.dispose()
            source.dispose()
            spare.dispose()
            factory.dispose()
            egl.release()
        }
    }

    @Test fun profileIdentityAndExplicitAudioHandoffAppearInPrivateCall() {
        val self = "11".repeat(32); val other = "22".repeat(32); val device = "33".repeat(32)
        var handoffs = 0
        var state by mutableStateOf(RoomState(roomId = "44".repeat(32), name = "Alex and Rowan", selfParticipant = self,
            selfDevice = device, relaysUp = 2, relaysTotal = 2, privateConversation = true, profilesEnabled = true, listeningHere = false, onCall = true,
            profiles = mapOf(other to PublicProfile("Rowan", null, 1, "55".repeat(32))),
            tiles = listOf(ParticipantTile(self, true, 2, emptyList(), null, false), ParticipantTile(other, false, 1, listOf(TileTrack("66".repeat(32), "remote-camera", Roles.CAMERA)), "66".repeat(32), false))))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent { KithMootTheme {
                RoomScreen(state, emptyMap(), null, {}, {}, {}, {}, {}, {}, {}, {},
                    modifier = Modifier.fillMaxSize(), chat = { Text("Private chat") },
                    onUseHere = { choice -> if (choice == CallRoleChoice.MIC_AND_SOUND) { handoffs++; state = state.copy(listeningHere = true) } })
            } } }
            ui.onNodeWithText("Return").performClick()
            // One other person: they fill the call, name and short key on
            // the stage, and nothing needs scrolling to.
            ui.onNodeWithText("Rowan").assertIsDisplayed()
            // No key on the call itself: it is in the person's sheet.
            ui.onNodeWithText(shortNpub(other)).assertDoesNotExist()
            ui.onNodeWithText("Connecting video…").assertIsDisplayed()
            ui.onNodeWithText("Rowan").performClick()
            ui.onNodeWithText(npubOf(other)).assertIsDisplayed()
            ui.onNodeWithText("Done").performClick()
            ui.mainClock.advanceTimeBy(500)
            ui.waitForIdle()
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val screenshot = instrumentation.uiAutomation.takeScreenshot()
            File(instrumentation.targetContext.getExternalFilesDir("ui-proof"), "private-call-identity.png")
                .outputStream().use { screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            screenshot.recycle()
            // Splitting the two is offered, but second to moving both.
            ui.onNodeWithText("Mic only").assertIsDisplayed()
            ui.onNodeWithText("Sound only").assertIsDisplayed()
            ui.onNodeWithText("Use mic and sound here").performClick()
            ui.runOnIdle { assertEquals(1, handoffs) }
            ui.onNodeWithText("Call audio is on another of your devices").assertDoesNotExist()
        }
    }
    @Test fun leaveCallIsReachableFromCallAndChatWithoutLeavingTheRoom() {
        var left = 0; var joined = 0; var roomLeft = 0
        // On the call and declared, with somebody else's device on it too, so
        // leaving offers to rejoin rather than to start a fresh one. "On the
        // call" is membership now, never "the engine is running" - see
        // ui/room/CallStance.kt.
        var state by mutableStateOf(
            RoomState(
                roomId = "77".repeat(32), selfParticipant = "11".repeat(32), name = "Call controls",
                micOn = true, onCall = true, callOtherDevices = 1,
            ),
        )
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent { KithMootTheme {
                RoomScreen(state, emptyMap(), null, {}, {}, {}, {}, {}, {}, {}, { roomLeft++ },
                    modifier = Modifier.fillMaxSize(), chat = { Text("Chat is still here") },
                    onLeaveCall = { left++; state = state.copy(onCall = false, mediaRunning = false, micOn = false) },
                    onJoinCall = { joined++; state = state.copy(onCall = true, mediaRunning = true) })
            } } }
            // Reading the chat on the call: the bar says so and carries Leave.
            ui.onNodeWithText("Leave").assertIsDisplayed()
            ui.onNodeWithText("Return").performClick()
            ui.onNodeWithContentDescription("Leave call").assertIsDisplayed().performClick()
            ui.onNodeWithText("Chat is still here").assertIsDisplayed()
            ui.onNodeWithText("Return").assertDoesNotExist()
            // Somebody else is still on it, so the banner offers to join again.
            ui.onNodeWithText("Join").assertIsDisplayed().performClick()
            ui.onNodeWithContentDescription("Leave call").assertIsDisplayed()
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val screenshot = instrumentation.uiAutomation.takeScreenshot()
            File(instrumentation.targetContext.getExternalFilesDir("ui-proof"), "leave-call-visible.png")
                .outputStream().use { screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            screenshot.recycle()
            ui.onAllNodesWithText("Chat").onFirst().performClick()
            ui.onNodeWithText("Leave").assertIsDisplayed().performClick()
            ui.runOnIdle { assertEquals(2, left); assertEquals(1, joined); assertEquals(0, roomLeft) }
        }
    }

}
