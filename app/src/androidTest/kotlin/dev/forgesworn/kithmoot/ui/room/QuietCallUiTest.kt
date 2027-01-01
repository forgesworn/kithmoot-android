package dev.forgesworn.kithmoot.ui.room

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import dev.forgesworn.kithmoot.MainActivity
import dev.forgesworn.kithmoot.protocol.CallStudioMixScope
import dev.forgesworn.kithmoot.protocol.RecordingView
import dev.forgesworn.kithmoot.session.BroadcastGuestNotice
import dev.forgesworn.kithmoot.session.BroadcastProducerNotice
import dev.forgesworn.kithmoot.session.RecordingWarning
import dev.forgesworn.kithmoot.session.Roles
import dev.forgesworn.kithmoot.session.RoomMix
import dev.forgesworn.kithmoot.ui.BroadcastOutputState
import dev.forgesworn.kithmoot.ui.RoomState
import dev.forgesworn.kithmoot.ui.theme.KithMootTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Exercise the whole room so an empty notice container cannot still shrink the video. */
class QuietCallUiTest {
    @get:Rule val ui = createEmptyComposeRule()

    private val host = "11".repeat(32)
    private val guest = "22".repeat(32)
    private val mix = RoomMix(CallStudioMixScope("call", 1L, false, 0L), emptyMap(), emptySet())
    private val received = "Fleetwing · Received signed media"
    private val waiting = "Fleetwing · Waiting for signed media"
    private var room by mutableStateOf(RoomState(
        roomId = "call", selfParticipant = host, selfDevice = "phone", onCall = true, micOn = true,
        tiles = listOf(
            ParticipantTile(host, true, 1, emptyList(), "phone", true, name = "Alex"),
            ParticipantTile(guest, false, 1, listOf(TileTrack("laptop", "camera", Roles.CAMERA)), "laptop", false, name = "Rowan"),
        ),
    ))
    private var handUp = false
    private var locked by mutableStateOf(false)

    private fun onCall(showVideo: Boolean = true, check: () -> Unit) {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    KithMootTheme {
                        RoomScreen(room, emptyMap(), null, {}, {}, {}, {}, {}, {}, {}, {},
                            modifier = Modifier.fillMaxSize(), chat = { Text("Chat") }, onRaiseHand = { handUp = it },
                            lockedCallOnly = locked)
                    }
                }
            }
            if (showVideo) ui.onNodeWithText("Return").performClick()
            check()
        }
    }

    private fun more() = ui.onNodeWithContentDescription("More call options").performClick()
    private fun stage() = ui.onNodeWithTag("call-video-stage").assertIsDisplayed().fetchSemanticsNode().boundsInRoot

    @Test fun smallestGalleryCardKeepsTheNameWhenMutedAndSilenced() {
        val peer = room.tiles.last().copy(name = "Rowan Bailey")
        var tile by mutableStateOf(peer.copy(micMuted = true, callVolume = 0f))
        var speakers by mutableStateOf(emptySet<String>())
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent { KithMootTheme {
                Box(Modifier.fillMaxSize()) {
                    CallTile(tile, CallItem(guest), CallTileContext(
                        emptyMap(), null, emptyMap(), emptyMap(), false, "phone", speakers,
                        emptyMap(), showAudio = true,
                    ), cardSize = DpSize(FITTED_GALLERY_MIN_CARD_WIDTH.dp, 180.dp), galleryCamera = true)
                }
            } } }
            val name = ui.onNodeWithText("Rowan Bailey", useUnmergedTree = true)
            fun checkName() = name.assertIsDisplayed().assertWidthIsAtLeast(36.dp)
            checkName()
            for (label in listOf("Muted", "Silenced for you")) {
                ui.onNodeWithContentDescription(label, useUnmergedTree = true).assertIsDisplayed()
            }
            ui.runOnIdle { tile = peer }
            val before = checkName().fetchSemanticsNode().boundsInRoot
            ui.runOnIdle { speakers = setOf(guest) }
            assertEquals(before, checkName().fetchSemanticsNode().boundsInRoot)
        }
    }

    @Test fun longScreenShareNameLeavesRoomForBothStatusIcons() {
        val share = TileTrack("laptop", "slides", Roles.SCREEN)
        val peer = room.tiles.last().copy(name = "Rowan Bailey with a long display name",
            videos = listOf(share), micMuted = true, callVolume = 0f)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent { KithMootTheme {
                Box(Modifier.fillMaxSize()) {
                    CallTile(peer, CallItem(guest, share), CallTileContext(
                        emptyMap(), null, emptyMap(), emptyMap(), false, "phone", emptySet(),
                        emptyMap(), showAudio = true,
                    ), cardSize = DpSize(168.dp, 180.dp), showExpand = false)
                }
            } } }
            ui.onNodeWithText("Rowan Bailey", substring = true, useUnmergedTree = true).assertIsDisplayed()
            for (label in listOf("Muted", "Silenced for you")) {
                ui.onNodeWithContentDescription(label, useUnmergedTree = true)
                    .assertIsDisplayed().assertWidthIsAtLeast(15.dp)
            }
        }
    }

    @Test fun hostingAndSigningDoNotCoverOrShrinkThePictures() = onCall {
        val ordinary = stage()
        for (notice in listOf(waiting, received)) {
            ui.runOnIdle { room = room.copy(meetingModerator = true, roomMix = mix, fleetwingNotice = notice) }
            for (label in listOf("Moderation", "Mixer", notice)) ui.onNodeWithText(label).assertDoesNotExist()
            assertEquals(ordinary, stage())
            ui.onNodeWithTag("call-floating-picture").assertIsDisplayed()
        }
        more()
        ui.onNodeWithText("Run as a meeting…").assertExists()
        ui.onNodeWithText("Mixer").performScrollTo().performClick()
        ui.onNodeWithText("You can view the shared mix.", substring = true).assertIsDisplayed()
    }

    @Test fun signedMediaStatusIsAvailableOnDemandAndUpdatesWhileOpen() = onCall {
        ui.runOnIdle { room = room.copy(fleetwingNotice = waiting) }
        ui.onNodeWithText(waiting).assertDoesNotExist()
        more()
        ui.onNodeWithText("Run as a meeting…").assertDoesNotExist()
        ui.onNodeWithText("Mixer").assertDoesNotExist()
        ui.onNodeWithText("Connection details…").performScrollTo().performClick()
        ui.onNodeWithText(waiting).performScrollTo().assertIsDisplayed()
        ui.runOnIdle { room = room.copy(fleetwingNotice = received) }
        ui.onNodeWithText(received).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("At least one incoming frame passed verification.", substring = true).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText(waiting).assertDoesNotExist()
        ui.onNodeWithText("Close").performScrollTo().performClick()
        ui.onNodeWithText(received).assertDoesNotExist()
    }

    @Test fun activeMeetingsStillLetModeratorsManageAndListenersRaiseTheirHands() = onCall {
        ui.runOnIdle { room = room.copy(meetingOn = true, delegatedStageRole = true) }
        ui.onNodeWithText("Moderation").assertIsDisplayed()
        ui.runOnIdle { room = room.copy(delegatedStageRole = false, meetingSpeaker = false) }
        ui.onNodeWithText("Moderation").assertDoesNotExist()
        ui.onNodeWithText("Raise your hand").assertIsDisplayed().performClick()
        ui.runOnIdle { assertEquals(true, handUp) }
    }

    @Test fun recordingAndLiveBroadcastControlsRemainProminent() = onCall {
        ui.runOnIdle {
            room = room.copy(recordingWarnings = listOf(RecordingWarning(RecordingView.On("notice", 1000L), null)))
        }
        ui.onNodeWithText("is being recorded", substring = true).assertIsDisplayed()
        ui.runOnIdle {
            room = room.copy(recordingWarnings = emptyList(), broadcastOutput = BroadcastOutputState.SENDING, roomMix = mix)
        }
        ui.onNodeWithText("Mixer").assertIsDisplayed().performClick()
        ui.onNodeWithText("Stop sending").performScrollTo().assertIsDisplayed()
    }

    @Test fun producersCanReviewBroadcastConsentInOneTap() = onCall {
        ui.runOnIdle {
            room = room.copy(roomMix = mix, canProduceBroadcast = true, broadcastProducerNotice = BroadcastProducerNotice("offer", 1))
        }
        ui.onNodeWithText("Mixer").assertIsDisplayed().performClick()
        ui.onNodeWithText("1 device has allowed its media").performScrollTo().assertIsDisplayed()
    }

    @Test fun failedMixAndBroadcastStillHaveAnImmediateShortcut() = onCall {
        ui.runOnIdle { room = room.copy(roomMix = mix, mixError = "Could not save") }
        ui.onNodeWithText("Mixer").assertIsDisplayed()
        val error = "Broadcast stopped unexpectedly"
        ui.runOnIdle { room = room.copy(mixError = null, broadcastError = error) }
        ui.onNodeWithText("Mixer").assertIsDisplayed().performClick()
        ui.onNodeWithText(error).performScrollTo().assertIsDisplayed()
    }

    @Test fun chatStillHasShortcutsWhileTheCallIsDocked() = onCall(showVideo = false) {
        ui.runOnIdle { room = room.copy(meetingModerator = true, roomMix = mix) }
        for (label in listOf("Return", "Moderation", "Mixer")) ui.onNodeWithText(label).assertIsDisplayed()
    }

    @Test fun lockingHidesOpenConnectionDetailsAndCallShortcuts() = onCall {
        ui.runOnIdle { room = room.copy(meetingModerator = true, roomMix = mix, fleetwingNotice = received) }
        more()
        ui.onNodeWithText("Connection details…").performScrollTo().performClick()
        ui.onNodeWithText(received).performScrollTo().assertIsDisplayed()
        ui.runOnIdle { locked = true }
        for (label in listOf(received, "Moderation", "Mixer", "Run as a meeting…", "Connection details…")) {
            ui.onNodeWithText(label).assertDoesNotExist()
        }
        ui.runOnIdle { locked = false }
        ui.onNodeWithText(received).assertDoesNotExist()
        more()
        ui.onNodeWithText("Run as a meeting…").performScrollTo().performClick()
        ui.onNodeWithText("Moderation").performScrollTo().assertIsDisplayed()
    }

    @Test fun mediaFailuresAndBroadcastRequestsStayVisibleWithoutOpeningMore() = onCall {
        val failure = "Some devices cannot exchange media yet. If this continues, update KithMoot on those devices to use signed media."
        ui.runOnIdle {
            room = room.copy(fleetwingNotice = failure, broadcastNotice = BroadcastGuestNotice(
                "offer", guest, "https://example.org/", audioOnly = false, live = false, choice = BroadcastGuestNotice.Choice.ASK,
            ))
        }
        ui.onNodeWithText(failure).assertIsDisplayed()
        ui.onNodeWithText("Broadcast request for YouTube").assertIsDisplayed()
    }
}
