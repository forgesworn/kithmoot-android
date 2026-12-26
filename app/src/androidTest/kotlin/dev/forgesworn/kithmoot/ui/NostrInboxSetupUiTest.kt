package dev.forgesworn.kithmoot.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import dev.forgesworn.kithmoot.ui.settings.DmRelaysPage
import dev.forgesworn.kithmoot.ui.start.AccountSettingsActions
import dev.forgesworn.kithmoot.account.ContactInboxView
import dev.forgesworn.kithmoot.account.NostrDirectMessage
import dev.forgesworn.kithmoot.account.NostrPeopleThread
import dev.forgesworn.kithmoot.account.NostrPeopleView
import dev.forgesworn.kithmoot.account.npubOf
import dev.forgesworn.kithmoot.account.shortNpub
import dev.forgesworn.kithmoot.ui.start.PeopleActions
import dev.forgesworn.kithmoot.ui.start.PeopleDestination
import dev.forgesworn.kithmoot.ui.theme.KithMootTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Synthetic Compose state; real relay receipt and hardware signers are separate checks. */
class NostrInboxSetupUiTest {
    @get:Rule val compose = createComposeRule()
    private val self = "11".repeat(32)
    private val peer = "22".repeat(32)
    private val hello = NostrDirectMessage("m1", peer, peer, "Hello from a stranger", 1_000)
    private fun state() = StartState(account = AccountView(self, npubOf(self), shortNpub(self), "local"),
        dmRelays = emptyList(), nostrPeople = NostrPeopleView(enabled = true, threads = listOf(NostrPeopleThread(peer, listOf(hello), 1))),
        contactInbox = ContactInboxView(ready = true))

    @Test fun publicProfilesAreOfferedOnlyWhileTheyAreOffAndPausedWhenNostrIsOff() {
        var state by mutableStateOf(state().copy(publicProfiles = false))
        var changes = 0
        compose.setContent {
            KithMootTheme {
                PeopleDestination(state, PeopleActions(setPublicProfiles = { changes++; state = state.copy(publicProfiles = it) }))
            }
        }
        compose.onNodeWithText("Turn on public profiles to see who you follow.").assertExists()
        compose.onNodeWithText("Turn on public profiles").performClick()
        compose.runOnIdle { assertEquals(1, changes) }
        compose.onNodeWithText("Turn on public profiles to see who you follow.").assertDoesNotExist()
        compose.onNodeWithContentDescription("Public profiles").assertDoesNotExist()
        compose.runOnIdle {
            state = state.copy(publicProfiles = false,
                accountNetworkMode = dev.forgesworn.kithmoot.account.AccountNetworkMode.PRIVATE_INVITATIONS)
        }
        compose.onNodeWithText("Turn on public profiles").assertDoesNotExist()
        compose.onNodeWithText("Public profiles are paused while Nostr networking is off.").assertExists()
    }

    @Test fun setupFromTheComposerPublishesOnlyOnRequest() {
        var state by mutableStateOf(state())
        var publications = 0
        compose.setContent {
            KithMootTheme {
                PeopleDestination(state, PeopleActions(
                    saveNostrRelays = { relays ->
                        assertEquals(listOf("wss://inbox.example/"), relays)
                        publications++
                        state = state.copy(dmRelays = relays, profileMessage = "Your Nostr inbox relays were published.")
                    },
                ), initialSelected = peer)
            }
        }
        compose.onNodeWithText("Set up your Nostr inbox before you send, so replies can reach you.").assertExists()
        compose.onNodeWithContentDescription("Message ${shortNpub(peer)} on Nostr").assertDoesNotExist()
        compose.onNodeWithText("Set up").performClick()
        val relays = compose.onNodeWithText("Published inbox relays").performScrollTo()
        relays.assertTextContains("wss://relay.primal.net/\nwss://relay.ditto.pub/\nwss://nostr.data.haus/")
        relays.performTextReplacement("wss://inbox.example/")
        compose.runOnIdle { assertEquals(0, publications) }
        compose.onNodeWithText("Publish relays").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("Your Nostr inbox relays were published.").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertEquals(1, publications) }
    }

    @Test fun anInvitationToSomeoneUnknownGoesByTheNodeRouteAndNeverReachesWithoutAChoice() {
        var invites = 0
        var rooms = 0
        compose.setContent {
            KithMootTheme {
                PeopleDestination(state().copy(dmRelays = listOf("wss://inbox.example/")),
                    PeopleActions(invitePrivateChat = { _, _ -> invites++ }, invite = { rooms++ }), initialSelected = peer)
            }
        }
        // On a phone Invite lives in the More menu; the intro card's button is the same action.
        if (compose.onAllNodesWithContentDescription("Invite to KithMoot").fetchSemanticsNodes().isNotEmpty())
            compose.onNodeWithContentDescription("Invite to KithMoot").performClick()
        else {
            compose.onNodeWithContentDescription("More").performClick()
            compose.onNode(hasText("Invite to KithMoot") and hasAnyAncestor(isPopup())).performClick()
        }
        compose.onNodeWithText("Only your contacts and the people you follow can be invited to a room.").assertExists()
        compose.onNodeWithText("A private chat").performClick()
        compose.runOnIdle { assertEquals(1, invites); assertEquals(0, rooms) }
    }

    @Test fun anInvitationOffersInboxSetupBeforeItCallsTheSender() {
        var invites = 0
        compose.setContent {
            KithMootTheme { PeopleDestination(state(), PeopleActions(invitePrivateChat = { _, _ -> invites++ }), initialSelected = peer) }
        }
        // On a phone Invite lives in the More menu; the intro card's button is the same action.
        if (compose.onAllNodesWithContentDescription("Invite to KithMoot").fetchSemanticsNodes().isNotEmpty())
            compose.onNodeWithContentDescription("Invite to KithMoot").performClick()
        else {
            compose.onNodeWithContentDescription("More").performClick()
            compose.onNode(hasText("Invite to KithMoot") and hasAnyAncestor(isPopup())).performClick()
        }
        compose.onNodeWithText("A private chat").performClick()
        compose.onNodeWithText("Published inbox relays").assertIsDisplayed()
        compose.onNodeWithText("Publish relays").assertIsEnabled()
        compose.onNodeWithText("Published inbox relays").assertTextContains("wss://relay.primal.net/\nwss://relay.ditto.pub/\nwss://nostr.data.haus/")
        compose.runOnIdle { assertEquals(0, invites) }
    }

    @Test fun settingsCanPublishDefaultsAndPreservesAnExistingCustomInbox() {
        var state by mutableStateOf(state())
        var published: List<String>? = null
        compose.setContent {
            KithMootTheme { androidx.compose.foundation.layout.Column { DmRelaysPage(state, AccountSettingsActions(publishDmRelays = { published = it })) } }
        }
        compose.onNodeWithText("Relays, one per line").assertTextContains("wss://relay.primal.net/\nwss://relay.ditto.pub/\nwss://nostr.data.haus/")
        compose.runOnIdle { assertEquals(null, published) }
        compose.onNodeWithText("Save to your Nostr account").performClick()
        compose.runOnIdle {
            assertEquals(listOf("wss://relay.primal.net/", "wss://relay.ditto.pub/", "wss://nostr.data.haus/"), published)
            state = state.copy(dmRelays = listOf("wss://my-inbox.example/"))
        }
        compose.onNodeWithText("Relays, one per line").assertTextContains("wss://my-inbox.example/")
        compose.onNodeWithText("Relays, one per line").assertTextEquals("Relays, one per line", "wss://my-inbox.example/")
    }

    @Test fun aListNamingARelaySomeCannotReachIsOfferedAnotherButNotPublished() {
        var published: List<String>? = null
        compose.setContent {
            KithMootTheme { androidx.compose.foundation.layout.Column {
                DmRelaysPage(state().copy(dmRelays = listOf("wss://nos.lol/", "wss://my-inbox.example/")), AccountSettingsActions(publishDmRelays = { published = it }))
            } }
        }
        compose.onNodeWithText("Use relay.primal.net instead").performClick()
        compose.onNodeWithText("Relays, one per line").assertTextContains("wss://relay.primal.net/\nwss://my-inbox.example/")
        compose.onNodeWithText("Use relay.primal.net instead").assertDoesNotExist()
        compose.runOnIdle { assertEquals(null, published) }
        compose.onNodeWithText("Save to your Nostr account").performClick()
        compose.runOnIdle { assertEquals(listOf("wss://relay.primal.net/", "wss://my-inbox.example/"), published) }
    }

    @Test fun anUnknownInboxListCannotBeReplacedBeforeTheLookupFinishes() {
        var state by mutableStateOf(state())
        compose.setContent { KithMootTheme { PeopleDestination(state, PeopleActions(), initialSelected = peer) } }
        compose.onNodeWithText("Set up").performClick()
        compose.runOnIdle { state = state.copy(dmRelays = null, profileBusy = true) }
        compose.onNodeWithText("Published inbox relays").assertIsNotEnabled()
        compose.onNodeWithText("Publish relays").assertIsNotEnabled()
    }
}
