package dev.forgesworn.kithmoot.session

import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.media.LocalSpeechBackend
import dev.forgesworn.kithmoot.media.OfflineSpeechController
import dev.forgesworn.kithmoot.media.OfflineSpeechPreferences
import dev.forgesworn.kithmoot.media.SpeechResult
import dev.forgesworn.kithmoot.media.isLoopbackSpeechUrl
import dev.forgesworn.kithmoot.protocol.AgentFileCapabilities
import dev.forgesworn.kithmoot.protocol.RoomMessageTimers
import dev.forgesworn.kithmoot.protocol.RosterEntry
import dev.forgesworn.kithmoot.protocol.assessStagedFilesForAgents
import dev.forgesworn.kithmoot.protocol.RoomAgentCapabilitySubject
import dev.forgesworn.kithmoot.protocol.StagedFileInfo
import dev.forgesworn.kithmoot.protocol.createDeviceCredential
import dev.forgesworn.kithmoot.protocol.deriveRoom
import dev.forgesworn.kithmoot.protocol.signRoomMessageTimer
import dev.forgesworn.kithmoot.storage.ConversationHistory
import dev.forgesworn.kithmoot.storage.RoomStorage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoadmapAppTracksTest {

    private fun memoryRoomStorage(): RoomStorage {
        var bytes: ByteArray? = null
        return object : RoomStorage {
            override fun read(): ByteArray? = bytes?.copyOf()
            override fun write(data: ByteArray) { bytes = data.copyOf() }
            override fun reset() { bytes = null }
        }
    }

    @Test
    fun `disappearing messages with voice notes encode, decode, stay out of durable history and expire`() {
        val now = 1_800_000_000L
        val room = deriveRoom(ByteArray(32) { 17 })
        val authoritySk = ByteArray(32) { (it + 3).toByte() }
        val authorityPk = Schnorr.publicKey(authoritySk).toHex()
        val personSk = ByteArray(32) { (it + 11).toByte() }
        val deviceSk = ByteArray(32) { (it + 23).toByte() }
        val personPk = Schnorr.publicKey(personSk).toHex()
        val devicePk = Schnorr.publicKey(deviceSk).toHex()
        val credential = createDeviceCredential(personSk, devicePk, room.roomId, expiresAt = now + 7_200L, createdAt = now)

        val timers = RoomMessageTimers(room.roomId, authorityPk)
        assertTrue(timers.apply(signRoomMessageTimer(room.roomId, now, 300L, authoritySk), now))

        val voiceAttachment = ChatAttachment(
            url = "https://files.example.invalid/${"11".repeat(32)}",
            sha256 = "11".repeat(32),
            key = "22".repeat(32),
            name = "Voice note.ogg",
            type = "audio/ogg;codecs=opus",
            size = 4096L,
        )
        val event = encodeChatEvent(
            body = "Voice note",
            participant = personPk,
            credential = credential,
            roomId = room.roomId,
            roomKey = room.roomKey,
            deviceSecretKey = deviceSk,
            sentAt = now,
            attachments = listOf(voiceAttachment),
            disappearsAt = now + 300L,
        )
        assertEquals(now + 300L, chatEventDeadline(event))

        // Live decode succeeds with matching timer and fails without timer or after expiry.
        val decoded = decodeChatEvent(event, room.roomId, room.roomKey, now + 10L, messageTimers = timers)
        assertNotNull(decoded)
        assertEquals(now + 300L, decoded!!.disappearsAt)
        assertEquals(1, decoded.attachments.size)
        assertNull(decodeChatEvent(event, room.roomId, room.roomKey, now + 10L, messageTimers = null))
        assertNull(decodeChatEvent(event, room.roomId, room.roomKey, now + 300L, messageTimers = timers))

        // ConversationHistory never archives disappearing messages to disk.
        val history = ConversationHistory(memoryRoomStorage(), "scope-disappearing")
        val permanent = decoded.copy(id = "perm-1", body = "Stays", disappearsAt = null)
        val merged = history.merge(epoch = 0, additions = listOf(decoded, permanent), now = now) { true }
        assertNotNull(merged)
        assertEquals(listOf("perm-1"), merged!!.messages.map { it.id })
    }

    @Test
    fun `participant exposes freshest agent fileCapabilities for local pre-Send guidance`() {
        val now = 1_800_000_000L
        val room = deriveRoom(ByteArray(32) { 19 })
        val agentSk = ByteArray(32) { (it + 5).toByte() }
        val device1Sk = ByteArray(32) { (it + 31).toByte() }
        val device2Sk = ByteArray(32) { (it + 37).toByte() }
        val agentPk = Schnorr.publicKey(agentSk).toHex()
        val dev1Pk = Schnorr.publicKey(device1Sk).toHex()
        val dev2Pk = Schnorr.publicKey(device2Sk).toHex()
        val cred1 = createDeviceCredential(agentSk, dev1Pk, room.roomId, expiresAt = now + 7_200L, createdAt = now)
        val cred2 = createDeviceCredential(agentSk, dev2Pk, room.roomId, expiresAt = now + 7_200L, createdAt = now)

        val participant = Participant(
            participant = agentPk,
            devices = listOf(
                RosterEntry(
                    participant = agentPk, device = dev1Pk, credential = cred1, updatedAt = now - 60,
                    name = "Tally", agent = true,
                    fileCapabilities = AgentFileCapabilities(listOf("text/plain"), maxBytes = 1024L, updatedAt = now - 60),
                ),
                RosterEntry(
                    participant = agentPk, device = dev2Pk, credential = cred2, updatedAt = now - 5,
                    name = "Tally", agent = true,
                    fileCapabilities = AgentFileCapabilities(listOf("text/plain", "image/*"), maxBytes = 4096L, updatedAt = now - 5),
                ),
            ),
            micDevice = null,
            monitorDevice = null,
        )
        assertEquals(listOf("text/plain", "image/*"), participant.fileCapabilities?.accepts)

        val guidance = assessStagedFilesForAgents(
            files = listOf(StagedFileInfo("note.txt", "text/plain", 500L), StagedFileInfo("deck.pdf", "application/pdf", 500L)),
            agents = listOf(RoomAgentCapabilitySubject(agentPk, "Tally", present = true, capabilities = participant.fileCapabilities)),
            nowSeconds = now,
            humanRecipientCount = 1,
        )
        assertTrue(guidance.hasWarning)
        assertTrue(guidance.lines.first().contains("note.txt"))
        assertTrue(guidance.lines.first().contains("deck.pdf"))
        assertTrue(guidance.memberNotice!!.contains("People in this room can still receive every file."))
    }

    @Test
    fun `offline speech refuses cloud URLs, stops on call entry and purges expired derived text`() = runBlocking {
        assertTrue(isLoopbackSpeechUrl("http://127.0.0.1:8080/transcribe"))
        assertTrue(isLoopbackSpeechUrl("http://[::1]:8080/transcribe"))
        assertTrue(isLoopbackSpeechUrl("http://localhost:9000"))
        assertFalse(isLoopbackSpeechUrl("https://api.openai.com/v1/audio"))
        assertFalse(isLoopbackSpeechUrl("https://speech.example.com/v1"))

        var clock = 1_800_000_000L
        val gate = CompletableDeferred<Unit>()
        val backend = object : LocalSpeechBackend {
            override val name = "On-Device Local"
            override val supportedLanguages = setOf("en", "fr")
            override suspend fun transcribe(audioBytes: ByteArray, mimeType: String, language: String?): String {
                gate.await()
                return "Local transcript"
            }
            override suspend fun dictate(language: String?): String = "Draft to review before send"
            override suspend fun translate(text: String, targetLanguage: String): String = "Bonjour"
        }

        val controller = OfflineSpeechController(backendProvider = { backend }, nowSeconds = { clock })
        // Off by default (opt-in only).
        assertTrue(controller.dictateDraft("en") is SpeechResult.Unavailable)

        // Rejects non-loopback endpoint.
        var threw = false
        try {
            controller.configure(OfflineSpeechPreferences(enabled = true, localEndpoint = "https://cloud.example/stt"))
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)

        controller.configure(OfflineSpeechPreferences(enabled = true, localEndpoint = "http://127.0.0.1:8080"))

        // Honest unavailable language without cloud fallback.
        val missingLang = controller.translateMessage("m1", "Hello", "ja")
        assertTrue(missingLang is SpeechResult.Unavailable)

        // Dictation returns editable draft text; translation inherits disappearing expiry (G32).
        val draft = controller.dictateDraft("en") as SpeechResult.Ok
        assertEquals("Draft to review before send", draft.text)
        val translated = controller.translateMessage("m-exp", "Hello", "fr", expiresAt = clock + 60L) as SpeechResult.Ok
        assertEquals("Bonjour", translated.text)
        assertNotNull(controller.getTranslation("m-exp", "fr"))

        // Expiry immediately purges derived text (G32).
        clock += 60L
        assertNull(controller.getTranslation("m-exp", "fr"))

        // Retraction purge immediately clears derived text.
        controller.translateMessage("m-ret", "Hello", "fr", expiresAt = null)
        assertEquals(1, controller.purgeForMessage("m-ret"))
        assertNull(controller.getTranslation("m-ret", "fr"))

        // Call entry cancels active transcription immediately.
        val inFlight = async { controller.transcribeVoiceNote("m-call", byteArrayOf(1, 2, 3), "audio/ogg", language = "en") }
        delay(25)
        controller.cancelForCall()
        assertEquals(SpeechResult.Cancelled, inFlight.await())
    }
}
