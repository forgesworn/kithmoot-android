package dev.forgesworn.kithmoot.relay

import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.account.LocalSigner
import dev.forgesworn.kithmoot.support.FakeSocketFactory
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

private class TestAuthenticator(private val signer: LocalSigner, private val clock: () -> Long) : RelayAuthenticator {
    override val pubkey: String get() = signer.pubkey
    var calls = 0
    override suspend fun sign(url: String, challenge: String): NostrEvent {
        calls += 1
        return signer.sign(22242, clock() / 1_000, listOf(listOf("relay", url), listOf("challenge", challenge)), "")
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class RelayPoolTest {

    private val relays = listOf("wss://one.example", "wss://two.example", "wss://three.example")
    private val onion = "wss://${"a".repeat(56)}.onion"

    private fun event(id: String, kind: Int = 20461) = NostrEvent(
        kind = kind,
        createdAt = 1799995000,
        tags = listOf(listOf("d", "room")),
        content = "opaque",
        pubkey = "aa".repeat(32),
        id = id,
        sig = "cc".repeat(64),
    )

    @Test fun keeper_registration_is_local_cold_and_keeps_frozen_filters_on_reconnect() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(listOf(relays.first()), sockets, backgroundScope, now = { currentTime }, random = Random(1))
        pool.start(); runCurrent()
        val invitation = mutableListOf("old-invitation")
        val filters = mutableListOf(Filter(kinds = listOf(20466), tags = mapOf("#d" to invitation)))
        var installed = 0
        val flow = pool.subscribeKeeperRequests(filters) { installed++ }
        assertEquals(0, installed)
        invitation[0] = "mutated-caller-value"; filters.clear()
        val collector = backgroundScope.launch { flow.collect { } }
        try {
            runCurrent(); assertEquals(1, installed)
            val first = sockets.opened.single()
            assertTrue(pool.connected.value.isEmpty(), "Local registration does not require an open remote socket or EOSE")
            first.open(); runCurrent()
            val request = first.sent.last { it.startsWith("[\"REQ\"") }
            val id = first.requestedSubscriptions().distinct().single()
            assertTrue(request.contains("old-invitation")); assertTrue(!request.contains("mutated-caller-value"))
            first.drop(); advanceTimeBy(5_000); runCurrent()
            val second = sockets.opened.last(); second.open(); runCurrent()
            assertEquals(listOf(id), second.requestedSubscriptions())
            assertEquals(request, second.sent.single { it.startsWith("[\"REQ\"") })
            assertEquals(1, installed, "Reconnect is not a second local collector registration")
            collector.cancelAndJoin()
            assertTrue(second.sent.contains("[\"CLOSE\",\"$id\"]"))
            second.drop(); advanceTimeBy(5_000); runCurrent(); sockets.opened.last().open(); runCurrent()
            assertTrue(sockets.opened.last().requestedSubscriptions().isEmpty())
        } finally { collector.cancelAndJoin(); pool.stop() }
    }

    @Test fun failed_keeper_registration_callback_closes_the_exact_subscription() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(listOf(relays.first()), sockets, backgroundScope, now = { currentTime }, random = Random(1))
        pool.start(); runCurrent(); sockets.openAll()
        var failure: Exception? = null
        val collector = backgroundScope.launch {
            try { pool.subscribeKeeperRequests(listOf(Filter(kinds = listOf(20466)))) { error("owner withdrawn") }.collect { } }
            catch (error: Exception) { failure = error }
        }
        try {
            runCurrent(); assertEquals("owner withdrawn", failure?.message)
            val first = sockets.opened.single(); val id = first.requestedSubscriptions().single()
            assertTrue(first.sent.contains("[\"CLOSE\",\"$id\"]"))
            first.drop(); advanceTimeBy(5_000); runCurrent(); sockets.opened.last().open(); runCurrent()
            assertTrue(sockets.opened.last().requestedSubscriptions().isEmpty(), "A failed owner must not survive reconnect")
        } finally { collector.cancelAndJoin(); pool.stop() }
    }

    @Test
    fun `offline confirmed event cannot leave after rekey and reconnect`() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(listOf(relays.first()), sockets, backgroundScope,
            now = { currentTime }, random = Random(1))
        pool.start(); runCurrent()
        val generation = pool.publicationGeneration()
        val pending = event("d1".repeat(32), kind = 1460)
        supervisorScope {
            val result = async {
                pool.publishConfirmedGuarded(pending, generation, { true }, 15_000)
            }
            runCurrent()
            pool.beginRekey()
            pool.rekey(ByteArray(32) { 7 })
            pool.completeRekey()
            sockets.opened.single().open()
            runCurrent()
            assertFailsWith<PublicationNotOfferedException> { result.await() }
            assertTrue(sockets.opened.single().publishedFrames().isEmpty())
        }
    }

    @Test
    fun `offline confirmed event cannot leave after its admission deadline`() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(listOf(relays.first()), sockets, backgroundScope,
            now = { currentTime }, random = Random(1))
        pool.start(); runCurrent()
        var admitted = true
        supervisorScope {
            val result = async {
                pool.publishConfirmedGuarded(event("d2".repeat(32), kind = 1460),
                    pool.publicationGeneration(), { admitted }, 15_000)
            }
            runCurrent()
            admitted = false
            sockets.opened.single().open()
            runCurrent()
            assertFailsWith<PublicationNotOfferedException> { result.await() }
            assertTrue(sockets.opened.single().publishedFrames().isEmpty())
        }
    }

    @Test fun `withdrawing authority during fanout prevents the next socket write`() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(relays.take(2), sockets, backgroundScope, now = { currentTime }, random = Random(1))
        pool.start(); runCurrent(); sockets.openAll(); runCurrent()
        var allowed = true
        sockets.opened.first().onSend = { if (it.startsWith("[\"EVENT\",")) allowed = false }
        val request = event("d3".repeat(32), kind = 20466)
        try {
            val result = async { pool.publishConfirmedGuarded(request, pool.publicationGeneration(), { allowed }) }
            runCurrent()
            assertEquals(1, sockets.opened.first().publishedFrames().size)
            assertTrue(sockets.opened.last().publishedFrames().isEmpty())
            sockets.opened.first().deliverOk(request.id, true)
            runCurrent()
            assertTrue(result.await(), "An already-written event may still be acknowledged")
        } finally { pool.stop() }
    }

    @Test
    fun `the circle is asked each time, so a card added mid-room moves the lane`() = runTest {
        var circle = emptySet<String>()
        val pool = RelayPool(relays, FakeSocketFactory(), backgroundScope, now = { currentTime }, random = Random(1), circle = { circle })
        assertEquals(emptySet(), pool.circleRelays())
        assertEquals(dev.forgesworn.kithmoot.protocol.Lane.PUBLIC, dev.forgesworn.kithmoot.protocol.laneOfRelays(pool.describe(), pool.circleRelays()))
        circle = relays.toSet()
        assertEquals(relays.toSet(), pool.circleRelays())
        assertEquals(dev.forgesworn.kithmoot.protocol.Lane.SHELTERED, dev.forgesworn.kithmoot.protocol.laneOfRelays(pool.describe(), pool.circleRelays()))
    }

    @Test
    fun `sheltered relay waits for successful auth before releasing work`() = runTest {
        val sockets = FakeSocketFactory()
        val auth = TestAuthenticator(LocalSigner(ByteArray(32) { 9 }), { currentTime })
        val url = "wss://one.example"
        val pool = RelayPool(listOf(url), sockets, backgroundScope, now = { currentTime }, random = Random(1),
            authenticators = RelayAuthenticatorProvider { requested -> auth.takeIf { requested == url } })
        pool.start()
        runCurrent()
        pool.publish(event("a1".repeat(32)))
        val socket = sockets.opened.single()
        socket.open()
        runCurrent()
        assertTrue(pool.connected.value.isEmpty())
        assertTrue(socket.sent.isEmpty())

        socket.deliverAuth("challenge-1")
        runCurrent()
        assertEquals(1, auth.calls)
        val authFrame = socket.authFrames().single()
        val signed = NostrEvent.fromJson(Json.parseToJsonElement(authFrame.substringAfter("[\"AUTH\",").dropLast(1)).jsonObject)
        socket.deliverOk(signed.id, true)
        runCurrent()

        assertEquals(setOf(url), pool.connected.value)
        assertEquals(1, socket.publishedFrames().size)
    }

    @Test
    fun `public DM relay works without AUTH, then pauses for a challenge and resumes after OK`() = runTest {
        val sockets = FakeSocketFactory()
        val auth = TestAuthenticator(LocalSigner(ByteArray(32) { 9 }), { currentTime })
        val url = "wss://dm.example"
        val pool = RelayPool(listOf(url), sockets, backgroundScope, now = { currentTime }, random = Random(1),
            authenticators = RelayAuthenticatorProvider { auth }, publicAuthOnChallenge = true)
        pool.start(); runCurrent()
        val socket = sockets.opened.single(); socket.open(); runCurrent()
        assertEquals(setOf(url), pool.connected.value)
        pool.publish(event("a1".repeat(32))); runCurrent()
        assertEquals(1, socket.publishedFrames().size)
        socket.deliverAuth("dm-challenge"); runCurrent()
        assertTrue(pool.connected.value.isEmpty())
        val signed = NostrEvent.fromJson(Json.parseToJsonElement(socket.authFrames().single().substringAfter("[\"AUTH\",").dropLast(1)).jsonObject)
        socket.deliverOk(signed.id, true); runCurrent()
        assertEquals(setOf(url), pool.connected.value)
    }

    @Test
    fun `public challenge option never releases a Link or known circle route without AUTH`() = runTest {
        for (url in listOf(LinkRelayAddress.canonicalForNode("11".repeat(32)), "wss://circle.example")) {
            val sockets = FakeSocketFactory()
            val auth = TestAuthenticator(LocalSigner(ByteArray(32) { 9 }), { currentTime })
            val pool = RelayPool(listOf(url), sockets, backgroundScope, now = { currentTime }, random = Random(1),
                circle = { setOf("wss://circle.example") }, authenticators = RelayAuthenticatorProvider { auth }, publicAuthOnChallenge = true)
            pool.start(); runCurrent(); sockets.opened.single().open(); runCurrent()
            assertTrue(pool.connected.value.isEmpty())
            assertTrue(sockets.opened.single().sent.isEmpty())
            pool.stop()
        }
    }

    @Test
    fun `NIP-77 is Link and NIP-42 gated, returns IDs only, then closes`() = runTest {
        val sockets = FakeSocketFactory()
        val auth = TestAuthenticator(LocalSigner(ByteArray(32) { 7 }), { currentTime })
        val url = LinkRelayAddress.canonicalForNode("11".repeat(32))
        val pool = RelayPool(listOf(url), sockets, backgroundScope, now = { currentTime }, random = Random(1), circle = { setOf(url) },
            authenticators = RelayAuthenticatorProvider { requested -> auth.takeIf { requested == url } })
        pool.start(); runCurrent()
        val socket = sockets.opened.single()
        socket.open(); socket.deliverAuth("negentropy-challenge"); runCurrent()
        val signed = NostrEvent.fromJson(Json.parseToJsonElement(socket.authFrames().single().substringAfter("[\"AUTH\",").dropLast(1)).jsonObject)
        socket.deliverOk(signed.id, true); runCurrent()

        val result = async {
            pool.reconcileNip77(url, Filter(kinds = listOf(1), since = 1, until = 2, limit = 1), emptyList())
        }
        runCurrent()
        val open = socket.sent.single { it.startsWith("[\"NEG-OPEN\"") }
        val subscriptionId = open.substringAfter("[\"NEG-OPEN\",\"").substringBefore("\"")
        assertTrue(socket.publishedFrames().isEmpty(), "reconciliation must not publish events")
        socket.deliverRaw("[\"NEG-MSG\",\"$subscriptionId\",\"6100000201${"bb".repeat(32)}\"]")
        runCurrent()

        assertEquals(listOf("bb".repeat(32)), result.await().need.map { id -> id.joinToString("") { "%02x".format(it.toInt() and 0xff) } })
        assertTrue(socket.sent.any { it == "[\"NEG-CLOSE\",\"$subscriptionId\"]" })
        assertTrue(socket.sent.none { it.startsWith("[\"REQ\"") || it.startsWith("[\"EVENT\"") })
    }

    @Test
    fun `NIP-77 refuses an ordinary relay before opening a socket`() = runTest {
        val sockets = FakeSocketFactory()
        val url = "wss://ordinary.example"
        val pool = RelayPool(listOf(url), sockets, backgroundScope, now = { currentTime }, random = Random(1), circle = { setOf(url) },
            authenticators = RelayAuthenticatorProvider { TestAuthenticator(LocalSigner(ByteArray(32) { 6 }), { currentTime }) })
        val failure = runCatching {
            pool.reconcileNip77(url, Filter(kinds = listOf(1), since = 1, until = 2, limit = 1), emptyList())
        }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
        assertTrue(sockets.opened.isEmpty())
    }

    @Test
    fun `NIP-77 stops when its circle authority is withdrawn mid-session`() = runTest {
        supervisorScope {
        val sockets = FakeSocketFactory()
        val auth = TestAuthenticator(LocalSigner(ByteArray(32) { 5 }), { currentTime })
        val url = LinkRelayAddress.canonicalForNode("12".repeat(32))
        var circle = setOf(url)
        val pool = RelayPool(listOf(url), sockets, backgroundScope, now = { currentTime }, random = Random(1), circle = { circle },
            authenticators = RelayAuthenticatorProvider { auth })
        pool.start(); runCurrent()
        val socket = sockets.opened.single()
        socket.open(); socket.deliverAuth("withdraw-challenge"); runCurrent()
        val signed = NostrEvent.fromJson(Json.parseToJsonElement(socket.authFrames().single().substringAfter("[\"AUTH\",").dropLast(1)).jsonObject)
        socket.deliverOk(signed.id, true); runCurrent()
        val operation = async { pool.reconcileNip77(url, Filter(kinds = listOf(1), since = 1, until = 2, limit = 1), emptyList()) }
        runCurrent()
        val id = socket.sent.single { it.startsWith("[\"NEG-OPEN\"") }.substringAfter("[\"NEG-OPEN\",\"").substringBefore("\"")
        circle = emptySet()
        socket.deliverRaw("[\"NEG-MSG\",\"$id\",\"6100000200\"]")
        runCurrent()
        val error = runCatching { operation.await() }.exceptionOrNull()
        assertTrue(error?.message?.contains("withdrawn") == true)
        assertTrue(socket.sent.any { it == "[\"NEG-CLOSE\",\"$id\"]" })
        }
    }

    @Test
    fun `NIP-77 fetch requests only compared IDs from the authenticated Link box`() = runTest {
        val sockets = FakeSocketFactory()
        val auth = TestAuthenticator(LocalSigner(ByteArray(32) { 4 }), { currentTime })
        val url = LinkRelayAddress.canonicalForNode("13".repeat(32))
        val pool = RelayPool(listOf(url), sockets, backgroundScope, now = { currentTime }, random = Random(1), circle = { setOf(url) },
            authenticators = RelayAuthenticatorProvider { auth })
        pool.start(); runCurrent()
        val socket = sockets.opened.single()
        socket.open(); socket.deliverAuth("fetch-challenge"); runCurrent()
        val signed = NostrEvent.fromJson(Json.parseToJsonElement(socket.authFrames().single().substringAfter("[\"AUTH\",").dropLast(1)).jsonObject)
        socket.deliverOk(signed.id, true); runCurrent()

        val returned = LocalSigner(ByteArray(32) { 3 }).sign(1460, 10, listOf(listOf("d", "room")), "opaque")
        val operation = async {
            pool.fetchNip77Events(
                url,
                Filter(ids = listOf(returned.id), kinds = listOf(1460), tags = mapOf("#d" to listOf("room")), since = 1, until = 20, limit = 1),
                listOf(returned.id),
            )
        }
        runCurrent()
        val request = socket.sent.single { it.startsWith("[\"REQ\"") }
        val subscriptionId = request.substringAfter("[\"REQ\",\"").substringBefore("\"")
        assertTrue(request.contains(returned.id))
        assertTrue(socket.sent.none { it.startsWith("[\"NEG-OPEN\"") || it.startsWith("[\"EVENT\"") })
        socket.deliverEvent(subscriptionId, returned)
        socket.deliverRaw("[\"EOSE\",\"$subscriptionId\"]")
        runCurrent()

        assertEquals(listOf(returned.id), operation.await().map(NostrEvent::id))
        assertTrue(socket.sent.any { it == "[\"CLOSE\",\"$subscriptionId\"]" })
    }

    @Test
    fun `NIP-77 fetch refuses an event outside the compared ID set`() = runTest {
        val sockets = FakeSocketFactory()
        val auth = TestAuthenticator(LocalSigner(ByteArray(32) { 4 }), { currentTime })
        val url = LinkRelayAddress.canonicalForNode("14".repeat(32))
        val pool = RelayPool(listOf(url), sockets, backgroundScope, now = { currentTime }, random = Random(1), circle = { setOf(url) },
            authenticators = RelayAuthenticatorProvider { auth })
        pool.start(); runCurrent()
        val socket = sockets.opened.single()
        socket.open(); socket.deliverAuth("fetch-refusal"); runCurrent()
        val signed = NostrEvent.fromJson(Json.parseToJsonElement(socket.authFrames().single().substringAfter("[\"AUTH\",").dropLast(1)).jsonObject)
        socket.deliverOk(signed.id, true); runCurrent()

        val expected = LocalSigner(ByteArray(32) { 3 }).sign(1460, 10, listOf(listOf("d", "room")), "opaque")
        val extra = LocalSigner(ByteArray(32) { 2 }).sign(1460, 10, listOf(listOf("d", "room")), "opaque")
        val operation = async {
            runCatching {
                pool.fetchNip77Events(
                    url,
                    Filter(ids = listOf(expected.id), kinds = listOf(1460), tags = mapOf("#d" to listOf("room")), since = 1, until = 20, limit = 1),
                    listOf(expected.id),
                )
            }
        }
        runCurrent()
        val subscriptionId = socket.requestedSubscriptions().single()
        socket.deliverEvent(subscriptionId, extra)
        runCurrent()

        assertTrue(operation.await().exceptionOrNull()?.message?.contains("unexpected") == true)
        assertTrue(socket.sent.any { it == "[\"CLOSE\",\"$subscriptionId\"]" })
    }

    @Test
    fun `NIP-77 fetch refuses an ordinary relay before opening a socket`() = runTest {
        val sockets = FakeSocketFactory()
        val url = "wss://ordinary.example"
        val id = "ab".repeat(32)
        val pool = RelayPool(listOf(url), sockets, backgroundScope, now = { currentTime }, random = Random(1), circle = { setOf(url) },
            authenticators = RelayAuthenticatorProvider { TestAuthenticator(LocalSigner(ByteArray(32) { 6 }), { currentTime }) })

        val failure = runCatching {
            pool.fetchNip77Events(
                url,
                Filter(ids = listOf(id), kinds = listOf(1460), tags = mapOf("#d" to listOf("room")), since = 1, until = 2, limit = 1),
                listOf(id),
            )
        }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertTrue(sockets.opened.isEmpty())
    }

    @Test
    fun `NIP-77 custody offer refuses an ordinary relay before opening a socket`() = runTest {
        val sockets = FakeSocketFactory()
        val url = "wss://ordinary.example"
        val event = LocalSigner(ByteArray(32) { 3 }).sign(1460, 10, listOf(listOf("d", "room")), "opaque")
        val pool = RelayPool(listOf(url), sockets, backgroundScope, now = { currentTime }, random = Random(1), circle = { setOf(url) },
            authenticators = RelayAuthenticatorProvider { TestAuthenticator(LocalSigner(ByteArray(32) { 6 }), { currentTime }) })

        val failure = runCatching {
            pool.offerNip77Events(
                url,
                Filter(ids = listOf(event.id), kinds = listOf(1460), tags = mapOf("#d" to listOf("room")), since = 1, until = 20, limit = 1),
                listOf(event),
            )
        }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertTrue(sockets.opened.isEmpty())
    }

    @Test
    fun `NIP-77 custody offer publishes only compared IDs to the authenticated Link box`() = runTest {
        val sockets = FakeSocketFactory()
        val auth = TestAuthenticator(LocalSigner(ByteArray(32) { 4 }), { currentTime })
        val url = LinkRelayAddress.canonicalForNode("15".repeat(32))
        val pool = RelayPool(listOf(url), sockets, backgroundScope, now = { currentTime }, random = Random(1), circle = { setOf(url) },
            authenticators = RelayAuthenticatorProvider { auth })
        pool.start(); runCurrent()
        val socket = sockets.opened.single()
        socket.open(); socket.deliverAuth("offer-challenge"); runCurrent()
        val signed = NostrEvent.fromJson(Json.parseToJsonElement(socket.authFrames().single().substringAfter("[\"AUTH\",").dropLast(1)).jsonObject)
        socket.deliverOk(signed.id, true); runCurrent()

        val event = LocalSigner(ByteArray(32) { 3 }).sign(1460, 10, listOf(listOf("d", "room")), "opaque")
        val operation = async {
            pool.offerNip77Events(
                url,
                Filter(ids = listOf(event.id), kinds = listOf(1460), tags = mapOf("#d" to listOf("room")), since = 1, until = 20, limit = 1),
                listOf(event),
            )
        }
        runCurrent()
        assertEquals(listOf(event.id), socket.publishedFrames().map { NostrEvent.fromJson(Json.parseToJsonElement(it.substringAfter("[\"EVENT\",").dropLast(1)).jsonObject).id })
        socket.deliverOk(event.id, true); runCurrent()

        assertEquals(1, operation.await())
        assertTrue(socket.sent.none { it.startsWith("[\"REQ\"") || it.startsWith("[\"NEG-") })
    }

    @Test
    fun `NIP-77 custody offer fails when authority is withdrawn before Bothy acknowledges`() = runTest {
        val sockets = FakeSocketFactory()
        val auth = TestAuthenticator(LocalSigner(ByteArray(32) { 4 }), { currentTime })
        val url = LinkRelayAddress.canonicalForNode("16".repeat(32))
        var circle = setOf(url)
        val pool = RelayPool(listOf(url), sockets, backgroundScope, now = { currentTime }, random = Random(1), circle = { circle },
            authenticators = RelayAuthenticatorProvider { auth })
        pool.start(); runCurrent()
        val socket = sockets.opened.single()
        socket.open(); socket.deliverAuth("offer-withdraw"); runCurrent()
        val signed = NostrEvent.fromJson(Json.parseToJsonElement(socket.authFrames().single().substringAfter("[\"AUTH\",").dropLast(1)).jsonObject)
        socket.deliverOk(signed.id, true); runCurrent()
        val event = LocalSigner(ByteArray(32) { 3 }).sign(1460, 10, listOf(listOf("d", "room")), "opaque")
        val operation = async { runCatching {
            pool.offerNip77Events(url, Filter(ids = listOf(event.id), kinds = listOf(1460), tags = mapOf("#d" to listOf("room")), since = 1, until = 20, limit = 1), listOf(event))
        } }
        runCurrent()
        circle = emptySet()
        socket.deliverOk(event.id, true); runCurrent()
        assertTrue(operation.await().exceptionOrNull()?.message?.contains("withdrawn") == true)
    }

    @Test
    fun `auth refusal blocks reconnect until explicit retry`() = runTest {
        val sockets = FakeSocketFactory()
        val auth = TestAuthenticator(LocalSigner(ByteArray(32) { 8 }), { currentTime })
        val url = "wss://one.example"
        val pool = RelayPool(listOf(url), sockets, backgroundScope, now = { currentTime }, random = Random(1),
            authenticators = RelayAuthenticatorProvider { auth })
        pool.start(); runCurrent()
        val first = sockets.opened.single(); first.open(); first.deliverAuth("challenge-2"); runCurrent()
        val signed = NostrEvent.fromJson(Json.parseToJsonElement(first.authFrames().single().substringAfter("[\"AUTH\",").dropLast(1)).jsonObject)
        first.deliverOk(signed.id, false); runCurrent()
        advanceTimeBy(60_000); runCurrent()
        assertEquals(1, sockets.opened.size)
        assertTrue(first.closedByPool)
        assertTrue(pool.retryAuthentication(url))
        runCurrent()
        assertEquals(2, sockets.opened.size)
    }

    @Test
    fun `the same event from every relay is delivered once`() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(relays, sockets, backgroundScope, now = { currentTime }, random = Random(1))
        pool.start()
        runCurrent()
        sockets.openAll()

        val received = mutableListOf<NostrEvent>()
        backgroundScope.launch { pool.subscribe(listOf(Filter(kinds = listOf(20461)))).collect { received += it } }
        runCurrent()

        val subscriptionId = sockets.opened.first().requestedSubscriptions().single()
        // Three relays, one event, three copies arriving. This is the normal
        // case, not an unusual one: publishing everywhere means receiving
        // everywhere.
        sockets.opened.forEach { it.deliverEvent(subscriptionId, event("ff".repeat(32))) }
        runCurrent()

        assertEquals(1, received.size)
    }

    @Test
    fun `overflowed history is replayed without losing or duplicating messages`() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(listOf(relays.first()), sockets, backgroundScope, now = { currentTime }, random = Random(1))
        pool.start(); runCurrent(); sockets.openAll()
        val socket = sockets.opened.single()
        val history = (1..600).map { event(it.toString(16).padStart(64, '0'), kind = 1460) }
        var requests = 0
        socket.onSend = { frame ->
            if (frame.startsWith("[\"REQ\"")) {
                requests++
                val id = socket.requestedSubscriptions().last()
                history.forEach { socket.deliverEvent(id, it) }
                socket.deliverRaw("[\"EOSE\",\"$id\"]")
            }
        }
        val received = mutableListOf<NostrEvent>()
        var completed = 0
        val collector = backgroundScope.launch {
            pool.subscribeReplayed(listOf(Filter(kinds = listOf(1460)))) {
                assertEquals(history, received, "Replay completion must follow every recovered event")
                completed++
            }.collect { received += it }
        }
        try {
            runCurrent()
            assertEquals(history, received)
            assertTrue(requests in 2..4, "Recovery must make bounded progress without reconnecting")
            assertEquals(1, completed)
            assertEquals(1, sockets.opened.size)
            history.forEach { socket.deliverEvent(socket.requestedSubscriptions().last(), it) }
            runCurrent()
            assertEquals(history, received, "A second relay copy must not duplicate recovered messages")
        } finally { collector.cancelAndJoin(); pool.stop() }
    }

    @Test
    fun `overflow recovery keeps the original window when a receive cursor advances`() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(listOf(relays.first()), sockets, backgroundScope, now = { currentTime }, random = Random(1))
        pool.start(); runCurrent(); sockets.openAll()
        val socket = sockets.opened.single()
        val history = (600 downTo 1).map { event(it.toString(16).padStart(64, '0'), kind = 1460).copy(createdAt = it * 10L) }
        var cursor = 0L
        var requests = 0
        socket.onSend = { frame ->
            if (frame.startsWith("[\"REQ\"")) {
                requests++
                val request = Json.parseToJsonElement(frame).jsonArray
                val id = request[1].jsonPrimitive.content
                val since = request[2].jsonObject.getValue("since").jsonPrimitive.content.toLong()
                history.filter { it.createdAt >= since }.forEach { socket.deliverEvent(id, it) }
                socket.deliverRaw("[\"EOSE\",\"$id\"]")
            }
        }
        val received = mutableListOf<NostrEvent>()
        val collector = backgroundScope.launch {
            pool.subscribe({ listOf(Filter(kinds = listOf(1460), since = cursor)) }).collect {
                cursor = maxOf(cursor, it.createdAt)
                received += it
            }
        }
        try {
            runCurrent()
            assertEquals(history, received)
            assertTrue(requests in 2..4)
        } finally { collector.cancelAndJoin(); pool.stop() }
    }

    @Test
    fun `overflow recovery stops at its budget without claiming complete history`() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(listOf(relays.first()), sockets, backgroundScope, now = { currentTime }, random = Random(1))
        pool.start(); runCurrent(); sockets.openAll()
        val socket = sockets.opened.single()
        val history = (1..4600).map { event(it.toString(16).padStart(64, '0'), kind = 1460) }
        var requests = 0
        socket.onSend = { frame ->
            if (frame.startsWith("[\"REQ\"")) {
                requests++
                val id = socket.requestedSubscriptions().last()
                history.forEach { socket.deliverEvent(id, it) }
                socket.deliverRaw("[\"EOSE\",\"$id\"]")
            }
        }
        val received = mutableListOf<NostrEvent>()
        var completed = 0
        val collector = backgroundScope.launch {
            pool.subscribeReplayed(listOf(Filter(kinds = listOf(1460)))) { completed++ }.collect { received += it }
        }
        try {
            runCurrent()
            assertEquals(16, requests)
            assertEquals(4096, received.size)
            assertEquals(received.size, received.map { it.id }.toSet().size)
            assertEquals(0, completed)
            collector.cancelAndJoin()
            runCurrent()
            assertEquals(16, requests, "Cancellation must not leave a replay worker running")
        } finally { collector.cancelAndJoin(); pool.stop() }
    }

    @Test
    fun `distinct events all get through`() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(relays, sockets, backgroundScope, now = { currentTime }, random = Random(1))
        pool.start()
        runCurrent()
        sockets.openAll()

        val received = mutableListOf<NostrEvent>()
        backgroundScope.launch { pool.subscribe(listOf(Filter(kinds = listOf(20461)))).collect { received += it } }
        runCurrent()

        val subscriptionId = sockets.opened.first().requestedSubscriptions().single()
        sockets.opened[0].deliverEvent(subscriptionId, event("11".repeat(32)))
        sockets.opened[1].deliverEvent(subscriptionId, event("22".repeat(32)))
        sockets.opened[2].deliverEvent(subscriptionId, event("33".repeat(32)))
        runCurrent()

        assertEquals(3, received.size)
    }

    @Test
    fun `a publish goes to every connected relay`() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(relays, sockets, backgroundScope, now = { currentTime }, random = Random(1))
        pool.start()
        runCurrent()
        sockets.openAll()

        pool.publish(event("44".repeat(32)))

        assertEquals(3, sockets.opened.count { it.publishedFrames().size == 1 })
    }

    @Test
    fun `a publish made before any relay is up is not lost`() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(relays, sockets, backgroundScope, now = { currentTime }, random = Random(1))
        pool.start()
        runCurrent()

        // Joining a room means announcing at once, which is always a few hundred
        // milliseconds before the first socket finishes opening. Losing this
        // publish means losing the announce that tells the room you arrived.
        pool.publish(event("55".repeat(32)))
        assertTrue(sockets.opened.all { it.publishedFrames().isEmpty() })

        sockets.openAll()
        assertEquals(3, sockets.opened.count { it.publishedFrames().size == 1 })
    }

    @Test
    fun `rekey blocks publication and discards old offline frames`() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(listOf("wss://one.example"), sockets, backgroundScope, now = { currentTime }, random = Random(1))
        pool.start()
        runCurrent()
        val old = event("57".repeat(32))
        val successor = event("58".repeat(32))
        pool.publish(old)

        pool.beginRekey()
        assertFailsWith<IllegalStateException> { pool.publish(successor) }
        pool.rekey(ByteArray(32) { 9 })
        pool.completeRekey()
        pool.publish(successor)

        sockets.opened.single().open()
        val frames = sockets.opened.single().publishedFrames()
        assertEquals(1, frames.size)
        assertTrue(successor.id in frames.single())
        assertTrue(old.id !in frames.single())
    }

    @Test
    fun `recovery control can cross the publication barrier while room traffic cannot`() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(listOf("wss://one.example"), sockets, backgroundScope, now = { currentTime }, random = Random(1))
        pool.start()
        runCurrent()
        val socket = sockets.opened.single()
        socket.open()
        val ordinary = event("59".repeat(32))
        val recovery = event("5a".repeat(32), 20_468)

        pool.beginRekey()
        assertFailsWith<IllegalStateException> { pool.publish(ordinary) }
        pool.publishRecovery(recovery)

        val frames = socket.publishedFrames()
        assertEquals(1, frames.size)
        assertTrue(recovery.id in frames.single())
    }

    @Test
    fun `a queued publish is dropped once it is stale`() = runTest {
        val sockets = FakeSocketFactory()
        val policy = RelayPolicy(outboxTtlMs = 5_000)
        val pool = RelayPool(
            listOf("wss://one.example"),
            sockets,
            backgroundScope,
            policy,
            now = { currentTime },
            random = Random(1),
        )
        pool.start()
        runCurrent()
        pool.publish(event("66".repeat(32)))

        advanceTimeBy(6_000)
        runCurrent()
        sockets.opened.first().open()

        // A stale signalling frame is worse than a dropped one: the negotiation
        // it belonged to has moved on.
        assertTrue(sockets.opened.first().publishedFrames().isEmpty())
    }

    @Test
    fun `a dropped relay is reconnected and its subscriptions re-sent`() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(
            listOf("wss://one.example"),
            sockets,
            backgroundScope,
            now = { currentTime },
            random = Random(1),
        )
        pool.start()
        runCurrent()
        sockets.opened.first().open()

        backgroundScope.launch { pool.subscribe(listOf(Filter(kinds = listOf(20461)))).collect { } }
        runCurrent()
        val first = sockets.opened.first()
        val subscriptionId = first.requestedSubscriptions().single()

        first.drop()
        assertEquals(emptySet(), pool.connected.value)

        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(2, sockets.opened.size, "the pool should have reopened the socket")

        val second = sockets.opened[1]
        second.open()
        runCurrent()

        // Subscriptions do not survive a dropped socket. A client that does not
        // re-send them goes silently deaf while still looking connected.
        assertEquals(listOf(subscriptionId), second.requestedSubscriptions())
        assertEquals(setOf("wss://one.example"), pool.connected.value)
    }

    @Test
    fun `addRelays joins a running pool without touching what is already open`() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(listOf("wss://one.example"), sockets, backgroundScope, now = { currentTime }, random = Random(1))
        pool.start()
        runCurrent()
        sockets.opened.first().open()
        backgroundScope.launch { pool.subscribe(listOf(Filter(kinds = listOf(20461)))).collect { } }
        runCurrent()
        val first = sockets.opened.first()
        val subscriptionId = first.requestedSubscriptions().single()

        // A relay already in the pool is left alone: no second socket, no
        // re-sent REQ, on a call that names nothing new.
        pool.addRelays(listOf("wss://one.example"))
        runCurrent()
        assertEquals(1, sockets.opened.size)

        pool.addRelays(listOf("wss://two.example"))
        runCurrent()
        assertEquals(listOf("wss://one.example", "wss://two.example"), pool.relayUrls)
        assertEquals(2, sockets.opened.size, "the new relay should have opened its own socket")
        val second = sockets.opened[1]
        second.open()
        runCurrent()

        // It joins exactly like a reconnect: the live subscription is
        // re-sent, and it is included in both reads and writes.
        assertEquals(listOf(subscriptionId), second.requestedSubscriptions())
        assertEquals(setOf("wss://one.example", "wss://two.example"), pool.connected.value)
        pool.publish(event("d1".repeat(32)))
        runCurrent()
        assertEquals(1, second.publishedFrames().size)
        // The relay already open, and its live subscription, are untouched.
        assertEquals(listOf(subscriptionId), first.requestedSubscriptions())
    }

    @Test
    fun `a Tor-only room's first publish waits out a slow onion circuit`() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(listOf(onion), sockets, backgroundScope, policy = TorCarrierTimings.policy,
            now = { currentTime }, random = Random(1))
        pool.start()
        runCurrent()
        val invitation = event("e1".repeat(32))
        val result = async { pool.publishConfirmed(invitation, TorCarrierTimings.FIRST_ANSWER_MS) }
        runCurrent()

        // A fresh onion answered its first CONNECT after 160 s in the lab;
        // Tor itself gives up at two minutes, so the circuit lands inside that.
        advanceTimeBy(TorCarrierTimings.CIRCUIT_MS - 1_000)
        runCurrent()
        val socket = sockets.opened.single()
        assertTrue(!socket.closedByPool, "the pool must not abandon a circuit Tor is still building")
        socket.open()
        runCurrent()
        assertEquals(1, socket.publishedFrames().size)
        socket.deliverOk(invitation.id, true)
        runCurrent()
        assertTrue(result.await())
    }

    @Test
    fun `the ordinary limits give up on that circuit`() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(listOf(onion), sockets, backgroundScope, now = { currentTime }, random = Random(1))
        pool.start()
        runCurrent()

        assertFailsWith<TimeoutCancellationException> { pool.publishConfirmed(event("e2".repeat(32)), 15_000) }
        advanceTimeBy(RelayPolicy().openTimeoutMs)
        runCurrent()
        assertTrue(sockets.opened.first().closedByPool, "a 30 s open limit abandons the first circuit")
    }

    @Test
    fun `an answered read does not hide another subscription's refused read on the same relay`() = runTest {
        val sockets = FakeSocketFactory()
        val url = relays.first()
        val pool = RelayPool(listOf(url), sockets, backgroundScope, now = { currentTime }, random = Random(1))
        pool.start(); runCurrent()
        val socket = sockets.opened.single(); socket.open(); runCurrent()
        val chat = backgroundScope.launch { pool.subscribe(listOf(Filter(kinds = listOf(1460)))).collect { } }
        val projects = backgroundScope.launch { pool.subscribe(listOf(Filter(kinds = listOf(30078)))).collect { } }
        runCurrent()
        val (chatId, projectId) = socket.requestedSubscriptions().distinct()
        socket.deliverRaw("[\"CLOSED\",\"$projectId\",\"restricted: members only\"]")
        socket.deliverRaw("[\"EOSE\",\"$chatId\"]")
        assertEquals("Read refused", pool.health.value.getValue(url).read)
        projects.cancelAndJoin(); runCurrent()
        assertEquals("History read confirmed", pool.health.value.getValue(url).read)
        chat.cancelAndJoin(); pool.stop()
    }

    @Test
    fun `a write refusal is described by its prefix, not in the relay's own words`() = runTest {
        val sockets = FakeSocketFactory()
        val url = relays.first()
        val pool = RelayPool(listOf(url), sockets, backgroundScope, now = { currentTime }, random = Random(1))
        pool.start(); runCurrent()
        val socket = sockets.opened.single(); socket.open(); runCurrent()
        val written = event("ee".repeat(32), kind = 1460)
        pool.publish(written); runCurrent()
        socket.deliverRaw("[\"OK\",\"${written.id}\",false,\"blocked: go away\"]")
        assertEquals("Write refused: not accepted from this account or kind", pool.health.value.getValue(url).write)
        pool.stop()
    }

    private fun readBacks(socket: dev.forgesworn.kithmoot.support.FakeSocket) =
        socket.requestedSubscriptions().filter { it.startsWith("km-readback-") }

    @Test
    fun `a relay that accepts chat and returns nothing when asked is reported as not keeping it`() = runTest {
        val sockets = FakeSocketFactory()
        val url = relays.first()
        val pool = RelayPool(listOf(url), sockets, backgroundScope, now = { currentTime }, random = Random(1))
        pool.start(); runCurrent()
        val socket = sockets.opened.single(); socket.open(); runCurrent()
        val chat = event("ee".repeat(32), kind = 1460)
        pool.publish(chat); runCurrent()
        socket.deliverOk(chat.id, true); runCurrent()
        assertTrue(readBacks(socket).isEmpty(), "it is asked back after a pause, not straight away")
        advanceTimeBy(3_001); runCurrent()
        val ask = readBacks(socket).single()
        assertTrue(socket.sent.any { it.startsWith("[\"REQ\",\"$ask\"") && it.contains(chat.id) })
        socket.deliverRaw("[\"EOSE\",\"$ask\"]"); runCurrent()
        assertEquals(setOf(1460), pool.health.value.getValue(url).unreturned)
        // Once per kind per connection.
        val next = event("ef".repeat(32), kind = 1460)
        pool.publish(next); runCurrent(); socket.deliverOk(next.id, true); advanceTimeBy(3_001); runCurrent()
        assertEquals(1, readBacks(socket).size)
        pool.stop()
    }

    @Test
    fun `a refused or unanswered read-back proves nothing and is tried again on a later write`() = runTest {
        val sockets = FakeSocketFactory()
        val url = relays.first()
        val pool = RelayPool(listOf(url), sockets, backgroundScope, now = { currentTime }, random = Random(1))
        pool.start(); runCurrent()
        val socket = sockets.opened.single(); socket.open(); runCurrent()
        val first = event("ee".repeat(32), kind = 1460)
        pool.publish(first); runCurrent(); socket.deliverOk(first.id, true); advanceTimeBy(3_001); runCurrent()
        socket.deliverRaw("[\"CLOSED\",\"${readBacks(socket).single()}\",\"restricted: no\"]"); runCurrent()
        assertTrue(pool.health.value.getValue(url).unreturned.isEmpty())
        val second = event("ef".repeat(32), kind = 1460)
        pool.publish(second); runCurrent(); socket.deliverOk(second.id, true); advanceTimeBy(3_001); runCurrent()
        assertEquals(2, readBacks(socket).size)
        advanceTimeBy(8_001); runCurrent()
        assertTrue(pool.health.value.getValue(url).unreturned.isEmpty(), "a read-back that timed out proves nothing")
        // Ephemeral kinds are never asked back.
        val presence = event("f0".repeat(32), kind = 20461)
        pool.publish(presence); runCurrent(); socket.deliverOk(presence.id, true); advanceTimeBy(3_001); runCurrent()
        assertEquals(2, readBacks(socket).size)
        pool.stop()
    }

    @Test
    fun `a relay that never answers the handshake is abandoned and retried`() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(relays, sockets, backgroundScope, now = { currentTime }, random = Random(1))
        pool.start()
        runCurrent()
        // Two relays answer; the third accepts the connection and goes quiet.
        sockets.forUrl("wss://one.example").first().open()
        sockets.forUrl("wss://two.example").first().open()
        val hung = sockets.forUrl("wss://three.example").single()

        advanceTimeBy(RelayPolicy().openTimeoutMs + 1)
        runCurrent()
        assertTrue(hung.closedByPool, "the pool should give up on a socket that never opens")
        assertEquals("No answer; retrying", pool.health.value.getValue("wss://three.example").connection)

        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(2, sockets.forUrl("wss://three.example").size, "and try that relay again")
        assertEquals(setOf("wss://one.example", "wss://two.example"), pool.connected.value)
    }

    @Test
    fun `an abandoned socket that opens late is closed, not used`() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(listOf("wss://one.example"), sockets, backgroundScope, now = { currentTime }, random = Random(1))
        pool.start()
        runCurrent()
        val late = sockets.opened.single()
        advanceTimeBy(RelayPolicy().openTimeoutMs + 1)
        runCurrent()

        late.open()
        late.drop()
        runCurrent()
        assertEquals(emptySet(), pool.connected.value, "a written-off socket must not count as connected")

        advanceTimeBy(5_000)
        runCurrent()
        val retry = sockets.opened.last()
        retry.open()
        runCurrent()
        assertEquals(setOf("wss://one.example"), pool.connected.value)
    }

    @Test
    fun `a new local route wakes a relay waiting after an unreachable handshake`() = runTest {
        val relay = relays.first()
        val sockets = FakeSocketFactory()
        val policy = RelayPolicy(openTimeoutMs = 100, unreachableAfterAttempts = 1, unreachableMaxDelayMs = 120_000)
        val pool = RelayPool(listOf(relay), sockets, backgroundScope, policy, now = { currentTime }, random = Random(1))
        pool.start()
        runCurrent()
        val first = sockets.opened.single()

        advanceTimeBy(4_000)
        runCurrent()
        assertTrue(first.closedByPool)
        assertEquals(1, sockets.opened.size)

        pool.reconnect()
        runCurrent()
        assertEquals(1, sockets.opened.size)

        pool.reconnect(networkChanged = true)
        runCurrent()
        assertEquals(2, sockets.opened.size)
        sockets.opened.last().open()
        runCurrent()
        assertEquals(setOf(relay), pool.connected.value)

        first.open()
        first.drop()
        advanceTimeBy(120_000)
        runCurrent()
        assertEquals(setOf(relay), pool.connected.value)
        assertEquals(2, sockets.opened.size)
    }

    @Test
    fun `network change resets unreachable backoff to base delay while preserving minDelay and jitter`() = runTest {
        val relay = relays.first()
        val observedPostChangeDelays = mutableListOf<Long>()
        for (seed in listOf(1, 2, 3, 4)) {
            val sockets = FakeSocketFactory()
            val traceBuffer = RelayTraceBuffer()
            val policy = RelayPolicy(
                baseDelayMs = 1_000,
                maxDelayMs = 30_000,
                minDelayMs = 1_000,
                unreachableAfterAttempts = 6,
                unreachableMaxDelayMs = 300_000,
                openTimeoutMs = 60_000,
            )
            val pool = RelayPool(
                listOf(relay),
                sockets,
                backgroundScope,
                policy,
                now = { currentTime },
                random = Random(seed),
                trace = traceBuffer.session(),
            )
            pool.start()
            runCurrent()

            // Drive 6 unopened offline failures so the relay enters the 5-minute unreachable ceiling.
            repeat(6) { index ->
                val countBefore = sockets.opened.size
                sockets.opened.last().drop()
                runCurrent()
                if (index < 5) {
                    val scheduled = traceBuffer.snapshot(32).entries.last { it.event == RelayTraceEvent.RETRY_SCHEDULED }.value
                    advanceTimeBy(scheduled + 1)
                    runCurrent()
                    assertEquals(countBefore + 1, sockets.opened.size, "Expected offline retry ${index + 1}")
                }
            }

            // Advance past minDelayMs so a network change wakes the 5-minute sleep immediately.
            advanceTimeBy(policy.minDelayMs)
            runCurrent()
            val beforeWake = sockets.opened.size
            pool.reconnect(networkChanged = true)
            runCurrent()
            assertEquals(beforeWake + 1, sockets.opened.size, "Network change should wake unreachable wait")

            // Fail the first post-change dial once before opening.
            val retriesBeforePostFail = traceBuffer.snapshot(1).entries
                .count { it.event == RelayTraceEvent.RETRY_SCHEDULED }
            sockets.opened.last().drop()
            runCurrent()

            val postChangeDelay = traceBuffer.snapshot(2).entries
                .filter { it.event == RelayTraceEvent.RETRY_SCHEDULED }
                .drop(retriesBeforePostFail)
                .single()
                .value
            observedPostChangeDelays += postChangeDelay

            // Must honour minDelayMs and remain within base backoff (not the 5-minute unreachable ceiling).
            val baseCeiling = policy.minDelayMs + policy.delayFor(1)
            assertTrue(
                postChangeDelay in policy.minDelayMs..baseCeiling,
                "Expected post-change retry in [${policy.minDelayMs}, $baseCeiling], got $postChangeDelay",
            )

            // Never fires before minDelayMs; always fires by baseCeiling.
            val countAfterDrop = sockets.opened.size
            advanceTimeBy(policy.minDelayMs - 1)
            runCurrent()
            assertEquals(countAfterDrop, sockets.opened.size, "Retry bypassed minDelayMs")

            advanceTimeBy(baseCeiling - (policy.minDelayMs - 1) + 1)
            runCurrent()
            assertEquals(countAfterDrop + 1, sockets.opened.size, "Retry did not fire on base backoff")
            pool.stop()
        }

        // Different RNG seeds must still produce jitter rather than a fixed minDelayMs.
        assertTrue(observedPostChangeDelays.distinct().size > 1, "Jitter was bypassed: $observedPostChangeDelays")
    }

    @Test
    fun `backoff grows and is capped`() {
        val policy = RelayPolicy(baseDelayMs = 500, maxDelayMs = 30_000)
        assertEquals(500, policy.delayFor(0))
        assertEquals(1_000, policy.delayFor(1))
        assertEquals(4_000, policy.delayFor(3))
        assertEquals(30_000, policy.delayFor(9))
        assertEquals(30_000, policy.delayFor(1_000))
    }

    @Test
    fun `one relay going down leaves the others carrying the room`() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(relays, sockets, backgroundScope, now = { currentTime }, random = Random(1))
        pool.start()
        runCurrent()
        sockets.openAll()

        val received = mutableListOf<NostrEvent>()
        backgroundScope.launch { pool.subscribe(listOf(Filter(kinds = listOf(20461)))).collect { received += it } }
        runCurrent()
        val subscriptionId = sockets.opened.first().requestedSubscriptions().single()

        sockets.forUrl("wss://one.example").first().drop()
        runCurrent()

        // No single relay is load-bearing. That is the point of the project.
        sockets.forUrl("wss://two.example").first().deliverEvent(subscriptionId, event("77".repeat(32)))
        runCurrent()
        assertEquals(1, received.size)
        assertEquals(2, pool.connected.value.size)
    }

    @Test
    fun `only targets the REQ to the named relays, never the rest of the pool`() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(relays, sockets, backgroundScope, now = { currentTime }, random = Random(1))
        pool.start()
        runCurrent()
        sockets.openAll()

        backgroundScope.launch {
            pool.subscribe({ listOf(Filter(kinds = listOf(1460))) }, only = setOf("wss://one.example")).collect { }
        }
        runCurrent()

        assertEquals(1, sockets.forUrl("wss://one.example").single().requestedSubscriptions().size)
        assertTrue(sockets.forUrl("wss://two.example").single().requestedSubscriptions().isEmpty())
        assertTrue(sockets.forUrl("wss://three.example").single().requestedSubscriptions().isEmpty())
    }

    @Test
    fun `the filter provider is re-evaluated on every reconnect, so since can advance`() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(listOf("wss://one.example"), sockets, backgroundScope, now = { currentTime }, random = Random(1))
        pool.start()
        runCurrent()
        sockets.opened.first().open()

        var since = 100L
        backgroundScope.launch {
            pool.subscribe({ listOf(Filter(kinds = listOf(1460), since = since)) }).collect { }
        }
        runCurrent()
        val first = sockets.opened.first()
        assertTrue(first.sent.single { it.startsWith("[\"REQ\"") }.contains("\"since\":100"))

        since = 200L
        first.drop()
        advanceTimeBy(5_000)
        runCurrent()
        val second = sockets.opened[1]
        second.open()
        runCurrent()

        // A reconnect must re-request with whatever `since` the caller has
        // advanced to by then, not the value captured at the original send.
        assertTrue(second.sent.single { it.startsWith("[\"REQ\"") }.contains("\"since\":200"))
    }

    @Test
    fun `replay completion waits for every relay and for queued events to be processed`() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(relays, sockets, backgroundScope, now = { currentTime }, random = Random(1))
        pool.start(); runCurrent(); sockets.openAll()
        val order = mutableListOf<String>()
        backgroundScope.launch {
            pool.subscribeReplayed(listOf(Filter(kinds = listOf(1460)))) { order += "replayed" }.collect {
                delay(100)
                order += "checked"
            }
        }
        runCurrent()
        val id = sockets.opened.first().requestedSubscriptions().single()
        sockets.opened.first().deliverRaw("[\"EVENT\",\"$id\",${event("ab".repeat(32), 1460).toCompactJson()}]")
        for (socket in sockets.opened.take(2)) socket.deliverRaw("[\"EOSE\",\"$id\"]")
        runCurrent()
        assertTrue(order.isEmpty())
        advanceTimeBy(100); runCurrent()
        assertEquals(listOf("checked"), order)
        sockets.opened.last().deliverRaw("[\"EOSE\",\"$id\"]")
        runCurrent()
        assertEquals(listOf("checked", "replayed"), order)
    }

    @Test
    fun `onEose fires per subscription and per relay that answers`() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(relays, sockets, backgroundScope, now = { currentTime }, random = Random(1))
        pool.start()
        runCurrent()
        sockets.openAll()

        val ended = mutableListOf<String>()
        backgroundScope.launch {
            pool.subscribe({ listOf(Filter(kinds = listOf(1460))) }, onEose = { url -> ended += url }).collect { }
        }
        runCurrent()
        val subscriptionId = sockets.opened.first().requestedSubscriptions().single()

        sockets.forUrl("wss://one.example").single().deliverRaw("[\"EOSE\",\"$subscriptionId\"]")
        sockets.forUrl("wss://two.example").single().deliverRaw("[\"EOSE\",\"$subscriptionId\"]")
        runCurrent()

        assertEquals(listOf("wss://one.example", "wss://two.example"), ended)
    }

    @Test
    fun `a hostile frame does not kill the socket`() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(
            listOf("wss://one.example"),
            sockets,
            backgroundScope,
            now = { currentTime },
            random = Random(1),
        )
        pool.start()
        runCurrent()
        sockets.opened.first().open()

        val received = mutableListOf<NostrEvent>()
        backgroundScope.launch { pool.subscribe(listOf(Filter(kinds = listOf(20461)))).collect { received += it } }
        runCurrent()
        val subscriptionId = sockets.opened.first().requestedSubscriptions().single()

        sockets.opened.first().deliverRaw("this is not json")
        sockets.opened.first().deliverRaw("""["EVENT","$subscriptionId",{"kind":"nonsense"}]""")
        sockets.opened.first().deliverEvent(subscriptionId, event("88".repeat(32)))
        runCurrent()

        assertEquals(1, received.size)
        assertEquals(setOf("wss://one.example"), pool.connected.value)
    }
    private suspend fun signed(text: String, kind: Int = 1460): NostrEvent =
        LocalSigner(ByteArray(32) { 7 }).sign(kind, 1799995000, listOf(listOf("d", "room")), text)

    @Test
    fun `a dropped chat socket releases its wait as unconfirmed and the same event can be offered again`() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(relays.take(1), sockets, backgroundScope, now = { currentTime }, random = Random(1))
        pool.start(); runCurrent()
        val first = sockets.opened.single(); first.open(); runCurrent()
        val message = signed("lost reply")
        val sending = backgroundScope.async {
            assertFailsWith<PublicationUnconfirmedException> {
                pool.publishConfirmedBounded(message, pool.publicationGeneration(), Long.MAX_VALUE, { true }, 75_000, false)
            }
        }
        runCurrent()
        assertEquals(1, first.publishedFrames().size)
        first.drop(); runCurrent()
        assertTrue(sending.isCompleted, "The only socket that could answer has closed")
        sending.await()
        assertFalse(pool.relayAccepted(message.id))
        advanceTimeBy(3_000); runCurrent()
        val next = sockets.opened.last(); next.open(); runCurrent()
        assertTrue(next.publishedFrames().isEmpty())
        val retry = backgroundScope.async {
            pool.publishConfirmedBounded(message, pool.publicationGeneration(), Long.MAX_VALUE, { true }, 75_000, false)
        }
        runCurrent()
        assertEquals(first.publishedFrames(), next.publishedFrames())
        next.deliverOk(message.id, true); runCurrent()
        assertTrue(retry.await())
        pool.stop()
    }

    @Test
    fun `one lost chat reply neither overrides another relay's OK nor turns a partial refusal into a definite refusal`() = runTest {
        for (accepted in listOf(true, false)) {
            val sockets = FakeSocketFactory()
            val pool = RelayPool(relays.take(2), sockets, backgroundScope, now = { currentTime }, random = Random(1))
            pool.start(); runCurrent()
            val (first, second) = sockets.opened
            first.open(); second.open(); runCurrent()
            val message = signed("two relays")
            val result = backgroundScope.async {
                runCatching { pool.publishConfirmedBounded(message, pool.publicationGeneration(), Long.MAX_VALUE, { true }, 75_000, false) }
            }
            runCurrent()
            first.drop(); runCurrent()
            assertFalse(result.isCompleted)
            second.deliverOk(message.id, accepted); runCurrent()
            assertTrue(result.isCompleted)
            if (accepted) assertTrue(result.await().getOrThrow())
            else assertTrue(result.await().exceptionOrNull() is PublicationUnconfirmedException)
            pool.stop()
        }
    }

    @Test
    fun `evidence for a write shows the relay's OK, then what it returned when asked back`() = runTest {
        val sockets = FakeSocketFactory()
        val url = relays.first()
        val pool = RelayPool(listOf(url), sockets, backgroundScope, now = { currentTime }, random = Random(1))
        pool.start(); runCurrent()
        val socket = sockets.opened.single(); socket.open(); runCurrent()
        val message = signed("hello")
        assertNull(pool.publishEvidence(message.id), "an event this pool never wrote has no evidence")
        val sending = backgroundScope.async { pool.publishConfirmed(message, 15_000) }
        runCurrent()
        val offered = pool.publishEvidence(message.id)!!
        assertEquals(1460, offered.kind)
        assertEquals(1, offered.pending, "offered and not yet answered")
        val before = offered.relays.single()
        assertEquals(url, before.url)
        assertTrue(before.readable)
        assertFalse(before.acked); assertNull(before.found); assertFalse(before.keeps); assertFalse(before.lost)

        socket.deliverOk(message.id, true); runCurrent()
        assertTrue(sending.await())
        val acknowledged = pool.publishEvidence(message.id)!!
        assertEquals(0, acknowledged.pending)
        assertTrue(acknowledged.relays.single().acked)
        assertNull(acknowledged.relays.single().found, "an OK alone says nothing of keeping it")

        advanceTimeBy(3_001); runCurrent()
        val ask = readBacks(socket).single()
        socket.deliverEvent(ask, message); socket.deliverRaw("[\"EOSE\",\"$ask\"]"); runCurrent()
        val returned = pool.publishEvidence(message.id)!!.relays.single()
        assertEquals(true, returned.found)
        assertTrue(returned.keeps)
        assertFalse(returned.lost)
        pool.stop()
    }

    @Test
    fun `a relay that said OK and ended the read-back without the event is recorded as not returning it`() = runTest {
        val sockets = FakeSocketFactory()
        val url = relays.first()
        val pool = RelayPool(listOf(url), sockets, backgroundScope, now = { currentTime }, random = Random(1))
        pool.start(); runCurrent()
        val socket = sockets.opened.single(); socket.open(); runCurrent()
        val message = signed("gone")
        backgroundScope.async { pool.publishConfirmed(message, 15_000) }
        runCurrent(); socket.deliverOk(message.id, true); advanceTimeBy(3_001); runCurrent()
        socket.deliverRaw("[\"EOSE\",\"${readBacks(socket).single()}\"]"); runCurrent()
        val relay = pool.publishEvidence(message.id)!!.relays.single()
        assertEquals(false, relay.found)
        assertTrue(relay.acked)
        assertTrue(relay.lost)
        assertFalse(relay.keeps)
        pool.stop()
    }

    @Test
    fun `a relay that refused the write is left out of the evidence and is never asked back`() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(listOf("wss://one.example", "wss://two.example"), sockets, backgroundScope, now = { currentTime }, random = Random(1))
        pool.start(); runCurrent()
        val one = sockets.forUrl("wss://one.example").single(); one.open()
        val two = sockets.forUrl("wss://two.example").single(); two.open(); runCurrent()
        val message = signed("refused by one")
        backgroundScope.async { pool.publishConfirmed(message, 15_000) }
        runCurrent()
        assertEquals(2, pool.publishEvidence(message.id)!!.relays.size)
        one.deliverOk(message.id, false); runCurrent()
        assertEquals(listOf("wss://two.example"), pool.publishEvidence(message.id)!!.relays.map { it.url })
        two.deliverOk(message.id, true); advanceTimeBy(3_001); runCurrent()
        assertTrue(readBacks(one).isEmpty())
        assertEquals(1, readBacks(two).size)
        pool.stop()
    }

    @Test
    fun `when every relay refused there is nothing to show`() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(listOf(relays.first()), sockets, backgroundScope, now = { currentTime }, random = Random(1))
        pool.start(); runCurrent()
        val socket = sockets.opened.single(); socket.open(); runCurrent()
        val message = signed("refused")
        val sending = backgroundScope.async { pool.publishConfirmed(message, 15_000) }
        runCurrent(); socket.deliverOk(message.id, false); runCurrent()
        assertFalse(sending.await())
        assertTrue(pool.publishEvidence(message.id)!!.relays.isEmpty())
        advanceTimeBy(3_001); runCurrent()
        assertTrue(readBacks(socket).isEmpty())
        pool.stop()
    }

    @Test
    fun `an event of an ephemeral kind gets no evidence`() = runTest {
        val sockets = FakeSocketFactory()
        val pool = RelayPool(listOf(relays.first()), sockets, backgroundScope, now = { currentTime }, random = Random(1))
        pool.start(); runCurrent()
        val socket = sockets.opened.single(); socket.open(); runCurrent()
        val presence = signed("presence", kind = 20461)
        backgroundScope.async { pool.publishConfirmed(presence, 15_000) }
        runCurrent(); socket.deliverOk(presence.id, true); runCurrent()
        assertNull(pool.publishEvidence(presence.id))
        pool.stop()
    }

    @Test
    fun `askBack asks by name at once and a relay that returns the event holds it without having said OK`() = runTest {
        val sockets = FakeSocketFactory()
        val url = relays.first()
        val pool = RelayPool(listOf(url), sockets, backgroundScope, now = { currentTime }, random = Random(1))
        pool.start(); runCurrent()
        val socket = sockets.opened.single(); socket.open(); runCurrent()
        val message = signed("OK lost on the way")
        backgroundScope.async { pool.publishConfirmed(message, 60_000) }
        runCurrent()
        assertTrue(readBacks(socket).isEmpty())
        pool.askBack(message.id); runCurrent()
        val ask = readBacks(socket).single()
        assertTrue(socket.sent.any { it.startsWith("[\"REQ\",\"$ask\"") && it.contains(message.id) })
        pool.askBack(message.id); runCurrent()
        assertEquals(1, readBacks(socket).size, "one question about one event at a time")
        socket.deliverEvent(ask, message); socket.deliverRaw("[\"EOSE\",\"$ask\"]"); runCurrent()
        val relay = pool.publishEvidence(message.id)!!.relays.single()
        assertEquals(true, relay.found)
        assertFalse(relay.acked)
        pool.stop()
    }

    @Test
    fun `a relay that never said OK is not held to account for the kind when it lacks the event`() = runTest {
        val sockets = FakeSocketFactory()
        val url = relays.first()
        val pool = RelayPool(listOf(url), sockets, backgroundScope, now = { currentTime }, random = Random(1))
        pool.start(); runCurrent()
        val socket = sockets.opened.single(); socket.open(); runCurrent()
        val message = signed("never taken")
        backgroundScope.async { pool.publishConfirmed(message, 60_000) }
        runCurrent(); pool.askBack(message.id); runCurrent()
        socket.deliverRaw("[\"EOSE\",\"${readBacks(socket).single()}\"]"); runCurrent()
        val relay = pool.publishEvidence(message.id)!!.relays.single()
        assertEquals(false, relay.found)
        assertFalse(relay.lost, "it never took the event, so it lost nothing")
        assertTrue(pool.health.value.getValue(url).unreturned.isEmpty())
        pool.stop()
    }

    @Test
    fun `writing the same event again is asked back even though the kind was checked on this connection`() = runTest {
        val sockets = FakeSocketFactory()
        val url = relays.first()
        val pool = RelayPool(listOf(url), sockets, backgroundScope, now = { currentTime }, random = Random(1))
        pool.start(); runCurrent()
        val socket = sockets.opened.single(); socket.open(); runCurrent()
        val message = signed("again")
        backgroundScope.async { pool.publishConfirmed(message, 15_000) }
        runCurrent(); socket.deliverOk(message.id, true); advanceTimeBy(3_001); runCurrent()
        socket.deliverRaw("[\"EOSE\",\"${readBacks(socket).single()}\"]"); runCurrent()
        assertEquals(false, pool.publishEvidence(message.id)!!.relays.single().found)

        backgroundScope.async { pool.publishConfirmed(message, 15_000) }
        runCurrent()
        assertEquals(1, readBacks(socket).size)
        socket.deliverOk(message.id, true); runCurrent()
        assertNull(pool.publishEvidence(message.id)!!.relays.single().found, "the earlier answer is not an answer about this write")
        advanceTimeBy(3_001); runCurrent()
        assertEquals(2, readBacks(socket).size, "a write again is asked back whatever was seen of the kind")
        socket.deliverEvent(readBacks(socket).last(), message); socket.deliverRaw("[\"EOSE\",\"${readBacks(socket).last()}\"]"); runCurrent()
        assertEquals(true, pool.publishEvidence(message.id)!!.relays.single().found)
        pool.stop()
    }

    @Test
    fun `what a socket showed it keeps is forgotten when it closes`() = runTest {
        val sockets = FakeSocketFactory()
        val url = relays.first()
        val pool = RelayPool(listOf(url), sockets, backgroundScope, now = { currentTime }, random = Random(1))
        pool.start(); runCurrent()
        val socket = sockets.opened.single(); socket.open(); runCurrent()
        val message = signed("kept")
        backgroundScope.async { pool.publishConfirmed(message, 15_000) }
        runCurrent(); socket.deliverOk(message.id, true); advanceTimeBy(3_001); runCurrent()
        val ask = readBacks(socket).single()
        socket.deliverEvent(ask, message); socket.deliverRaw("[\"EOSE\",\"$ask\"]"); runCurrent()
        assertTrue(pool.publishEvidence(message.id)!!.relays.single().keeps)
        socket.drop(); runCurrent()
        assertFalse(pool.publishEvidence(message.id)!!.relays.single().keeps, "a new connection has shown nothing yet")
        pool.stop()
    }
}
