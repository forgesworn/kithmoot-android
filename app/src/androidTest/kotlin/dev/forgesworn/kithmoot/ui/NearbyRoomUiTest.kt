package dev.forgesworn.kithmoot.ui

import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import dev.forgesworn.kithmoot.relay.RoomRoute
import dev.forgesworn.kithmoot.storage.SavedRoomSummary
import dev.forgesworn.kithmoot.ui.start.StartScreen
import dev.forgesworn.kithmoot.ui.start.InviteLinkSection
import dev.forgesworn.kithmoot.ui.theme.KithMootTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class NearbyRoomUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun fresh_nearby_choice_explains_local_identity_before_submitting_the_code() {
        var nearby: String? = null
        var route: RoomRoute? = null
        var internet = 0
        compose.setContent { KithMootTheme {
            InviteLinkSection("https://fixture.invalid/j/#invitation", {}, true, { internet++ },
                collapsible = false, onJoinNearby = { code, choice -> nearby = code; route = choice })
        } }
        compose.onNodeWithText("Join nearby with Bluetooth").performClick()
        compose.onNodeWithText("You will join with a new identity kept on this phone. Your account's other activity keeps its own connection settings.").assertIsDisplayed()
        compose.onNodeWithText("Nearby code").performTextInput("fixture-code")
        compose.runOnIdle { assertNull(nearby); assertEquals(0, internet) }
        compose.onNodeWithText("Join with local identity").performClick()
        compose.runOnIdle { assertEquals("fixture-code", nearby); assertEquals(RoomRoute.NEARBY, route); assertEquals(0, internet) }
    }

    @Test fun mixed_entry_is_an_explicit_choice_before_permission_or_connection() {
        var request: Pair<String, RoomRoute>? = null
        compose.setContent { KithMootTheme {
            InviteLinkSection("https://fixture.invalid/j/#invitation", {}, true, {}, collapsible = false,
                onJoinNearby = { code, route -> request = code to route })
        } }
        compose.onNodeWithText("Join nearby with Bluetooth").performClick()
        compose.onNodeWithText("Nearby + Internet").performClick()
        compose.onNodeWithText("Use Bluetooth and the Internet relays in this invitation for the same conversation.").assertIsDisplayed()
        compose.onNodeWithText("Nearby code").performTextInput("mixed-code")
        compose.runOnIdle { assertNull(request) }
        compose.onNodeWithText("Join with local identity").performClick()
        compose.runOnIdle { assertEquals("mixed-code" to RoomRoute.MIXED, request) }
    }

    @Test fun connection_is_chosen_before_room_entry_and_the_row_keeps_the_choice() {
        var saved by mutableStateOf(SavedRoomSummary("room", "Nearby fixture", false, System.currentTimeMillis() / 1000))
        var opened: Pair<String, RoomRoute>? = null
        compose.setContent {
            KithMootTheme {
                StartScreen(state = StartState(loadingRooms = false, savedRooms = listOf(saved)),
                    onRoomNameChanged = {}, onJoinUrlChanged = {}, onRelaysChanged = {},
                    onAnonymousModeChanged = {}, onPersistentGroupChanged = {}, onStartRoom = {}, onJoin = {},
                    onReopen = { opened = it to saved.route }, onForget = {}, onProject = { _, _ -> },
                    onRetryStorage = {}, onResetStorage = {},
                    onRoomRoute = { id, route -> assertEquals(saved.id, id); saved = saved.copy(route = route) })
            }
        }
        compose.onNodeWithText("Nearby fixture").performTouchInput { longClick() }
        compose.onNodeWithText("Connection: Internet").performClick()
        compose.onNodeWithText("Nearby only").performClick()
        compose.runOnIdle { assertNull(opened); assertEquals(RoomRoute.NEARBY, saved.route) }
        compose.onNodeWithText("Nearby fixture").performTouchInput { longClick() }
        compose.onNodeWithText("Connection: Nearby only").performClick()
        compose.onNodeWithText("✓ Nearby only").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Nearby fixture").performClick()
        compose.runOnIdle { assertEquals("room" to RoomRoute.NEARBY, opened) }
    }

    @Test fun the_screen_stays_on_only_while_a_nearby_join_is_waiting() {
        var state by mutableStateOf(StartState(loadingRooms = false))
        lateinit var view: android.view.View
        compose.setContent {
            view = androidx.compose.ui.platform.LocalView.current
            KithMootTheme {
                StartScreen(state = state, onRoomNameChanged = {}, onJoinUrlChanged = {}, onRelaysChanged = {},
                    onAnonymousModeChanged = {}, onPersistentGroupChanged = {}, onStartRoom = {}, onJoin = {},
                    onReopen = {}, onForget = {}, onProject = { _, _ -> }, onRetryStorage = {}, onResetStorage = {})
            }
        }
        compose.runOnIdle { assertFalse(view.keepScreenOn); state = state.copy(busy = true, opening = WAITING_TO_BE_LET_IN, joiningNearby = true) }
        compose.onNodeWithText(WAITING_TO_BE_LET_IN).assertIsDisplayed()
        compose.runOnIdle { assertTrue(view.keepScreenOn); state = StartState(loadingRooms = false) }
        compose.runOnIdle { assertFalse(view.keepScreenOn) }
    }
}
