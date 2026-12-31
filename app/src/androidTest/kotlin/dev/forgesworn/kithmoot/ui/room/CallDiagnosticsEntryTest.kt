package dev.forgesworn.kithmoot.ui.room

import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import dev.forgesworn.kithmoot.KithMootApplication
import dev.forgesworn.kithmoot.MainActivity
import dev.forgesworn.kithmoot.media.CallRelayConfig
import dev.forgesworn.kithmoot.media.CallRelayStore
import dev.forgesworn.kithmoot.projects.ProjectTestRelay
import dev.forgesworn.kithmoot.storage.RecoveryUi
import dev.forgesworn.kithmoot.ui.DiagnosticSymptom
import dev.forgesworn.kithmoot.ui.RoomState
import dev.forgesworn.kithmoot.ui.RoomViewModel
import dev.forgesworn.kithmoot.ui.Stage
import dev.forgesworn.kithmoot.ui.theme.KithMootTheme
import java.net.DatagramSocket
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class CallDiagnosticsEntryTest {
    @get:Rule val compose = createComposeRule()

    @Test fun thePublicRelayActionNeedsAnEligibleRoomAndAStalledCall() {
        var state by mutableStateOf(RoomState(onCall = true, mediaConnections = mapOf("peer" to "failed")))
        var eligible by mutableStateOf(false)
        var leaves = 0
        compose.setContent {
            KithMootTheme {
                Column {
                    CallStatusNotices(state, {}, null, onLeaveToChooseRelay = if (eligible) ({ leaves++ }) else null)
                }
            }
        }
        val action = compose.onNodeWithText("Leave call and choose a public relay")
        action.assertDoesNotExist()
        compose.runOnIdle { eligible = true }
        action.assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(1, leaves)
            state = state.copy(callHasRelay = true)
        }
        action.assertDoesNotExist()
    }

    @Test fun showCameraAnywayIsVisibleOnlyWhileProtectingLiveSpeech() {
        var state by mutableStateOf(RoomState(onCall = true, mediaRunning = true, micOn = true, cameraOn = true,
            speechPause = dev.forgesworn.kithmoot.media.SpeechPause.CONNECTION,
            selfParticipant = "self", speechPauseRecipients = listOf("self")))
        var overrides = 0
        compose.setContent {
            KithMootTheme {
                Column { CallStatusNotices(state, {}, null) { overrides++ } }
            }
        }
        compose.onNodeWithText("Camera paused for your other device because audio packets were lost.", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Retrying at low quality", substring = true).assertIsDisplayed()
        val show = compose.onNodeWithText("Show camera anyway")
        show.assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, overrides); state = state.copy(micMuted = true) }
        show.assertDoesNotExist()
        compose.runOnIdle { state = state.copy(micMuted = false, cameraOn = false) }
        show.assertDoesNotExist()
    }

    @Test fun diagnosticsRemainsAvailableWhenAStalledCallFails() {
        var state by mutableStateOf(RoomState(
            onCall = true, callHasRelay = true, mediaRunning = true, listeningHere = true,
            mediaConnections = mapOf("peer" to "checking"), mediaStuck = setOf("peer"),
        ))
        var starts = 0
        compose.setContent {
            KithMootTheme {
                Column { CallStatusNotices(state, onUseHere = {}, onDiagnostics = { starts++ }) }
            }
        }
        val run = compose.onNodeWithText("Run diagnostics")
        run.assertIsDisplayed()
        compose.runOnIdle {
            state = state.copy(mediaConnections = mapOf("peer" to "failed"), mediaStuck = emptySet())
        }
        run.assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(1, starts)
            state = state.copy(mediaConnections = mapOf("peer" to "connected"))
        }
        run.assertDoesNotExist()
    }
}

class JoinedCallDiagnosticsRecoveryTest {
    @Test fun relaySettingsReopensTheSameDiagnosticAfterLeavingAJoinedCall() {
        assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish"))
        val ui = RecoveryUi(declineBackgroundBatteryAsk = true)
        val store = CallRelayStore(ApplicationProvider.getApplicationContext<KithMootApplication>())
        val previousRelay = store.read()
        ProjectTestRelay().use { signalling ->
            // This socket never replies to TURN requests.
            DatagramSocket(0).use { noTurn ->
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    lateinit var model: RoomViewModel
                    scenario.onActivity { model = ViewModelProvider(it)[RoomViewModel::class.java] }
                    ui.home()
                    val previousRelays = model.start.value.relays
                    val previousHideIp = model.start.value.hideIpOnCalls
                    var roomId: String? = null
                    try {
                        store.save(CallRelayConfig.parse("turn:127.0.0.1:${noTurn.localPort}", "test", "test"))
                        scenario.onActivity {
                            model.onRelaysChanged(signalling.url)
                            model.setHideIpOnCalls(true)
                            model.onRoomNameChanged("Relay recovery")
                            model.startRoom()
                        }
                        ui.room()
                        roomId = model.room.value.roomId
                        ui.click("Start call")
                        ui.await("the microphone prompt") { ui.hasText("Microphone") }
                        ui.click("Not now")
                        ui.await("the original call is joined with the microphone off") {
                            model.room.value.onCall && !model.room.value.micOn
                        }
                        scenario.onActivity { model.launchDiagnostics(DiagnosticSymptom.CALL) }
                        ui.await("the call relay failed") {
                            ui.hasText("This phone couldn’t get a connection from the configured call relay.")
                        }
                        ui.click("Leave call and open relay settings")
                        ui.await("relay settings after leaving the call") {
                            model.stage.value == Stage.START && !model.room.value.onCall &&
                                ui.hasText("Return to diagnostics")
                        }
                        ui.click("Remove…")
                        ui.click("Remove")
                        ui.await("the broken relay was removed") { store.read() == null }
                        ui.click("Return to diagnostics")
                        ui.await("fresh result for the same room and relay step", timeoutMs = 90_000) {
                            model.stage.value == Stage.ROOM && model.room.value.roomId == roomId &&
                                !model.room.value.onCall && model.start.value.hideIpOnCalls &&
                                ui.hasText("Call relay") &&
                                ui.hasText("This room needs a call relay, and its relay login is unavailable.")
                        }
                    } finally {
                        ui.await("room opening settled") { !model.start.value.busy }
                        scenario.onActivity {
                            model.closeDiagnostics()
                            if (model.stage.value == Stage.ROOM) model.leave()
                        }
                        ui.await("room closed") { model.stage.value == Stage.START && !model.start.value.busy }
                        store.save(previousRelay)
                        scenario.onActivity {
                            roomId?.let(model::forgetRoom)
                            model.onRelaysChanged(previousRelays)
                            model.setHideIpOnCalls(previousHideIp)
                        }
                    }
                }
            }
        }
    }
}
