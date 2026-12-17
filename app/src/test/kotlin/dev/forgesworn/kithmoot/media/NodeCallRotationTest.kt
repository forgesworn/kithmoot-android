package dev.forgesworn.kithmoot.media

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NodeCallRotationTest {
    private fun row(id: String, type: String, vararg values: Pair<String, Any?>) = CallRouteStat(id, type, values.toMap())
    private fun stats(type: String = "relay", ufrag: String? = "new") = listOf(
        row("transport", "transport", "selectedCandidatePairId" to "pair"),
        row("pair", "candidate-pair", "localCandidateId" to "own", "remoteCandidateId" to "other"),
        row("stale", "candidate-pair", "localCandidateId" to "old", "selected" to true),
        row("own", "local-candidate", "candidateType" to type, "usernameFragment" to ufrag),
        row("old", "local-candidate", "candidateType" to "relay", "usernameFragment" to "old"),
        row("other", "remote-candidate", "candidateType" to "relay"),
    )

    @Test fun `the window ends before the fallback margin and refuses a short one`() {
        assertEquals(14_000L, rotationWindow(60_000))
        assertEquals(14_000L, rotationWindow(300_000))
        assertEquals(10_000L, rotationWindow(35_000))
        assertEquals(5_000L, rotationWindow(30_000))
        assertNull(rotationWindow(29_999))
        assertNull(rotationWindow(0))
    }

    @Test fun `the local ufrag comes from the description's first ice-ufrag line`() {
        val sdp = "v=0\r\no=- 1 2 IN IP4 127.0.0.1\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\na=ice-ufrag:AbC+/1\r\na=ice-pwd:x\r\n" +
            "m=video 9 UDP/TLS/RTP/SAVPF 96\r\na=ice-ufrag:AbC+/1\r\n"
        assertEquals("AbC+/1", localUfrag(sdp))
        assertNull(localUfrag("v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\n"))
        assertNull(localUfrag(null))
    }

    @Test fun `the selected pair is found through the transport and ignores another pair's flag`() {
        val selected = selectedLocal(stats())!!
        assertEquals("relay", selected.type); assertEquals("new", selected.ufrag)
    }

    @Test fun `without transport stats the pair flagged as selected is used`() {
        val flagged = stats().filterNot { it.type == "transport" }
        assertEquals("old", selectedLocal(flagged)!!.ufrag)
        assertNull(selectedLocal(flagged.filterNot { it.id == "stale" }))
    }

    @Test fun `ambiguous or incomplete selections are not a selection`() {
        assertNull(selectedLocal(stats() + row("t2", "transport", "selectedCandidatePairId" to "stale")))
        assertNull(selectedLocal(stats().filterNot { it.id == "own" }))
        assertNull(selectedLocal(emptyList()))
    }

    @Test fun `proof needs a relay candidate of a generation gathered after the new login`() {
        fun proof(stats: List<CallRouteStat>, generations: Set<String> = setOf("new")) =
            rotationProof(selectedLocal(stats), generations)
        assertEquals(RotationProof.PROVEN, proof(stats()))
        // A far-end restart has moved the current generation on since.
        assertEquals(RotationProof.PROVEN, proof(stats(), generations = setOf("new", "newer")))
        // The restart was deferred: no generation has begun since the new login.
        assertEquals(RotationProof.UNPROVEN, proof(stats(ufrag = "old"), generations = emptySet()))
        // The new generation exists but the old pair is still selected.
        assertEquals(RotationProof.UNPROVEN, proof(stats(ufrag = "old")))
        // A host or reflexive candidate is never the node's relay.
        assertEquals(RotationProof.UNPROVEN, proof(stats(type = "srflx")))
        assertEquals(RotationProof.UNPROVEN, proof(stats(type = "host")))
        assertEquals(RotationProof.UNPROVEN, proof(emptyList()))
        assertEquals(RotationProof.UNPROVEN, proof(stats(), generations = emptySet()))
        // An engine that names the relay without its ufrag can never prove a move.
        assertEquals(RotationProof.UNPROVABLE, proof(stats(ufrag = null)))
        assertEquals(RotationProof.UNPROVEN, proof(stats(type = "host", ufrag = null)))
    }

    /** One link as the proof sees it. The restart lands at [restartAt]. */
    private class Link {
        var current = true
        var superseded = false
        var paused = false
        var ufrag = "old"
        var selected: SelectedLocal? = SelectedLocal("relay", "old")
        var reads = 0
        fun restarted(selectNew: Boolean = true) {
            ufrag = "new"
            if (selectNew) selected = SelectedLocal("relay", "new")
        }
    }

    private fun TestScope.proof(link: Link, window: Long = 14_000, oldDeadline: Long = 60_000) =
        NodeRotationProof(window, "old", oldDeadline, { testScheduler.currentTime },
            current = { link.current }, superseded = { link.superseded }, paused = { link.paused },
            selected = { link.reads++; link.selected }, currentUfrag = { link.ufrag })

    @Test fun `a proven move that is still selected at the re-check keeps the link`() = runTest {
        val link = Link(); val proofs = mutableListOf<Long>()
        val end = async { proof(link).track { proofs += currentTime } }
        advanceTimeBy(500); link.restarted()
        assertEquals(RotationEnd.KEPT, end.await())
        assertEquals(listOf(1_000L), proofs)
        assertEquals(35_000L, currentTime)
    }

    @Test fun `a restart never proven within the window is replaced at its end`() = runTest {
        val link = Link()
        val end = async { proof(link).track { fail("not proven") } }
        advanceTimeBy(500); link.restarted(selectNew = false)
        assertEquals(RotationEnd.REPLACE, end.await())
        assertEquals(14_000L, currentTime)
    }

    @Test fun `a deferred restart cannot pass on the generation from before the new login`() = runTest {
        val link = Link()
        val tracker = proof(link, window = 5_000)
        assertEquals(RotationEnd.REPLACE, tracker.track { fail("not proven") })
        assertEquals(5_000L, currentTime); assertFalse(tracker.unprovable)
    }

    @Test fun `an engine without the candidate ufrag is replaced at once and marked unprovable`() = runTest {
        val link = Link().apply { selected = SelectedLocal("relay", null) }
        val tracker = proof(link)
        assertEquals(RotationEnd.REPLACE, tracker.track { fail("not proven") })
        assertTrue(tracker.unprovable); assertEquals(1_000L, currentTime)
    }

    @Test fun `a far-end restart briefly selecting the previous generation is tolerated at the re-check`() = runTest {
        val link = Link()
        val end = async { proof(link).track {} }
        advanceTimeBy(500); link.restarted()
        advanceTimeBy(34_000); link.selected = SelectedLocal("relay", "old")
        advanceTimeBy(2_000); link.selected = SelectedLocal("relay", "new")
        assertEquals(RotationEnd.KEPT, end.await())
        assertEquals(37_000L, currentTime)
    }

    @Test fun `a far-end restart after the proof moving the local generation on keeps the link`() = runTest {
        val link = Link()
        val end = async { proof(link).track {} }
        advanceTimeBy(500); link.restarted()
        // Answering the far end's own restart: a newer local generation while
        // the selected pair stays on the one proven on the new login.
        advanceTimeBy(5_000); link.ufrag = "newer"
        assertEquals(RotationEnd.KEPT, end.await())
        assertEquals(35_000L, currentTime)
    }

    @Test fun `the old generation selected again before the old login ends replaces the link`() = runTest {
        val link = Link(); var proofs = 0
        val end = async { proof(link).track { proofs++ } }
        advanceTimeBy(500); link.restarted()
        advanceTimeBy(10_000); link.selected = SelectedLocal("relay", "old")
        assertEquals(RotationEnd.REPLACE, end.await())
        assertEquals(1, proofs); assertEquals(40_000L, currentTime)
    }

    @Test fun `a forced recovery stops the proof and the backstop replaces a link nothing else did`() = runTest {
        val link = Link()
        val end = async { proof(link).track { fail("not proven") } }
        advanceTimeBy(3_500); link.superseded = true
        advanceTimeBy(1_000); val reads = link.reads
        assertEquals(RotationEnd.REPLACE, end.await())
        assertEquals(60_000L, currentTime); assertEquals(reads, link.reads)
    }

    @Test fun `a forced recovery after the proof leaves the re-check to the backstop`() = runTest {
        val link = Link()
        val end = async { proof(link).track {} }
        advanceTimeBy(500); link.restarted()
        advanceTimeBy(10_000); link.superseded = true
        assertEquals(RotationEnd.REPLACE, end.await())
        assertEquals(60_000L, currentTime)
    }

    @Test fun `a link replaced by another path is left alone`() = runTest {
        val link = Link()
        val end = async { proof(link).track { fail("not proven") } }
        advanceTimeBy(3_500); link.superseded = true
        advanceTimeBy(5_000); link.current = false
        assertEquals(RotationEnd.LEFT, end.await())
        assertEquals(60_000L, currentTime)
        val closed = Link().apply { current = false }
        assertEquals(RotationEnd.LEFT, proof(closed).track { fail("not proven") })
    }

    @Test fun `a pending per-pair repair pauses the proof until it replaces the link`() = runTest {
        val link = Link().apply { paused = true }
        val end = async { proof(link).track { fail("not proven") } }
        advanceTimeBy(500); link.restarted()
        advanceTimeBy(19_000); link.current = false
        assertEquals(RotationEnd.LEFT, end.await())
        assertEquals(0, link.reads); assertEquals(20_000L, currentTime)
    }

    @Test fun `a link still unreplaced at the old login's end is replaced then`() = runTest {
        val link = Link().apply { paused = true }
        assertEquals(RotationEnd.REPLACE, proof(link).track { fail("not proven") })
        assertEquals(60_000L, currentTime); assertEquals(0, link.reads)
    }

    @Test fun `a proof resumes when the pause ends`() = runTest {
        val link = Link().apply { paused = true }
        val end = async { proof(link).track {} }
        advanceTimeBy(500); link.restarted()
        advanceTimeBy(20_000); link.paused = false
        assertEquals(RotationEnd.KEPT, end.await())
    }
}
