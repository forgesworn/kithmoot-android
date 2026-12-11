package dev.forgesworn.kithmoot.projects

import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import dev.forgesworn.kithmoot.KithMootApplication
import dev.forgesworn.kithmoot.MainActivity
import dev.forgesworn.kithmoot.account.*
import dev.forgesworn.kithmoot.protocol.*
import dev.forgesworn.kithmoot.session.PendingChatState
import dev.forgesworn.kithmoot.storage.*
import dev.forgesworn.kithmoot.ui.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import java.io.File

/** Isolated emulator only: synthetic account, loopback relay and real Keystore/Compose. */
class AccountExperienceUiTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)
    private val ui = RecoveryUi(useSwipeFallback = false)
    private val app get() = ApplicationProvider.getApplicationContext<KithMootApplication>()
    private lateinit var model: RoomViewModel
    private val actor = LocalSigner(ByteArray(32) { 41 })
    private lateinit var relay: ProjectTestRelay
    private fun ready() = ui.await("account and room sync ready") {
        model.start.value.account != null && model.start.value.roomBookmarks.ready && model.start.value.projects.ready
    }
    private fun signIn() {
        activity.scenario.onActivity { model.onRelaysChanged(relay.url); model.installLocalTestAccount(ByteArray(32) { 41 }, emulateExternalSigner = true) }
        ready()
    }
    private fun roomAccount() {
        ui.click("More for this room")
        ui.click("Account…")
        ui.await("the active persona in the room account menu") { ui.hasText("Current persona") }
    }
    private fun screenshot(name: String) {
        InstrumentationRegistry.getInstrumentation().uiAutomation.waitForIdle(500, 5_000)
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        val directory = app.getExternalFilesDir("account-proof")!!; directory.mkdirs()
        File(directory, name).outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle()
    }
    @Before fun setup() {
        Assume.assumeTrue("Uses disposable emulator storage only", android.os.Build.HARDWARE in setOf("ranchu", "goldfish"))
        relay = ProjectTestRelay()
        activity.scenario.onActivity { model = ViewModelProvider(it)[RoomViewModel::class.java] }
        ui.home()
        if (app.accounts.load() != null) {
            ui.await("saved account loaded") { model.start.value.account != null }
            activity.scenario.onActivity { model.signOut() }; ui.await("signed out") { model.start.value.account == null }
        }
        app.savedRooms.reset(); resetProjectTestVault(app, actor)
        EncryptedRoomStorage(app, "kithmoot.bookmarks.${actor.pubkey}", RoomBookmarks.MAX_CACHE_BYTES).reset()
        app.getSharedPreferences("kithmoot.display", 0).edit().remove("relayChoices.${actor.pubkey}").commit()
        activity.scenario.onActivity { model.refreshSavedRooms() }
        relay.publish(runBlocking { actor.sign(0, System.currentTimeMillis()/1000 - 10, emptyList(),
            """{"display_name":"Alex Rowan","about":"Before","custom_client_field":{"keep":true}}""") })
        signIn()
        ui.await("profile avatar identity") { model.start.value.account?.shownName == "Alex Rowan" }
    }
    @After fun cleanup() {
        if (::model.isInitialized) {
            if (model.stage.value == Stage.ROOM) { activity.scenario.onActivity { model.leave() }; ui.await("room closed") { !model.start.value.busy } }
            activity.scenario.onActivity { model.signOut() }; ui.await("account closed") { model.start.value.account == null }
        }
        if (::relay.isInitialized) relay.close()
    }

    @Test fun restoresRoomWithoutDeviceVaultThenOpensSameRoomAndRetainsHistory() {
        ui.newRoom(); ui.replace("Room name (optional)", "Design conversation"); ui.click("Start a room"); ui.room()
        ui.await("bookmark published") { model.start.value.roomBookmarks.rooms.size == 1 && !model.start.value.roomSyncBusy }
        activity.scenario.onActivity { model.sendChat("A message from the first device") }
        ui.await("first device message stored") { model.room.value.chat.any { it.body == "A message from the first device" } }
        val saved = app.savedRooms.get(app.savedRooms.list().single().id)!!
        // A fresh install has no admission and no local bookmark cache, but the account and relay record remain.
        activity.scenario.onActivity { model.leave() }; ui.await("room closed") { !model.start.value.busy }
        activity.scenario.onActivity { model.signOut() }; ui.await("signed out") { model.start.value.account == null }
        app.savedRooms.reset()
        RollbackResistantRoomStorage(app, "kithmoot.epoch.v1", 1024 * 1024).reset()
        EncryptedRoomStorage(app, "kithmoot.bookmarks.${actor.pubkey}", RoomBookmarks.MAX_CACHE_BYTES).reset()
        activity.scenario.onActivity { model.refreshSavedRooms() }; signIn()
        assertTrue(model.start.value.savedRooms.isEmpty())
        assertEquals(saved.id, model.start.value.roomBookmarks.rooms.single().roomId)
        ui.await("restored account rooms rendered") { ui.hasText("From your other devices.") && ui.hasText("Chats") }
        screenshot("restored-account-room.png")
        assertFalse(ui.hasText("Remove from account"))
        ui.longClick("Design conversation"); ui.click("Remove from account")
        ui.await("account removal confirmation") { ui.hasText("Remove Design conversation from your account?") }
        ui.click("Cancel")
        ui.click("Design conversation"); ui.room()
        ui.await("history restored from relay") { model.room.value.chat.any { it.body == "A message from the first device" } }
        assertEquals(saved.id, model.room.value.roomId); assertEquals(actor.pubkey, model.room.value.selfParticipant)
        assertFalse(model.room.value.micOn); assertFalse(model.room.value.cameraOn)
        assertEquals(actor.pubkey, app.savedRooms.get(saved.id)!!.participant)
        screenshot("room-conversation.png")
        // The menu is reachable inside a conversation, without first navigating home.
        roomAccount(); ui.click("Relays"); screenshot("relay-status-in-room.png"); ui.click("Done")
        roomAccount(); ui.click("Sign out")
        ui.await("sign-out confirmation") { ui.hasText("Leave this room and sign out?") }
        ui.click("Sign out")
        ui.await("leave and sign out") { model.stage.value == Stage.START && model.start.value.account == null }
        assertNotNull(app.savedRooms.get(saved.id))
    }

    @Test fun retriesAnEmptyRoomListFromChats() {
        assertTrue(model.start.value.savedRooms.isEmpty())
        assertTrue(model.start.value.roomBookmarks.rooms.isEmpty())
        ui.click("Run diagnostics")
        ui.await("room list check reports missing bookmarks") { ui.hasText("Check 1 of 1 · Couldn’t verify") }
        ui.click("Show details")
        ui.await("room-list error code") { ui.hasText("ROOM_BOOKMARKS_NOT_FOUND") }

        val openedAt = System.currentTimeMillis() / 1000
        val roomId = "a".repeat(64)
        val name = "Recovered private room"
        val link = encodeInvitationUrl("https://kithmoot.example/j/",
            RoomInvitation(ByteArray(32) { 2 }, actor.pubkey, true), listOf(relay.url))
        val record = buildJsonObject {
            put("roomId", roomId)
            put("at", openedAt * 1000)
            put("room", buildJsonObject {
                put("roomId", roomId); put("openedAt", openedAt); put("name", name); put("link", link)
            })
        }
        // Seed history only. The open subscription receives nothing until the retry reads it.
        relay.events.add(runBlocking {
            actor.sign(30078, openedAt, listOf(listOf("d", "kithmoot.rooms.v1." + java.util.UUID.randomUUID()),
                listOf("l", "kithmoot.rooms.v1")), actor.nip44Encrypt(actor.pubkey, record.toString()))
        })
        ui.click("Retry room sync")
        ui.await("room-list retry confirmed") { ui.hasText("Your room list has loaded.") }
        ui.click("Close")
        ui.await("restored room shown in Chats") { ui.hasText(name) }
    }

    @Test fun switchesFromAnOpenChatAndKeepsTheDraftWithItsPersona() {
        val otherKey = ByteArray(32) { 42 }
        val other = LocalSigner(otherKey)
        activity.scenario.onActivity { model.installLocalTestAccount(otherKey, emulateExternalSigner = true) }
        ui.await("second persona connected") { model.start.value.account?.pubkey == other.pubkey && !model.start.value.signingIn }
        val firstLabel = model.start.value.personas.single { it.pubkey == actor.pubkey }.personaName
        val otherLabel = model.start.value.account!!.personaName
        ui.click("Account menu for $otherLabel"); ui.click(firstLabel)
        ui.await("original persona connected") { model.start.value.account?.pubkey == actor.pubkey && !model.start.value.signingIn }
        ready()
        ui.newRoom(); ui.replace("Room name (optional)", "Persona review"); ui.click("Start a room"); ui.room()
        val draft = "A draft for my original persona"
        ui.replace("Say something", draft)
        ui.await("draft rendered in the composer") { ui.hasText(draft) }

        roomAccount(); ui.click(otherLabel)
        ui.await("persona confirmation offered") { ui.hasText("Switch to $otherLabel?") }
        ui.click("Cancel")
        assertEquals(actor.pubkey, model.start.value.account?.pubkey)
        ui.await("draft stays in the composer after cancelling") { ui.hasText(draft) }

        roomAccount(); ui.click(otherLabel); ui.click("Leave and switch")
        ui.await("changed persona and returned to Chats") {
            model.stage.value == Stage.START && model.start.value.account?.pubkey == other.pubkey && !model.start.value.signingIn
        }
        assertFalse(ui.hasText(draft))
        ui.click("Account menu for $otherLabel"); ui.click(firstLabel)
        ui.await("original persona restored") { model.start.value.account?.pubkey == actor.pubkey && !model.start.value.signingIn }
        ui.click("Persona review"); ui.room()
        ui.await("draft restored with its persona") { ui.hasText(draft) }
        assertFalse(model.room.value.chat.any { it.body == draft })
    }

    @Test fun confirmedMessagesClearAndTheComposerStaysEditableWithoutAcknowledgement() {
        ui.newRoom(); ui.replace("Room name (optional)", "Send regression"); ui.click("Start a room"); ui.room()
        ui.await("bookmark settled") { model.start.value.roomBookmarks.rooms.size == 1 && !model.start.value.roomSyncBusy }
        repeat(8) { index ->
            val body = "Confirmed message $index"
            activity.scenario.onActivity { model.sendChat(body) }
            ui.await("message $index has a relay receipt") {
                model.room.value.chat.any { it.body == body } && model.room.value.pendingChats.none { it.text == body } && !model.room.value.chatSending
            }
            assertNull(model.room.value.chatSendError)
        }
        relay.acknowledge = false
        relay.storeReceivedEvents = false
        val unconfirmed = "Waiting for a relay receipt"
        activity.scenario.onActivity { model.sendChat(unconfirmed) }
        ui.await("kept message releases the composer while delivery is pending") {
            model.room.value.pendingChats.any { it.text == unconfirmed } && !model.room.value.chatSending
        }
        ui.replace("Say something", "My next message")
        ui.await("next draft rendered while send pending") { ui.hasText("My next message") }
        screenshot("composer-awaiting-confirmation.png")
        ui.await("missing acknowledgement leaves a retryable kept message", 90_000) {
            model.room.value.pendingChats.any { it.text == unconfirmed && it.state == PendingChatState.UNKNOWN } && ui.enabled("Retry")
        }
        assertTrue(ui.hasText("My next message"))
        relay.acknowledge = true
        relay.storeReceivedEvents = true
        ui.click("Send")
        ui.await("next message sends after timeout") { !model.room.value.chatSending && model.room.value.chat.any { it.body == "My next message" } }
        activity.scenario.onActivity { model.leave() }; ui.await("room closed") { !model.start.value.busy }
        ui.longClick("Send regression")
        ui.click("Remove from this phone")
        ui.await("explicit removal confirmation") { ui.hasText("Remove Send regression from this phone?") }
        ui.click("Keep room")
        assertNotNull(app.savedRooms.list().singleOrNull { it.name == "Send regression" })
        screenshot("conversation-list.png")
        ui.click("Send regression"); ui.room()
    }

    @Test fun editsPublicProfileFromTopRightAndDisplaysRealRelayStatus() {
        ui.openSettings(); screenshot("account-menu.png"); ui.click("Alex Rowan"); ui.click("Edit public profile")
        ui.await("profile loaded") { model.start.value.profileMetadata != null && !model.start.value.profileBusy }
        screenshot("profile-editor-top.png")
        ui.replace("Display name", "Alex Updated"); ui.replace("About", "Updated in KithMoot")
        ui.click("Publish profile")
        ui.await("profile accepted") { model.start.value.account?.shownName == "Alex Updated" && !model.start.value.profileBusy }
        val profile = relay.writes.last { it.kind == 0 }
        assertTrue(Events.verify(profile))
        val metadata = Json.parseToJsonElement(profile.content).jsonObject
        assertEquals(JsonPrimitive("Updated in KithMoot"), metadata["about"])
        assertEquals(JsonPrimitive(true), metadata.getValue("custom_client_field").jsonObject["keep"])
        screenshot("profile-editor.png")
        ui.back(); ui.await("account page") { ui.hasText("Rooms on your devices") }
        ui.back(); ui.await("settings list") { ui.hasText("Display") }
        ui.click("Relays"); ui.click("Nostr relays")
        ui.await("read receipt visible") { ui.hasText("Read: History read confirmed") }
        screenshot("relay-status.png")
        val eventCount = relay.writes.size
        // A list is already published, with a tag this app does not model: it is shown, replaced and its other tag kept.
        relay.publish(runBlocking { actor.sign(10002, System.currentTimeMillis() / 1000 - 30,
            listOf(listOf("r", "wss://elsewhere.example"), listOf("alt", "kept")), "") })
        ui.click("Publish public relay list")
        ui.await("published list shown") { ui.hasText("This replaces your published list of 1 relay.") }
        ui.click("Replace relay list")
        ui.await("relay list accepted") { relay.writes.drop(eventCount).any { it.kind == 10002 } && !model.start.value.profileBusy }
        assertEquals(listOf(listOf("r", relay.url.removeSuffix("/")), listOf("alt", "kept")), relay.writes.last { it.kind == 10002 }.tags)
        ui.back()
    }
}
