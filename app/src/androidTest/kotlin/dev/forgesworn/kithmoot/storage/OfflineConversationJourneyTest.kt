package dev.forgesworn.kithmoot.storage

import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.forgesworn.kithmoot.KithMootApplication
import dev.forgesworn.kithmoot.MainActivity
import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.projects.ProjectTestRelay
import dev.forgesworn.kithmoot.protocol.*
import dev.forgesworn.kithmoot.session.*
import dev.forgesworn.kithmoot.ui.RoomViewModel
import dev.forgesworn.kithmoot.ui.Stage
import androidx.compose.ui.text.input.TextFieldValue
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Run seed and confirmOffline in separate instrumentation processes. The loopback relay ends with seed. */
@RunWith(AndroidJUnit4::class)
class OfflineConversationJourneyTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)
    private val ui = RecoveryUi(freshNodes = true, declineBackgroundBatteryAsk = true)
    private val app get() = ApplicationProvider.getApplicationContext<KithMootApplication>()
    private val names = listOf("Offline test workshop", "Offline test planning")
    private fun model(): RoomViewModel {
        lateinit var model: RoomViewModel
        activity.scenario.onActivity { model = ViewModelProvider(it)[RoomViewModel::class.java] }
        return model
    }

    @Test fun seed() {
        val model = model()
        ProjectTestRelay().use { relay ->
            for (name in names) {
                ui.home()
                check(app.savedRooms.list().none { it.name == name }) { "Use a fresh disposable fixture" }
                val now = System.currentTimeMillis() / 1000
                val secret = Entropy.bytes(32)
                val room = deriveRoom(secret)
                val who = PrimaryIdentity.create(room.roomId, now + 86400, now)
                val host = createRoomInvitation(true)
                val relays = listOf(relay.url)
                val saved = SavedRoom.create(secret, who, encodeInvitationUrl("https://kithmoot.example/j/", host.invitation, relays),
                    relays, name, now, host, host.invitation.canonicalInviter)
                app.savedRooms.saveNew(saved)
                if (name == names.first()) java.io.File(app.noBackupFilesDir, "offline-journey-room-id").writeText(saved.id)
                val event = encodeChatEvent("Last exchange in $name", who.participant, who.credential, room.roomId,
                    room.roomKey, who.deviceSecretKey, now)
                relay.publish(event)
                if (name == names.first()) {
                    val oldAt = now - 90L * 86_400
                    val then = PrimaryIdentity.create(room.roomId, oldAt + 3600, oldAt)
                    fun historical(body: String, at: Long, reply: MessageRef? = null, files: List<ChatAttachment> = emptyList()) =
                        requireNotNull(decodeChatEvent(encodeChatEvent(body, then.participant, then.credential, room.roomId,
                            room.roomKey, then.deviceSecretKey, at, reply = reply, attachments = files), room.roomId, room.roomKey, at))
                    val original = historical("Minutes from the previous quarter", oldAt)
                    val file = ChatAttachment("https://files.example/" + "a".repeat(64), "a".repeat(64), "b".repeat(64), "Minutes-90days.pdf")
                    val reply = historical("Signed meeting record", oldAt + 1, refOf(original), listOf(file))
                    ConversationHistory.onDevice(app, saved.id, saved.participant, saved.devicePubkey)
                        .merge(0, listOf(original, reply), oldAt + 1) { true }
                    java.io.File(app.noBackupFilesDir, "offline-journey-port").writeText(java.net.URI(relay.url).port.toString())
                    java.io.File(app.noBackupFilesDir, "offline-journey-event").writeText(event.toJson().toString())
                }
                activity.scenario.onActivity { model.refreshSavedRooms() }
                ui.await("saved room row") { ui.hasText(name) }
                ui.click(name)
                ui.await("live authenticated chat") { model.room.value.chat.any { it.body == "Last exchange in $name" } }
                val target = refOf(model.room.value.chat.single { it.body == "Last exchange in $name" })
                ui.await("protected local history") { model.room.value.savedConversation?.messages?.any { refOf(it) == target } == true }
                val editor = requireNotNull(model.room.value.composerDraft)
                activity.scenario.onActivity { editor.edit(TextFieldValue("Reply in $name")); editor.answer(target) }
                runBlocking { editor.flush() }
                ui.room()
                ui.click("Back to chats")
                ui.await("room teardown") { model.stage.value == Stage.START && !model.start.value.busy }
            }
        }
    }

    @Test fun confirmReconnect() {
        val id = java.io.File(app.noBackupFilesDir, "offline-journey-room-id").readText()
        val port = java.io.File(app.noBackupFilesDir, "offline-journey-port").readText().toInt()
        val old = NostrEvent.fromJson(kotlinx.serialization.json.Json.parseToJsonElement(
            java.io.File(app.noBackupFilesDir, "offline-journey-event").readText()))
        val model = model()
        ui.home()
        ui.click(names.first())
        ui.await("saved message before reconnect") { ui.hasText("Last exchange in ${names.first()}") }
        val saved = requireNotNull(app.savedRooms.get(id))
        ProjectTestRelay(port).use { server ->
            server.publish(old)
            val now = System.currentTimeMillis() / 1000
            val who = saved.identity(now)
            val room = deriveRoom(saved.secret)
            server.publish(encodeChatEvent("Message after reconnect", who.participant, who.credential, id,
                room.roomKey, who.deviceSecretKey, now))
            ui.await("new live message after reconnect") { ui.hasText("Message after reconnect") }
            ui.await("replay merged without a second copy") {
                val rows = model.room.value.savedConversation?.messages.orEmpty()
                rows.count { it.body == "Last exchange in ${names.first()}" } == 1 && rows.count { it.body == "Message after reconnect" } == 1
            }
        }
    }

    @Test fun confirmOffline() {
        val model = model()
        for (name in names) {
            ui.home()
            ui.click(name)
            ui.await("cached exchange after process death") { ui.hasText("Last exchange in $name") }
            ui.await("draft belongs to this chat") { ui.hasText("Reply in $name") }
            val state = model.room.value
            assertEquals("Reply in $name", state.composerDraft?.value?.text)
            assertNotNull(state.composerDraft?.reply)
            assertEquals(1, state.savedConversation?.messages?.count { it.body == "Last exchange in $name" })
            if (name == names.first()) {
                if (!ui.hasDescription("Search in room")) ui.click("More for this room")
                ui.click("Search in room")
                ui.replace("Search messages or people", "Minutes-90days", awaitValue = true)
                // On a phone, the keyboard can cover the lower half of a matched reply.
                activity.scenario.onActivity {
                    it.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                        .hideSoftInputFromWindow(it.window.decorView.windowToken, 0)
                }
                ui.await("old saved file reference") { ui.hasDescription("File, Minutes-90days.pdf") }
                ui.click("Show in conversation")
                ui.await("context after jumping") {
                    !ui.hasText("Search messages or people") && ui.hasDescription("File, Minutes-90days.pdf") &&
                        (ui.hasText("Minutes from the previous quarter") || ui.hasDescription("Go to Somebody's message: Minutes from the previous quarter"))
                }
            }
            ui.click("Back to chats")
            ui.await("room teardown") { model.stage.value == Stage.START && !model.start.value.busy }
        }
    }
}
