package dev.forgesworn.kithmoot.media

import kotlin.test.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest

class ForwardedRtpRestartTest {
    private val first = "v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\na=mid:0\r\na=recvonly\r\n" +
        "a=fingerprint:sha-256 AA:BB\r\na=ice-ufrag:before\r\n" +
        "a=candidate:1 1 udp 10 192.0.2.1 12345 typ relay\r\n"
    private val fresh = first.replace("before", "after").replace("12345", "54321")

    @Test fun requiresAFreshBundledRelayAndToleratesBrowserAttributeOrdering() {
        assertTrue(sameRtpTransport(first, fresh.replace("a=mid:0\r\na=recvonly", "a=recvonly\r\na=mid:0")))
        assertFalse(sameRtpTransport(first, first))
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
    private inner class Link : RtpRestartTransport {
        override var stable = true
        override var connected = true
        override var local = first
        override var remote = first.replace("before", "remote")
        override val gathered = true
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
}
