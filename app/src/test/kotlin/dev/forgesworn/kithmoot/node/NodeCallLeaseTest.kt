package dev.forgesworn.kithmoot.node

import dev.forgesworn.kithmoot.account.LocalSigner
import dev.forgesworn.kithmoot.media.NodeCallLease
import dev.forgesworn.kithmoot.protocol.NodeRooms
import org.webrtc.PeerConnection
import kotlin.test.*
import kotlinx.coroutines.runBlocking

class NodeCallLeaseTest {
    private val now = 1_900_000_000L
    private val root = LocalSigner(ByteArray(32) { 3 }); private val device = LocalSigner(ByteArray(32) { 4 }); private val service = LocalSigner(ByteArray(32) { 5 })
    private val node = requireNotNull(NodeRooms.read(NodeRooms.sign(root.secretKeyForStorage(), "ee".repeat(32), "https://node.example", service.pubkey, now).toJson(), now))
    private fun login(end: Long = now + 300, urls: List<String> = node.turnUrls) = NodeTurnLogin(node.event.id, device.pubkey, urls, "$end:${"ab".repeat(12)}", "a".repeat(27) + "=", end, now + 3600)
    @Test fun `overlapping rooms on one relay cannot exchange logins or renew each other`() {
        val second = requireNotNull(NodeRooms.read(NodeRooms.sign(root.secretKeyForStorage(),
            "ff".repeat(32), node.origin, service.pubkey, now).toJson(), now))
        assertEquals(node.turnUrls, second.turnUrls)
        val firstLease = NodeCallLease(node, device.pubkey, { true }, { now }, { 0 })
        val otherDevice = LocalSigner(ByteArray(32) { 6 })
        val secondLease = NodeCallLease(second, otherDevice.pubkey, { true }, { now }, { 0 })
        fun response(roomEvent: String, key: String) = NodeTurnLogin(roomEvent, key, node.turnUrls,
            "${now + 240}:${"cd".repeat(12)}", "b".repeat(27) + "=", now + 240, now + 3600)
        val secondLogin = response(second.event.id, otherDevice.pubkey)
        assertFailsWith<IllegalArgumentException> { firstLease.install(response(second.event.id, device.pubkey)) }
        assertFailsWith<IllegalArgumentException> { firstLease.install(response(node.event.id, otherDevice.pubkey)) }
        assertFalse(firstLease.permitted())
        firstLease.install(login())
        secondLease.install(secondLogin)
        val remaining = secondLease.allocation()
        assertFailsWith<IllegalArgumentException> { firstLease.install(secondLogin) }
        assertFailsWith<IllegalArgumentException> { secondLease.install(login()) }
        assertEquals(now + 300, firstLease.expiresAt())
        firstLease.close()
        assertFalse(firstLease.permitted())
        assertEquals(240000L, remaining.remainingMillis())
        secondLease.assertConfiguration(second, otherDevice.pubkey, remaining.servers, true)
        secondLease.install(secondLogin)
        assertTrue(secondLease.permitted())
        assertEquals("NodeTurnLogin(redacted)", secondLogin.toString())
    }

    @Test fun `a private TCP selection survives renewal and network change without fallback`() {
        val tcp = node.turnUrls.single { it.startsWith("turn:") && it.endsWith("?transport=tcp") }
        val lease = NodeCallLease(node, device.pubkey, { true }, { now }, { 0 }, requiredTurnUrl = tcp)
        lease.install(login(now + 120))
        val original = lease.allocation()
        assertEquals(listOf(tcp), original.servers.single().urls)
        assertFalse(lease.advanceRoute(tcp))
        assertFalse(lease.advanceRoute(node.turnUrls.first()))
        lease.accessUnavailable()
        lease.resetRoutes()
        lease.install(login())
        assertEquals(listOf(tcp), lease.servers().single().urls)
        assertEquals(120000L, original.remainingMillis())
        assertEquals(300000L, lease.remainingMillis())
        lease.assertConfiguration(node, device.pubkey, lease.servers(), true)
    }

    @Test fun `a route selection cannot broaden the signed list or conceal an invalid login`() {
        val outside = "turn:other.example:3478?transport=tcp"
        for (url in listOf(outside, node.iceUrls.single(), "")) {
            assertFailsWith<IllegalArgumentException> {
                NodeCallLease(node, device.pubkey, { true }, { now }, { 0 }, requiredTurnUrl = url)
            }
        }
        assertFailsWith<IllegalArgumentException> {
            NodeCallLease(node.copy(turnUrls = listOf(outside)), device.pubkey, { true }, { now }, { 0 }, requiredTurnUrl = outside)
        }
        val selected = node.turnUrls.last()
        val lease = NodeCallLease(node, device.pubkey, { true }, { now }, { 0 }, requiredTurnUrl = selected)
        assertFailsWith<IllegalArgumentException> { lease.install(login(urls = listOf(selected, outside))) }
        assertFailsWith<IllegalArgumentException> { lease.install(login(urls = listOf(selected, selected))) }
        assertFalse(lease.permitted())
        assertFailsWith<IllegalArgumentException> { lease.install(login(urls = node.turnUrls.dropLast(1))) }
        assertFailsWith<IllegalStateException> { lease.servers() }
    }

    @Test fun `withdrawal of the selected route ends the lease and cached allocations`() {
        val selected = node.turnUrls.last()
        val lease = NodeCallLease(node, device.pubkey, { true }, { now }, { 0 }, requiredTurnUrl = selected)
        lease.install(login(now + 120))
        val original = lease.allocation()
        assertFailsWith<IllegalArgumentException> { lease.install(login(urls = node.turnUrls.dropLast(1))) }
        assertFalse(lease.permitted())
        assertEquals(0L, original.remainingMillis())
        assertEquals(0L, lease.remainingMillis())
        lease.resetRoutes()
        assertFailsWith<IllegalStateException> { lease.install(login()) }
    }

    @Test fun `a caller cannot change approved routes after installation`() {
        val urls = node.turnUrls.toMutableList()
        val lease = NodeCallLease(node, device.pubkey, { true }, { now }, { 0 })
        lease.install(login(urls = urls))
        urls.clear()
        urls.add("turn:other.example:3478?transport=udp")
        lease.resetRoutes()
        assertEquals(listOf(node.turnUrls.first()), lease.servers().single().urls)
    }

    @Test fun `a node peer gathers one UDP route instead of reserving all four TURN routes`() {
        val lease = NodeCallLease(node, device.pubkey, { true }, { now }, { 0 })
        lease.install(login())
        assertEquals(listOf(node.turnUrls.first()), lease.servers().single().urls)
    }
    @Test fun `native configuration accepts only its current own node TURN login in relay only mode`() {
        val lease = NodeCallLease(node, device.pubkey, { true }, { now }, { 0 })
        lease.install(login()); val servers = lease.servers()
        lease.assertConfiguration(node, device.pubkey, servers, true)
        assertEquals(listOf(node.turnUrls.first()), servers.single().urls)
        assertFailsWith<IllegalArgumentException> { lease.assertConfiguration(node, device.pubkey, servers, false) }
        assertFailsWith<IllegalArgumentException> { lease.assertConfiguration(node, root.pubkey, servers, true) }
        assertFailsWith<IllegalArgumentException> { lease.assertConfiguration(node, device.pubkey, servers + PeerConnection.IceServer.builder("stun:stun.example:3478").createIceServer(), true) }
        assertFailsWith<IllegalArgumentException> { lease.install(login(urls = listOf("turns:other.example:443?transport=tcp"))) }
    }
    @Test fun `wall clock rollback never extends the monotonic cached login ceiling`() {
        var wall = now; var ticks = 0L
        val lease = NodeCallLease(node, device.pubkey, { true }, { wall }, { ticks })
        lease.install(login()); assertTrue(lease.permitted())
        wall -= 600; ticks = 300_000_000_000L
        assertFalse(lease.permitted()); assertFailsWith<IllegalStateException> { lease.servers() }
    }
    @Test fun `reinstalling a cached login after a clock change cannot restart its five minute ceiling`() {
        var wall = now; var ticks = 0L
        val lease = NodeCallLease(node, device.pubkey, { true }, { wall }, { ticks })
        val cached = NodeTurnLogin(node.event.id, device.pubkey, node.turnUrls, "${now + 300}:${"ab".repeat(12)}", "a".repeat(27) + "=", now + 300, now + 3600, now)
        lease.install(cached)
        ticks = 240_000_000_000L; wall = now + 230
        lease.install(cached)
        ticks = 300_000_000_000L; wall = now + 290
        assertFalse(lease.permitted())
        assertFailsWith<IllegalStateException> { lease.install(cached) }
        val fresh = NodeTurnLogin(node.event.id, device.pubkey, node.turnUrls, "${wall + 300}:${"ab".repeat(12)}", "a".repeat(27) + "=", wall + 300, now + 3600, wall)
        lease.install(fresh); assertTrue(lease.permitted())
    }
    @Test fun `issuer clock skew does not extend five minute monotonic use or accept overlong issued lifetimes`() {
        var ticks = 0L
        val lease = NodeCallLease(node, device.pubkey, { true }, { now }, { ticks })
        fun issued(at: Long, end: Long) = NodeTurnLogin(node.event.id, device.pubkey, node.turnUrls, "$end:${"ab".repeat(12)}", "a".repeat(27) + "=", end, now + 3600, at)
        lease.install(issued(now + 1, now + 301)); assertTrue(lease.permitted())
        ticks = 300_000_000_000L; assertFalse(lease.permitted())
        assertFailsWith<IllegalArgumentException> { lease.install(issued(now + 31, now + 331)) }
        assertFailsWith<IllegalArgumentException> { lease.install(issued(now, now + 301)) }
    }
    @Test fun `withdrawal and close clear the capability and an overlong credential cannot install`() {
        var allowed = true
        val lease = NodeCallLease(node, device.pubkey, { allowed }, { now }, { 0 })
        assertFailsWith<IllegalArgumentException> { lease.install(login(now + 301)) }
        lease.install(login()); allowed = false; assertFalse(lease.permitted())
        allowed = true; lease.close(); assertFalse(lease.permitted()); assertFailsWith<IllegalStateException> { lease.install(login()) }
    }
    @Test fun `pending fallback cannot change the route before authorised login installation`() {
        val lease = NodeCallLease(node, device.pubkey, { true }, { now }, { 0 })
        lease.install(login()); val udp = lease.servers().single().urls.single()
        repeat(3) { assertTrue(lease.advanceRoute(udp)) }
        assertEquals(listOf(udp), lease.servers().single().urls)
        lease.install(login())
        assertEquals(listOf(node.turnUrls.first { it.startsWith("turns:") && it.contains(":443?") }), lease.servers().single().urls)
        assertTrue(lease.advanceRoute(lease.servers().single().urls.single()))
        lease.resetRoutes(); lease.install(login())
        assertEquals(listOf(udp), lease.servers().single().urls)
    }
    @Test fun `unavailable access discards offline fallback evidence before retrying the current route`() {
        val lease = NodeCallLease(node, device.pubkey, { true }, { now }, { 0 })
        lease.install(login()); lease.advanceRoute(lease.servers().single().urls.single()); lease.install(login())
        val tls = lease.servers().single().urls.single()
        assertTrue(lease.advanceRoute(tls)); lease.accessUnavailable()
        assertTrue(lease.advanceRoute(tls)); lease.install(login())
        assertEquals(listOf(tls), lease.servers().single().urls)
        assertTrue(lease.advanceRoute(tls)); lease.install(login())
        assertEquals(listOf(node.turnUrls.first { it.startsWith("turns:") && !it.contains(":443?") }), lease.servers().single().urls)
    }
    @Test fun `an inner HTTP retry preserves the current route even when the read eventually succeeds`() = runBlocking {
        val lease = NodeCallLease(node, device.pubkey, { true }, { now }, { 0 })
        lease.install(login()); lease.advanceRoute(lease.servers().single().urls.single()); lease.install(login())
        val tls = lease.servers().single().urls.single(); assertTrue(lease.advanceRoute(tls))
        var attempts = 0
        val fresh = readNodeForRoute(lease) { if (++attempts == 1) throw NodeRequestException(503); login() }
        lease.install(fresh)
        assertEquals(2, attempts); assertEquals(listOf(tls), lease.servers().single().urls)
    }
    @Test fun `a retired pending peer cannot commit a shared route change`() {
        val lease = NodeCallLease(node, device.pubkey, { true }, { now }, { 0 })
        lease.install(login()); val original = lease.servers().single().urls
        var current = true
        assertTrue(lease.advanceRoute(original.single()) { current })
        current = false; lease.install(login())
        assertEquals(original, lease.servers().single().urls)
    }
    @Test fun `fallback orders routes reuses preference and resets only on explicit network change`() {
        val lease = NodeCallLease(node, device.pubkey, { true }, { now }, { 0 })
        lease.install(login(urls = node.turnUrls.reversed()))
        val udp = node.turnUrls.first { it.endsWith("?transport=udp") }
        val tls443 = node.turnUrls.first { it.startsWith("turns:") && it.contains(":443?") }
        val tls = node.turnUrls.first { it.startsWith("turns:") && !it.contains(":443?") }
        val tcp = node.turnUrls.first { it.startsWith("turn:") && it.endsWith("?transport=tcp") }
        assertEquals(listOf(udp), lease.servers().single().urls)
        val stale = lease.servers()
        assertTrue(lease.advanceRoute(udp)); lease.install(login()); assertEquals(listOf(tls443), lease.servers().single().urls)
        assertTrue(lease.advanceRoute(udp)); assertEquals(listOf(tls443), lease.servers().single().urls)
        assertFailsWith<IllegalArgumentException> { lease.assertConfiguration(node, device.pubkey, stale, true) }
        lease.install(login()); assertEquals(listOf(tls443), lease.servers().single().urls)
        assertTrue(lease.advanceRoute(tls443)); lease.install(login()); assertEquals(listOf(tls), lease.servers().single().urls)
        assertTrue(lease.advanceRoute(tls)); lease.install(login()); assertEquals(listOf(tcp), lease.servers().single().urls)
        assertFalse(lease.advanceRoute(tcp)); assertEquals(listOf(tcp), lease.servers().single().urls)
        assertFalse(lease.advanceRoute("turns:other.example:443?transport=tcp"))
        lease.resetRoutes(); assertEquals(listOf(udp), lease.servers().single().urls)
    }
    @Test fun `routing respects issuer subset expiry and withdrawn permission`() {
        var ticks = 0L; var allowed = true
        val lease = NodeCallLease(node, device.pubkey, { allowed }, { now }, { ticks })
        val tls = node.turnUrls.first { it.startsWith("turns:") }
        lease.install(login(urls = listOf(tls)))
        assertEquals(listOf(tls), lease.servers().single().urls); assertFalse(lease.advanceRoute(tls))
        ticks = 290_000_000_000L; lease.resetRoutes(); lease.install(login(urls = listOf(tls)))
        assertEquals(10_000, lease.remainingMillis())
        allowed = false; assertFalse(lease.advanceRoute(tls))
        allowed = true; ticks = 300_000_000_000L; lease.resetRoutes()
        assertFalse(lease.permitted()); assertFalse(lease.advanceRoute(tls))
        lease.close(); lease.resetRoutes(); assertFalse(lease.permitted())
    }

}
