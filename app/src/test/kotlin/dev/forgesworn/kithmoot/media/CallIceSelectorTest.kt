package dev.forgesworn.kithmoot.media

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.webrtc.PeerConnection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

class CallIceSelectorTest {
    private val hand = CallRelayConfig.parse("turn:own.example.org:3478", "me", "own-secret")!!
    private val spry = CallRelayConfig.parse("turn:spry.example.org:3478", "spry", "spry-secret")!!
    private val spry2 = CallRelayConfig.parse("turn:spry.example.org:3478", "spry", "renewed-secret")!!
    private val stun = CallStunConfig.parse("stun:stun.own.example.org:3478")!!
    private val found = PinnedPublicRelay("a".repeat(64), "relay.example.org",
        listOf("turn:203.0.114.7:3478?transport=udp", "turns:203.0.114.7:5349?transport=tcp"), "1793003600:pub-0123456789abcdef01234567", "c2VjcmV0", 1_793_003_600)

    private class Engine {
        val pushes = ArrayList<List<PeerConnection.IceServer>>()
        val wakeFlags = ArrayList<Boolean>()
        val withdrawnFlags = ArrayList<Boolean>()
    }
    private fun selector(hand: CallRelayConfig? = null, relayOnly: Boolean = false, own: CallStunConfig? = null): Pair<CallIceSelector, Engine> {
        val engine = Engine()
        val selector = CallIceSelector(hand, relayOnly, own, defaults = listOf("stun:default.example.org:3478"))
        return selector to engine
    }
    private fun CallIceSelector.built(engine: Engine, discoveredChosen: Boolean = false): List<PeerConnection.IceServer>? =
        initial(discoveredChosen).also {
            attach { servers, wake, withdrawn ->
                engine.pushes += servers
                engine.wakeFlags += wake
                engine.withdrawnFlags += withdrawn
            }
        }
    private fun turnUrls(servers: List<PeerConnection.IceServer>?) = servers.orEmpty().filter { s -> s.urls.any { it.startsWith("turn") } }.flatMap { it.urls }
    private fun passwords(servers: List<PeerConnection.IceServer>?) = servers.orEmpty().map { it.password }.filter { it.isNotEmpty() }

    @Test fun precedenceForEveryCombination() {
        for (relayOnly in listOf(false, true)) for (withHand in listOf(false, true)) for (withSpry in listOf(false, true)) for (withFound in listOf(false, true)) {
            val label = "relayOnly=$relayOnly hand=$withHand spry=$withSpry found=$withFound"
            val (selector, engine) = selector(if (withHand) hand else null, relayOnly)
            if (withSpry) selector.updateSpry(spry)
            selector.built(engine, discoveredChosen = withFound)
            val accepted = selector.updateDiscovered(if (withFound) found else null)
            val expected = when {
                withHand -> CallRelaySource.HAND_ENTERED
                withSpry -> CallRelaySource.SPRY
                withFound -> CallRelaySource.DISCOVERED
                else -> CallRelaySource.NONE
            }
            assertEquals(expected, selector.source, label)
            if (withFound) assertEquals(!withHand && !withSpry, accepted, label)
            val now = selector.current()
            when (expected) {
                CallRelaySource.HAND_ENTERED -> assertEquals(listOf("own-secret"), passwords(now.servers), label)
                CallRelaySource.SPRY -> assertEquals(listOf("spry-secret"), passwords(now.servers), label)
                CallRelaySource.DISCOVERED -> {
                    assertEquals(found.urls, turnUrls(now.servers), label)
                    assertEquals("relay.example.org", now.servers!!.last().hostname, label)
                }
                CallRelaySource.DEFAULT -> fail(label)
                CallRelaySource.NONE -> if (relayOnly) assertNull(now.servers, label) else assertFalse(now.hasRelay, label)
            }
            if (relayOnly) assertTrue(now.servers == null || now.servers.all { s -> s.urls.all { it.startsWith("turn") } }, label)
        }
    }

    @Test fun spryArrivingMidCallNeverOverridesAHandEnteredRelay() {
        val (selector, engine) = selector(hand)
        val built = selector.built(engine)
        assertEquals(listOf("own-secret"), passwords(built))
        selector.updateSpry(spry)
        selector.updateSpry(null)
        selector.updateSpry(spry2)
        assertTrue(engine.pushes.isEmpty())
        assertEquals(CallRelaySource.HAND_ENTERED, selector.source)
    }

    @Test fun aLateRelayNeedsANamedHostAndAPairStillWaitingInThisCall() = runTest {
        val (selector, _) = selector(hand, relayOnly = true)
        val backup = checkNotNull(selector.savedFallback)
        val host = MutableStateFlow<String?>(null)
        val active = MutableStateFlow(true)
        val stalled = MutableStateFlow(true)
        backgroundScope.launch { backup.follow("peer", { true }, { false }) { _, _, _ -> } }
        delay(3100)
        val offered = async { backup.awaitNamedOffer(host, active, stalled) }
        delay(1)
        assertFalse(offered.isCompleted)
        stalled.value = false
        host.value = "host"
        delay(1)
        assertFalse(offered.isCompleted)
        stalled.value = true
        assertTrue(offered.await())

        host.value = null
        val left = async { backup.awaitNamedOffer(host, active, stalled) }
        delay(1)
        active.value = false
        assertFalse(left.await())
        active.value = true
        val ready = async { backup.awaitNamedOffer(host, active, stalled) }
        delay(1)
        selector.updateSpry(spry)
        assertFalse(ready.await())
    }

    @Test fun savedRelayFailoverIsPerLinkAndPerRoomAndKeepsTheRelayOnlyPolicy() = runTest {
        for (hide in listOf(true, false)) {
            val (selector, engine) = selector(hand, hide, stun)
            selector.built(engine)
            val fallback = checkNotNull(selector.savedFallback)
            var requests = 0
            fallback.request = { requests++ }
            val changes = mutableListOf<List<PeerConnection.IceServer>>()
            val changeWakes = mutableListOf<Boolean>()
            var live = true
            var connected = false
            val watch = backgroundScope.launch {
                fallback.follow("stalled", { live }, { connected }) { servers, wake, _ ->
                    changes += servers
                    changeWakes += wake
                }
            }
            backgroundScope.launch { fallback.follow("healthy", { true }, { true }) { _, _, _ -> fail("a working link changed") } }
            backgroundScope.launch { fallback.follow("closed", { false }, { false }) { _, _, _ -> fail("a closed link changed") } }
            delay(2_999)
            assertEquals(0, requests)
            delay(2)
            assertEquals(1, requests)
            assertTrue(changes.isEmpty())
            selector.updateSpry(spry)
            delay(1)
            assertEquals(listOf("spry-secret"), passwords(changes.single()))
            assertEquals(listOf(true), changeWakes)
            val replacement = checkNotNull(fallback.replacement("stalled"))
            assertEquals(listOf("spry-secret"), passwords(replacement.servers))
            assertNull(fallback.replacement("healthy"))
            val renewals = mutableListOf<List<PeerConnection.IceServer>>()
            val renewalWakes = mutableListOf<Boolean>()
            val replacementWatch = backgroundScope.launch {
                fallback.follow("stalled", { true }, { true }, replacement) { servers, wake, _ ->
                    renewals += servers
                    renewalWakes += wake
                }
            }
            connected = true
            selector.updateSpry(spry2)
            delay(1)
            assertEquals(listOf("renewed-secret"), passwords(changes.last()))
            assertEquals(listOf("renewed-secret"), passwords(renewals.single()))
            assertEquals(listOf(true, false), changeWakes)
            assertEquals(listOf(false), renewalWakes)
            replacementWatch.cancel()
            selector.updateSpry(null)
            delay(1)
            assertEquals(listOf("own-secret"), passwords(changes.last()))
            assertEquals(listOf(true, false, false), changeWakes)
            for (servers in changes) {
                assertEquals(!hide, servers.any { it.urls.contains("stun:stun.own.example.org:3478") })
                assertTrue(CallIceServers.hasRelay(servers))
            }
            live = false
            selector.updateSpry(spry)
            delay(1)
            assertTrue(watch.isCompleted)
            selector.callEnded()
            assertNull(fallback.replacement("stalled"))
            assertFalse(fallback.requested)
            assertEquals(3, changes.size)
            assertTrue(engine.pushes.isEmpty())
            assertFalse(selector.discoveredMayStart())
            assertFalse(selector.defaultTurnMayStart())
            assertEquals(CallRelaySource.HAND_ENTERED, selector.source)
            val (another, _) = selector()
            assertNull(another.savedFallback)
            assertFalse(another.current().hasRelay)
        }
    }

    @Test fun aLateLoginCannotDisplaceAWorkingSavedConnection() = runTest {
        val (selector, _) = selector(hand)
        val fallback = checkNotNull(selector.savedFallback)
        var working = false
        val watch = backgroundScope.launch {
            fallback.follow("recovered", { true }, { working }) { _, _, _ -> fail("the original route recovered") }
        }
        delay(3_001)
        working = true
        selector.updateSpry(spry)
        delay(1)
        assertTrue(watch.isCompleted)
    }

    @Test fun deniedRoomGrantClearsOnlyThatLoginAndNeverEnablesDirectConnections() {
        val (selector, engine) = selector(relayOnly = true)
        selector.updateSpry(spry)
        assertEquals(listOf("spry-secret"), passwords(selector.built(engine)))
        selector.updateSpry(null, revoked = true)
        assertTrue(engine.pushes.single().isEmpty())
        assertTrue(selector.relayOnly)
        assertNull(selector.current().servers)
        selector.updateSpry(spry2)
        assertEquals(listOf("renewed-secret"), passwords(engine.pushes.last()))
    }

    @Test fun aRefusalAfterExpiryClearsOnlyTheLastInstalledGrant() {
        val (selector, engine) = selector(relayOnly = true)
        val selection = SpryLoginSelection(selector::updateSpry)
        selection.choose("first", spry) { false }
        assertEquals(listOf("spry-secret"), passwords(selector.built(engine)))
        selection.choose(null, null) { false }
        selection.choose(null, null) { it == "other" }
        assertTrue(engine.pushes.isEmpty())
        selection.choose(null, null) { it == "first" }
        assertTrue(engine.pushes.single().isEmpty())
        selection.choose("second", spry2) { false }
        selection.choose("second", spry2) { it == "first" }
        selection.choose(null, null) { it == "first" }
        assertEquals(2, engine.pushes.size)
        assertEquals(listOf("renewed-secret"), passwords(engine.pushes.last()))
        selection.choose(null, null) { it == "second" }
        assertEquals(3, engine.pushes.size)
        assertTrue(engine.pushes.last().isEmpty())
    }

    @Test fun withdrawingAfterExpiryClearsTheLoginEvenWhileTheEngineIsStarting() {
        for (attached in listOf(false, true)) {
            val (selector, engine) = selector(relayOnly = true)
            selector.updateSpry(spry)
            assertEquals(listOf("spry-secret"), passwords(selector.initial(false)))
            if (attached) selector.attach { servers, wake, withdrawn -> engine.pushes += servers; engine.wakeFlags += wake; engine.withdrawnFlags += withdrawn }
            selector.updateSpry(null)
            assertTrue(engine.pushes.isEmpty())
            selector.updateSpry(null, revoked = true)
            if (!attached) selector.attach { servers, wake, withdrawn -> engine.pushes += servers; engine.wakeFlags += wake; engine.withdrawnFlags += withdrawn }
            selector.updateSpry(null, revoked = true)
            assertTrue(engine.pushes.single().isEmpty())
            selector.updateSpry(spry2)
            assertEquals(listOf("renewed-secret"), passwords(engine.pushes.last()))
        }
    }

    @Test fun spryExpiringInRelayOnlyNeverPushesAnEmptyList() {
        val (selector, engine) = selector(relayOnly = true)
        selector.updateSpry(spry)
        val relays = ArrayList<Boolean>()
        selector.onRelayChanged = { relays += it }
        assertEquals(listOf("spry-secret"), passwords(selector.built(engine)))
        selector.updateSpry(null)
        assertTrue(engine.pushes.isEmpty())
        assertEquals(false, relays.last())
        selector.updateSpry(spry2)
        assertEquals(listOf(listOf("renewed-secret")), engine.pushes.map(::passwords))
        assertTrue(engine.pushes.none { it.isEmpty() })
    }

    @Test fun spryExpiringInAnOrdinaryCallKeepsThePersonsOwnStun() {
        val (selector, engine) = selector(own = stun)
        selector.updateSpry(spry)
        selector.built(engine)
        selector.updateSpry(null)
        assertEquals(listOf(listOf("stun:stun.own.example.org:3478")), engine.pushes.map { pushed -> pushed.flatMap { it.urls } })
    }

    @Test fun spryRenewalsReachTheEngineWithTheOwnStunKept() {
        val (selector, engine) = selector(own = stun)
        selector.updateSpry(spry)
        selector.built(engine)
        selector.updateSpry(spry2)
        assertEquals(1, engine.pushes.size)
        assertEquals("stun:stun.own.example.org:3478", engine.pushes.single().first().urls.single())
        assertEquals("renewed-secret", engine.pushes.single().last().password)
    }

    @Test fun aSpryCredentialThatLandsBeforeTheEngineIsPushedOnAttach() {
        val (selector, engine) = selector()
        val built = selector.initial(false)
        assertFalse(CallIceServers.hasRelay(built!!))
        selector.updateSpry(spry)
        selector.attach { servers, wake, withdrawn -> engine.pushes += servers; engine.wakeFlags += wake; engine.withdrawnFlags += withdrawn }
        assertEquals(listOf(listOf("spry-secret")), engine.pushes.map(::passwords))
    }

    private val defaultLogin = CallRelayConfig.parse("turn:kithmoot.forgesworn.dev:3478", "default-user", "default-secret")!!

    @Test fun theDefaultRelayComesAfterEveryRelayOfTheirsAndBeforeBareStun() {
        for (relayOnly in listOf(false, true)) {
            val (selector, engine) = selector(null, relayOnly)
            assertTrue(selector.defaultTurnMayStart())
            selector.built(engine)
            assertTrue(selector.updateDefaultTurn(defaultLogin))
            assertEquals(CallRelaySource.DEFAULT, selector.source)
            assertEquals(listOf("default-secret"), passwords(selector.current().servers))
            assertTrue(selector.current().hasRelay)
            if (relayOnly) assertEquals(listOf(listOf("turn:kithmoot.forgesworn.dev:3478")), selector.current().servers!!.map { it.urls })
            // A discovered relay outranks it, and Spry outranks both.
            assertTrue(selector.updateDiscovered(found))
            assertEquals(CallRelaySource.DISCOVERED, selector.source)
            selector.updateSpry(spry)
            assertEquals(CallRelaySource.SPRY, selector.source)
            assertFalse(selector.updateDefaultTurn(defaultLogin))
        }
        val (withHand, _) = selector(hand)
        assertFalse(withHand.defaultTurnMayStart())
        assertFalse(withHand.updateDefaultTurn(defaultLogin))
        assertEquals(CallRelaySource.HAND_ENTERED, withHand.source)
    }

    @Test fun aRenewedDefaultLoginIsPushedToTheEngine() {
        val (selector, engine) = selector()
        selector.built(engine)
        selector.updateDefaultTurn(defaultLogin)
        selector.updateDefaultTurn(CallRelayConfig.parse("turn:kithmoot.forgesworn.dev:3478", "default-user", "renewed-secret")!!)
        assertEquals(listOf(listOf("default-secret"), listOf("renewed-secret")), engine.pushes.map(::passwords))
    }

    @Test fun relayOnlyWithNoDefaultLoginStillRefuses() {
        val (selector, _) = selector(null, relayOnly = true)
        assertNull(selector.initial(false))
    }

    @Test fun aDiscoveredRelayStandsDownWhenSpryArrivesAndDoesNotReturn() {
        val (selector, engine) = selector()
        var superseded = 0
        selector.onDiscoveredSuperseded = { superseded++ }
        selector.built(engine)
        assertTrue(selector.discoveredMayStart())
        assertTrue(selector.updateDiscovered(found))
        assertEquals(CallRelaySource.DISCOVERED, selector.source)
        selector.updateSpry(spry)
        assertEquals(1, superseded)
        assertEquals(CallRelaySource.SPRY, selector.source)
        assertFalse(selector.discoveredMayStart())
        // Spry lapsing does not bring the discovered relay back in this call.
        selector.updateSpry(null)
        assertFalse(selector.updateDiscovered(found))
        assertEquals(CallRelaySource.NONE, selector.source)
        assertEquals(listOf(true, true, false), engine.pushes.map(CallIceServers::hasRelay))
        // A new call with no Spry relay may use one again.
        selector.callEnded()
        assertTrue(selector.discoveredMayStart())
    }

    @Test fun noDiscoveredRelayWhileAHandEnteredOrSpryRelayIsPresent() {
        assertFalse(selector(hand).first.discoveredMayStart())
        val (withSpry, _) = selector()
        withSpry.updateSpry(spry)
        assertFalse(withSpry.discoveredMayStart())
        assertFalse(withSpry.updateDiscovered(found))
    }

    @Test fun relayOnlyIsBuiltEmptyOnlyForAChosenDiscoveredRelay() {
        assertNull(selector(relayOnly = true).first.initial(discoveredChosen = false))
        assertEquals(emptyList(), selector(relayOnly = true).first.initial(discoveredChosen = true))
        // A hand-entered relay builds with it, whatever was chosen.
        assertEquals(listOf("own-secret"), passwords(selector(hand, relayOnly = true).first.initial(discoveredChosen = true)))
    }

    @Test fun relayOnlyDiscoveredRelayCarriesNoStunAndOnlyIpUrls() {
        val (selector, engine) = selector(relayOnly = true)
        selector.built(engine, discoveredChosen = true)
        selector.updateDiscovered(found)
        val pushed = engine.pushes.single()
        assertEquals(1, pushed.size)
        assertEquals(found.urls, pushed.single().urls)
        assertEquals("relay.example.org", pushed.single().hostname)
        // Lost: an empty list, so the engine keeps no stranger's server or login.
        selector.updateDiscovered(null)
        assertEquals(listOf(1, 0), engine.pushes.map { it.size })
    }

    @Test fun aRelayOnlyCallEndingEmptiesTheDiscoveredServer() {
        val (selector, engine) = selector(relayOnly = true)
        selector.built(engine, discoveredChosen = true)
        selector.updateDiscovered(found)
        selector.callEnded()
        assertEquals(emptyList(), engine.pushes.last())
        // Nothing more is pushed while nothing changes.
        selector.callEnded()
        assertEquals(2, engine.pushes.size)
    }

    @Test fun anOrdinaryCallGoesBackToStunWhenTheDiscoveredRelayEnds() {
        val (selector, engine) = selector()
        selector.built(engine)
        selector.updateDiscovered(found)
        selector.callEnded()
        assertEquals(listOf(true, false), engine.pushes.map(CallIceServers::hasRelay))
        assertEquals(listOf("stun:default.example.org:3478"), engine.pushes.last().flatMap { it.urls })
    }

    @Test fun aDiscoveredRelaysStunIsItsPinnedAddress() {
        val servers = CallIceServers.resolveDiscovered(found, null, relayOnly = false)
        assertEquals(listOf("stun:203.0.114.7:3478"), servers.first().urls)
        assertEquals(found.urls, servers.last().urls)
        assertEquals(found.username, servers.last().username)
        val own = CallIceServers.resolveDiscovered(found, stun, relayOnly = false)
        assertEquals(listOf("stun:stun.own.example.org:3478"), own.first().urls)
    }

    @Test fun nothingIsPushedAfterDetach() {
        val (selector, engine) = selector()
        selector.built(engine)
        selector.detach()
        selector.updateSpry(spry)
        assertTrue(engine.pushes.isEmpty())
    }

    @Test fun `spry renewals do not wake resting pairs unless a new relay address is gained`() {
        val (selector, engine) = selector()
        selector.built(engine)
        selector.updateSpry(spry)
        selector.updateSpry(spry2)
        val extraSpry = CallRelayConfig.parse("turn:spry-b.example.org:3478", "spry", "secret-3")!!
        selector.updateSpry(extraSpry)
        assertEquals(listOf(true, false, true), engine.wakeFlags)
        assertEquals(listOf(false, false, true), engine.withdrawnFlags)
    }

    @Test fun `relayOnly transient spry expiry forgets live relay so recovery wakes resting pairs`() {
        val (selector, engine) = selector(relayOnly = true)
        selector.built(engine)
        selector.updateSpry(spry)
        assertEquals(listOf(true), engine.wakeFlags)
        assertEquals(listOf(false), engine.withdrawnFlags)

        selector.updateSpry(null)
        assertEquals(1, engine.pushes.size)

        // Same URL returning after transient expiry must wake resting pairs without claiming withdrawal.
        selector.updateSpry(spry2)
        assertEquals(listOf(true, true), engine.wakeFlags)
        assertEquals(listOf(false, false), engine.withdrawnFlags)

        selector.updateSpry(null, revoked = true)
        assertEquals(listOf(true, true, false), engine.wakeFlags)
        assertEquals(listOf(false, false, true), engine.withdrawnFlags)
        selector.updateSpry(spry)
        assertEquals(listOf(true, true, false, true), engine.wakeFlags)
        assertEquals(listOf(false, false, true, false), engine.withdrawnFlags)

        // Explicit refusal AFTER transient expiry still marks withdrawn = true so resting pairs drop the allocation.
        selector.updateSpry(null)
        assertEquals(4, engine.pushes.size)
        selector.updateSpry(null, revoked = true)
        assertEquals(listOf(true, true, false, true, false), engine.wakeFlags)
        assertEquals(listOf(false, false, true, false, true), engine.withdrawnFlags)
    }

    @Test fun `default TURN and discovered public relay wake resting pairs only on new relays`() {
        val (selector, engine) = selector()
        selector.built(engine)
        assertTrue(selector.updateDefaultTurn(defaultLogin))
        val renewedDefault = CallRelayConfig.parse("turn:kithmoot.forgesworn.dev:3478", "default-user", "renewed-secret")!!
        assertTrue(selector.updateDefaultTurn(renewedDefault))

        val foundRenewed = PinnedPublicRelay(found.key, found.host, found.urls, "1793004000:pub-0123456789abcdef01234567", "cmVuZXdlZA==", 1_793_004_000)
        assertTrue(selector.updateDiscovered(found))
        assertTrue(selector.updateDiscovered(foundRenewed))
        assertTrue(selector.updateDefaultTurn(null))
        assertTrue(selector.updateDiscovered(null))

        assertEquals(listOf(true, false, true, false, false), engine.wakeFlags)
        assertEquals(listOf(false, false, true, false, true), engine.withdrawnFlags)
    }

    @Test fun `saved relay fallback delivers late login to rebuilt link before STABLE and ignores withdrawal wakes`() = runTest {
        val (selector, engine) = selector(hand, relayOnly = false, own = stun)
        selector.built(engine)
        val fallback = checkNotNull(selector.savedFallback)
        var requests = 0
        fallback.request = { requests++ }

        // Link 1 stalls and is cancelled before STABLE and before any room login arrives.
        val link1 = backgroundScope.launch {
            fallback.follow("peerA", { true }, { false }) { _, _, _ -> fail("link1 was cancelled before login") }
        }
        delay(3_001)
        assertEquals(1, requests)
        assertTrue(fallback.hasStalled("peerA"))
        assertFalse(fallback.hasStalled("peerB"))
        link1.cancel()

        // A freshly joined peer B still gets its own 3s grace on primary.
        var peerBConnected = false
        val peerBWatch = backgroundScope.launch {
            fallback.follow("peerB", { true }, { peerBConnected }) { _, _, _ -> fail("peerB recovered on primary") }
        }
        delay(2_000)
        peerBConnected = true
        delay(1_500)
        assertTrue(peerBWatch.isCompleted)
        assertFalse(fallback.hasStalled("peerB"))

        // Rebuilt Link 2 for peerA is sitting in HAVE_LOCAL_OFFER and starts watching immediately (no 3s wait).
        val link2Events = mutableListOf<Triple<List<String>, Boolean, Boolean>>()
        backgroundScope.launch {
            fallback.follow("peerA", { true }, { false }) { servers, wake, withdrawn ->
                link2Events += Triple(passwords(servers), wake, withdrawn)
            }
        }
        delay(1)
        selector.updateSpry(spry)
        delay(1)
        assertNotNull(fallback.replacement("peerA"))
        assertEquals(listOf(Triple(listOf("spry-secret"), true, false)), link2Events)

        selector.updateSpry(spry2)
        delay(1)
        selector.updateSpry(null)
        delay(1)
        selector.updateSpry(spry)
        delay(1)
        assertEquals(
            listOf(
                Triple(listOf("spry-secret"), true, false),
                Triple(listOf("renewed-secret"), false, false),
                Triple(listOf("own-secret"), false, true),
                Triple(listOf("spry-secret"), true, false),
            ),
            link2Events,
        )
    }

    @Test fun `rebuilt switched link keeps live relay set so same-relay renewals do not wake`() = runTest {
        val (selector, engine) = selector(hand, relayOnly = true)
        selector.built(engine)
        val fallback = checkNotNull(selector.savedFallback)
        val link1 = backgroundScope.launch {
            fallback.follow("peer", { true }, { false }) { _, _, _ -> }
        }
        delay(3_001)
        selector.updateSpry(spry)
        delay(1)
        val rep = checkNotNull(fallback.replacement("peer"))
        link1.cancel()

        val link2Events = mutableListOf<Triple<List<String>, Boolean, Boolean>>()
        backgroundScope.launch {
            fallback.follow("peer", { true }, { false }, initialLogin = rep) { servers, wake, withdrawn ->
                link2Events += Triple(passwords(servers), wake, withdrawn)
            }
        }
        delay(1)
        selector.updateSpry(spry2)
        delay(1)
        selector.updateSpry(null)
        delay(1)
        selector.updateSpry(spry)
        delay(1)
        assertEquals(
            listOf(
                Triple(listOf("renewed-secret"), false, false),
                Triple(listOf("own-secret"), false, true),
                Triple(listOf("spry-secret"), true, false),
            ),
            link2Events,
        )
    }

    @Test fun `recovering on saved primary clears stalled so a replacement link keeps its three-second head start`() = runTest {
        val (selector, engine) = selector(hand, relayOnly = true)
        selector.built(engine)
        val fallback = checkNotNull(selector.savedFallback)
        var connected = false
        val firstWatch = backgroundScope.launch {
            fallback.follow("peer", { true }, { connected }) { _, _, _ -> fail("should not install before login") }
        }
        delay(3_001)
        assertTrue(fallback.hasStalled("peer"))
        // Peer recovers on its own primary before any room login arrives; clearStalled mirrors onConnectionChange("connected").
        connected = true
        fallback.clearStalled("peer")
        assertFalse(fallback.hasStalled("peer"))
        selector.updateSpry(spry)
        delay(1)
        assertTrue(firstWatch.isCompleted)

        // A later replacement link must wait the full 3s again before requesting fallback.
        var requestsAfterRecovery = 0
        fallback.request = { requestsAfterRecovery++ }
        var secondConnected = false
        val secondWatch = backgroundScope.launch {
            fallback.follow("peer", { true }, { secondConnected }) { _, _, _ -> fail("should not install before 3s") }
        }
        delay(2_500)
        assertEquals(0, requestsAfterRecovery)
        assertFalse(fallback.hasStalled("peer"))
        secondConnected = true
        fallback.clearStalled("peer")
        delay(501)
        assertTrue(secondWatch.isCompleted)
        assertEquals(0, requestsAfterRecovery)
    }
}
