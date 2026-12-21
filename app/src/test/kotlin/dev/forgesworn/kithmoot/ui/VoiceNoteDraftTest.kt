package dev.forgesworn.kithmoot.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertContentEquals

class VoiceNoteDraftTest {
    private class Capture : VoiceNoteCapture {
        var starts = 0
        var reads = 0
        var closes = 0
        var plays = 0
        var length = 3L
        lateinit var limit: () -> Unit
        lateinit var error: () -> Unit
        override fun start(onLimit: () -> Unit, onError: () -> Unit) { starts++; limit = onLimit; error = onError }
        override fun stop() = length
        override fun listen(onError: () -> Unit) { plays++; error = onError }
        override fun read(): ByteArray { reads++; return byteArrayOf(1, 2, 3) }
        override fun close() { closes++ }
    }

    private val capture = Capture()
    private var allowed = true
    private var phase = VoiceNoteDraft.Phase.IDLE
    private val draft = VoiceNoteDraft(capture, { allowed }, { phase = it })

    @Test fun `the two minute limit and preview never release audio for upload`() {
        assertEquals(120_000, VOICE_NOTE_MAX_MS)
        draft.record()
        draft.record()
        assertEquals(1, capture.starts)
        assertNull(draft.take())
        capture.limit()
        draft.listen()
        assertEquals(1, capture.plays)
        assertEquals(VoiceNoteDraft.Phase.READY, phase)
        assertEquals(0, capture.reads)
        assertContentEquals(byteArrayOf(1, 2, 3), draft.take())
        assertNull(draft.take())
        assertEquals(1, capture.closes)
    }

    @Test fun `discard while recording ignores late recorder callbacks`() {
        draft.record()
        draft.close()
        capture.limit()
        capture.error()
        assertNull(draft.take())
        assertEquals(VoiceNoteDraft.Phase.CLOSED, phase)
        assertEquals(1, capture.closes)
        assertEquals(0, capture.reads)
    }

    @Test fun `permission after dismissal cannot start recording`() {
        draft.close()
        draft.record()
        assertEquals(0, capture.starts)
    }

    @Test fun `a blocked microphone never starts`() {
        allowed = false
        draft.record()
        assertEquals(0, capture.starts)
        assertEquals(1, capture.closes)
    }

    @Test fun `a call or mask change during review prevents attachment`() {
        draft.record()
        draft.stop()
        allowed = false
        assertNull(draft.take())
        assertEquals(1, capture.closes)
        assertEquals(0, capture.reads)
    }

    @Test fun `errors from capture and playback each discard exactly once`() {
        for (preview in listOf(false, true)) {
            val input = Capture()
            val note = VoiceNoteDraft(input, { true }, { phase = it })
            note.record()
            if (preview) { note.stop(); note.listen() }
            input.error()
            input.limit()
            assertEquals(VoiceNoteDraft.Phase.FAILED, phase)
            assertNull(note.take())
            note.close()
            assertEquals(1, input.closes)
            assertEquals(0, input.reads)
        }
    }

    @Test fun `ordinary room allows recording but calls and unavailable file sharing block it`() {
        val room = RoomState(roomId = "example")
        assertEquals(false, room.voiceNoteBlocked())
        for (busy in listOf(
            room.copy(onCall = true), room.copy(currentCall = CallSummary(null, 2, 1)),
            room.copy(callOtherDevices = 1), room.copy(pendingCallAudio = CallJoinAudio.WITHOUT_AUDIO), room.copy(callChanging = true),
            room.copy(callRelayPending = true), room.copy(chatOnly = true), room.copy(micOn = true),
            room.copy(screenOn = true), room.copy(cameraOn = true), room.copy(anonymous = true),
            room.copy(requiresRoomStorage = true), room.copy(roomStorageNodes = emptyList()),
            room.copy(mediaBusy = true), room.copy(fileNotice = FileNotice("example", null)),
        )) assertEquals(true, busy.voiceNoteBlocked())
    }

    @Test fun `empty and oversized captures fail closed`() {
        assertEquals(10 * 1024 * 1024, VOICE_NOTE_MAX_BYTES)
        for (size in listOf(0L, VOICE_NOTE_MAX_BYTES + 1L)) {
            val input = Capture().also { it.length = size }
            val note = VoiceNoteDraft(input, { true }, { phase = it })
            note.record()
            note.stop()
            assertEquals(VoiceNoteDraft.Phase.FAILED, phase)
            assertNull(note.take())
            assertEquals(1, input.closes)
        }
    }
}
