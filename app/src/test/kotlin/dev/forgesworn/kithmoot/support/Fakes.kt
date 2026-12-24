package dev.forgesworn.kithmoot.support

import dev.forgesworn.kithmoot.media.IceCandidateData
import dev.forgesworn.kithmoot.media.IceGathering
import dev.forgesworn.kithmoot.media.PeerConnectionHandle
import dev.forgesworn.kithmoot.media.SdpData
import dev.forgesworn.kithmoot.media.RtpProgress
import dev.forgesworn.kithmoot.media.SlotKind
import dev.forgesworn.kithmoot.media.SignalType
import dev.forgesworn.kithmoot.media.SignalingState
import dev.forgesworn.kithmoot.protocol.NostrEvent
import dev.forgesworn.kithmoot.relay.Filter
import dev.forgesworn.kithmoot.relay.RelaySocket
import dev.forgesworn.kithmoot.relay.RelaySocketFactory
import dev.forgesworn.kithmoot.relay.RelaySocketListener
import dev.forgesworn.kithmoot.relay.RoomTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onSubscription

/**
 * A relay that lives in the test process.
 *
 * It matches the filters the session actually uses - kinds and single-letter
 * tags - and fans an event out to every matching subscriber, which is the only
 * relay behaviour the session depends on.
 */
class FakeRelay {

    /** Everything anybody published, in order. Counting these proves the absence of a storm. */
    val published = mutableListOf<NostrEvent>()

    /** Whether the relay confirms a durable publication. */
    var confirmsPublications: Boolean = true

    /** Whether a write relay is connected; off, a durable send is not offered at all. */
    var reachable: Boolean = true

    /** Whether a confirmed publication runs out of time with no relay answering, as a real pool's does. */
    var timesOut: Boolean = false

    /** What a confirmed send does instead of the settings above. Null leaves them in charge. */
    var onConfirmedSend: (suspend FakeRelay.(NostrEvent) -> Boolean)? = null

    /** Every event a confirmed send offered, in order, whatever came of it. */
    val offered = mutableListOf<NostrEvent>()

    /** Whether hearing an event back shows a relay kept it; off, as when only a phone nearby echoed it. */
    var receiptConfirms: Boolean = true

    /** Events every relay refused with a reason that means it kept nothing. */
    val refusedOutright = mutableSetOf<String>()

    private val awaitingAnswer = mutableListOf<kotlinx.coroutines.CompletableDeferred<Boolean>>()

    /** No answer comes. As in the real pool, a key change that starts meanwhile ends the wait as a refusal. */
    suspend fun noAnswer(): Boolean {
        val answer = kotlinx.coroutines.CompletableDeferred<Boolean>().also(awaitingAnswer::add)
        return try { kotlinx.coroutines.withTimeout(15_000) { answer.await() } } finally { awaitingAnswer -= answer }
    }
    var publicationBlocked: Boolean = false
        private set
    private var publicationGeneration = 0L
    val transitionCalls = mutableListOf<String>()

    private val subscriptions = mutableListOf<Subscription>()

    /**
     * Whether a new subscription is first handed everything already published
     * that it matches, as a relay replays what it stores. Off, as before, a
     * subscriber hears only what is published after it.
     */
    var replays: Boolean = false

    /** Whether [RoomTransport.queryAvailable] answers from what is held. Off, it is unsupported, as before. */
    var answersQueries: Boolean = false

    fun transport(): RoomTransport = object : RoomTransport {
        override fun receivedEventConfirmsPublication(eventId: String): Boolean = receiptConfirms
        override fun refusedOutright(eventId: String): Boolean = eventId in refusedOutright
        override fun publish(event: NostrEvent) {
            check(!publicationBlocked) { "Room publication is blocked during a secure update" }
            this@FakeRelay.publish(event)
        }

        override fun reachable(): Boolean = this@FakeRelay.reachable

        override suspend fun publishConfirmed(event: NostrEvent, timeoutMs: Long): Boolean {
            offered += event
            onConfirmedSend?.let { return it(this@FakeRelay, event) }
            if (timesOut) kotlinx.coroutines.withTimeout(1) { kotlinx.coroutines.awaitCancellation() }
            if (confirmsPublications) this@FakeRelay.publish(event)
            return confirmsPublications
        }

        override fun publicationGeneration(): Long = this@FakeRelay.publicationGeneration

        override suspend fun publishConfirmedGuarded(event: NostrEvent, generation: Long,
            stillAllowed: () -> Boolean, timeoutMs: Long): Boolean {
            if (publicationBlocked || generation != publicationGeneration || !stillAllowed())
                throw dev.forgesworn.kithmoot.relay.PublicationNotOfferedException()
            return publishConfirmed(event, timeoutMs)
        }

        override fun subscribe(filters: List<Filter>): Flow<NostrEvent> {
            val subscription = Subscription(filters)
            return subscription.events
                .onSubscription {
                    subscriptions += subscription
                    if (replays) published.toList().filter { e -> filters.any { matches(it, e) } }.forEach(subscription::offer)
                }
                .onCompletion { subscriptions -= subscription }
        }

        /** What a storing relay answers: everything held that matches, when [answersQueries] is on. */
        override suspend fun queryAvailable(filters: List<Filter>, timeoutMs: Long): List<NostrEvent> {
            if (!answersQueries) throw UnsupportedOperationException("this fake relay stores nothing to query")
            return published.toList().filter { e ->
                filters.any { f -> matches(f, e) && (f.since == null || e.createdAt >= f.since) && (f.until == null || e.createdAt <= f.until) }
            }
        }

        override suspend fun beginRekey() {
            publicationBlocked = true
            publicationGeneration += 1
            awaitingAnswer.toList().forEach { it.complete(false) }
            transitionCalls += "begin"
        }

        override suspend fun rekey(roomKey: ByteArray) {
            check(publicationBlocked && roomKey.size == 32)
            transitionCalls += "rekey"
        }

        override fun completeRekey() {
            check(publicationBlocked)
            transitionCalls += "complete"
            publicationBlocked = false
        }

        override fun publishRecovery(event: NostrEvent) {
            require(event.kind in setOf(1462, 20_468, 20_469, 20_471, 20_472))
            this@FakeRelay.publish(event)
        }
    }

    fun publish(event: NostrEvent) {
        published += event
        for (subscription in subscriptions.toList()) {
            if (subscription.filters.any { matches(it, event) }) subscription.offer(event)
        }
    }

    fun countOfKind(kind: Int): Int = published.count { it.kind == kind }

    /** How many events of a kind one device published. The precise measure of who answered what. */
    fun countFrom(devicePubkey: String, kind: Int): Int =
        published.count { it.pubkey == devicePubkey && it.kind == kind }

    private class Subscription(val filters: List<Filter>) {
        private val _events = MutableSharedFlow<NostrEvent>(replay = 0, extraBufferCapacity = 512)
        val events = _events.asSharedFlow()
        fun offer(event: NostrEvent) {
            _events.tryEmit(event)
        }
    }

    companion object {
        fun matches(filter: Filter, event: NostrEvent): Boolean {
            if (filter.kinds != null && event.kind !in filter.kinds) return false
            if (filter.ids != null && event.id !in filter.ids) return false
            if (filter.authors != null && event.pubkey !in filter.authors) return false
            for ((name, wanted) in filter.tags) {
                val tag = name.removePrefix("#")
                val present = event.tags.filter { it.size >= 2 && it[0] == tag }.map { it[1] }
                if (present.none { it in wanted }) return false
            }
            return true
        }
    }
}

/** A websocket that never touches a network. */
class FakeSocket(val url: String, private val listener: RelaySocketListener) : RelaySocket {
    val sent = mutableListOf<String>()
    var onSend: (String) -> Unit = {}
    var closedByPool = false
        private set

    override fun send(text: String) {
        sent += text
        onSend(text)
    }

    override fun close() {
        closedByPool = true
    }

    fun open() = listener.onOpen()

    fun drop(reason: String = "test drop") = listener.onClosed(reason)

    fun deliverEvent(subscriptionId: String, event: NostrEvent) =
        listener.onMessage("""["EVENT","$subscriptionId",${event.toCompactJson()}]""")

    fun deliverAuth(challenge: String) = listener.onMessage("""["AUTH","$challenge"]""")

    fun deliverOk(eventId: String, accepted: Boolean) =
        listener.onMessage("""["OK","$eventId",$accepted,""]""")

    fun deliverRaw(text: String) = listener.onMessage(text)

    /** The subscription ids this socket has been asked to open, in order. */
    fun requestedSubscriptions(): List<String> = sent
        .filter { it.startsWith("[\"REQ\"") }
        .map { it.substringAfter("[\"REQ\",\"").substringBefore("\"") }

    fun publishedFrames(): List<String> = sent.filter { it.startsWith("[\"EVENT\"") }

    fun authFrames(): List<String> = sent.filter { it.startsWith("[\"AUTH\"") }
}

class FakeSocketFactory : RelaySocketFactory {
    val opened = mutableListOf<FakeSocket>()

    override fun open(url: String, listener: RelaySocketListener): RelaySocket =
        FakeSocket(url, listener).also { opened += it }

    fun forUrl(url: String): List<FakeSocket> = opened.filter { it.url == url }

    fun openAll() = opened.forEach { it.open() }
}

/**
 * A peer connection that enforces the state rules the real one enforces.
 *
 * In particular `addIceCandidate` throws before a remote description has been
 * applied, exactly as libwebrtc does. Without that the candidate-buffering test
 * would pass whether or not the buffering existed.
 */
class FakePeerConnection : PeerConnectionHandle {

    var state: SignalingState = SignalingState.STABLE
        private set

    val addedCandidates = mutableListOf<IceCandidateData>()
    val remoteDescriptions = mutableListOf<SdpData>()
    val localDescriptions = mutableListOf<SdpData>()
    var rollbacks: Int = 0
        private set
    var closed: Boolean = false
        private set

    private var remoteApplied = false

    /**
     * Holds every [setRemoteDescription] until it is completed.
     *
     * Two negotiation steps that overlap are the whole of I6, and they only
     * overlap around a suspension point. This is that point, made
     * controllable.
     */
    var gate: CompletableDeferred<Unit>? = null

    /** Reject the next [setRemoteDescription] only, then behave normally. */
    var failNextSetRemoteDescription: Boolean = false

    // --- fixed media slots ---------------------------------------------------

    /** Every transceiver added, in creation order. Its index is its mid, which
     *  is what a real connection does for a fresh Unified Plan offer. */
    val slotTransceivers = mutableListOf<SlotKind>()

    /** The mids widened to `sendrecv`, in the order they were widened. */
    val widened = mutableListOf<String>()

    /** Every `setTrack`, in order: which mid, and what went in it. */
    val trackSwaps = mutableListOf<kotlin.Pair<String, Any?>>()

    /** Mids whose `setTrack` is refused, so the broken-slot path has a case. */
    var refuseTrackAt: Set<String> = emptySet()

    /** Extra m-lines the next local offer describes, to stand for a code path
     *  that called `addTrack` on a slotted connection. */
    var strayMediaSections: Int = 0

    /** What each slot currently holds, by mid. */
    fun trackAt(mid: String): Any? = trackSwaps.lastOrNull { it.first == mid }?.second

    override fun addSlotTransceiver(kind: SlotKind) {
        slotTransceivers += kind
    }

    override fun setSlotDirection(mid: String): Boolean {
        widened += mid
        return true
    }

    override fun setSlotTrack(mid: String, media: Any?): Boolean {
        if (mid in refuseTrackAt) return false
        trackSwaps += mid to media
        return true
    }

    /**
     * An offer describing one m-line per transceiver, mids in creation order.
     *
     * Real SDP rather than a placeholder because the slot map is read off the
     * description, which is the only thing the far end will ever see.
     */
    private fun offerSdp(): String = buildString {
        appendLine("v=0")
        appendLine("o=- 0 0 IN IP4 127.0.0.1")
        val kinds = slotTransceivers.map { if (it == SlotKind.AUDIO) "audio" else "video" } +
            List(strayMediaSections) { "video" }
        kinds.forEachIndexed { index, kind ->
            appendLine("m=$kind 9 UDP/TLS/RTP/SAVPF 111")
            appendLine("a=mid:$index")
            appendLine("a=sendrecv")
        }
    }

    /** How many times ICE was restarted on this connection. */
    var iceRestarts: Int = 0
        private set

    override fun restartIce(): Boolean {
        iceRestarts++
        // A restart leaves the connection able to offer again, exactly as the
        // real one does.
        if (state == SignalingState.CLOSED) return false
        return true
    }

    override fun transceivers(): List<String> = slotTransceivers.indices.map { it.toString() }

    override fun localDescription(): SdpData? {
        val last = localDescriptions.lastOrNull() ?: return null
        if (gathered.isEmpty()) return last
        return last.copy(sdp = last.sdp + gathered.joinToString("") { "\r\na=$it" })
    }

    // --- candidate gathering --------------------------------------------------

    /** What [iceGatheringState] reports. Null, the default, is a connection that
     *  cannot say, so every description is sent the moment it is applied. */
    var gathering: IceGathering? = null

    /** Whether a gathered candidate is written into the current local
     *  description, as libwebrtc and browsers do. Off stands for a stack whose
     *  description never accrues them. */
    var accrues: Boolean = true

    /** The ICE ufrag the next local description carries, when set. A new value
     *  stands for new ICE credentials, which is what a restart produces. */
    var ufrag: String? = null

    /** Candidates written into the current local description since it was set. */
    private val gathered = mutableListOf<String>()

    /** The connection found a candidate: written into its local description,
     *  if it [accrues]. The test still raises it on the link itself. */
    fun gatherCandidate(line: String) {
        if (accrues) gathered += line
    }

    override fun iceGatheringState(): IceGathering? = gathering

    /** What [localMedia] reports. Null, the default, cannot say, so a repeated
     *  offer is answered afresh rather than from store. */
    var media: Set<String>? = null

    override fun localMedia(): Set<String>? = media

    /** Counters the health ladder reads, scripted by the test. */
    var stats: List<RtpProgress> = emptyList()

    override suspend fun getStats(): List<RtpProgress> = stats

    override fun signalingState(): SignalingState = state

    override suspend fun setLocalDescription(): SdpData {
        val description = when (state) {
            SignalingState.STABLE -> {
                state = SignalingState.HAVE_LOCAL_OFFER
                SdpData(SignalType.OFFER, if (slotTransceivers.isEmpty()) "local-offer" else offerSdp())
            }

            // As the real implicit setLocalDescription does, a second offer
            // replaces the one still waiting for its answer.
            SignalingState.HAVE_LOCAL_OFFER ->
                SdpData(SignalType.OFFER, if (slotTransceivers.isEmpty()) "local-offer" else offerSdp())

            SignalingState.HAVE_REMOTE_OFFER -> {
                state = SignalingState.STABLE
                SdpData(SignalType.ANSWER, "local-answer")
            }

            else -> throw IllegalStateException("cannot set a local description in $state")
        }.let { described -> ufrag?.let { described.copy(sdp = described.sdp + "\r\na=ice-ufrag:$it") } ?: described }
        gathered.clear()
        localDescriptions += description
        return description
    }

    override suspend fun setRemoteDescription(sdp: SdpData) {
        gate?.await()
        if (failNextSetRemoteDescription) {
            failNextSetRemoteDescription = false
            throw IllegalStateException("setRemoteDescription rejected")
        }
        when (sdp.type) {
            SignalType.OFFER -> {
                if (state != SignalingState.STABLE) {
                    throw IllegalStateException("cannot apply a remote offer in $state")
                }
                state = SignalingState.HAVE_REMOTE_OFFER
            }

            SignalType.ANSWER -> {
                if (state != SignalingState.HAVE_LOCAL_OFFER) {
                    throw IllegalStateException("cannot apply a remote answer in $state")
                }
                state = SignalingState.STABLE
            }

            else -> throw IllegalStateException("unknown description type ${sdp.type}")
        }
        remoteDescriptions += sdp
        remoteApplied = true
    }

    override suspend fun rollbackLocalDescription() {
        rollbacks++
        state = SignalingState.STABLE
    }

    override suspend fun addIceCandidate(candidate: IceCandidateData) {
        if (!remoteApplied) throw IllegalStateException("no remote description yet")
        addedCandidates += candidate
    }

    override fun close() {
        closed = true
        state = SignalingState.CLOSED
    }
}
