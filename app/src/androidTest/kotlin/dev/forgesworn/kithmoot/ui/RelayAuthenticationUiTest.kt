package dev.forgesworn.kithmoot.ui

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import dev.forgesworn.kithmoot.account.npubOf
import dev.forgesworn.kithmoot.relay.RelayChoice
import dev.forgesworn.kithmoot.ui.settings.RelayRepairOffer
import dev.forgesworn.kithmoot.ui.settings.RelaysPage
import dev.forgesworn.kithmoot.ui.settings.RoomRelaysPage
import dev.forgesworn.kithmoot.ui.settings.RoomRelaysView
import dev.forgesworn.kithmoot.ui.settings.rememberRelayEditor
import dev.forgesworn.kithmoot.ui.start.AccountSettingsActions
import dev.forgesworn.kithmoot.ui.theme.KithMootTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Fixed public fixture data only; never connects to a relay or real signer. */
class RelayAuthenticationUiTest {
    @get:Rule val compose = createComposeRule()
    private val url = "wss://relay.example"
    private val key = "03".repeat(32)
    private fun fixture() = StartState(account = AccountView(key, npubOf(key), "npub1test…", "local"),
        relayChoices = listOf(RelayChoice(url)), relayAuthenticationEpoch = 7, loadingRooms = false)

    @Test fun confirmation_cancel_approve_and_withdraw_are_explicit() {
        var state by mutableStateOf(fixture())
        val choices = mutableListOf<Boolean>()
        compose.setContent { KithMootTheme { Surface(Modifier.fillMaxSize()) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                RelaysPage(state, rememberRelayEditor(state.relayChoices, state.account?.pubkey),
                    AccountSettingsActions(roomRelayAuthentication = { requested, epoch, enabled ->
                        assertEquals(url, requested); assertEquals(7L, epoch)
                        choices += enabled
                        state = state.copy(roomRelayAuthentication = if (enabled) setOf(url) else emptySet())
                        null
                    }))
            }
        } } }
        compose.onNodeWithText("Use signed-in account").performClick()
        compose.onNodeWithText("Identify to this relay?").assertIsDisplayed()
        capture("consent")
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(emptyList<Boolean>(), choices)
        compose.onNodeWithText("Use signed-in account").performClick()
        compose.onNodeWithText("Use this account").performClick()
        compose.onNodeWithText("Stop identifying").assertIsDisplayed()
        capture("permitted")
        compose.onNodeWithText("Stop identifying").performClick()
        assertEquals(listOf(true, false), choices)
        compose.onNodeWithText("Use signed-in account").assertIsDisplayed()
    }

    @Test fun account_change_dismisses_an_unconfirmed_grant() {
        var state by mutableStateOf(fixture())
        compose.setContent { KithMootTheme { Surface(Modifier.fillMaxSize()) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                RelaysPage(state, rememberRelayEditor(state.relayChoices, state.account?.pubkey), AccountSettingsActions())
            }
        } } }
        compose.onNodeWithText("Use signed-in account").performClick()
        compose.runOnIdle { state = state.copy(relayAuthenticationEpoch = 8) }
        compose.onNodeWithText("Identify to this relay?").assertDoesNotExist()
    }

    private val room = RoomRelaysView(mapOf("wss://silent.example" to "Connection failed; retrying", "wss://mine.example" to "Connected"), listOf("wss://silent.example/"),
        RelayRepairOffer("silent.example isn't answering this phone.", "wss://nostr.data.haus/"))

    @Test fun a_room_shows_its_own_relays_and_changes_nothing_on_this_phone() {
        compose.setContent { KithMootTheme { Surface(Modifier.fillMaxSize()) {
            Column(Modifier.verticalScroll(rememberScrollState())) { RoomRelaysPage(room, AccountSettingsActions()) }
        } } }
        compose.onNodeWithText("silent.example").assertIsDisplayed()
        compose.onNodeWithText("Connection failed; retrying").assertIsDisplayed()
        compose.onNodeWithText("Everyone in this room uses it").assertIsDisplayed()
        compose.onNodeWithText("mine.example").assertIsDisplayed()
        compose.onNodeWithText("Used by this phone").assertIsDisplayed()
        for (control in listOf("Use signed-in account", "Remove", "Save relay choices")) compose.onNodeWithText(control).assertDoesNotExist()
    }

    @Test fun the_rooms_maker_confirms_before_adding_a_relay_for_everyone() {
        val asked = mutableListOf<String>()
        var answer: ((String, Boolean) -> Unit)? = null
        compose.setContent { KithMootTheme { Surface(Modifier.fillMaxSize()) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                RoomRelaysPage(room, AccountSettingsActions(addRoomRelay = { relay, done -> asked += relay; answer = done }))
            }
        } } }
        compose.onNodeWithText("Add nostr.data.haus for everyone").performClick()
        compose.runOnIdle { assertEquals(emptyList<String>(), asked) }
        compose.onNodeWithText("Add for everyone").performClick()
        compose.runOnIdle { assertEquals(listOf("wss://nostr.data.haus/"), asked) }
        // On screen without scrolling, and not offered twice while it is being done.
        compose.onNodeWithText("Telling everyone in the room…").assertIsDisplayed()
        compose.onNodeWithText("Add nostr.data.haus for everyone").assertDoesNotExist()
        compose.runOnIdle { answer!!("Asked.", false) }
        compose.onNodeWithText("Asked.").assertIsDisplayed()
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val directory = File(instrumentation.targetContext.getExternalFilesDir(null), "relay-auth").also { it.mkdirs() }
        val bitmap = instrumentation.uiAutomation.takeScreenshot()
        File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
}
