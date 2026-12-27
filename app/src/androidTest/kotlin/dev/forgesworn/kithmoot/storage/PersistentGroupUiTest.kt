package dev.forgesworn.kithmoot.storage

import dev.forgesworn.kithmoot.ui.start.roomLabel
import android.os.Process
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.forgesworn.kithmoot.KithMootApplication
import dev.forgesworn.kithmoot.MainActivity
import dev.forgesworn.kithmoot.epoch.activeEpochFor
import dev.forgesworn.kithmoot.protocol.*
import dev.forgesworn.kithmoot.relay.RelayChoice
import dev.forgesworn.kithmoot.session.decodeChatEvent
import dev.forgesworn.kithmoot.ui.RoomViewModel
import dev.forgesworn.kithmoot.ui.Stage
import kotlinx.serialization.json.*
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.util.Properties
import java.util.Collections

/** Real installed app, Keystore and WebSockets. All rooms and relay data are synthetic. */
@RunWith(AndroidJUnit4::class)
class PersistentGroupUiTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)
    private val ui = RecoveryUi()
    private val app get() = ApplicationProvider.getApplicationContext<KithMootApplication>()
    private val marker get() = File(app.noBackupFilesDir, "group-restart-test.properties")
    private val fixture get() = Json.parseToJsonElement(InstrumentationRegistry.getInstrumentation().context.assets
        .open("persistent-group-web.json").bufferedReader().use { it.readText() }).jsonObject
    private var relay: StoredGroupRelay? = null

    @After fun closeRelay() { relay?.close() }

    private fun reset() {
        ui.home()
        lateinit var model: RoomViewModel
        activity.scenario.onActivity { model = ViewModelProvider(it)[RoomViewModel::class.java] }
        // The header is visible in both stages. Leave changes the screen before
        // its IO teardown finishes; clearing storage must wait for that work.
        ui.await("idle start screen before clearing the room fixture") {
            model.stage.value == Stage.START && !model.start.value.busy && !model.start.value.loadingRooms
        }
        app.savedRooms.reset()
        activity.scenario.onActivity { model.refreshSavedRooms() }
        ui.home()
    }

    private fun chooseRelay(url: String) {
        activity.scenario.onActivity {
            val model = ViewModelProvider(it)[RoomViewModel::class.java]
            assertNull(model.saveAccountRelays(model.accountRelayChoices() + RelayChoice(url)))
        }
    }

    /** Saves [choices] as the account's whole relay list, and returns the list it replaced. */
    private fun useRelays(choices: List<RelayChoice>): List<RelayChoice> {
        lateinit var before: List<RelayChoice>
        activity.scenario.onActivity {
            val model = ViewModelProvider(it)[RoomViewModel::class.java]
            before = model.accountRelayChoices()
            assertNull(model.saveAccountRelays(choices))
        }
        return before
    }

    private fun webLink(server: StoredGroupRelay): String {
        val invitation = decodeInvitationUrl(fixture.getValue("url").jsonPrimitive.content)!!.invitation
        return encodeInvitationUrl("https://kithmoot.forgesworn.dev/j/", invitation, listOf(server.url))
    }

    @Test fun creates_with_a_signed_moderated_call() {
        val server = StoredGroupRelay().also { relay = it }
        reset()
        chooseRelay(server.url)
        ui.replace("Room name (optional)", "Moderated from creation")
        ui.click("Moderated call")
        ui.click("Start a room")
        ui.await("the new moderated room and its stage controls") {
            ui.hasText("Moderation") && ui.hasText("Meeting mode is on. No hands raised.")
        }
        val record = requireNotNull(app.savedRooms.get(app.savedRooms.list().single().id))
        val now = System.currentTimeMillis() / 1000
        val epoch = requireNotNull(activeEpochFor(record, app.roomEpochs.get(record.id)))
        val signed = server.snapshot().asSequence()
            .mapNotNull { decodeChatEvent(it, epoch.id, epoch.key, now, record.policy, "control", credentialRoomId = record.id) }
            .mapNotNull { decodeMeetingOp(it.body) }
            .single()
        assertTrue(signed.policy.on)
        assertEquals(listOf(record.participant), signed.policy.speakers)
        assertTrue(verifyMeetingPolicy(record.id, signed.policy, signed.sig, requireNotNull(record.authority)))
        assertNull(signed.audio)
        assertNull(record.pendingModerationAt)
    }

    @Test fun creates_live_audio_with_the_gallery_collapsed_and_capture_off() {
        val server = StoredGroupRelay().also { relay = it }
        reset()
        chooseRelay(server.url)
        ui.replace("Room name (optional)", "Live audio from creation")
        ui.click("Live audio")
        ui.click("Start a room")
        lateinit var model: RoomViewModel
        activity.scenario.onActivity { model = ViewModelProvider(it)[RoomViewModel::class.java] }
        ui.await("the host joined Live audio", timeoutMs = 45_000) {
            model.room.value.onCall && model.room.value.liveAudio && ui.hasText("Show video")
        }
        assertFalse(model.room.value.micOn)
        assertFalse(model.room.value.cameraOn)
        val record = requireNotNull(app.savedRooms.get(model.room.value.roomId))
        val now = System.currentTimeMillis() / 1000
        val epoch = requireNotNull(activeEpochFor(record, app.roomEpochs.get(record.id)))
        val signed = server.snapshot().asSequence()
            .mapNotNull { decodeChatEvent(it, epoch.id, epoch.key, now, record.policy, "control", credentialRoomId = record.id) }
            .mapNotNull { decodeMeetingOp(it.body) }
            .first()
        assertEquals(listOf(record.participant), signed.policy.speakers)
        assertTrue(verifyAudioMeeting(record.id, signed.policy.version, requireNotNull(signed.audio), requireNotNull(record.authority)))
        assertNull(record.pendingModerationAt)
        ui.click("Show video")
        ui.await("gallery is visible") { ui.hasText("Show audio stage") }
        ui.click("Show audio stage")
        ui.await("gallery is collapsed again") { ui.hasText("Show video") }
    }

    @Test fun a_create_and_join_web_group() {
        val server = StoredGroupRelay().also { relay = it }
        reset()
        chooseRelay(server.url)
        ui.replace("Room name (optional)", "Native persistent group")
        ui.click("Start a room")
        ui.room()
        val created = app.savedRooms.get(app.savedRooms.list().single().id)!!
        assertTrue(created.invitation!!.invitation.persistent)
        assertNotNull(created.host(System.currentTimeMillis() / 1000))
        assertTrue(server.snapshot().any { decodePersistentInvitation(it, created.invitation!!.invitation) != null })
        activity.scenario.onActivity { ViewModelProvider(it)[RoomViewModel::class.java].rotateInvitation() }
        ui.await("stored replacement link") { app.savedRooms.get(created.id)?.joinUrl != created.joinUrl }
        val rotated = app.savedRooms.get(created.id)!!
        assertTrue(rotated.invitation!!.invitation.persistent)
        assertEquals(created.authority, rotated.invitation!!.invitation.canonicalInviter)
        assertEquals(created.participant, rotated.participant)
        assertTrue(rotated.retirements.any { decodeInvitationRetirement(it, created.invitation!!.invitation) })
        // The replacement is saved before publication. This journey clears the
        // local record and must first establish the relay's retired-link proof.
        ui.await("published retirement of the previous group link") {
            server.snapshot().any { decodeInvitationRetirement(it, created.invitation!!.invitation) }
        }
        ui.click("Back to chats")
        reset()
        activity.scenario.onActivity { ViewModelProvider(it)[RoomViewModel::class.java].joinFromUrl(created.joinUrl) }
        ui.await("retirement of previous group link") { ui.hasText("This invite link is no longer valid. Ask somebody in the room for its current invite link.") }
        ui.home()
        activity.scenario.onActivity { ViewModelProvider(it)[RoomViewModel::class.java].joinFromUrl(rotated.joinUrl) }
        ui.room()
        assertEquals(created.id, app.savedRooms.list().single().id)
        ui.click("Back to chats")
        reset()
        // Nobody serves the web fixture. Admission can only come from relay storage.
        server.events.add(NostrEvent.fromJson(fixture.getValue("event")))
        activity.scenario.onActivity { ViewModelProvider(it)[RoomViewModel::class.java].joinFromUrl(webLink(server)) }
        ui.room()
        val saved = app.savedRooms.get(app.savedRooms.list().single().id)!!
        assertEquals(fixture.getValue("room").jsonPrimitive.content, saved.id)
        assertNull(saved.host(System.currentTimeMillis() / 1000))
        assertFalse(server.snapshot().any { it.kind == KIND_INVITATION_REQUEST })
        val identity = saved.identity(System.currentTimeMillis() / 1000 + 4 * 24 * 60 * 60)
        Properties().apply {
            setProperty("id", saved.id)
            setProperty("name", saved.name)
            setProperty("participant", identity.participant)
            setProperty("device", identity.devicePubkey)
            setProperty("pid", Process.myPid().toString())
        }.also { expected -> marker.outputStream().use { expected.store(it, "Synthetic group identifiers only") } }
    }

    @Test fun b_reopen_without_relay_or_creator() {
        assertTrue("Run a_create_and_join_web_group first", marker.isFile)
        val expected = Properties().apply { marker.inputStream().use { load(it) } }
        if (InstrumentationRegistry.getArguments().getString("requireRestart") == "true") {
            assertNotEquals(expected.getProperty("pid"), Process.myPid().toString())
        }
        ui.home()
        ui.click(roomLabel(expected.getProperty("name"), expected.getProperty("id")))
        ui.room()
        activity.scenario.onActivity {
            val state = ViewModelProvider(it)[RoomViewModel::class.java].room.value
            assertEquals(expected.getProperty("id"), state.roomId)
            assertEquals(expected.getProperty("participant"), state.selfParticipant)
            assertEquals(expected.getProperty("device"), state.selfDevice)
            assertFalse(state.canRotateInvitation)
            assertFalse(state.micOn)
            assertFalse(state.cameraOn)
            assertFalse(state.screenOn)
        }
    }

    @Test fun d_shared_work_survives_initial_epoch_and_real_room_entry() {
        val server = StoredGroupRelay().also { relay = it }
        reset()
        chooseRelay(server.url)
        // The self-destruct journey leaves a tombstone, so this is a
        // returning home even after the saved-room fixture is cleared.
        ui.await("room creation entry point") { ui.hasText("Start a room") || ui.hasText("New room") }
        if (!ui.hasText("Start a room")) ui.newRoom()
        ui.replace("Room name (optional)", "Shared work entry")
        ui.click("Start a room")
        ui.room()
        lateinit var model: RoomViewModel
        activity.scenario.onActivity { model = ViewModelProvider(it)[RoomViewModel::class.java] }
        ui.await("verified shared work after initial room state") { model.room.value.work.ready }
        // A room with no tasks has no Board tab yet: the first starts from ⋮.
        ui.click("More for this room"); ui.click("New task…")
        ui.await("empty shared work") { ui.hasText("No shared work yet") }
        ui.assertEnabled("New task", true)
        // Exercise the production view model and journal, not a replacement UI callback.
        activity.scenario.onActivity {
            model.submitWork(null, buildJsonObject {
                put("op", "create")
                put("objective", "Verify native room entry")
                put("criteria", "The task survives leaving and reopening this room")
                put("owner", model.room.value.selfParticipant)
            }, null)
        }
        ui.await("confirmed assignment") { model.room.value.work.assignments.size == 1 && !model.room.value.workBusy }
        ui.await("rendered native assignment") { ui.hasText("Verify native room entry") }
        val original = model.room.value.work.assignments.single()
        assertEquals("offered", original.status)
        assertEquals(0, model.room.value.work.pendingSends)
        assertFalse(model.room.value.micOn)
        assertFalse(model.room.value.cameraOn)
        val saved = app.savedRooms.list().single()
        ui.click("Back to chats")
        ui.home()
        ui.click(saved.name)
        ui.room()
        ui.await("reopened work") { model.room.value.work.ready && model.room.value.work.assignments.any { it.id == original.id } }
        assertEquals(original, model.room.value.work.assignments.single())
        // The room has a task now, so it has its Board tab.
        if (!ui.hasText("Shared work")) ui.click("Board")
        ui.await("restored task on screen") { ui.hasText("Verify native room entry") }
        val picture = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(app.getExternalFilesDir("ui-proof"), "shared-work-entry.png").outputStream().use {
            picture.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        picture.recycle()
        ui.click("Back to chats")
        AssignmentVault(app, saved.id, original.creator).reset()
    }

    @Test fun c_refused_publication_and_retired_web_link_stay_outside_room() {
        val server = StoredGroupRelay().also { relay = it; it.rejectPublications = true }
        reset()
        // The only relay: a new group is offered to every chosen relay as it
        // connects, so a public one that took it would make the room after all.
        val before = useRelays(listOf(RelayChoice(server.url)))
        ui.click("Start a room")
        ui.await("publication rejection") { ui.hasText("The relays refused this group invitation. Try again or choose another relay.") }
        assertTrue(app.savedRooms.list().isEmpty())
        ui.home()
        ui.assertEnabled("Start a room", true)
        server.events.add(NostrEvent.fromJson(fixture.getValue("event")))
        server.events.add(NostrEvent.fromJson(fixture.getValue("retirement")))
        activity.scenario.onActivity { ViewModelProvider(it)[RoomViewModel::class.java].joinFromUrl(webLink(server)) }
        ui.await("retired invitation") { ui.hasText("This invite link is no longer valid. Ask somebody in the room for its current invite link.") }
        assertTrue(app.savedRooms.list().isEmpty())
        // The saved list outlives this test, and later ones add to it.
        useRelays(before)
    }
}

private class StoredGroupRelay : AutoCloseable {
    val events: MutableList<NostrEvent> = Collections.synchronizedList(mutableListOf())
    @Volatile var rejectPublications = false
    private val server = MockWebServer()
    val url: String get() = server.url("/").toString().replace("http://", "ws://")
    fun snapshot(): List<NostrEvent> = synchronized(events) { events.toList() }
    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    val frame = Json.parseToJsonElement(text).jsonArray
                    when (frame[0].jsonPrimitive.content) {
                        "EVENT" -> {
                            val event = NostrEvent.fromJson(frame[1])
                            val accepted = !rejectPublications && Events.verify(event)
                            if (accepted) events.add(event)
                            webSocket.send("""["OK","${event.id}",$accepted,""]""")
                        }
                        "REQ" -> {
                            val id = frame[1].jsonPrimitive.content
                            val filters = frame.drop(2).map { it.jsonObject }
                            snapshot().filter { event -> filters.any { matches(it, event) } }.forEach {
                                webSocket.send("""["EVENT","$id",${it.toJson()}]""")
                            }
                            webSocket.send("""["EOSE","$id"]""")
                        }
                    }
                }
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, reason) }
            })
        }
        server.start()
    }
    override fun close() = server.close()
    private fun matches(filter: JsonObject, event: NostrEvent): Boolean {
        if (filter["kinds"]?.jsonArray?.none { it.jsonPrimitive.int == event.kind } == true) return false
        if (filter["authors"]?.jsonArray?.none { it.jsonPrimitive.content == event.pubkey } == true) return false
        return filter.filterKeys { it.startsWith("#") }.all { (key, values) ->
            event.tags.any { it.size >= 2 && it[0] == key.drop(1) && values.jsonArray.any { value -> value.jsonPrimitive.content == it[1] } }
        }
    }
}
