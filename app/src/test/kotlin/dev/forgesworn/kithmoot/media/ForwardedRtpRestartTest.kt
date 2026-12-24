package dev.forgesworn.kithmoot.media

import kotlin.test.*
import dev.forgesworn.kithmoot.node.NodeRequestException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest

class ForwardedRtpRestartTest {
    private val first = "v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\na=mid:0\r\na=recvonly\r\n" +
        "a=fingerprint:sha-256 AA:BB\r\na=ice-ufrag:before\r\n" +
        "a=candidate:1 1 udp 10 192.0.2.1 12345 typ relay\r\n"
    private val fresh = first.replace("before", "after").replace("12345", "54321")

    @Test
    fun `has lost sound sent again, and changes nothing else`() {
        val sound = "m=audio 9 UDP/TLS/RTP/SAVPF 111\r\na=mid:0\r\na=rtpmap:111 opus/48000/2\r\na=rtcp-fb:111 transport-cc\r\n"
        val picture = "m=video 9 UDP/TLS/RTP/SAVPF 96\r\na=mid:1\r\na=rtpmap:96 VP8/90000\r\n"
        val offer = "v=0\r\n" + sound + picture + sound.replace("111", "109").replace("mid:0", "mid:2")
        val changed = repairSound(offer)
        assertEquals(listOf("a=rtcp-fb:111 nack", "a=rtcp-fb:109 nack"), changed.split("\r\n") - offer.split("\r\n").toSet())
        assertEquals(offer, changed.replace(Regex("a=rtcp-fb:\\d+ nack\r\n"), ""))
        assertEquals(changed, repairSound(changed))
        assertEquals("v=0\r\n" + picture, repairSound("v=0\r\n" + picture))
    }

    @Test fun anEmptyFirstGatherCanAcquireALateRelayBeforeSigning() = runTest {
        var reads = 0
        val sdp = initialForwardedOffer {
            when (++reads) {
                1, 2 -> first.substringBefore("a=candidate")
                3 -> null
                4, 5 -> first
                else -> fresh
            }
        }
        assertEquals(fresh, sdp)
        assertEquals(16, reads)
    }

    @Test fun delayedReleaseSettlesANewRelayBeforeHandingOutTheOffer() = runTest {
        var releases = 0
        var reads = 0
        val sdp = initialForwardedOffer({ releases++ }) {
            if (releases == 0) first else if (++reads == 1) null else fresh
        }
        assertEquals(fresh, sdp)
        assertEquals(1, releases)
        assertEquals(12, reads)
    }

    @Test fun delayedReleaseCannotSkipEvenOneForbiddenCandidateOrRevocation() = runTest {
        var ready = false
        var checks = 0
        assertFailsWith<IllegalArgumentException> {
            initialForwardedOffer({ ready = true }) {
                if (ready && ++checks == 1) first.replace("typ relay", "typ host") else first
            }
        }
        assertEquals(1, checks)
        ready = false
        assertFailsWith<IllegalStateException> {
            initialForwardedOffer({ ready = true }) { check(!ready); first }
        }
    }

    @Test fun aDirectCandidateEndsTheWaitImmediately() = runTest {
        var reads = 0
        assertFailsWith<IllegalArgumentException> {
            initialForwardedOffer {
                if (++reads == 2) first.replace("typ relay", "typ host") else first
            }
        }
        assertEquals(2, reads)
    }

    @Test fun noNetworkAndChangingDescriptionsHaveABoundedLifetime() = runTest {
        assertFailsWith<kotlinx.coroutines.TimeoutCancellationException> {
            initialForwardedOffer { first.substringBefore("a=candidate") }
        }
        var flip = false
        assertFailsWith<kotlinx.coroutines.TimeoutCancellationException> {
            initialForwardedOffer { flip = !flip; if (flip) first else fresh }
        }
    }

    @Test fun anAuthorityChangeStopsGatheringBeforeDelivery() = runTest {
        var reads = 0
        assertFailsWith<IllegalStateException> {
            initialForwardedOffer { check(++reads < 3); first }
        }
        assertEquals(3, reads)
    }

    @Test fun requiresAFreshBundledRelayAndToleratesBrowserAttributeOrdering() {
        assertTrue(sameRtpTransport(first, fresh.replace("a=mid:0\r\na=recvonly", "a=recvonly\r\na=mid:0")))
        assertFalse(sameRtpTransport(first, first))
        assertFalse(sameRtpTransport(first, fresh + "a=ptime:40\r\n"))
        assertTrue(sameRtpTransport(first + "a=ptime:40\r\n", fresh + "a=ptime:40\r\n"))
        assertFalse(sameRtpTransport(first, fresh.substringBefore("a=candidate")))
        assertFalse(sameRtpTransport(first, fresh + "a=ice-ufrag:more\r\n"))
        assertFalse(sameRtpTransport(first, fresh + " a=CANDIDATE:1 1 udp 10 192.0.2.2 12346 typ host\r\n"))
    }

    @Test fun keepsEachSlotDirectionCertificateAndMediaTypeBound() {
        for ((before, after) in listOf("AA:BB" to "BB:CC", "recvonly" to "sendonly",
            "mid:0" to "mid:1", "m=audio" to "m=video", "audio 9" to "audio 0")) {
            assertFalse(sameRtpTransport(first, fresh.replace(before, after)))
        }
        val two = fresh + fresh.substringAfter("v=0\r\n").replace("mid:0", "mid:1")
        val previous = two.replace("after", "before")
        assertTrue(sameRtpTransport(previous, two))
        assertFalse(sameRtpTransport(previous, two.replace("mid:0", "mid:2").replace("mid:1", "mid:0").replace("mid:2", "mid:1")))
    }
    @Test fun aReleasedOfferMayGainRelayCandidatesAndNothingElse() {
        val more = "a=candidate:2 1 udp 9 192.0.2.9 10009 typ relay\r\na=end-of-candidates\r\n"
        assertTrue(sameRtpOffer(first, first))
        assertTrue(sameRtpOffer(first, first.replace("audio 9", "audio 12345") + more))
        for ((before, after) in listOf("before" to "after", "recvonly" to "sendrecv", "mid:0" to "mid:1",
            "audio 9" to "audio 0", "AA:BB" to "AA:CC", "111" to "96", "a=mid" to "a=extra\r\na=mid"))
            assertFalse(sameRtpOffer(first, first.replace(before, after)), after)
        assertFalse(sameRtpOffer(first, first + more.replace("typ relay", "typ host")))
        assertFalse(sameRtpOffer(first, first.substringBefore("a=candidate")))
    }

    @Test fun aRestartGoesOnWhileAnotherInterfaceStillWaitsForTheRelay() = runTest {
        val peer = Link().apply { gathered = false }
        restartForwardedRtp(peer, 60_000, { peer.current }, { offer ->
            assertEquals(fresh, offer)
            // The slow interface answers after all. Nobody is told, and nothing breaks.
            peer.local += "a=candidate:2 1 udp 9 192.0.2.9 10009 typ relay\r\n"
            ForwardedRtpAnswer(peer.remote.replace("remote", "renewed"), "proof")
        }, { offer, _, _ -> offer == fresh }, clock = { testScheduler.currentTime })
        assertEquals(1, peer.applied)
    }

    private inner class Link : RtpRestartTransport {
        override var stable = true
        override var connected = true
        override var local = first
        override var remote = first.replace("before", "remote")
        override var gathered = true
        var current = true
        var applied = 0
        var selections = 0
        var revert = false
        override suspend fun restart() {
            stable = false
            local = fresh
        }
        override suspend fun apply(answer: String) {
            applied++
            stable = true
            remote = answer
        }
        override suspend fun selected(): SelectedLocal {
            selections++
            return SelectedLocal("relay", if (revert && selections > 1) "before" else "after")
        }
    }

    private suspend fun TestScope.rotate(link: Link, accepted: Boolean = true, withdraw: Boolean = false) {
        val reply = fresh.replace("after", "next")
        restartForwardedRtp(link, 60_000, { link.current }, exchange = { offer ->
            assertEquals(fresh, offer)
            delay(50)
            if (withdraw) link.current = false
            ForwardedRtpAnswer(reply, "proof")
        }, authenticate = { offer, answer, proof ->
            accepted && offer == fresh && answer == reply && proof == "proof"
        }, clock = { testScheduler.currentTime })
    }

    @Test fun requiresProofAndRecheckOfTheSameRelayGeneration() = runTest {
        val link = Link()
        rotate(link)
        assertEquals(1, link.applied)
        assertEquals(2, link.selections)
        assertEquals(35_000L, testScheduler.currentTime)
    }

    @Test fun failsIfTheOldAllocationReturnsAfterSelection() = runTest {
        val link = Link().apply { revert = true }
        assertFailsWith<IllegalStateException> { rotate(link) }
        assertEquals(1, link.applied)
        assertTrue(link.selections > 2)
    }

    @Test fun refusesALateOrUnauthenticatedAnswerBeforeWebRtc() = runTest {
        val late = Link()
        assertFailsWith<IllegalStateException> { rotate(late, withdraw = true) }
        val wrong = Link()
        assertFailsWith<IllegalStateException> { rotate(wrong, accepted = false) }
        assertEquals(0, late.applied + wrong.applied)
    }

    private suspend fun TestScope.mend(link: Link, remaining: Long = 60_000, accepted: Boolean = true, exchange: suspend (String) -> Unit = {}) {
        val reply = fresh.replace("after", "next")
        restartForwardedRtp(link, remaining, { link.current }, { offer -> exchange(offer); ForwardedRtpAnswer(reply, "proof") },
            { _, answer, proof -> accepted && answer == reply && proof == "proof" }, broken = true, clock = { testScheduler.currentTime })
    }

    @Test fun mendsABrokenConnectionAsSoonAsItsNewRouteIsProven() = runTest {
        val link = Link().apply { connected = false }
        backgroundScope.launch { delay(900); link.connected = true }
        mend(link)
        assertEquals(1, link.applied)
        assertEquals(1, link.selections)
        assertTrue(testScheduler.currentTime < 1_100)
        // A renewal still needs a connection that works.
        assertFailsWith<IllegalStateException> { rotate(Link().apply { connected = false }) }
    }

    @Test fun doesNotMendWithoutTheNodesAnswerOrAnApproval() = runTest {
        val broken = { Link().apply { connected = false } }
        val removed = broken()
        assertFailsWith<NodeRequestException> { mend(removed) { throw NodeRequestException(409, "call-not-open") } }
        val withdrawn = broken()
        assertFailsWith<IllegalStateException> { mend(withdrawn) { withdrawn.current = false } }
        val forged = broken()
        assertFailsWith<IllegalStateException> { mend(forged, accepted = false) }
        assertEquals(0, removed.applied + withdrawn.applied + forged.applied)
        assertFailsWith<IllegalStateException> { mend(broken(), remaining = 4_000) }
    }

    @Test fun givesUpSoonOnARelayThatCannotBeReached() = runTest {
        val link = Link().apply { connected = false; gathered = false }
        // Another address every time, so that the offer never settles.
        backgroundScope.launch { while (true) { delay(50); link.local += "a=candidate:2 1 udp 9 192.0.2.9 10009 typ relay\r\n" } }
        assertFailsWith<IllegalStateException> { mend(link) }
        assertTrue(testScheduler.currentTime < 3_200)
        val stuck = Link().apply { connected = false }
        assertFailsWith<kotlinx.coroutines.TimeoutCancellationException> { mend(stuck) }
        assertTrue(testScheduler.currentTime < 20_000)
    }
}
