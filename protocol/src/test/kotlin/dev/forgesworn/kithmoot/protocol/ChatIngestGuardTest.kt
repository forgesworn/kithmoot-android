package dev.forgesworn.kithmoot.protocol

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatIngestGuardTest {
    @Test
    fun `bounds invalid decodes per pubkey while allowing other senders in the same window`() {
        val guard = ChatIngestGuard()
        val attacker = "aa".repeat(32)
        val honest = "bb".repeat(32)
        repeat(MAX_INVALID_CHAT_PER_PUBKEY) {
            assertTrue(guard.admit(attacker, "wss://relay.example/", 1_000))
            guard.recordInvalid(attacker, "wss://relay.example/", 1_000)
        }
        assertFalse(guard.admit(attacker, "wss://relay.example/", 1_000))
        assertTrue(guard.admit(honest, "wss://relay.example/", 1_000))
    }

    @Test
    fun `isolates invalid flood per relay and protects known devices`() {
        val guard = ChatIngestGuard()
        val member = "cc".repeat(32)
        val newcomer = "dd".repeat(32)
        guard.markKnownDevice(member)

        repeat(MAX_INVALID_CHAT_PER_RELAY) { index ->
            val key = index.toString(16).padStart(64, '0')
            assertTrue(guard.admit(key, "wss://flood.example/", 1_000))
            guard.recordInvalid(key, "wss://flood.example/", 1_000)
        }

        assertFalse(guard.admit(newcomer, "wss://flood.example/", 1_000))
        assertTrue(guard.admit(member, "wss://flood.example/", 1_000))
        assertTrue(guard.admit(newcomer, "wss://clean.example/", 1_000))
    }

    @Test
    fun `caps global invalid decodes and recovers after window rolls over`() {
        val guard = ChatIngestGuard()
        val member = "ee".repeat(32)
        guard.markKnownDevice(member)

        repeat(MAX_INVALID_CHAT_GLOBAL) { index ->
            val key = (index + 1).toString(16).padStart(64, '0')
            assertTrue(guard.admit(key, null, 1_000))
            guard.recordInvalid(key, null, 1_000)
        }

        val stranger = "ff".repeat(32)
        assertFalse(guard.admit(stranger, null, 1_000))
        assertTrue(guard.admit(member, null, 1_000))
        assertTrue(guard.admit(stranger, null, 1_000, externalKnown = true))
        assertTrue(guard.admit(stranger, null, 1_000 + CHAT_FLOOD_WINDOW_SECONDS))
    }

    @Test
    fun `admits a 500-message EOSE history burst without dropping valid messages`() {
        val guard = ChatIngestGuard()
        repeat(500) { index ->
            val key = (index + 10).toString(16).padStart(64, '0')
            assertTrue(guard.admit(key, "wss://relay.example/", 1_000))
            guard.recordValid(key)
        }
        assertTrue(MAX_CHAT_DECODES_PER_WINDOW >= 2048)
    }
}
