package dev.forgesworn.kithmoot.media

import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.test.*

class ForwardedRtpLayoutTest {
    private fun roster(count: Int) = (0 until count).associate { i ->
        "dev$i" to buildMap {
            put("mic", "mic$i")
            put("camera", "cam$i")
            if (i == 1 || i == 2) {
                put("screen-audio", "sound$i")
                put("screen", "share$i")
            }
        }
    }

    private fun description(tracks: Map<String, Map<String, String>>, local: String, answer: Boolean): String {
        val all = tracks.flatMap { (device, roles) -> roles.map { (role, _) -> device to role } }
        return buildString {
            append("v=0\r\na=group:BUNDLE " + all.indices.joinToString(" ") + "\r\n")
            for ((mid, member) in all.withIndex()) {
                val (device, role) = member
                val video = role == "camera" || role == "screen"
                val send = (device == local) != answer
                append("m=" + (if (video) "video" else "audio") + " 9 UDP/TLS/RTP/SAVPF 111\r\n")
                append("a=mid:$mid\r\n")
                append(if (send) "a=sendonly\r\n" else "a=recvonly\r\n")
                if (mid == 0) append("a=candidate:1 1 UDP 10 192.0.2.1 8000 typ relay\r\n")
            }
        }
    }
    private val all = roster(32)
    private fun order(t: Map<String, Map<String, String>>) = t.values.flatMap { it.values }
    private fun layout(local: String = "dev0") = forwardedRtpLayout(
        all, local, order(all), description(all, local, false), description(all, local, true),
    )
    private val gains = (1..31).associate { "mic$it" to 1.0 } + mapOf("sound1" to .5, "sound2" to .5)
    private val own = setOf("dev0")

    @Test fun packetDurationFollowsOnlyTheLocalMicrophoneInTheAnswer() {
        val tracks = roster(3)
        val offer = description(tracks, "dev1", false)
        val answer = description(tracks, "dev1", true)
        fun duration(offerSdp: String, answerSdp: String) =
            forwardedRtpLayout(tracks, "dev1", order(tracks), offerSdp, answerSdp)
                .mapNotNull { line -> line.microphonePacketMs?.let { line.id to it } }
        val timed = answer.replace("a=mid:", "a=ptime:40\r\na=mid:")
        assertEquals(listOf("mic1" to 40), duration(offer, timed))
        assertEquals(listOf("mic1" to 60), duration(offer, timed.replace("a=ptime:40", "a=ptime:60")))
        assertTrue(duration(offer.replace("a=mid:", "a=ptime:40\r\na=mid:"), answer).isEmpty())
        assertTrue(duration(offer, timed.replace("a=ptime:40", "a=ptime:20\r\na=ptime:40")).isEmpty())
        assertTrue(duration(offer, timed.replace("a=ptime:40", "a=fmtp:111 minptime=40")).isEmpty())
    }

    @Test fun all32LayoutsKeepPublisherCountsAndBothPresentersAcrossPages() {
        var mics = 0
        var screens = 0
        var sounds = 0
        var cameras = 0
        for (device in all.keys) {
            val lines = layout(device)
            assertEquals(68, lines.size)
            assertEquals(all.getValue(device).values.toSet(), lines.filter { it.send }.map { it.id }.toSet())
            mics += lines.count { !it.send && it.role == "mic" }
            cameras += lines.count { !it.send && it.role == "camera" }
            screens += lines.count { !it.send && it.role == "screen" }
            sounds += lines.count { !it.send && it.role == "screen-audio" }
        }
        assertEquals(992, mics)
        assertEquals(992, cameras)
        assertEquals(62, screens)
        assertEquals(62, sounds)
        val lines = layout()
        val pages = (1..31).chunked(9)
        assertEquals(listOf(9, 9, 9, 4), pages.map { it.size })
        for (page in pages + listOf(pages.first())) {
            val video = page.associate { "cam$it" to "view$it" } + mapOf("share1" to "A", "share2" to "B")
            val media = forwardedMedia<Any, String>(lines, own, emptyList(), false, true, false, gains, video)
            assertEquals(33, media.gains.size)
            assertEquals(gains, media.gains)
            assertEquals(video, media.video)
            assertTrue(media.outgoing.isEmpty())
        }
    }

    @Test fun theSignedOperatorCannotChooseTheRolesOrMediaIdentifiers() {
        val tracks = roster(3)
        val offer = description(tracks, "dev0", false)
        val answer = description(tracks, "dev0", true)
        fun bind(remote: String, order: List<String> = order(tracks)) =
            forwardedRtpLayout(tracks, "dev0", order, offer, remote)
        assertEquals(10, bind(answer).size)
        for (bad in listOf(
            answer.replaceFirst("audio", "video"), answer.replaceFirst("relay", "host"),
            answer.replaceFirst("recvonly", "sendonly"), answer.replaceFirst("recvonly", "inactive"),
            answer.replaceFirst("recvonly", "sendrecv"), answer.replaceFirst("recvonly", "recvonly\r\na=sendonly"),
            answer.replaceFirst("mid:1", "mid:0"), answer.replaceFirst("mid:1", "mid:11"),
            answer.replaceFirst("BUNDLE 0 1", "BUNDLE 1 0"), answer.replaceFirst(" 9 UDP", " 0 UDP"),
            answer.substringBeforeLast("m="), answer + answer.substringAfter("v=0"),
            answer.replaceFirst("a=mid:0", "a=mid:1\r\na=mid:0"),
        )) assertFails { bind(bad) }
        assertFails { bind(answer, order(tracks).drop(1)) }
        assertFails { bind(answer, order(tracks).reversed()) }
        assertFails { bind(answer, order(tracks).dropLast(1) + "mic0") }
    }

    @Test fun outgoingConsentAndListeningFollowSeparateRoleClaims() {
        val mic = ForwardedSource("M", "mic", microphoneOn = true)
        val camera = ForwardedSource("C", "camera")
        val lines = layout()
        val ownDevices = setOf("dev0", "dev1")
        fun select(m: ForwardedSource<String>, speak: Boolean, listen: Boolean) = forwardedMedia<String, Any>(
            lines, ownDevices, listOf(m, camera), speak, listen, false, gains, emptyMap(),
        )
        val sending = select(mic, true, false)
        assertEquals(mapOf("mic0" to "M", "cam0" to "C"), sending.outgoing)
        assertTrue(sending.gains.isEmpty())
        val listening = select(mic, false, true)
        assertEquals(mapOf("cam0" to "C"), listening.outgoing)
        assertEquals(gains - "mic1" - "sound1", listening.gains)
        assertFalse("mic0" in select(ForwardedSource("M", "mic", muted = true, microphoneOn = true), true, true).outgoing)
        assertFalse("mic0" in select(ForwardedSource("M", "mic", microphoneOn = true, microphoneMuted = true), true, true).outgoing)
        assertFalse("mic0" in select(ForwardedSource("M", "mic"), true, true).outgoing)
    }

    @Test fun neverSendsAMixedMicrophoneAsPresentationAudio() {
        val screen = ForwardedSource("S", "screen")
        val audio = ForwardedSource("A", "screen-audio")
        val lines = layout("dev1")
        fun send(vararg sources: ForwardedSource<String>, consent: Boolean = true) = forwardedMedia<String, Any>(
            lines, setOf("dev1"), sources.toList(), false, false, consent, emptyMap(), emptyMap(),
        ).outgoing
        assertEquals(mapOf("share1" to "S", "sound1" to "A"), send(screen, audio))
        assertEquals(mapOf("share1" to "S"), send(screen, audio, consent = false))
        assertEquals(mapOf("share1" to "S"), send(screen, ForwardedSource("A", "screen-audio", microphoneOn = true)))
        assertEquals(mapOf("share1" to "S"), send(screen,
            ForwardedSource("A", "screen-audio", microphoneOn = true, microphoneMuted = true)))
        assertTrue(send(audio).isEmpty())
        assertFails { send(screen, audio, ForwardedSource("M", "mic", microphoneOn = true)) }
        assertFails { send(screen, ForwardedSource("S", "camera")) }
    }

    @Test fun refusesAliasesForeignSlotsAndUnboundedPages() {
        val lines = layout()
        fun select(gains: Map<String, Double> = emptyMap(), video: Map<String, String> = emptyMap()) =
            forwardedMedia<Any, String>(lines, own, emptyList(), true, true, false, gains, video)
        assertFails { select(video = (1..10).associate { "cam$it" to "view$it" }) }
        assertFails { select(video = mapOf("cam1" to "a", "cam2" to "a")) }
        for (id in listOf("mic1", "cam0", "unknown")) assertFails { select(video = mapOf(id to "v")) }
        for (id in listOf("cam1", "mic0", "unknown")) assertFails { select(mapOf(id to 1.0)) }
        assertFails { select(mapOf("mic1" to Double.NaN)) }
        assertTrue(select(mapOf("mic1" to 0.0)).gains.isEmpty())
    }

    @Test fun requiresOneSucceededRelayPairInBothDirections() {
        val transport = CallRouteStat("bundle", "transport", mapOf("selectedCandidatePairId" to "a"))
        val pair = CallRouteStat("a", "candidate-pair", mapOf("state" to "succeeded", "selected" to true,
            "localCandidateId" to "l", "remoteCandidateId" to "r"))
        val local = CallRouteStat("l", "local-candidate", mapOf("candidateType" to "relay", "usernameFragment" to "new"))
        val remote = CallRouteStat("r", "remote-candidate", mapOf("candidateType" to "relay"))
        val stats = listOf(transport, pair, local, remote)
        assertEquals(ForwardedPairStatus.CONFIRMED, inspectForwardedPair(stats).first)
        assertEquals(ForwardedPairStatus.EMPTY_REPORT, inspectForwardedPair(emptyList()).first)
        assertEquals(ForwardedPairStatus.NO_SELECTION, inspectForwardedPair(listOf(local, remote)).first)
        assertEquals(ForwardedPairStatus.NO_PAIR, inspectForwardedPair(stats - pair).first)
        assertEquals(ForwardedPairStatus.CONFLICT, inspectForwardedPair(stats + pair.copy(id = "b")).first)
        assertEquals(ForwardedPairStatus.MISSING_LOCAL, inspectForwardedPair(stats - local).first)
        assertEquals(ForwardedPairStatus.MISSING_REMOTE, inspectForwardedPair(stats - remote).first)
        val waiting = stats - pair + pair.copy(members = pair.members + ("state" to "in-progress"))
        assertEquals(ForwardedPairStatus.UNSETTLED, inspectForwardedPair(waiting).first)
        val unknown = stats - remote + remote.copy(members = mapOf("candidateType" to "prflx"))
        assertEquals(ForwardedPairStatus.UNVERIFIED_REMOTE, inspectForwardedPair(unknown).first)
        assertNull(forwardedRelayPair(unknown))
        assertEquals(ForwardedPairStatus.UNVERIFIED_LOCAL, inspectForwardedPair(
            stats - local + local.copy(members = mapOf("candidateType" to "host"))).first)
        assertEquals("new", forwardedRelayPair(stats)?.ufrag)
        assertNull(forwardedRelayPair(stats)?.relayProtocol)
        fun observed(protocol: String) = forwardedRelayPair(stats - local +
            local.copy(members = local.members + ("relayProtocol" to protocol)))?.relayProtocol
        assertEquals("tcp", observed("TCP"))
        assertNull(observed("other"))
        assertEquals("new", forwardedRelayPair(stats.drop(1))?.ufrag)
        for (bad in listOf(stats - local, stats - remote, stats - pair, stats + transport, stats + local,
            stats + pair.copy(id = "b"), stats - remote + remote.copy(members = mapOf("candidateType" to "host")),
            stats - local + local.copy(members = mapOf("candidateType" to "srflx")),
            stats - pair + pair.copy(members = pair.members + ("state" to "in-progress"))))
            assertNull(forwardedRelayPair(bad))
    }

    private fun route(state: String, id: String = "a", local: String = "relay", remote: String = "relay") = listOf(
        CallRouteStat("bundle", "transport", mapOf("selectedCandidatePairId" to id)),
        CallRouteStat(id, "candidate-pair", mapOf("state" to state, "selected" to true,
            "localCandidateId" to "l$id", "remoteCandidateId" to "r$id")),
        CallRouteStat("l$id", "local-candidate", mapOf("candidateType" to local, "usernameFragment" to "new")),
        CallRouteStat("r$id", "remote-candidate", mapOf("candidateType" to remote)))

    private fun settle(vararg reports: List<CallRouteStat>?): Triple<ForwardedPairStatus?, Int, Long> {
        var reads = 0
        var status: ForwardedPairStatus? = null
        var elapsed = 0L
        runTest {
            status = settledForwardedStats { reports[minOf(reads++, reports.lastIndex)] }
                ?.let { inspectForwardedPair(it).first }
            elapsed = currentTime
        }
        return Triple(status, reads, elapsed)
    }

    @Test fun waitsBrieflyForTheKeepaliveOnTheSameRelayPair() {
        val checking = route("in-progress")
        assertEquals(Triple(ForwardedPairStatus.CONFIRMED, 1, 0L), settle(route("succeeded")))
        assertEquals(Triple(ForwardedPairStatus.CONFIRMED, 2, 20L), settle(checking, route("succeeded")))
        assertEquals(Triple(ForwardedPairStatus.CONFIRMED, 5, 240L),
            settle(checking, checking, checking, checking, route("succeeded")))
        // A pair that never answers stays unconfirmed at the deadline.
        assertEquals(Triple(ForwardedPairStatus.UNSETTLED, 5, 240L), settle(checking))
        assertEquals(Triple(ForwardedPairStatus.UNSETTLED, 5, 240L),
            settle(checking, checking, checking, checking, checking, route("succeeded")))
    }

    @Test fun setupKeepsWaitingOnlyUntilItsOwnDeadline() = runTest {
        val waits = generateSequence(20L) { minOf(it * 2, 100L) }
        val slow = settledForwardedStats(waits) { route(if (currentTime < 900) "in-progress" else "succeeded") }
        assertEquals(ForwardedPairStatus.CONFIRMED, inspectForwardedPair(checkNotNull(slow)).first)
        assertFailsWith<TimeoutCancellationException> {
            withTimeout(2_500L) { settledForwardedStats(waits) { route("in-progress") } }
        }
    }

    @Test fun neverConfirmsAnotherRouteWhileWaiting() {
        val checking = route("in-progress")
        // The replacement may itself be a valid relay pair. This check
        // started on another one, so it still fails.
        for (other in listOf(route("succeeded", "b"), route("succeeded", remote = "host"),
            route("succeeded", local = "srflx"), route("failed"), emptyList()))
            assertEquals(Triple(ForwardedPairStatus.UNSETTLED, 2, 20L), settle(checking, other, route("succeeded")))
        assertEquals(Triple(null, 2, 20L), settle(checking, null, route("succeeded")))
        // No second look for any other incomplete report.
        for (final in listOf(null, emptyList(), route("failed"), route("waiting"), route("in-progress", local = "host"),
            route("in-progress", remote = "prflx"), checking.drop(1).map { it.copy(members = it.members - "selected") },
            checking + route("succeeded", "b").drop(1)))
            assertEquals(1, settle(final, route("succeeded")).second)
    }
}
