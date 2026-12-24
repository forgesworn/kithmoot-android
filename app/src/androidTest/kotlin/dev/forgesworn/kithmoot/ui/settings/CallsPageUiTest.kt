package dev.forgesworn.kithmoot.ui.settings

import android.Manifest
import android.media.AudioManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.forgesworn.kithmoot.media.CallAudioActivity
import dev.forgesworn.kithmoot.media.MICROPHONE_GATE_DEFAULT_DB
import dev.forgesworn.kithmoot.media.MicrophoneGateSettings
import dev.forgesworn.kithmoot.media.MicrophoneTestSample
import dev.forgesworn.kithmoot.ui.RoomState
import dev.forgesworn.kithmoot.ui.room.CallDock
import dev.forgesworn.kithmoot.ui.room.MicrophoneGateControls
import dev.forgesworn.kithmoot.ui.room.RoomScreen
import dev.forgesworn.kithmoot.ui.theme.KithMootTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The Calls page for a screen reader: its summary head, and its rows in the order the design gives. */
@RunWith(AndroidJUnit4::class)
class CallsPageUiTest {
    @get:Rule val compose = createComposeRule()

    private val view = CallPathWords.view(CallPathFacts(builtInRow = "Off", nowMs = 0))

    @Test fun fleetwingCanBeEnabledAndDisabled() {
        val enabled = mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                CallsPage(view, hideIpOnCalls = false, onHideIpOnCalls = {}, publicShown = true,
                    requireFleetwing = enabled.value, onRequireFleetwing = { enabled.value = it }, onOpen = {})
            }
        }
        for (expected in listOf(true, false)) {
            compose.onNodeWithText("Require Fleetwing for calls (experimental)")
                .assertHasClickAction().performSemanticsAction(SemanticsActions.OnClick)
            compose.runOnIdle { assertEquals(expected, enabled.value) }
        }
    }

    @Test fun speechPriorityDefaultsOnAndCanBeTurnedOff() {
        var selected: Boolean? = null
        compose.setContent {
            MaterialTheme {
                CallsPage(view, hideIpOnCalls = false, onHideIpOnCalls = {}, publicShown = true,
                    onPrioritiseSpeech = { selected = it }, onOpen = {})
            }
        }
        compose.onNodeWithText("Prioritise speech").assertHasClickAction().performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertEquals(false, selected) }
    }

    @Test fun summaryHeadIsAPoliteLiveRegionHeading() {
        compose.setContent { MaterialTheme { CallsPage(view, hideIpOnCalls = false, onHideIpOnCalls = {}, publicShown = true, onOpen = {}) } }
        compose.onNodeWithText("Direct only")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }

    @Test fun everyRowOpensItsPage() {
        val opened = mutableListOf<SettingsPage>()
        compose.setContent { MaterialTheme { CallsPage(view, hideIpOnCalls = false, onHideIpOnCalls = {}, publicShown = true, onOpen = { opened += it }) } }
        for ((title, page) in listOf("My microphone" to SettingsPage.MICROPHONE,
            "Call relay on this phone" to SettingsPage.CALL_RELAY, "Your Spry node" to SettingsPage.SPRY,
            "Relay server" to SettingsPage.RELAY_SERVER, "Public call relays" to SettingsPage.PUBLIC_RELAYS, "STUN settings" to SettingsPage.CALL_ADVANCED)) {
            compose.onNodeWithText(title).assertHasClickAction().performSemanticsAction(SemanticsActions.OnClick)
            compose.waitForIdle()
            assertEquals(page, opened.lastOrNull())
        }
        assertEquals(6, opened.size)
        assertEquals(1, compose.onAllNodesWithText("Hide my IP address on calls").fetchSemanticsNodes().size)
    }

    @Test fun microphoneCalibrationAppliesAThresholdThatCanBeResetAndAdjusted() {
        val settings = MicrophoneGateSettings.forDevice(InstrumentationRegistry.getInstrumentation().targetContext)
        val original = settings.thresholdDb.value
        val meter = flow {
            while (true) {
                emit(.001f)
                delay(60)
            }
        }
        try {
            settings.setThreshold(null)
            compose.setContent { MaterialTheme { MicrophoneGateControls(settings, .001f, meter) } }
            compose.onNodeWithText("Calibrate automatically").performClick()
            compose.onNodeWithText("Stay quiet for 3 seconds", substring = true).assertIsDisplayed()
            compose.waitUntil(timeoutMillis = 6_000) { settings.thresholdDb.value == -54 }
            compose.onNodeWithText("Threshold set to -54 dBFS.").assertIsDisplayed()
            compose.onNodeWithText("Reset to default").performClick()
            assertEquals(MICROPHONE_GATE_DEFAULT_DB, settings.thresholdDb.value)
            compose.onNodeWithContentDescription("Noise gate threshold")
                .performSemanticsAction(SemanticsActions.SetProgress) { it(-42f) }
            assertEquals(-42, settings.thresholdDb.value)
        } finally {
            settings.setThreshold(original)
        }
    }

    @Test fun micSetupOpensFromTheRoomAndFromTheCallControls() {
        val settings = MicrophoneGateSettings.forDevice(InstrumentationRegistry.getInstrumentation().targetContext)
        val original = settings.thresholdDb.value
        val room = mutableStateOf(RoomState(roomId = "01".repeat(32), name = "Mic setup fixture"))
        var micToggles = 0
        try {
            settings.setThreshold(-42)
            compose.setContent { KithMootTheme {
                Box(Modifier.width(320.dp)) {
                    RoomScreen(
                        state = room.value, videos = emptyMap(), eglBase = null,
                        onToggleMic = { micToggles++ }, onToggleAgentsMayHear = {}, onToggleCamera = {},
                        onSwitchCamera = {}, onToggleScreenShare = {}, onAddDevice = {},
                        onRotateInvitation = {}, onLeave = {}, chat = {}, microphoneGate = settings,
                    )
                }
            } }
            compose.onNodeWithText("Mic setup").assertIsDisplayed().performClick()
            compose.onNodeWithText("Calibrate automatically").assertIsDisplayed().assertIsEnabled()
            compose.onNodeWithText("Done").performClick()
            compose.runOnIdle { room.value = room.value.copy(onCall = true, mediaRunning = true, callViewRequest = 1) }
            compose.onNodeWithText("Mic setup").assertIsDisplayed().performClick()
            compose.onNodeWithText("Microphone & background noise").assertIsDisplayed()
            compose.onNodeWithText("Test microphone").performScrollTo().assertIsEnabled()
            compose.onNodeWithText("Reset to default").performClick()
            assertEquals(MICROPHONE_GATE_DEFAULT_DB, settings.thresholdDb.value)
            compose.onNodeWithContentDescription("Noise gate threshold")
                .performSemanticsAction(SemanticsActions.SetProgress) { it(-42f) }
            assertEquals(-42, settings.thresholdDb.value)
            compose.onNodeWithText("Done").performClick()
            compose.onNodeWithText("Chat").performClick()
            compose.onNodeWithText("Mic setup").assertIsDisplayed().performClick()
            compose.onNodeWithText("Done").performClick()
            compose.onNodeWithText("Return").assertIsDisplayed()
            compose.onNode(hasContentDescription("Leave call") and hasText("Leave")).assertIsDisplayed()
            compose.runOnIdle { room.value = RoomState(roomId = "04".repeat(32), name = "Second mic setup fixture") }
            compose.onNodeWithText("Mic setup").assertIsDisplayed().performClick()
            compose.onNodeWithText("-42 dBFS").assertIsDisplayed()
            compose.onNodeWithText("Done").performClick()
            assertEquals(0, micToggles)
        } finally {
            settings.setThreshold(original)
        }
    }

    @Test fun dockedMutedCallCalibratesWithItsPrivateMeterWithoutOpeningAnotherRecorder() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.RECORD_AUDIO)
        val settings = MicrophoneGateSettings.forDevice(context)
        val original = settings.thresholdDb.value
        val roomId = "02".repeat(32)
        val activity = MutableStateFlow(CallAudioActivity(roomId = roomId, privateMicrophone = MicrophoneTestSample(1, null)))
        val audio = context.getSystemService(AudioManager::class.java)
        var micToggles = 0
        try {
            settings.setThreshold(-42)
            compose.setContent {
                KithMootTheme {
                    CallDock(RoomState(roomId = roomId, name = "Muted fixture", onCall = true, micOn = true, micMuted = true),
                        onToggleMic = { micToggles++ }, onBack = {}, onLeave = {},
                        audioActivity = activity, microphoneGate = settings)
                }
            }
            compose.onNodeWithText("Mic setup").performClick()
            compose.onNodeWithText("Your call mic stays off on this phone.", substring = true).assertIsDisplayed()
            compose.onNodeWithText("Calibrate automatically").performClick()
            compose.onNodeWithText("Starting microphone…").assertIsDisplayed()
            compose.onNodeWithText("Cancel calibration").performClick()
            compose.onNodeWithText("Calibration cancelled.", substring = true).assertIsDisplayed()
            assertEquals(-42, settings.thresholdDb.value)
            compose.onNodeWithText("Calibrate automatically").performClick()
            assertEquals(0, audio.activeRecordingConfigurations.size)
            activity.value = activity.value.copy(privateMicrophone = MicrophoneTestSample(2, .001f))
            compose.waitUntil(timeoutMillis = 1_500) {
                compose.onAllNodesWithText("-60 dBFS").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("-60 dBFS").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Stay quiet for 3 seconds", substring = true).performScrollTo().assertIsDisplayed()
            for (sample in 3L..26L) {
                activity.value = activity.value.copy(privateMicrophone = MicrophoneTestSample(sample, .001f))
                Thread.sleep(75)
            }
            compose.waitUntil(timeoutMillis = 5_000) { settings.thresholdDb.value == -54 }
            compose.onNodeWithText("Threshold set to -54 dBFS.").performScrollTo().assertIsDisplayed()
            assertEquals(0, audio.activeRecordingConfigurations.size)
            compose.onNodeWithText("Done").performClick()
            assertEquals(0, micToggles)
        } finally {
            settings.setThreshold(original)
        }
    }

    @Test fun listeningOnlyCallStartsAndReleasesThePrivateRecorder() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.RECORD_AUDIO)
        val settings = MicrophoneGateSettings.forDevice(context)
        val room = RoomState(roomId = "03".repeat(32), name = "Listening fixture", onCall = true,
            mediaRunning = true, callViewRequest = 1)
        val audio = context.getSystemService(AudioManager::class.java)
        var micToggles = 0
        compose.setContent {
            KithMootTheme {
                RoomScreen(
                    state = room, videos = emptyMap(), eglBase = null,
                    onToggleMic = { micToggles++ }, onToggleAgentsMayHear = {}, onToggleCamera = {},
                    onSwitchCamera = {}, onToggleScreenShare = {}, onAddDevice = {}, onRotateInvitation = {},
                    onLeave = {}, chat = {}, microphoneGate = settings,
                )
            }
        }
        compose.onNodeWithText("Mic setup").performClick()
        assertEquals(0, audio.activeRecordingConfigurations.size)
        compose.onNodeWithText("Test microphone").performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 3_000) { audio.activeRecordingConfigurations.size == 1 }
        compose.onNodeWithText("Done").performClick()
        compose.waitUntil(timeoutMillis = 3_000) { audio.activeRecordingConfigurations.isEmpty() }
        assertEquals(0, micToggles)
    }
}
