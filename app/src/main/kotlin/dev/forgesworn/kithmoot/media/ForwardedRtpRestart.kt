package dev.forgesworn.kithmoot.media

import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** The control channel returns a signature over the exact exchange.
 * Do not include either description in exceptions or diagnostics. */
internal class ForwardedRtpAnswer(val sdp: String, val proof: String)

internal fun relayDescription(sdp: String): Boolean {
    if (sdp.length !in 1..1_048_576) return false
    val candidates = sdp.lineSequence().map { it.trim() }.filter { it.startsWith("a=candidate:", ignoreCase = true) }
    var seen = false
    for (line in candidates) {
        val fields = line.split(Regex("\\s+"), limit = 9)
        if (fields.getOrNull(6) != "typ" || fields.getOrNull(7) != "relay") return false
        seen = true
    }
    return seen
}

private val opusLine = Regex("^a=rtpmap:(\\d+) opus/48000/2\r?$", setOf(RegexOption.MULTILINE, RegexOption.IGNORE_CASE))

/** Have lost sound sent again, as lost pictures are. WebRTC does not offer
 * that by itself for Opus, but does it once both descriptions say so. */
internal fun repairSound(offer: String): String = offer.split(Regex("(?=^m=)", RegexOption.MULTILINE)).joinToString("") { section ->
    val line = if (section.startsWith("m=audio ")) opusLine.find(section) else null
    val ask = "a=rtcp-fb:${line?.groupValues?.get(1)} nack"
    if (line == null || section.lineSequence().any { it.trim() == ask }) section
    else section.replaceRange(line.range, line.value.trimEnd() + "\r\n" + ask + if (line.value.endsWith("\r")) "\r" else "")
}

/** Make this peer's offer, with lost sound repaired, and stand by it. */
internal fun PeerConnection.offerRepairingSound(local: SdpObserver) = createOffer(object : SdpObserver {
    override fun onCreateSuccess(description: SessionDescription) =
        setLocalDescription(local, SessionDescription(description.type, repairSound(description.description)))
    override fun onCreateFailure(error: String?) = local.onSetFailure(error)
    override fun onSetSuccess() = Unit
    override fun onSetFailure(error: String?) = Unit
}, MediaConstraints())

/** Whether a peer still stands by the offer it released. Gathering may go on
 * after that and add relay candidates, which nobody else is told of. It also
 * moves the default address of each section. Nothing else may change. */
internal fun sameRtpOffer(released: String, now: String): Boolean {
    if (released == now) return true
    fun lasting(sdp: String) = sdp.lineSequence().map { it.trimEnd('\r') }
        .filterNot { it.startsWith("a=candidate:") || it.trimEnd() == "a=end-of-candidates" || it.startsWith("a=rtcp:") || it.startsWith("c=") }
        .map { it.replace(defaultPort, "$1* ") }.toList()
    return relayDescription(now) && lasting(released) == lasting(now)
}
private val defaultPort = Regex("^(m=\\S+ )[1-9]\\d* ")

/** An interface that cannot reach the relay keeps gathering for half a
 * minute, while another found its way at once. Android can also report
 * COMPLETE before it has listed any network. So neither says when to send a
 * non-trickle offer: a relay candidate and then nothing new for a while does.
 * A forbidden candidate is never retryable. */
internal suspend fun initialForwardedOffer(
    beforeRelease: (() -> Unit)? = null,
    readComplete: () -> String?,
): String {
    val first = settledRelayOffer(readComplete)
    if (beforeRelease == null) return first
    // The signalling channel may be busy while another peer is admitted.
    // Recheck the local offer after that wait. Only an unsent offer may
    // settle again. Include the very first observation in validation.
    beforeRelease()
    val current = readComplete()
    if (current == first) return first
    var initial = true
    return settledRelayOffer {
        if (initial) { initial = false; current } else readComplete()
    }
}

private suspend fun settledRelayOffer(readComplete: () -> String?): String {
    return withTimeout(8_000L) {
        var previous: String? = null
        var stable = 0
        var late = false
        while (true) {
            val sdp = readComplete()
            if (sdp == null || sdp.lineSequence().none { it.trim().startsWith("a=candidate:", ignoreCase = true) }) {
                late = true
                previous = null
                stable = 0
            } else {
                require(relayDescription(sdp))
                if (sdp == previous) {
                    stable++
                    if (stable >= (if (late) 10 else 4)) break
                } else {
                    if (previous != null) late = true
                    previous = sdp
                    stable = 0
                }
            }
            delay(50L)
        }
        checkNotNull(previous)
    }
}

/** Attribute order can differ in a browser's copy. Keep each media
 * section separate, including its MID, direction and certificate. */
private fun mediaBinding(sdp: String): List<List<String>> {
    val sections = mutableListOf(mutableListOf<String>())
    for (line in sdp.lineSequence()) {
        when {
            line.startsWith("m=") -> {
                val fields = line.split(' ', limit = 4)
                require(fields.size == 4)
                sections.add(mutableListOf(fields[0], (fields[1] == "0").toString(), fields[2]))
            }
            line.startsWith("a=fingerprint:") -> sections.last().add(line.lowercase())
            line.startsWith("a=mid:") || line.startsWith("a=ptime:") || line in directions -> sections.last().add(line)
        }
    }
    return sections.map { it.sorted() }
}

private val directions = setOf("a=sendonly", "a=recvonly", "a=sendrecv", "a=inactive")

internal fun sameRtpTransport(previous: String, fresh: String): Boolean {
    fun identity(sdp: String) = sdp.lineSequence().filter { it.startsWith("a=ice-ufrag:") }
        .map { it.substringAfter(':').trim() }.toSet().singleOrNull()?.takeIf { it.isNotEmpty() }
    if (!relayDescription(fresh) || previous.length !in 1..1_048_576) return false
    val old = identity(previous) ?: return false
    val next = identity(fresh) ?: return false
    return old != next && runCatching { mediaBinding(previous) == mediaBinding(fresh) }.getOrDefault(false)
}

private suspend fun setDescription(action: (SdpObserver) -> Unit) = suspendCancellableCoroutine<Unit> { wait ->
    action(object : SdpObserver {
        override fun onSetSuccess() { if (wait.isActive) wait.resume(Unit) }
        override fun onSetFailure(error: String?) {
            if (wait.isActive) wait.resumeWithException(IllegalStateException("Relay negotiation failed"))
        }
        override fun onCreateFailure(error: String?) = onSetFailure(null)
        override fun onCreateSuccess(description: SessionDescription?) = onSetFailure(null)
    })
}

internal suspend fun forwardedStats(peer: PeerConnection): List<CallRouteStat> = suspendCancellableCoroutine { wait ->
    peer.getStats { report ->
        val result = runCatching {
            report.statsMap.values.map { CallRouteStat(it.id, it.type, it.members, it.timestampUs.toLong() / 1000) }
        }.getOrDefault(emptyList())
        if (wait.isActive) wait.resume(result)
    }
}

internal suspend fun selectedForwardedCandidate(peer: PeerConnection) = forwardedRelayPair(forwardedStats(peer))

/** Keep the native peer on the call dispatcher. The decision and proof
 * logic below can be exercised without camera or microphone access. */
internal interface RtpRestartTransport {
    val stable: Boolean
    val connected: Boolean
    val local: String
    val remote: String
    val gathered: Boolean
    suspend fun restart()
    suspend fun apply(answer: String)
    suspend fun selected(): SelectedLocal?
}

internal class NativeRtpRestart(
    private val peer: PeerConnection,
    private val configuration: PeerConnection.RTCConfiguration,
) : RtpRestartTransport {
    override val stable get() = peer.signalingState() == PeerConnection.SignalingState.STABLE
    override val connected get() = peer.connectionState() == PeerConnection.PeerConnectionState.CONNECTED
    override val local: String get() = checkNotNull(peer.localDescription).description
    override val remote: String get() = checkNotNull(peer.remoteDescription).description
    override val gathered get() = peer.iceGatheringState() == PeerConnection.IceGatheringState.COMPLETE &&
        peer.localDescription?.type == SessionDescription.Type.OFFER
    override suspend fun restart() {
        check(peer.setConfiguration(configuration))
        peer.restartIce()
        setDescription { peer.offerRepairingSound(it) }
    }
    override suspend fun apply(answer: String) {
        setDescription { peer.setRemoteDescription(it, SessionDescription(SessionDescription.Type.ANSWER, answer)) }
    }
    override suspend fun selected() = selectedForwardedCandidate(peer)
}

/** Run on the serial call dispatcher. Every suspension can coincide with
 * room withdrawal, including while the operator is signing the answer.
 *
 * A [broken] connection has lost its way to the relay, not its approval. It is
 * mended with a new login and the node's signed answer, as in a renewal. Its
 * old route is dead, so one proof of the new one is enough. */
internal suspend fun restartForwardedRtp(
    peer: RtpRestartTransport,
    remaining: Long,
    current: () -> Boolean,
    exchange: suspend (String) -> ForwardedRtpAnswer,
    authenticate: (String, String, String) -> Boolean,
    broken: Boolean = false,
    clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    val started = clock()
    val window = checkNotNull(if (broken) minOf(ROTATION_PROOF_MAX_MS, remaining).takeIf { it >= ROTATION_PROOF_MIN_MS } else rotationWindow(remaining))
    check(current() && peer.stable && (broken || peer.connected))
    val previous = peer.local
    val remote = peer.remote
    val old = checkNotNull(localUfrag(previous))
    val offer = withTimeout(window) {
        peer.restart()
        var seen: String? = null
        var since = 0L
        while (true) {
            check(current())
            // This network may let nothing through to this relay. Look for another way.
            check(!broken || clock() - started < MEND_GATHER_MS)
            val local = peer.local
            if (relayDescription(local) && localUfrag(local) != old) {
                if (peer.gathered) break
                if (local != seen) { seen = local; since = clock() }
                else if (clock() - since >= QUIET_MS) break
            }
            delay(20)
        }
        val fresh = peer.local
        check(sameRtpTransport(previous, fresh))
        val reply = exchange(fresh)
        check(current() && sameRtpOffer(fresh, peer.local) && peer.remote == remote)
        check(sameRtpTransport(remote, reply.sdp) && authenticate(fresh, reply.sdp, reply.proof))
        check(current())
        peer.apply(reply.sdp)
        fresh
    }
    val left = window - (clock() - started)
    val expected = checkNotNull(localUfrag(offer))
    fun approved() = current() && peer.stable && localUfrag(peer.local) == expected
    check(left > 0 && approved())
    if (broken) return withTimeout(left) {
        while (!peer.connected || rotationProof(peer.selected(), setOf(expected)) != RotationProof.PROVEN) { delay(100); check(approved()) }
    }
    val proof = NodeRotationProof(left, old, started + remaining, clock, ::approved,
        superseded = { false }, paused = { false },
        selected = { withTimeoutOrNull(ROTATION_POLL_MS) { peer.selected() } },
        currentUfrag = { expected })
    check(proof.track {} == RotationEnd.KEPT && approved() && peer.connected)
}

private const val QUIET_MS = 300L
private const val MEND_GATHER_MS = 3000L
