package dev.forgesworn.kithmoot.vectors

import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.protocol.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class RoomMessageTimerVectorsTest {
    private val vectors = Json.parseToJsonElement(requireNotNull(javaClass.getResourceAsStream("/room-message-timer-v1.json"))
        .bufferedReader().use { it.readText() }).jsonObject
    private val room = vectors.getValue("roomId").jsonPrimitive.content
    private val authority = vectors.getValue("authority").jsonPrimitive.content
    private val settings = vectors.getValue("settings").jsonArray.map { it.jsonObject }

    @Test fun `shared vectors verify exact digests and control round trips`() {
        for (setting in settings) {
            val json = setting.getValue("control").jsonObject
            val timer = requireNotNull(decodeRoomMessageTimer(json.toString()))
            assertEquals(setting.getValue("digest").jsonPrimitive.content, roomMessageTimerDigest(room.uppercase(), timer.version, timer.seconds).toHex())
            assertEquals(json, Json.parseToJsonElement(encodeRoomMessageTimer(timer)))
            assertTrue(verifyRoomMessageTimer(room, authority.uppercase(), timer))
            assertFalse(verifyRoomMessageTimer("cd".repeat(32), authority, timer))
            assertFalse(verifyRoomMessageTimer(room, "cd".repeat(32), timer))
            assertFalse(verifyRoomMessageTimer(room, authority, timer.copy(seconds = if (timer.seconds == 0L) 300 else 0)))
        }
    }

    @Test fun `requires a verified current policy and suspends conflicting equal versions`() {
        val (first, second, conflicting) = settings.map { requireNotNull(decodeRoomMessageTimer(it.getValue("control").toString())) }
        val state = RoomMessageTimers(room, authority)
        assertThrows(IllegalStateException::class.java) { state.forSend(room, first.version) }
        assertFalse(state.apply(first, first.version - 1))
        assertFalse(state.apply(first.copy(sig = "0".repeat(128)), first.version))
        assertTrue(state.apply(first, first.version))
        assertEquals(first, state.forSend(room.uppercase(), first.version))
        assertThrows(IllegalStateException::class.java) { state.forSend(room, first.version - 1) }
        assertThrows(IllegalStateException::class.java) { state.forSend("cd".repeat(32), first.version) }
        assertTrue(state.apply(second, second.version))
        assertFalse(state.apply(first, second.version))
        assertFalse(state.apply(second, second.version))
        assertFalse(state.apply(conflicting, second.version))
        assertThrows(IllegalStateException::class.java) { state.forSend(room, second.version) }
        assertFalse(state.apply(second, second.version))
        assertThrows(IllegalStateException::class.java) { state.forSend(room, second.version) }
        val version = second.version + 1
        val replacement = RoomMessageTimer(version, 300, Schnorr.sign(roomMessageTimerDigest(room, version, 300), ByteArray(32) { 0x11 }, ByteArray(32)).toHex())
        assertTrue(state.apply(replacement, version))
        assertEquals(replacement, state.forSend(room, version))
    }

    @Test fun `refuses malformed control shapes and noncanonical signature`() {
        val control = settings[0].getValue("control").toString()
        assertNull(decodeRoomMessageTimer(control.dropLast(1) + ",\"extra\":true}"))
        assertNull(decodeRoomMessageTimer(control.replace("1800000000", "\"1800000000\"")))
        assertNull(decodeRoomMessageTimer(control.replace("300", "301")))
        assertNull(decodeRoomMessageTimer(control.replace("1800000000", "9007199254740991")))
        val timer = requireNotNull(decodeRoomMessageTimer(control))
        assertFalse(verifyRoomMessageTimer(room, authority, timer.copy(sig = timer.sig.uppercase())))
        assertNull(decodeRoomMessageTimer(control.replace(timer.sig, timer.sig.uppercase())))
    }
}
