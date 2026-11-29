package dev.forgesworn.kithmoot.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import dev.forgesworn.kithmoot.account.ContactInboxView
import dev.forgesworn.kithmoot.account.NostrDirectMessage
import dev.forgesworn.kithmoot.account.NostrPeopleThread
import dev.forgesworn.kithmoot.account.NostrPeopleView
import dev.forgesworn.kithmoot.account.SendOutcome
import dev.forgesworn.kithmoot.account.npubOf
import dev.forgesworn.kithmoot.account.shortNpub
import dev.forgesworn.kithmoot.ui.room.PublicProfile
import dev.forgesworn.kithmoot.ui.start.PeopleActions
import dev.forgesworn.kithmoot.ui.start.PeopleDestination
import dev.forgesworn.kithmoot.ui.start.PeopleWords
import dev.forgesworn.kithmoot.ui.theme.KithMootTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.text.DateFormat
import java.util.Date

/**
 * People's Nostr thread (design-people-nostr A31 to A33 and A38) over synthetic state: a
 * page with its own top bar, never a sheet; list and thread side by side where there is room;
 * a refusal leaves the words in the field. Screenshots of the composed root go to
 * `files/people/` under the app's external files directory.
 */
class PeopleThreadUiTest {
    @get:Rule val compose = createComposeRule()
    private val self = "11".repeat(32)
    private val priya = "a2".repeat(32)
    private val name = "Priya Natarajan"
    private val now = 1_800_000_000L
    private fun say(id: String, mine: Boolean, text: String, ago: Long, outcome: SendOutcome? = null) =
        NostrDirectMessage(id, if (mine) self else priya, priya, text, now - ago, outcome = outcome)
    private val messages = listOf(
        say("1", false, "Did the invite link open for you?", 7_200),
        say("2", true, "Yes, straight in. Thank you.", 7_000, SendOutcome.SENT),
        say("3", false, "Lovely. Shall we try a call on Thursday afternoon, once the new build is out?", 600),
        say("4", true, "Thursday works for me.", 300, SendOutcome.SENT),
    )
    private fun state() = StartState(
        account = AccountView(self, npubOf(self), shortNpub(self), "local"), publicProfiles = true,
        follows = listOf(priya), followProfiles = mapOf(priya to PublicProfile(name, null, 1, "e")),
        dmRelays = listOf("wss://relay.example/"), contactInbox = ContactInboxView(ready = true),
        nostrPeople = NostrPeopleView(enabled = true, threads = listOf(NostrPeopleThread(priya, messages, 0))),
    )

    private fun shoot(file: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val out = File(instrumentation.targetContext.getExternalFilesDir(null), "people").apply { mkdirs() }
        compose.waitForIdle()
        instrumentation.uiAutomation.waitForIdle(500, 5_000)
        // The whole screen, so an open menu (its own window) is in the picture too.
        val bitmap = instrumentation.uiAutomation.takeScreenshot()
        File(out, file).outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    private fun content(state: () -> StartState, actions: PeopleActions = PeopleActions(), dark: Boolean = false, fontScale: Float? = null,
        listWidth: Boolean = false, initial: String? = null, online: Boolean = true) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides if (fontScale != null) Density(density.density, fontScale) else density) {
                KithMootTheme(darkTheme = dark) {
                    Box(Modifier) {
                        PeopleDestination(state(), actions, initialSelected = initial, now = { now },
                            listWidth = if (listWidth) 360.dp else null, online = online)
                    }
                }
            }
        }
    }

    @Test fun tappingARowOpensAPageWithItsOwnTopBarAndNoSheet() {
        content({ state() }, online = false)
        // Offline says so over the list, in the web's words, with nothing to press.
        compose.onNodeWithText(PeopleWords.OFFLINE).assertExists()
        // A long press opens the row menu; TalkBack reaches the same choices as custom actions (a tap is Open).
        val row = compose.onNode(hasText(name) and hasClickAction())
        assertEquals(listOf(PeopleWords.CONTACT_INFO, PeopleWords.block(name)),
            row.fetchSemanticsNode().config[SemanticsActions.CustomActions].map { it.label })
        row.performTouchInput { longClick() }
        for (item in listOf(PeopleWords.OPEN, PeopleWords.CONTACT_INFO, PeopleWords.block(name)))
            compose.onNode(hasText(item) and hasAnyAncestor(isPopup())).assertExists()
        shoot("android-row-menu.png")
        compose.onNode(hasText(PeopleWords.CONTACT_INFO) and hasAnyAncestor(isPopup())).performClick()
        compose.onNodeWithContentDescription(PeopleWords.backTo(name)).assertExists()
        shoot("android-contact-info.png")
        androidx.test.espresso.Espresso.pressBack()
        compose.onNodeWithContentDescription(PeopleWords.backTo(name)).assertDoesNotExist()
        androidx.test.espresso.Espresso.pressBack()
        shoot("android-people-offline.png")
        compose.onNode(hasText(name) and hasClickAction()).performClick()
        compose.onNode(hasText(name) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).assertExists()
        // The list is lazy: bring each bubble into view before asserting on it. TalkBack reads each
        // bubble's one description: who, the words and the time, and for the older sent message,
        // which has no line under it, what its tick means.
        val clock = { at: Long -> DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(at * 1000)) }
        val spoken = listOf(
            "$name: ${messages[0].text}, ${clock(messages[0].sentAt)}",
            "You: ${messages[1].text}, ${clock(messages[1].sentAt)}, ${PeopleWords.OUTCOME_SENT}",
            "$name: ${messages[2].text}, ${clock(messages[2].sentAt)}",
            "You: ${messages[3].text}, ${clock(messages[3].sentAt)}",
        )
        for ((m, words) in messages.zip(spoken)) {
            compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(m.text))
            compose.onNodeWithText(m.text).assertExists()
            compose.onNodeWithContentDescription(words).assertExists()
        }
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(messages.last().text))
        compose.onNodeWithContentDescription("Message $name on Nostr").assertExists()
        compose.onNode(isDialog()).assertDoesNotExist()
        shoot("android-thread-phone.png")
        androidx.test.espresso.Espresso.pressBack()
        compose.onNode(hasText(name) and hasClickAction()).assertExists()
    }

    @Test fun openingAThreadWithUnreadMessagesAsksOnceToMarkThemRead() {
        val asked = mutableListOf<Set<String>>()
        val unread = state().let { it.copy(nostrPeople = it.nostrPeople.copy(threads = listOf(NostrPeopleThread(priya, messages, 2)))) }
        content({ unread }, PeopleActions(markNostrRead = { asked += it }), initial = priya)
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(listOf(messages.map { it.id }.toSet()), asked) }
    }

    @Test fun onATabletTheListStaysBesideTheThread() {
        // Needs a window of 840 dp or more: run after `android-emu.sh tablet on`.
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getInstrumentation().targetContext.resources.configuration.screenWidthDp >= 840)
        content({ state() }, listWidth = true, initial = priya)
        compose.onNodeWithText("Messages").assertExists()
        compose.onNodeWithContentDescription("Message $name on Nostr").assertExists()
        compose.onNodeWithContentDescription("Back to people").assertDoesNotExist()
        compose.onNodeWithText(messages.last().text).assertExists()
        shoot("android-thread-tablet.png")
    }

    @Test fun atTwiceTheTextSizeCallsMoveIntoTheOverflowAndTheNameStaysWhole() {
        content({ state() }, dark = true, fontScale = 2f, initial = priya)
        compose.onNodeWithContentDescription("Voice call").assertDoesNotExist()
        compose.onNodeWithContentDescription("Video call").assertDoesNotExist()
        compose.onNodeWithContentDescription("More").performClick()
        compose.onNodeWithText("Voice call").assertExists()
        compose.onNodeWithText("Video call").assertExists()
        // The intro card has a Contact info button too: the menu's item is the one in the popup.
        compose.onNode(hasText("Contact info") and hasAnyAncestor(isPopup())).assertExists()
        // The menu's order is the spec's: Contact info, Open private chat (none here), the calls and Invite
        // that the large size moved in, Copy public key, then Block.
        assertEquals(listOf("Contact info", "Voice call", "Video call", "Invite to KithMoot", "Copy public key", "Block $name"),
            compose.onAllNodes(hasAnyAncestor(isPopup()) and hasClickAction()).fetchSemanticsNodes()
                .map { node -> node.config[SemanticsProperties.Text].joinToString("") })
        shoot("android-thread-phone-2x-dark.png")
    }

    @Test fun aRefusingSignerLeavesTheWordsAndSaysNotSent() {
        val reason = "Your signer could not prepare it. Check it and try again."
        var state by mutableStateOf(state())
        content({ state }, PeopleActions(sendNostr = { peer, _, _ ->
            state = state.copy(nostrPeople = state.nostrPeople.copy(sends = state.nostrPeople.sends + 1, notSentTo = peer, sendStatus = reason))
        }), initial = priya)
        val field = compose.onNodeWithContentDescription("Message $name on Nostr")
        field.performTextInput("Are you there?")
        compose.onNodeWithContentDescription("Send").performClick()
        compose.onNodeWithContentDescription("Message $name on Nostr").assertTextContains("Are you there?")
        compose.onNode(hasText("Not sent. $reason") and SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)).assertExists()
        // The refused words are in the field only: no bubble, and no new line claiming Sent
        // (the one "Sent" line belongs to the last message that really was).
        compose.onAllNodesWithText("Are you there?").assertCountEquals(1)
        // Edit sits beside Retry and takes the line away, leaving the words in the field with the cursor.
        compose.onNodeWithText(PeopleWords.RETRY).assertExists()
        compose.onNodeWithText(PeopleWords.EDIT).assertExists()
        // The thread is lazy: bring its newest line into composition before counting.
        compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText("Sent to their inbox relay"))
        compose.onAllNodesWithText("Sent to their inbox relay").assertCountEquals(1)
        // The bare test window pans for the keyboard (the app resizes), so the picture is taken without it.
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        shoot("android-not-sent.png")
        assertEquals(reason, state.nostrPeople.sendStatus)
        compose.onNodeWithText(PeopleWords.EDIT).performClick()
        compose.onNodeWithText("Not sent. $reason").assertDoesNotExist()
        compose.onNodeWithContentDescription("Message $name on Nostr").assertTextContains("Are you there?").assertIsFocused()
        androidx.test.espresso.Espresso.closeSoftKeyboard()
    }
}
