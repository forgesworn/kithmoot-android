package dev.forgesworn.kithmoot.media

import dev.forgesworn.kithmoot.ui.HIDE_IP_NO_RELAY
import dev.forgesworn.kithmoot.ui.room.RELAY_MISSING_NOTICE
import dev.forgesworn.kithmoot.ui.room.relayMissingNote
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CallIceServersTest {
    @Test fun `custom login is attached only to its own relay with separate STUN`() {
        val relay = CallRelayConfig.parse("turn:private.example:3478,turns:private.example:5349", "friend", "test-secret")!!
        val servers = CallIceServers.resolve(relay)
        assertEquals(listOf("stun:private.example:3478"), servers.first().urls)
        assertEquals("", servers.first().password)
        assertEquals(relay.urls, servers.last().urls)
        assertEquals("friend", servers.last().username)
        assertEquals("test-secret", servers.last().password)
        assertTrue(CallIceServers.hasRelay(servers))
    }

    @Test fun `hiding the IP uses only the selected relay and never STUN`() {
        val relay = CallRelayConfig.parse("turn:private.example:3478,turns:private.example:5349", "friend", "test-secret")!!
        val servers = requireNotNull(CallIceServers.resolveRelayOnly(relay))
        assertEquals(1, servers.size)
        assertTrue(servers.all { it.urls.all { url -> url.startsWith("turn") } })
        assertEquals(relay.urls, servers.single().urls)
        assertEquals("friend", servers.single().username)
        assertEquals("test-secret", servers.single().password)
        assertNull(CallIceServers.resolveRelayOnly())
    }
    @Test fun `a call names Google's STUN then Cloudflare's, and no relay of its own`() {
        assertEquals(listOf("stun:stun.l.google.com:19302", "stun:stun.cloudflare.com:3478"), CallIceServers.DEFAULT_STUN_URLS)
        assertEquals(CallIceServers.STOCK_STUN, CallIceServers.DEFAULT_STUN_URLS)
        assertEquals(listOf(listOf("stun:stun.l.google.com:19302"), listOf("stun:stun.cloudflare.com:3478")), CallIceServers.resolve().map { it.urls })
        assertNull(CallIceServers.resolveRelayOnly())
    }

    @Test fun `the default relay follows the person's STUN, or the build's, and relay-only is the login alone`() {
        val login = CallRelayConfig.parse("turn:kithmoot.forgesworn.dev:3478,turns:kithmoot.forgesworn.dev:5349", "user", "test-secret")!!
        val servers = CallIceServers.resolveDefaultTurn(login, null, relayOnly = false)
        assertEquals(listOf(listOf("stun:stun.l.google.com:19302"), listOf("stun:stun.cloudflare.com:3478"), login.urls), servers.map { it.urls })
        assertEquals("user", servers.last().username)
        assertEquals("test-secret", servers.last().password)
        assertTrue(CallIceServers.hasRelay(servers))
        val own = CallStunConfig.parse("stun:mine.example:3478")!!
        assertEquals(listOf(listOf("stun:mine.example:3478"), login.urls), CallIceServers.resolveDefaultTurn(login, own, relayOnly = false).map { it.urls })
        val alone = CallIceServers.resolveDefaultTurn(login, null, relayOnly = true)
        assertEquals(listOf(login.urls), alone.map { it.urls })
    }

    @Test fun `your own STUN server comes before your relay's and the default`() {
        val relay = CallRelayConfig.parse("turn:private.example:3478", "friend", "test-secret")!!
        val own = CallStunConfig.parse("stun:mine.example:3478, stun:mine.example:3479")!!
        val servers = CallIceServers.resolve(relay, own)
        assertEquals(listOf(listOf("stun:mine.example:3478"), listOf("stun:mine.example:3479"), relay.urls), servers.map { it.urls })
        assertEquals("test-secret", servers.last().password)
        assertEquals(own.urls, CallIceServers.stunUrls(null, own))
        assertTrue(CallIceServers.resolve(null, own).none { it.urls.any { url -> "cloudflare" in url } })
    }

    @Test fun `a relay without a plain turn address and nothing of your own asks no STUN server`() {
        val relay = CallRelayConfig.parse("turns:private.example:5349", "friend", "test-secret")!!
        assertEquals(emptyList(), CallIceServers.stunUrls(relay))
        assertEquals(listOf(relay.urls), CallIceServers.resolve(relay).map { it.urls })
    }

    @Test fun `a build can name other STUN servers or none`() {
        assertEquals(emptyList(), CallIceServers.defaultStunUrls(""))
        assertEquals(listOf("stun:a.example:3478", "stun:b.example"), CallIceServers.defaultStunUrls("stun:a.example:3478, nonsense, stun:b.example"))
        assertEquals(emptyList(), CallIceServers.resolve(defaults = emptyList()))
        assertEquals("Google’s and Cloudflare’s unless you set your own", CallIceServers.defaultStunWords())
        assertEquals("Cloudflare’s unless you set your own", CallIceServers.defaultStunWords(listOf(CallIceServers.CLOUDFLARE_STUN)))
        assertEquals("No STUN server unless you set one", CallIceServers.defaultStunWords(emptyList()))
        assertEquals("a.example, b.example unless you set your own", CallIceServers.defaultStunWords(listOf("stun:a.example:3478", "stun:b.example")))
    }

    @Test fun `hiding the IP address is off unless chosen`() {
        assertEquals(false, dev.forgesworn.kithmoot.ui.StartState().hideIpOnCalls)
    }

    @Test fun `the words match the web's switch-off notices`() {
        assertEquals("No call relay is set up on this device, so this call may not connect on some networks. Set one up in Settings › Calls.", RELAY_MISSING_NOTICE)
        assertTrue(HIDE_IP_NO_RELAY.startsWith("This room has no usable TURN relay."))
        assertTrue("Settings › Calls › Relay server" in HIDE_IP_NO_RELAY)
        assertTrue("You can keep “Hide my IP address on calls” on." in HIDE_IP_NO_RELAY)
        // Android cannot read a room's own call servers from its link yet, so it promises no relay-enabled link.
        assertFalse("relay-enabled link" in HIDE_IP_NO_RELAY)
    }

    @Test fun `a call that cannot connect directly and has no relay says so, and only then`() {
        assertNull(relayMissingNote(onCall = true, hasRelay = false, connections = mapOf("a" to "connected")))
        assertEquals(RELAY_MISSING_NOTICE, relayMissingNote(onCall = true, hasRelay = false, connections = mapOf("a" to "connected", "b" to "failed")))
        assertEquals(RELAY_MISSING_NOTICE, relayMissingNote(onCall = true, hasRelay = false, connections = mapOf("b" to "disconnected")))
        assertNull(relayMissingNote(onCall = true, hasRelay = true, connections = mapOf("b" to "failed")))
        assertNull(relayMissingNote(onCall = false, hasRelay = false, connections = mapOf("b" to "failed")))
    }

    @Test fun `gainsRelay detects new relay addresses and ignores renewals or withdrawals`() {
        val relayA = CallRelayConfig.parse("turn:a.example:3478?transport=udp,turns:a.example:5349?transport=tcp", "u1", "p1")!!
        val relayARenewed = CallRelayConfig.parse("TURN:A.EXAMPLE:3478?transport=udp,turns:a.example:5349?transport=tcp", "u2", "p2")!!
        val relayASubset = CallRelayConfig.parse("turn:a.example:3478?transport=udp", "u2", "p2")!!
        val relayAPlusB = CallRelayConfig.parse("turn:a.example:3478?transport=udp,turn:b.example:3478", "u2", "p2")!!
        val relayB = CallRelayConfig.parse("turn:b.example:3478", "u2", "p2")!!

        val heldA = CallIceServers.relayUrls(CallIceServers.resolve(relayA))
        assertTrue(CallIceServers.gainsRelay(emptySet(), CallIceServers.resolve(relayA)))
        assertFalse(CallIceServers.gainsRelay(heldA, CallIceServers.resolve(relayARenewed)))
        assertFalse(CallIceServers.gainsRelay(heldA, CallIceServers.resolve(relayASubset)))
        assertTrue(CallIceServers.gainsRelay(heldA, CallIceServers.resolve(relayAPlusB)))
        assertTrue(CallIceServers.gainsRelay(heldA, CallIceServers.resolve(relayB)))
        assertFalse(CallIceServers.gainsRelay(heldA, CallIceServers.resolve(null)))
        assertFalse(CallIceServers.gainsRelay(heldA, emptyList()))
        assertTrue(CallIceServers.gainsRelay(CallIceServers.relayUrls(emptyList()), CallIceServers.resolve(relayA)))
    }

    @Test fun `dropsRelay detects withdrawals and removed relay URLs while ignoring renewals`() {
        val relayA = CallRelayConfig.parse("turn:a.example:3478?transport=udp,turns:a.example:5349?transport=tcp", "u1", "p1")!!
        val relayARenewed = CallRelayConfig.parse("TURN:A.EXAMPLE:3478?transport=udp,turns:a.example:5349?transport=tcp", "u2", "p2")!!
        val relayASubset = CallRelayConfig.parse("turn:a.example:3478?transport=udp", "u2", "p2")!!
        val relayB = CallRelayConfig.parse("turn:b.example:3478", "u2", "p2")!!

        val heldA = CallIceServers.relayUrls(CallIceServers.resolve(relayA))
        assertFalse(CallIceServers.dropsRelay(emptySet(), CallIceServers.resolve(relayA)))
        assertFalse(CallIceServers.dropsRelay(heldA, CallIceServers.resolve(relayARenewed)))
        assertTrue(CallIceServers.dropsRelay(heldA, CallIceServers.resolve(relayASubset)))
        assertTrue(CallIceServers.dropsRelay(heldA, CallIceServers.resolve(relayB)))
        assertTrue(CallIceServers.dropsRelay(heldA, CallIceServers.resolve(null)))
        assertTrue(CallIceServers.dropsRelay(heldA, emptyList()))
    }
}
