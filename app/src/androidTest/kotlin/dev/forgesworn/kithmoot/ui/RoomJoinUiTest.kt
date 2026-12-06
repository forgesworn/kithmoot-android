package dev.forgesworn.kithmoot.ui

import android.Manifest
import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import dev.forgesworn.kithmoot.KithMootApplication
import dev.forgesworn.kithmoot.MainActivity
import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.media.CallRelayConfig
import dev.forgesworn.kithmoot.media.CallRelayStore
import dev.forgesworn.kithmoot.notifications.IncomingCallActionReceiver
import dev.forgesworn.kithmoot.projects.ProjectTestRelay
import dev.forgesworn.kithmoot.protocol.deriveRoom
import dev.forgesworn.kithmoot.protocol.encodeJoinUrl
import dev.forgesworn.kithmoot.session.ChatMessage
import dev.forgesworn.kithmoot.session.PrimaryIdentity
import dev.forgesworn.kithmoot.storage.SavedConversation
import dev.forgesworn.kithmoot.storage.SavedRoom
import dev.forgesworn.kithmoot.ui.theme.KithMootTheme
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class RoomJoinUiTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun connectingSavedConversationKeepsHeaderAndHistoryInsideSystemBars() {
        val now = epochSeconds()
        val participant = "02".repeat(32)
        val messages = (1..30).map { number ->
            ChatMessage(number.toString().padStart(64, '0'), participant, participant, "Saved message $number", now + number, "Fixture")
        }
        val saved = OfflineRoomView("01".repeat(32), "Saved room", participant, null, 0, now + 300, SavedConversation(messages))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            var safeTop = 0
            var safeBottom = 0
            var windowHeight = 0
            scenario.onActivity { activity ->
                val model = ViewModelProvider(activity)[RoomViewModel::class.java]
                activity.setContent {
                    KithMootTheme { SavedConversationScreen(saved, model, StartState(busy = true), Modifier) }
                }
            }
            ui.waitForIdle()
            scenario.onActivity { activity ->
                val decor = activity.window.decorView
                val insets = requireNotNull(ViewCompat.getRootWindowInsets(decor))
                    .getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                safeTop = insets.top
                safeBottom = insets.bottom
                windowHeight = decor.height
            }
            assertTrue("Expected visible status and navigation bars", safeTop > 0 && safeBottom > 0)
            val back = ui.onNodeWithText("Back").fetchSemanticsNode().boundsInWindow
            val history = ui.onNode(hasScrollAction()).fetchSemanticsNode().boundsInWindow
            assertTrue("Back must be below the status bar: $back, top $safeTop", back.top >= safeTop)
            assertTrue("History must end above navigation: $history, bottom $safeBottom",
                history.bottom <= windowHeight - safeBottom)
        }
    }

    @Test fun unavailableAnswerReleasesTheNextNotificationAndValidAnswerShowsTheCall() {
        assumeTrue("Requires a synthetic emulator", Build.HARDWARE in setOf("ranchu", "goldfish"))
        val app = ApplicationProvider.getApplicationContext<KithMootApplication>()
        assumeTrue("Use a clean synthetic install", app.savedRooms.list().isEmpty() && app.accounts.load() == null)
        InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.RECORD_AUDIO)
        val callRelay = CallRelayStore(app)
        val previous = callRelay.read()
        ProjectTestRelay().use { relay ->
            val secret = Entropy.bytes(32)
            val room = deriveRoom(secret)
            val now = epochSeconds()
            val member = PrimaryIdentity.create(room.roomId, now + 3600, now)
            val relays = listOf(relay.url)
            val saved = SavedRoom.create(secret, member, encodeJoinUrl("https://fixture.invalid/j/", secret, relays), relays,
                "Answer fixture", now, null, null)
            try {
                // Exercise the call UI without depending on the public TURN login.
                callRelay.save(CallRelayConfig.parse("turn:127.0.0.1:3478", "fixture", "fixture"))
                app.savedRooms.save(saved)
                val missing = IncomingCallActionReceiver.answerIntent(app, "00".repeat(32), "Missing fixture", "01".repeat(16))
                ActivityScenario.launch<MainActivity>(missing).use { scenario ->
                    lateinit var model: RoomViewModel
                    scenario.onActivity { model = ViewModelProvider(it)[RoomViewModel::class.java] }
                    ui.waitUntil(10_000) {
                        ui.onAllNodesWithText("Couldn’t open the room to answer.", substring = true).fetchSemanticsNodes().isNotEmpty()
                    }
                    fun answer(callId: String, state: String) {
                        val started = SystemClock.elapsedRealtime()
                        scenario.onActivity { activity ->
                            activity.startActivity(IncomingCallActionReceiver.answerIntent(app, saved.id, saved.name, callId))
                        }
                        ui.waitUntil(15_000) {
                            model.room.value.onCall && model.room.value.roomId == saved.id &&
                                ui.onAllNodesWithContentDescription("Leave call").fetchSemanticsNodes().isNotEmpty()
                        }
                        android.util.Log.i("RoomJoinUiTest", "$state answer to call controls: ${SystemClock.elapsedRealtime() - started}ms")
                    }
                    answer("02".repeat(16), "Closed room")
                    ui.onNodeWithContentDescription("Leave call").performClick()
                    ui.waitUntil(10_000) { !model.room.value.onCall && !model.room.value.callChanging }
                    assertTrue("Room was kept open", model.stage.value == Stage.ROOM && model.room.value.roomId == saved.id)
                    answer("03".repeat(16), "Open room")
                    ui.onNodeWithContentDescription("Leave call").performClick()
                }
            } finally {
                app.savedRooms.forget(saved.id)
                callRelay.save(previous)
            }
        }
    }
}
