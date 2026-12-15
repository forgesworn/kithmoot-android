package dev.forgesworn.kithmoot.ui.settings

import android.content.ClipboardManager
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dev.forgesworn.kithmoot.MainActivity
import dev.forgesworn.kithmoot.ui.DeliveryWords
import dev.forgesworn.kithmoot.ui.RoomState
import dev.forgesworn.kithmoot.ui.StartState
import dev.forgesworn.kithmoot.ui.room.RoomScreen
import dev.forgesworn.kithmoot.ui.start.AccountActions
import dev.forgesworn.kithmoot.ui.start.AccountRoomActions
import dev.forgesworn.kithmoot.ui.start.AccountSettingsActions
import dev.forgesworn.kithmoot.ui.start.SettingsScreen
import dev.forgesworn.kithmoot.ui.theme.KithMootTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class PrivacyDialUiTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val dial = "Explore privacy levels"
    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("privacyScreenshots") != "true") return
        val file = java.io.File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "privacy-$name.png")
        val image = ui.onRoot().captureToImage().asAndroidBitmap()
        file.outputStream().use { image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun select(level: Int) {
        ui.onNodeWithContentDescription(dial).performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(level.toFloat()) }
    }

    @Test fun deviceDragPreviewsWithoutChangingSettingsAndKeepsYourPlaceAfterOpeningCalls() {
        var page by mutableStateOf(SettingsPage.PRIVACY)
        var state by mutableStateOf(StartState(publicProfiles = true, sendDeliveryReceipts = true))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent {
                KithMootTheme {
                    SettingsScreen(state, AccountActions.None, AccountSettingsActions(), AccountRoomActions(),
                        emptyList(), { false }, {}, page, { page = it }, {},
                        onPublicProfiles = { state = state.copy(publicProfiles = it) },
                        onSendDeliveryReceipts = { state = state.copy(sendDeliveryReceipts = it) })
                }
            } }
            ui.waitUntil(15_000) { ui.onAllNodesWithContentDescription(dial).fetchSemanticsNodes().isNotEmpty() }
            val knob = ui.onNodeWithContentDescription(dial)
            capture("device")
            knob.performScrollTo().performTouchInput {
                for (level in 1..11) {
                    val angle = Math.toRadians(140.0 + (level - 1) * 28)
                    val point = center + Offset(cos(angle).toFloat(), sin(angle).toFloat()) * (width * .35f)
                    if (level == 1) down(point) else moveTo(point, 40L)
                }
                up()
            }
            ui.onNodeWithText("Level 11 · In development").assertIsDisplayed()
            ui.onNodeWithText("Current level 1 of 11").assertIsDisplayed()
            assertTrue(state.publicProfiles && state.sendDeliveryReceipts)
            capture("eleven")
            knob.performTouchInput { click(Offset(width * .5f, height * .1f)) }
            ui.onNodeWithText("Level 6 · Plan ahead").assertIsDisplayed()
            select(3)
            ui.onNodeWithText(DeliveryWords.SETTING_LABEL).performScrollTo().performClick()
            ui.onNodeWithText("Level 3 · Configured ahead").performScrollTo().assertIsDisplayed()
            assertFalse(state.sendDeliveryReceipts)
            ui.onNodeWithText("Go to level 2").performScrollTo().performClick()
            ui.onNodeWithText("Show other people’s profile names and pictures").performScrollTo().performClick()
            ui.onNodeWithText("Current level 3 of 11").performScrollTo().assertIsDisplayed()
            select(7)
            ui.onNodeWithText("Review call relays").performScrollTo().performClick()
            ui.onNodeWithText("Relay server").performScrollTo().assertIsDisplayed()
            ui.onNodeWithContentDescription("Back").performClick()
            ui.waitUntil(15_000) { ui.onAllNodesWithContentDescription(dial).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("Choose a call relay you trust").performScrollTo().assertIsDisplayed()
        }
    }

    @Test fun roomDialCopiesExactlyThePreviewAndCanConfigureDeliveryAheadWithLargeText() {
        val state = RoomState(roomId = "3c".repeat(32), selfParticipant = "03".repeat(32), name = "Private test room")
        var receipts by mutableStateOf(true)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent {
                KithMootTheme(textScale = 1.5f) {
                    RoomScreen(state, emptyMap(), null, {}, {}, {}, {}, {}, {}, {}, {},
                        modifier = Modifier.fillMaxSize(), chat = { Text("Chat") },
                        sendDeliveryReceipts = receipts, onSendDeliveryReceipts = { receipts = it })
                }
            } }
            capture("room-button")
            ui.onNodeWithContentDescription("Room privacy level 1 of 11").assertIsDisplayed().performClick()
            select(3)
            ui.onNodeWithText(DeliveryWords.SETTING_LABEL).performScrollTo().performClick()
            ui.onNodeWithText("Level 3 · Configured ahead").performScrollTo().assertIsDisplayed()
            assertFalse(receipts)
            capture("room-ahead")
            ui.onNodeWithText("Copy AI prompt").performScrollTo().performClick()
            ui.onNodeWithText("Copied. Paste into your AI", substring = true).performScrollTo().assertIsDisplayed()
            capture("room-copied")
            var prompt = ""
            scenario.onActivity { activity ->
                prompt = activity.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString()
            }
            assertTrue(prompt.contains("room privacy · level 3"))
            assertFalse(prompt.contains(state.name))
            ui.onNodeWithText("Preview prompt").performScrollTo().performClick()
            ui.onNodeWithText(prompt).assertExists()
            select(11)
            ui.onNodeWithText(prompt).assertDoesNotExist()
            ui.onNodeWithText("Copied. Paste into your AI", substring = true).assertDoesNotExist()
            ui.onNodeWithText("Current level 1 of 11").performScrollTo().assertIsDisplayed()
            assertEquals(false, receipts)
        }
    }

    @Test fun keeperRoomSaysWhoDecidesWhoJoinsWithNoButtonThatLeadsNowhere() {
        val room = RoomState(roomId = "3c".repeat(32), selfParticipant = "03".repeat(32), name = "Keeper room",
            joinUrl = "https://kithmoot.example/j/#room", roomKeeper = "04".repeat(32))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent {
                KithMootTheme {
                    RoomScreen(room, emptyMap(), null, {}, {}, {}, {}, {}, {}, {}, {},
                        modifier = Modifier.fillMaxSize(), chat = { Text("Chat") })
                }
            } }
            ui.onNodeWithContentDescription("Room privacy level 1 of 11").performClick()
            select(2)
            ui.onNodeWithText("Anyone with the link can join. This room’s keeper lets them in.").performScrollTo().assertIsDisplayed()
            ui.onNodeWithText("Only whoever runs this room’s keeper can change who can join.").performScrollTo().assertIsDisplayed()
            ui.onNodeWithText("Review invitations").assertDoesNotExist()
            capture("room-keeper-level2")
            select(5)
            ui.onNodeWithText("Only whoever runs this room’s keeper can choose shared storage", substring = true).performScrollTo().assertIsDisplayed()
            ui.onNodeWithText("Review room storage").assertDoesNotExist()
        }
    }

    @Test fun roomMakerWithoutANodeIsTakenToTheSettingsThatFixEachStep() {
        val room = RoomState(roomId = "3d".repeat(32), selfParticipant = "05".repeat(32), name = "Our room",
            joinUrl = "https://kithmoot.example/j/#room", roomMaker = true)
        val opened = mutableListOf<SettingsPage>()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent {
                KithMootTheme {
                    RoomScreen(room, emptyMap(), null, {}, {}, {}, {}, {}, {}, {}, {},
                        modifier = Modifier.fillMaxSize(), chat = { Text("Chat") }, onOpenSettings = { opened += it })
                }
            } }
            ui.onNodeWithContentDescription("Room privacy level 1 of 11").performClick()
            select(2)
            ui.onNodeWithText("To approve everyone who joins, pair your KithMoot node, then move this room to it.").performScrollTo().assertIsDisplayed()
            ui.onNodeWithText("Pair your node").performScrollTo().performClick()
            select(7)
            ui.onNodeWithText("Review call relays").performScrollTo().performClick()
            ui.runOnIdle { assertEquals(listOf(SettingsPage.NODE, SettingsPage.CALLS), opened) }
        }
    }
}
