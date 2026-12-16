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
        // A dialog is a window of its own, over the screen's: the whole screen shows both.
        val image = if (ui.onAllNodes(androidx.compose.ui.test.isRoot()).fetchSemanticsNodes().size > 1) {
            ui.waitForIdle(); InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        } else ui.onAllNodes(androidx.compose.ui.test.isRoot())[0].captureToImage().asAndroidBitmap()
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

    @Test fun aKeeperRoomAdminTurnsAskingOnWithTheSwitchAndWaitsForTheKeeper() {
        val off = dev.forgesworn.kithmoot.protocol.AskFirstState(on = false, can = true, version = 0)
        var room by mutableStateOf(RoomState(roomId = "3e".repeat(32), selfParticipant = "03".repeat(32), name = "Keeper room",
            joinUrl = "https://kithmoot.example/j/#room", roomKeeper = "04".repeat(32), askFirst = KeeperAskFirst(off, admin = true)))
        val asked = mutableListOf<Boolean>()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent {
                KithMootTheme {
                    RoomScreen(room, emptyMap(), null, {}, {}, {}, {}, {}, {}, {}, {},
                        modifier = Modifier.fillMaxSize(), chat = { Text("Chat") }, onAskFirst = { asked += it })
                }
            } }
            ui.onNodeWithContentDescription("Room privacy level 1 of 11").performClick()
            select(2)
            ui.onNodeWithText("Turn it on to approve everyone who joins.").performScrollTo().assertIsDisplayed()
            capture("ask-first-admin-off")
            // The first turn on says what changes, and nothing is asked until it is confirmed.
            ui.onNodeWithText(ASK_FIRST_LABEL).performScrollTo().performClick()
            ui.onNodeWithText(dev.forgesworn.kithmoot.ui.room.ASK_FIRST_CONFIRM_TEXT).assertIsDisplayed()
            capture("ask-first-confirm")
            ui.onNodeWithText("Cancel").performClick()
            assertTrue(asked.isEmpty())
            ui.onNodeWithText(ASK_FIRST_LABEL).performScrollTo().performClick()
            ui.onNodeWithText("Ask first").performClick()
            assertEquals(listOf(true), asked)
            // The app shows the request waiting until the keeper's signed state says so.
            room = room.copy(askFirst = KeeperAskFirst(off, admin = true, pendingTo = true))
            ui.onNodeWithText(WAITING_FOR_KEEPER).performScrollTo().assertIsDisplayed()
            capture("ask-first-admin-pending")
            room = room.copy(askFirst = KeeperAskFirst(off.copy(on = true, version = 7), admin = true))
            ui.onNodeWithText("Joining needs approval. This room’s keeper asks its admins about everyone new.").performScrollTo().assertIsDisplayed()
            ui.onNodeWithText("Level 2 · Configured").assertIsDisplayed()
            capture("ask-first-admin-on")
            // Off is a plain switch-off, with nothing to confirm.
            ui.onNodeWithText(ASK_FIRST_LABEL).performScrollTo().performClick()
            assertEquals(listOf(true, false), asked)
        }
    }

    @Test fun aBrowserRoomMakerTurnsAskingOnInPlaceAndOffAgain() {
        var room by mutableStateOf(RoomState(roomId = "3a".repeat(32), selfParticipant = "03".repeat(32), name = "Browser room",
            joinUrl = "https://kithmoot.example/j/#room", roomMaker = true, linkDoor = RoomDoor.WALK_IN,
            browserAskFirst = BrowserAskFirst(maker = true, knocks = false)))
        val asked = mutableListOf<Boolean>()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent {
                KithMootTheme {
                    RoomScreen(room, emptyMap(), null, {}, {}, {}, {}, {}, {}, {}, {},
                        modifier = Modifier.fillMaxSize(), chat = { Text("Chat") }, onAskFirst = { asked += it })
                }
            } }
            ui.onNodeWithContentDescription("Room privacy level", substring = true).performClick()
            select(2)
            ui.onNodeWithText("Anyone with the link can join without asking.").performScrollTo().assertIsDisplayed()
            ui.onNodeWithText("Turn it on to approve everyone who joins.").performScrollTo().assertIsDisplayed()
            capture("room-switch-off")
            // The first turn on says what changes, and nothing changes until it is confirmed.
            ui.onNodeWithText(ASK_FIRST_LABEL).performScrollTo().performClick()
            // The web's words: only the maker's devices let people in.
            ui.onNodeWithText(dev.forgesworn.kithmoot.ui.room.ASK_FIRST_MAKER_CONFIRM_TEXT).assertIsDisplayed()
            capture("room-switch-confirm")
            ui.onNodeWithText("Ask first").performClick()
            assertEquals(listOf(true), asked)
            room = room.copy(browserAskFirst = BrowserAskFirst(maker = true, knocks = false, pendingTo = true))
            ui.onNodeWithText(CHANGING).performScrollTo().assertIsDisplayed()
            capture("room-switch-pending")
            room = room.copy(ownerApprovedAccess = true, linkDoor = RoomDoor.OWNER,
                browserAskFirst = BrowserAskFirst(maker = true, knocks = true, on = true))
            ui.onNodeWithText("Joining needs your approval. Only this phone can let people in.").performScrollTo().assertIsDisplayed()
            capture("room-switch-on")
            // Off again is a plain switch-off, with nothing to confirm.
            ui.onNodeWithText(ASK_FIRST_LABEL).performScrollTo().performClick()
            assertEquals(listOf(true, false), asked)
        }
    }

    @Test fun aBrowserRoomMakerMidRecordingIsToldWhyBeforeAnythingChanges() {
        var room by mutableStateOf(RoomState(roomId = "3c".repeat(32), selfParticipant = "03".repeat(32), name = "Browser room",
            joinUrl = "https://kithmoot.example/j/#room", roomMaker = true, linkDoor = RoomDoor.WALK_IN,
            recording = dev.forgesworn.kithmoot.protocol.RecordingView.On("rec", 1),
            browserAskFirst = BrowserAskFirst(maker = true, knocks = false)))
        val asked = mutableListOf<Boolean>()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent {
                KithMootTheme {
                    RoomScreen(room, emptyMap(), null, {}, {}, {}, {}, {}, {}, {}, {},
                        modifier = Modifier.fillMaxSize(), chat = { Text("Chat") }, onAskFirst = { asked += it })
                }
            } }
            ui.onNodeWithContentDescription("Room privacy level", substring = true).performClick()
            select(2)
            // No confirm to read through first: the switch is handed straight on, and the phone says why it waits.
            ui.onNodeWithText(ASK_FIRST_LABEL).performScrollTo().performClick()
            ui.onNodeWithText(dev.forgesworn.kithmoot.ui.room.ASK_FIRST_MAKER_CONFIRM_TEXT).assertDoesNotExist()
            assertEquals(listOf(true), asked)
            room = room.copy(browserAskFirst = BrowserAskFirst(maker = true, knocks = false, failed = dev.forgesworn.kithmoot.ui.room.ASK_FIRST_RECORDING))
            ui.onNodeWithText(dev.forgesworn.kithmoot.ui.room.ASK_FIRST_RECORDING).performScrollTo().assertIsDisplayed()
            capture("room-switch-recording")
        }
    }

    @Test fun aBrowserRoomMemberSeesTheSwitchLockedWithWhoCanChangeIt() {
        val asked = mutableListOf<Boolean>()
        val room = RoomState(roomId = "3b".repeat(32), selfParticipant = "03".repeat(32), name = "Browser room",
            joinUrl = "https://kithmoot.example/j/#room", linkDoor = RoomDoor.OTHERS,
            browserAskFirst = BrowserAskFirst(maker = false, knocks = false))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent {
                KithMootTheme {
                    RoomScreen(room, emptyMap(), null, {}, {}, {}, {}, {}, {}, {}, {},
                        modifier = Modifier.fillMaxSize(), chat = { Text("Chat") }, onAskFirst = { asked += it })
                }
            } }
            ui.onNodeWithContentDescription("Room privacy level", substring = true).performClick()
            select(2)
            ui.onNodeWithText(ONLY_MAKER_CAN).performScrollTo().assertIsDisplayed()
            ui.onNodeWithText(ASK_FIRST_LABEL).performScrollTo().performClick()
            assertTrue(asked.isEmpty())
            capture("room-switch-member")
        }
    }

    @Test fun aKeeperRoomMemberSeesWhetherItAsksButCannotChangeIt() {
        val on = dev.forgesworn.kithmoot.protocol.AskFirstState(on = true, can = true, version = 7)
        val asked = mutableListOf<Boolean>()
        val room = RoomState(roomId = "3f".repeat(32), selfParticipant = "03".repeat(32), name = "Keeper room",
            joinUrl = "https://kithmoot.example/j/#room", roomKeeper = "04".repeat(32), askFirst = KeeperAskFirst(on, admin = false))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent {
                KithMootTheme {
                    RoomScreen(room, emptyMap(), null, {}, {}, {}, {}, {}, {}, {}, {},
                        modifier = Modifier.fillMaxSize(), chat = { Text("Chat") }, onAskFirst = { asked += it })
                }
            } }
            ui.onNodeWithContentDescription("Room privacy level", substring = true).performClick()
            select(2)
            ui.onNodeWithText(ONLY_ROOM_ADMINS).performScrollTo().assertIsDisplayed()
            ui.onNodeWithText(ASK_FIRST_LABEL).performScrollTo().performClick()
            assertTrue(asked.isEmpty())
            capture("ask-first-member")
        }
    }

    @Test fun anAdminAnswersAKnockCardInTheRoom() {
        val knock = dev.forgesworn.kithmoot.protocol.KeeperKnock("knock-0123456789abcdef", "Rowan", null, false, Long.MAX_VALUE)
        val answers = mutableListOf<Pair<String, Boolean>>()
        var room by mutableStateOf(RoomState(roomId = "40".repeat(32), selfParticipant = "03".repeat(32), name = "Keeper room",
            joinUrl = "https://kithmoot.example/j/#room", roomKeeper = "04".repeat(32), knockCards = listOf(knock)))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent {
                KithMootTheme {
                    RoomScreen(room, emptyMap(), null, {}, {}, {}, {}, {}, {}, {}, {},
                        modifier = Modifier.fillMaxSize(), chat = { Text("Chat") },
                        onAnswerKnock = { id, letIn -> answers += id to letIn; room = room.copy(knockCards = emptyList()) })
                }
            } }
            ui.onNodeWithText("Rowan wants to join").assertIsDisplayed()
            ui.onNodeWithText("Name not checked").assertIsDisplayed()
            capture("knock-card")
            ui.onNodeWithText("Let in").performClick()
            assertEquals(listOf("knock-0123456789abcdef" to true), answers)
            ui.onNodeWithText("Rowan wants to join").assertDoesNotExist()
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
