package dev.forgesworn.kithmoot.media

import android.content.Context
import android.util.Log
import dev.forgesworn.kithmoot.protocol.SignalBody
import dev.forgesworn.kithmoot.protocol.TrackRef
import dev.forgesworn.kithmoot.session.CALL_PROFILE_2
import dev.forgesworn.kithmoot.session.CALL_PROFILE_2_ENABLED
import dev.forgesworn.kithmoot.session.Roles
import dev.forgesworn.kithmoot.session.RoomEpochState
import dev.forgesworn.kithmoot.session.RoomSession
import dev.forgesworn.kithmoot.media.broadcast.ProgrammeEncoder
import dev.forgesworn.kithmoot.media.recording.CallAudioCapture
import dev.forgesworn.kithmoot.media.recording.AacRecordingFile
import dev.forgesworn.kithmoot.media.recording.ComposedAvRecordingFile
import dev.forgesworn.kithmoot.media.recording.RecordingVideoScene
import dev.forgesworn.kithmoot.media.recording.RecordingVideoPlan
import dev.forgesworn.kithmoot.media.recording.RecordingVideoKey
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import org.webrtc.AudioTrack
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaStream
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpSender
import org.webrtc.RtpTransceiver
import org.webrtc.VideoSink
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule

/** A remote track, with the device that published it. */
data class RemoteTrack(
    val device: String,
    val track: MediaStreamTrack,
    /** The track id as the far end advertised it in its own SDP `a=msid`,
     *  recovered per mid by `remoteTrackIds` - a receiver's own `track.id()`
     *  can differ from the sender's once libwebrtc reuses a receiver across a
     *  renegotiation. Defaults to the receiver's own id for a track built
     *  outside that path. */
    val trackId: String = track.id(),
    /** The transceiver's mid, when known. Agrees on both ends of a pair in
     *  every Unified Plan implementation, unlike the track id. */
    val mid: String? = null,
    /** True when the owning transceiver's `currentDirection` is actually
     *  receiving (`sendrecv` or `recvonly`). False is the stale-muted-receiver
     *  shape H5 describes: the far end has moved this slot on and the
     *  transceiver already says so, even though the receiver and its track
     *  linger. Defaults true so a track discovered by an older path (still
     *  possible during the transition) is not silently dropped. */
    val receiving: Boolean = true,
    /**
     * The slot this track arrived in, read off the generation-opening offer's
     * `slots` map by [mid].
     *
     * Only ever set on a profile-2 pair, and there it is the whole of
     * receive-side role resolution (spec section 4): a mid agrees on both ends
     * of a pair in every Unified Plan implementation, where a sender's `a=msid`
     * in a fixed slot is minted per transceiver and so never matches the track
     * id the roster advertised. Null on profile 1, where the advert is still
     * the only thing that ties a receiver to a slot.
     */
    val role: String? = null,
)

/** Only these two routine notices belong in connection details. */
internal const val SIGNED_MEDIA_RECEIVED = "Fleetwing · Received signed media"
internal const val SIGNED_MEDIA_WAITING = "Fleetwing · Waiting for signed media"

internal fun useNodeRouteWatcher(managed: Boolean, relayOnly: Boolean, watching: Boolean) =
    managed && relayOnly && watching

/** One RTCStats entry, reduced to what [summariseMediaProgress] reads. */
internal data class StatsEntry(val type: String, val members: Map<String, Any?>)

/**
 * The per-peer progress line for [WebRtcEngine.PeerLink.reportMediaProgress].
 *
 * `framesDecoded` only exists on video inbound-rtp; an audio line built from
 * it always reads `frames=0`, which once passed for audio not decoding.
 * Audio gets its own counters instead - packets, loss, samples and
 * concealment - plus a sender's own packetsSent so a stalled outbound leg is
 * visible too.
 */
internal fun summariseMediaProgress(entries: List<StatsEntry>): String =
    entries.mapNotNull { entry ->
        val kind = entry.members["kind"] ?: entry.members["mediaType"]
        when (entry.type) {
            "inbound-rtp" -> when (kind) {
                "audio" -> buildString {
                    append("audio: packets=${entry.members["packetsReceived"] ?: 0}")
                    append(", lost=${entry.members["packetsLost"] ?: 0}")
                    append(", samples=${entry.members["totalSamplesReceived"] ?: 0}")
                    append(", concealed=${entry.members["concealedSamples"] ?: 0}")
                    entry.members["silentConcealedSamples"]?.let { append(", silentConcealed=$it") }
                    entry.members["audioLevel"]?.let { append(", level=$it") }
                }
                "video" -> "video: frames=${entry.members["framesDecoded"] ?: 0}, lost=${entry.members["packetsLost"] ?: 0}"
                else -> "$kind: packets=${entry.members["packetsReceived"] ?: 0}"
            }
            "outbound-rtp" -> if (kind == "audio") "audioSent: packets=${entry.members["packetsSent"] ?: 0}" else null
            else -> null
        }
    }.joinToString("; ")

/**
 * The media half of a room: one peer connection per remote **device**.
 *
 * Per device, not per person. Presence groups a person's devices into one
 * participant, but their laptop's camera and their phone's screen share are two
 * separate streams from two separate machines and there is nothing to be gained
 * by pretending otherwise. What the grouping buys is in the interface, not here.
 */
class WebRtcEngine(
    private val context: Context,
    private val session: RoomSession,
    private val scope: CoroutineScope,
    iceServers: List<PeerConnection.IceServer>,
    /** "Hide my IP address on calls": gather relay candidates only, so no peer learns this phone's address. */
    val relayOnly: Boolean = false,
    private val nodeLease: NodeCallLease? = null,
    nodeRouteWatched: Boolean = false,
    /** The room's node forwards its calls. This engine then never connects to
     * another person's device, whatever the roster says. */
    forwarding: ForwardingNode? = null,
) {

    init {
        if (session.requireFleetwing) {
            try { FleetwingNative } catch (_: LinkageError) { error("Fleetwing is unavailable on this device") }
        }
        require((forwarding != null) == session.forwardsCalls) { "This room's calls go through its node" }
        if (forwarding != null) require(relayOnly && nodeLease == null && iceServers.isEmpty())
        else session.nodeRoom?.let { record -> requireNotNull(nodeLease) { "Node calls require a managed login" }.assertConfiguration(record, session.identity.devicePubkey, iceServers, relayOnly) }
        require(nodeLease == null || session.nodeRoom != null)
    }
    private fun assertNodeConfiguration(servers: List<PeerConnection.IceServer>) {
        session.nodeRoom?.let { record -> requireNotNull(nodeLease).assertConfiguration(record, session.identity.devicePubkey, servers, relayOnly) }
    }
    /** The ICE servers a new link is built with: replaced by [updateIceServers]. */
    @Volatile private var iceServers: List<PeerConnection.IceServer> = iceServers

    /** Only set in an ordinary room with an explicitly saved relay. */
    @Volatile internal var savedRelayFallback: SavedRelayFallback? = null
        set(value) {
            require(value == null || nodeLease == null && !session.forwardsCalls)
            field = value
        }

    internal fun diagnosticIceServers(): List<PeerConnection.IceServer> =
        if (nodeLease == null) iceServers else if (nodeLease.permitted()) nodeLease.servers() else emptyList()


    /**
     * New ICE servers (a renewed TURN credential, or a relay added or removed)
     * for every link: new links are built with them, and each link already
     * made gets them through `setConfiguration`, and one that is using a relay
     * restarts ICE to move to the new login. Called only
     * by [CallIceSelector]. A [relayOnly] engine gets only relay servers,
     * or an empty list when a discovered relay is dropped, clearing its login.
     */
    fun updateIceServers(fresh: List<PeerConnection.IceServer>, wakeResting: Boolean = false, withdrawn: Boolean = false) {
        assertNodeConfiguration(fresh)
        val previous = iceServers
        iceServers = fresh
        val active = synchronized(lock) { links.values().toList() }
        active.forEach { it.refreshIce(fresh, wakeResting, withdrawn, previous) }
    }

    /** Stats are sampled only when the person opens Connection details. */
    suspend fun callConnections(): Map<String, CallConnection> = kotlinx.coroutines.withContext(MediaDispatcher) {
        forwarded?.let { return@withContext it.details() }
        val result = linkedMapOf<String, CallConnection>()
        for ((device, link) in links.snapshot()) {
            val details = kotlinx.coroutines.withTimeoutOrNull(1500) { link.connectionDetails() }
            if (links.isCurrent(device, link)) result[device] = details
                ?: observedCallConnection(_connections.value[device] ?: "connecting", emptyList())
        }
        result
    }

    // Use the existing periodic samples. An export must still work when
    // a native callback or the inbound signalling collector is stuck.
    internal fun callDiagnostics(): List<CallPeerSnapshot> =
        links.snapshot().map { (_, link) -> link.diagnosticSnapshot() }
    internal fun forwardedFacts(): ForwardedCallFacts? = forwarded?.facts

    internal fun incomingAudioWindows(): Map<String, IncomingAudioWindow> {
        val now = android.os.SystemClock.elapsedRealtime()
        forwarded?.let { return if (callActive) it.incomingAudio(now) else emptyMap() }
        return synchronized(lock) {
            if (!callActive) emptyMap()
            else links.snapshot().mapNotNull { (device, link) ->
                link.incomingAudioWindow(now)?.let { device to it }
            }.toMap()
        }
    }

    /** Node TURN allocations must be replaced, not restarted under an old
     * username. A scoped repair leaves healthy peers on their original lease.
     * Only the rotation timer's own renewal ([scheduled]) may keep a healthy
     * link: it rotates that link's login in place and must prove the move
     * (see [NodeRotationProof]); every other link is replaced as before. */
    internal suspend fun replaceNodePeers(fresh: List<PeerConnection.IceServer>, peers: Set<String>?, graceMillis: Long,
        scheduled: Boolean, stillCurrent: () -> Boolean) =
        kotlinx.coroutines.withContext(MediaDispatcher) {
            if (!stillCurrent()) return@withContext
            require(nodeLease != null)
            assertNodeConfiguration(fresh)
            iceServers = fresh
            // Fixed now, for the login just installed: a later per-pair mint
            // must not lend a link rotated here its own deadline.
            val freshDeadline = System.nanoTime() + nodeLease.remainingMillis() * 1_000_000
            val replacing = synchronized(lock) { links.snapshot().filter { peers == null || it.first in peers } }
            for ((device, current) in replacing) {
                if (!stillCurrent()) break
                if (!links.isCurrent(device, current)) continue
                if (scheduled && peers == null && current.rotateInPlace(fresh, freshDeadline, stillCurrent)) continue
                rebuildLink(device, nextGeneration(current.link.generation, current.link.lastRemoteGeneration), true, graceMillis)
            }
        }

    // An engine whose statistics name the selected relay candidate without
    // its ufrag can never prove an in-place rotation. After the first such
    // link it replaces every link at renewal, as before.
    @Volatile private var nodeRotationUnprovable = false
    private val nodeRotatedInPlace = java.util.concurrent.atomic.AtomicInteger()
    private val nodeRotationFallbacks = java.util.concurrent.atomic.AtomicInteger()

    /** Scheduled login renewals proven on a kept link, and kept links that
     *  were replaced instead. Counts only, in memory; null outside node calls. */
    internal fun nodeRotationCounts(): Pair<Int, Int>? = nodeLease?.let { nodeRotatedInPlace.get() to nodeRotationFallbacks.get() }

    internal var onNodeRecovery: ((String) -> Unit)? = null

    /**
     * Where the engine's jobs run.
     *
     * A supervisor under the caller's scope, with a handler: a job that throws
     * is a logged failure, not the end of the process, and does not take the
     * other jobs with it. Cancelling the caller's scope still cancels all of
     * it. The caller's dispatcher is kept; the collectors pick
     * [MediaDispatcher] themselves.
     */
    private val engineScope = CoroutineScope(
        scope.coroutineContext +
            SupervisorJob(scope.coroutineContext[Job]) +
            CoroutineExceptionHandler { _, failure -> Log.e("KithMootMedia", "engine job failed", failure) },
    )

    val eglBase: EglBase = EglBase.create()

    private val factory: PeerConnectionFactory
    private val fleetwingCodecs: FleetwingCodecs?
    private val _fleetwingNotice = MutableStateFlow<String?>(null)
    internal val fleetwingNotice = _fleetwingNotice.asStateFlow()
    internal fun fleetwingCounts(send: Boolean) = links.values().mapNotNull { it.cipher?.counters(send) }

    /**
     * The audio stack's own native object.
     *
     * Held rather than dropped because disposing the factory does not release
     * it. It owns an `AudioRecord`, an `AudioTrack` and their threads, and only
     * [dispose] gives them back.
     */
    private val playbackAudio = PlaybackAudio()
    private val captureGate = PcmNoiseGate()
    @Volatile internal var microphoneGate: MicrophoneGateSettings? = null
    private val recordingLock = Any()
    @Volatile private var audioRecording: CallAudioCapture? = null
    @Volatile private var programmeCapture: CallAudioCapture? = null
    private var recordingVideo: RecordingVideoScene? = null
    private var recordingInputs: Map<AudioTrack, Double> = emptyMap()
    private var recordingLocalAllowed = false
    private val audioDevice: JavaAudioDeviceModule
    val localMedia: LocalMedia
    private val forwarded: ForwardedCallHost?
    val audioRouting = CallAudioRouting(context)

    /**
     * Guards [links].
     *
     * A plain monitor rather than a coroutine mutex, and deliberately so:
     * teardown has to finish before the caller disposes the factory, and the
     * caller cancels this scope moments after asking for it. Anything launched
     * here would be cancelled before it ran, leaving every peer connection
     * alive behind a factory that had already gone.
     *
     * Two rules keep it from deadlocking against libwebrtc, whose callbacks
     * arrive on its signalling thread and whose `close` waits for that thread:
     * nothing that runs on a WebRTC callback takes this lock (see
     * [LinkTable]), and a link is closed only after this lock is released.
     */
    private val lock = Any()
    private val links = LinkTable<ManagedLink>()
    private val legacyOffers = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong>()
    private val legacyVideoDeliveryBudgets = LegacyVideoDeliveryBudgets()
    private val retiring = PeerHandover<ManagedLink>(CoroutineScope(engineScope.coroutineContext + MediaDispatcher)) { peer ->
        val received = peer.receivedTracks()
        runCatching { peer.close() }
        _remoteTracks.update { tracks -> tracks.filterNot { track -> received.any { it === track.track } } }
    }

    /**
     * Which remote devices this device's media may be sent to.
     *
     * Everybody, until a caller says otherwise. A device this refuses is
     * sent an EMPTY track list, which `syncLocalTracks` turns into removed
     * senders rather than muted ones: the media never leaves this device for
     * them, which is the only version of that promise worth making. See
     * `setAudience`, and `Mesh.#audience` in the TypeScript client, which
     * this mirrors.
     */
    @Volatile
    private var audience: (String) -> Boolean = { true }

    private val _remoteTracks = MutableStateFlow<List<RemoteTrack>>(emptyList())
    private val _connections = MutableStateFlow<Map<String, String>>(emptyMap())
    val connections: StateFlow<Map<String, String>> = _connections.asStateFlow()

    /** Every track arriving from every remote device, keyed by the device that sent it. */
    val remoteTracks: StateFlow<List<RemoteTrack>> = _remoteTracks.asStateFlow()

    /** Actual receiver counters, including the bounded retiring transport.
     * Identity keys let qualification follow counter resets across handover. */
    internal suspend fun receivedMediaProgress(includeRetiring: Boolean = true): Map<Any, List<RtpProgress>> {
        val peers = synchronized(lock) { links.values() } + if (includeRetiring) retiring.snapshot().map { it.second } else emptyList()
        val progress = linkedMapOf<Any, List<RtpProgress>>()
        for (peer in peers.distinct()) progress[peer] = runCatching { peer.link.stats() }.getOrDefault(emptyList())
        return progress
    }

    /** This device's microphone, measured on the record thread. See [SpeakingLevels.RMS]. */
    private val microphoneLevel = WaveformMeter()
    private fun metersVisible() = callActive && localMedia.appVisibility.value
    /** Local diagnostic. A track can be enabled even when Android refused to open the recorder. */
    @Volatile internal var microphoneOpenFailed = false
        private set
    @Volatile private var microphoneRecorderRunning = false
    private val _audioActivity = MutableStateFlow(DeviceAudioActivity())
    val audioActivity: StateFlow<DeviceAudioActivity> = _audioActivity.asStateFlow()
    private val _speakingDevices = MutableStateFlow<Set<String>>(emptySet())
    /**
     * The "you are speaking" cue: the raw microphone, confirmed by the level
     * libwebrtc measures after echo cancellation once a connection has one.
     */
    private val selfSpeech = SelfSpeaking()
    private val _selfSpeaking = MutableStateFlow(false)

    /** Remote devices whose microphone is currently carrying speech. */
    val speakingDevices: StateFlow<Set<String>> = _speakingDevices.asStateFlow()

    /** This device's own microphone is carrying speech. Not gated on mute:
     *  the caller knows whether the microphone is live and muted. */
    val selfSpeaking: StateFlow<Boolean> = _selfSpeaking.asStateFlow()

    /**
     * The playback gain this device applies to a remote device, set by the
     * caller from the per-person volume. libwebrtc measures a receiver's level
     * after that gain, so a person turned down to half would otherwise have
     * to shout to light their cue here.
     */
    @Volatile var speakingGain: (String) -> Double = { 1.0 }

    init {
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
                .createInitializationOptions(),
        )
        audioDevice = JavaAudioDeviceModule.builder(context.applicationContext)
            .setSampleRate(48_000)
            .setAudioRecordErrorCallback(object : JavaAudioDeviceModule.AudioRecordErrorCallback {
                override fun onWebRtcAudioRecordInitError(message: String?) {
                    // See repairRecorderInit: without this, one failed open silences the microphone until the app restarts.
                    val repaired = repairRecorderInit(audioDevice.audioInput)
                    microphoneOpenFailed = true
                    Log.w("KithMootMedia", "microphone recorder did not open repaired=$repaired")
                }
                override fun onWebRtcAudioRecordStartError(code: JavaAudioDeviceModule.AudioRecordStartErrorCode?, message: String?) {
                    Log.w("KithMootMedia", "microphone recorder did not start code=$code")
                }
                override fun onWebRtcAudioRecordError(message: String?) {
                    Log.w("KithMootMedia", "microphone recorder error")
                }
            })
            .setAudioRecordStateCallback(object : JavaAudioDeviceModule.AudioRecordStateCallback {
                override fun onWebRtcAudioRecordStart() {
                    microphoneOpenFailed = false
                    microphoneRecorderRunning = true
                }
                override fun onWebRtcAudioRecordStop() { microphoneRecorderRunning = false }
            })
            .setAudioBufferCallback { buffer, format, channels, rate, bytes, timestamp ->
                // Measured before any app sound is mixed in, so the speaking
                // cue follows this person's voice rather than a shared video.
                if (format == android.media.AudioFormat.ENCODING_PCM_16BIT) {
                    if (metersVisible()) runCatching { microphoneLevel.addPcm16(buffer, bytes) }
                    val threshold = if (playbackAudio.microphone) microphoneGate?.thresholdDb?.value else null
                    captureGate.apply(buffer, channels, rate, bytes, threshold)
                }
                playbackAudio.fill(buffer, format, channels, rate, bytes,
                    microphoneGate?.voiceMask?.value ?: VoiceMaskPreset.OFF)
                // The buffer now contains exactly the outgoing, post-mute
                // microphone/app mix. Never tap the raw microphone above.
                val bits = if (format == android.media.AudioFormat.ENCODING_PCM_16BIT) 16 else 0
                val frames = if (channels > 0) bytes / (2 * channels) else 0
                audioRecording?.localSamples(buffer, bits, rate, channels, frames)
                programmeCapture?.localSamples(buffer, bits, rate, channels, frames)
                timestamp
            }
            // WebRTC's own echo canceller (AEC3) and noise suppressor, not the
            // handset's. A phone that reports a built-in canceller switches
            // AEC3 off, and many cope badly with the loudspeaker a call
            // defaults to, so listeners hear themselves back as reverb. A
            // built-in suppressor ahead of AEC3 also leaves echo it can no
            // longer cancel cleanly, so both go together.
            .setUseHardwareAcousticEchoCanceler(false)
            .setUseHardwareNoiseSuppressor(false)
            .createAudioDeviceModule()
        factory = PeerConnectionFactory.builder()
            .setOptions(PeerConnectionFactory.Options().apply {
                // The managed call owns handover and reopens signalling
                // before replacing relay connections on the new route.
                disableNetworkMonitor = useNodeRouteWatcher(nodeLease != null || forwarding != null, relayOnly, nodeRouteWatched)
            })
            .setAudioDeviceModule(audioDevice)
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(eglBase.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(eglBase.eglBaseContext))
            .createPeerConnectionFactory()
        fleetwingCodecs = try {
            FleetwingNative
            FleetwingCodecs(factory)
        } catch (failure: Throwable) {
            if (session.requireFleetwing || failure is kotlinx.coroutines.CancellationException ||
                failure !is IllegalStateException && failure !is LinkageError) {
                factory.dispose()
                audioDevice.release()
                eglBase.release()
                throw failure
            }
            null
        }
        if (fleetwingCodecs != null) session.enableFleetwingSupport()
        localMedia = LocalMedia(context.applicationContext, factory, eglBase, playbackAudio)
        forwarded = forwarding?.let { node ->
            ForwardedCallHost(session, node, factory, localMedia, engineScope, { callActive }, ::ownMicrophone, _remoteTracks, _connections)
        }
    }

    private val callActivity = MutableStateFlow(true)
    private val _speechPause = MutableStateFlow<SpeechNotice?>(null)
    internal val speechPause = _speechPause.asStateFlow()
    @Volatile private var speechEnabled = true
    @Volatile private var priority: SpeechPriority? = SpeechPriority()

    internal fun prioritiseSpeech(enabled: Boolean, protection: SpeechPriority = SpeechPriority()) {
        speechEnabled = enabled
        priority = if (enabled) protection else null
    }

    internal fun showCameraAnyway() { priority = null }

    @Volatile private var offPageCameras: Set<String> = emptySet()

    internal fun setOffPageCameras(devices: Set<String>) {
        if (offPageCameras == devices) return
        offPageCameras = devices.toSet()
        forwarded?.let { return it.hide(offPageCameras) }
        // A slow negotiation must not hold up the other tiles on this page.
        for (peer in links.values()) {
            engineScope.launch(MediaDispatcher) { peer.updateCameraView() }
        }
    }

    private fun endSpeechProtection() {
        priority = if (speechEnabled) SpeechPriority() else null
        _speechPause.value = null
    }
    val callActive: Boolean get() = callActivity.value

    // Identity matters. A delayed playback update from the last call must
    // never open the speaker on a subsequent quiet join.
    internal class Output(val allowed: Boolean) {
        fun listeningHere(roles: dev.forgesworn.kithmoot.session.LocalRoles, held: Boolean) =
            allowed && !held && (roles.monitorDevice == null || roles.holdsMonitor)
    }
    private val _output = MutableStateFlow(Output(true))
    internal val output: StateFlow<Output> = _output
    @Volatile internal var speakerMuted = false
        private set

    private fun setOutput(active: Boolean, soundOff: Boolean) {
        // A receiver may start before the roster or track collector sees it.
        speakerMuted = !active || soundOff
        audioDevice.setSpeakerMute(speakerMuted)
        callActivity.value = active
        _output.value = Output(active && !soundOff)
        if (active) {
            // A warmed room already has links, including a possible replacement pair.
            for (link in links.values()) link.syncRecording()
            for ((_, link) in retiring.snapshot()) link.syncRecording()
        }
    }

    internal fun silencePreview() = synchronized(lock) {
        if (callActive) setOutput(active = true, soundOff = true)
    }

    fun setCallActive(active: Boolean, soundOff: Boolean = false) {
        synchronized(lock) { setOutput(active, soundOff) }
        if (!active) stop()
        else if (forwarded != null) forwarded.follows()
        else engineScope.launch(MediaDispatcher) { reconcileRoster() }
    }

    internal fun listenHere() = synchronized(lock) {
        if (callActive && !_output.value.allowed) _output.value = Output(true)
    }

    internal fun playbackApplied(applied: Output) = synchronized(lock) {
        if (speakerMuted && callActive && applied === _output.value && applied.allowed) {
            audioDevice.setSpeakerMute(false)
            speakerMuted = false
        }
    }

    /** Use the same authorised inputs and gains as local call playback.
     * Called by the room owner whenever roster, hold or meeting policy changes. */
    fun setRecordingInputs(remote: Map<AudioTrack, Double>, localAllowed: Boolean) {
        synchronized(recordingLock) {
            recordingInputs = if (callActive) remote.toMap() else emptyMap()
            recordingLocalAllowed = callActive && localAllowed
            audioRecording?.setInputs(recordingInputs, recordingLocalAllowed)
        }
    }

    /** The caller must first confirm the room's signed notice. No discovery,
     * upload or public metadata publication is initiated by local capture. */
    class PreparedRecording internal constructor(internal val engine: WebRtcEngine,
        val capture: CallAudioCapture, internal val scene: RecordingVideoScene? = null)

    fun prepareAudioRecording(file: File, stillAllowed: () -> Boolean,
        sourceGrant: (AudioTrack?) -> Any?): PreparedRecording {
        check(callActive) { "Join the call before recording" }
        return PreparedRecording(this, CallAudioCapture(file, output = { AacRecordingFile(it) },
            allowed = stillAllowed, startSuspended = true, sourceGrant = sourceGrant))
    }

    fun prepareVideoRecording(file: File, plan: RecordingVideoPlan, tracks: Map<RecordingVideoKey, VideoTrack>,
        stillAllowed: () -> Boolean, audioGrant: (AudioTrack?) -> Any?,
        videoGrant: (RecordingVideoKey, VideoTrack) -> Any?): PreparedRecording {
        check(callActive) { "The original call is unavailable" }
        val permission = dev.forgesworn.kithmoot.media.recording.RecordingCapturePermission(stillAllowed)
        val scene = RecordingVideoScene(plan, permission::allowed, videoGrant)
        val capture = try { CallAudioCapture(file, output = { ComposedAvRecordingFile(it, eglBase.eglBaseContext, scene) },
            allowed = permission::allowed, startSuspended = true, sourceGrant = audioGrant) }
            catch (error: Throwable) { scene.dispose(); throw error }
        try {
            scene.setPlan(plan, tracks)
            return PreparedRecording(this, capture, scene)
        } catch (error: Throwable) { capture.discard(); throw error }
    }

    fun installPreparedRecording(prepared: PreparedRecording) = synchronized(recordingLock) {
        check(prepared.engine === this && callActive && audioRecording == null) { "The original call is unavailable or already recording" }
        prepared.capture.activate()
        prepared.capture.setInputs(recordingInputs, recordingLocalAllowed)
        recordingVideo = prepared.scene
        audioRecording = prepared.capture
    }

    fun updateRecordingVideo(capture: CallAudioCapture, plan: RecordingVideoPlan, tracks: Map<RecordingVideoKey, VideoTrack>) =
        synchronized(recordingLock) { if (audioRecording === capture) recordingVideo?.setPlan(plan, tracks); Unit }

    fun revokeRecordingVideo(key: RecordingVideoKey? = null, reason: String = "Video unavailable") =
        synchronized(recordingLock) { recordingVideo?.revoke(key, reason); Unit }

    /** Detach ownership before asynchronous finalisation. The returned capture
     * must be finished or discarded by the caller; engine teardown cannot
     * race it into a second export or remove its completed file. */
    fun takeAudioRecording(expected: CallAudioCapture? = null): CallAudioCapture? = synchronized(recordingLock) {
        if (expected != null && audioRecording !== expected) return@synchronized null
        recordingVideo = null
        audioRecording.also { audioRecording = null; it?.detachInputs() }
    }

    fun audioRecordingError(): Throwable? = audioRecording?.error()

    internal data class ProgrammeSources(
        val plan: RecordingVideoPlan,
        val video: Map<RecordingVideoKey, VideoTrack>,
        val audio: Map<AudioTrack, Double>,
        val localAudioGain: Double,
    )

    /** Collection starts after the receiver admits the ticket and ends before
     * the call's track and EGL owners are released. */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    internal fun programmeFrames(
        permitted: () -> Boolean,
        sources: () -> ProgrammeSources,
        audioGrant: (AudioTrack?) -> Any?,
        videoGrant: (RecordingVideoKey, VideoTrack) -> Any?,
    ) = channelFlow {
        val allowed = { callActive && permitted() }
        withContext(MediaDispatcher) {
            val initial = sources()
            val (capture, scene) = synchronized(recordingLock) {
                check(allowed() && programmeCapture == null) { "This call's programme is unavailable." }
                val scene = RecordingVideoScene(initial.plan, allowed, videoGrant)
                val encoder = ProgrammeEncoder(eglBase.eglBaseContext, scene, allowed) { fragment ->
                    check(trySend(fragment).isSuccess) { "The programme receiver is falling behind." }
                }
                CallAudioCapture(encoder, allowed, audioGrant).also { programmeCapture = it } to scene
            }
            fun renewSources(start: Boolean = false) {
                val current = sources()
                synchronized(recordingLock) {
                    check(programmeCapture === capture && allowed()) { "Broadcast permission ended." }
                    scene.setPlan(current.plan, current.video)
                    capture.setInputs(current.audio, current.localAudioGain > 0, current.localAudioGain)
                    if (start) capture.activate()
                }
            }
            try {
                val ready = withTimeoutOrNull(5_000) {
                    while (!capture.prepared()) {
                        capture.error()?.let { throw it }
                        check(allowed()) { "Broadcast permission ended." }
                        delay(25)
                    }
                    true
                }
                check(ready == true) { "The broadcast encoder did not start." }
                renewSources(start = true)
                while (isActive && allowed()) {
                    delay(100)
                    capture.error()?.let { throw it }
                    renewSources()
                }
            } finally {
                discardProgrammeCapture(capture)
            }
        }
    }.buffer(4)

    private fun discardProgrammeCapture(expected: CallAudioCapture? = null) = synchronized(recordingLock) {
        val capture = programmeCapture ?: return@synchronized
        if (expected != null && capture !== expected) return@synchronized
        programmeCapture = null
        runCatching { capture.discard() }.onFailure { Log.e("KithMootProgramme", "Discard failed", it) }
        Unit
    }

    private fun discardAudioRecording() {
        val capture = synchronized(recordingLock) {
            recordingVideo = null
            recordingInputs = emptyMap()
            recordingLocalAllowed = false
            audioRecording.also { audioRecording = null }
        }
        runCatching { capture?.discard() }.onFailure { Log.e("KithMootRecording", "Discard failed", it) }
    }

    /**
     * Everything here runs on [MediaDispatcher], never on the caller's thread.
     * Opening and closing a peer connection blocks until libwebrtc's signalling
     * thread has done it, and a roster change used to do that on the main
     * thread, which is where the input timeout is measured.
     */
    fun start() {
        // A working connection keeps its device in the roster through a
        // relay's silence. A plain state read: the session calls this under
        // its own lock.
        session.mediaConnected = { device -> forwarded?.hears(device) ?: (_connections.value[device] == "connected") }
        if (forwarded != null) {
            engineScope.launch { forwarded.notice.collect { _fleetwingNotice.value = it } }
            forwarded.start()
        } else startLinks()
        engineScope.launch(MediaDispatcher) { localMedia.tracks.collect { onLocalTracksChanged(it) } }
        engineScope.launch(MediaDispatcher) { pollSpeaking() }
        engineScope.launch(MediaDispatcher) { pollAudioActivity() }
        // Profile 1 also needs transport recovery after a VPN/network change.
        // Profile 2 additionally samples media progress: whether packets move is
        // the only honest evidence that a direction is alive: a connection can
        // be `connected`, the signalling quiet, every object healthy, and one
        // direction carrying nothing at all.
        engineScope.launch(MediaDispatcher) {
            while (isActive) {
                callActivity.awaitCallSample(HEALTH_SAMPLE_MS)
                // UI work must not interrupt transport recovery. A solo
                // recorder still needs retries while its meter is parked.
                runCatching {
                    if (localMedia.appVisibility.value) localMedia.refreshCameraFormat()
                    else updateMicrophoneCapture(localMedia.tracks.value)
                }
                if (forwarded != null) continue
                val sampling = synchronized(lock) { if (callActive) links.values() else emptyList() }
                for (link in sampling) runCatching { link.sampleHealth() }
                updateFleetwingNotice()
            }
        }
    }

    /** One connection to each other device, for rooms without a forwarder. */
    private fun startLinks() {
        // The set of devices to connect to is derived from the roster, so a
        // device that joins, leaves or lapses is reconciled here rather than
        // being handled as an event.
        engineScope.launch(MediaDispatcher) {
            session.mediaRoster.combine(session.epochState) { roster, epoch -> roster to epoch }
                .collect { reconcileRoster() }
        }
        engineScope.launch(MediaDispatcher) {
            session.signals.collect { signal ->
                val target = managedLinkFor(signal.from) ?: return@collect
                try {
                    target.onRemoteSignal(inboundEnvelope(signal.from, signal.body))
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) {
                    // A signal can finish after its link was deliberately
                    // replaced. That old link's exception must not relabel the
                    // replacement as failed: publish only while this is still
                    // the device's current link.
                    if (callActive && links.isCurrent(signal.from, target)) {
                        Log.w("KithMootMedia", "signal failed peer=${signal.from.take(8)}", failure)
                        _connections.update { it + (signal.from to "failed") }
                    }
                }
            }
        }
        engineScope.launch(MediaDispatcher) {
            while (isActive) {
                callActivity.awaitCallSample(10_000)
                // Each link guards its native lifetime. Do not take the
                // engine lock into the frame or stats callbacks.
                links.values().forEach { it.reportMediaProgress() }
            }
        }
    }

    /**
     * Who is speaking, a few times a second.
     *
     * Remote devices from each connection's receive statistics, this device
     * from its own record buffers, confirmed by the send statistics' level
     * measured after echo cancellation; two scales, two sets of thresholds
     * (see [SpeakingLevels]). A poll that times out keeps that device's detector
     * as it was rather than reading as silence.
     */
    private suspend fun pollSpeaking() {
        val remote = SpeakingSet(SpeakingLevels.STATS)
        var nextSample = 0L
        var previous: SpeechTracks? = null
        var policy: SpeechPriority? = null
        while (kotlin.coroutines.coroutineContext.isActive) {
            callActivity.awaitSpeechSample(localMedia.appVisibility) {
                remote.retain(emptySet())
                _speakingDevices.value = emptySet()
            }
            if (!callActive) continue
            val now = android.os.SystemClock.elapsedRealtime()
            val sampling = synchronized(lock) { if (callActive) links.values() else emptyList() }
            // Reuse the speech poll. A listener or a phone without a live camera
            // and microphone needs no extra reports, timers or encoder work.
            val current = priority
            val tracks = localMedia.speechTracks.takeIf { current != null && localMedia.appVisibility.value }
            val changed = previous !== tracks || policy !== current
            val due = changed || now >= nextSample
            val collect = tracks != null && due
            val reports = if (collect) mutableMapOf<String, SpeechReport>() else null

            var processed: Double? = null
            // The loudest sound playing here, after each person's volume and
            // with shared screens' sound: what the loudspeaker sends back into
            // the microphone.
            var farEnd = 0.0
            forwarded?.speech()?.let { reading ->
                processed = reading.local
                farEnd = reading.playing ?: 0.0
                for ((device, level) in reading.people) {
                    val gain = runCatching { speakingGain(device) }.getOrDefault(1.0)
                    remote.update(device, if (gain > 0.01) level / gain else 0.0, now)
                }
            }
            for (link in sampling) {
                val reading = withTimeoutOrNull(SPEAKING_SAMPLE_MS) { link.speechLevel(collect) } ?: continue
                if (reading.stats != null && current != null && tracks != null) {
                    current.read(reading.stats, tracks)?.let { reports?.put(link.device, it) }
                }
                reading.local?.let { processed = maxOf(processed ?: 0.0, it) }
                reading.playing?.let { farEnd = maxOf(farEnd, it) }
                val level = reading.remote ?: continue
                val gain = runCatching { speakingGain(link.device) }.getOrDefault(1.0)
                remote.update(link.device, if (gain > 0.01) level / gain else 0.0, now)
            }
            if (callActive && current === priority && due && (changed || collect || sampling.any { it.pendingCameraChange })) {
                val owners = sampling.filter { links.isCurrent(it.device, it) &&
                    runCatching { audience(it.device) }.getOrDefault(false) }.associate { it.device to it.speechGeneration }
                val sending = tracks != null && localMedia.speechTracks === tracks && localMedia.appVisibility.value
                val paused = current?.sample(now, owners, reports.orEmpty(), sending).orEmpty()
                val applied = mutableMapOf<String, SpeechPause>()
                for (peer in sampling + retiring.snapshot().map { it.second }) {
                    val pause = paused[peer.device]
                    val limit = if (sending && pause == null) current?.limit(peer.device) else null
                    if (peer.setSpeechCamera(SpeechCamera(pause != null, limit)) && pause != null) applied[peer.device] = pause
                }
                if (callActive && current === priority) {
                    val reason = if (SpeechPause.UPLINK in applied.values) SpeechPause.UPLINK else applied.values.firstOrNull()
                    _speechPause.value = reason?.let { SpeechNotice(it, applied.keys.toSet()) }
                }
                previous = tracks
                policy = current
                nextSample = now + HEALTH_SAMPLE_MS
            }
            processed?.let { selfSpeech.updateProcessed(it, now, farEnd) }
            remote.retain(if (forwarded != null) _connections.value.keys else sampling.map { it.device }.toSet())
            _speakingDevices.value = remote.active()
        }
    }

    /** Used only by the poll below. */
    private val forwardedMeters = mutableMapOf<String, TrackAudioActivity>()

    private suspend fun pollAudioActivity() {
        fun resetMeters() {
            selfSpeech.reset()
            _audioActivity.value = DeviceAudioActivity()
            _selfSpeaking.value = false
        }
        while (kotlin.coroutines.coroutineContext.isActive) {
            callActivity.awaitCallSample(50, ::resetMeters)
            if (!localMedia.appVisibility.value) {
                resetMeters()
                localMedia.appVisibility.first { it }
                // Drop partial readings from before the screen went dark.
                // No native audio sink is detached and no track is muted.
                microphoneLevel.drain()
                val peers = synchronized(lock) { links.values() } + retiring.snapshot().map { it.second }
                for (peer in peers) peer.activityLevel(emptyList(), emptyList())
                continue
            }
            updateMicrophoneCapture(localMedia.tracks.value)
            val microphone = microphoneLevel.drain()
            val micLive = callActive && localMedia.tracks.value.any { it.microphoneOn && !it.microphoneMuted }
            val mic = microphone.level.takeIf { micLive }
            val visible = _remoteTracks.value.filter { it.receiving && it.track is AudioTrack }
            val adverts = session.participants.value.flatMap { it.liveTracks }
            val microphones = visible.filter { remote ->
                (remote.role ?: adverts.firstOrNull { it.device == remote.device && it.trackId == remote.trackId }?.role) == Roles.MIC
            }
            val peers = synchronized(lock) { links.values() } + retiring.snapshot().map { it.second }
            val readings = peers.distinct().map { peer ->
                val tracks = visible.filter { it.device == peer.device }.map { it.track as AudioTrack }
                val micTracks = microphones.filter { it.device == peer.device }.map { it.track as AudioTrack }
                peer.device to peer.activityLevel(tracks, micTracks)
            } + if (forwarded == null) emptyList() else {
                val byDevice = visible.groupBy({ it.device }, { it.track as AudioTrack })
                forwardedMeters.keys.filter { it !in byDevice }.forEach { forwardedMeters.remove(it)?.setTracks(emptyList()) }
                byDevice.map { (device, tracks) -> device to forwardedMeters.getOrPut(device) { TrackAudioActivity(::metersVisible) }
                    .also { it.setTracks(tracks) }.drain(tracks, microphones.filter { it.device == device }.map { it.track as AudioTrack }) }
            }
            fun loudest(select: (PeerAudioActivity) -> AudioReading?) = readings.mapNotNull { (device, reading) ->
                select(reading)?.let { device to it }
            }.groupBy({ it.first }, { it.second }).mapValues { it.value.maxBy { reading -> reading.level ?: 0.0 } }
            val incoming = loudest { it.incoming }
            val now = android.os.SystemClock.elapsedRealtime()
            val speaking = if (mic == null) { selfSpeech.reset(); false } else selfSpeech.update(mic, now)
            // The meter sees input before PlaybackAudio clears a muted mic. Only the local setup
            // dialog reads this peak. Keeping it separate leaves the call's meters muted.
            val privateMicrophone = if (!micLive && (microphoneRecorderRunning || microphone.waveform.isNotEmpty()))
                MicrophoneTestSample(now, microphone.waveform.maxOfOrNull { kotlin.math.abs(it) }) else null
            _audioActivity.value = if (metersVisible()) DeviceAudioActivity(mic, incoming.mapValues { it.value.level },
                now, microphone.waveform.takeIf { micLive } ?: emptyList(),
                incoming.mapValues { it.value.waveform }, loudest { it.microphone },
                microphoneHearsOthers = mic != null && !speaking && selfSpeech.othersAudible,
                privateMicrophone = privateMicrophone) else DeviceAudioActivity()
            _selfSpeaking.value = speaking
        }
    }

    /** Tears down every connection and every capturer. */
    fun stop() {
        offPageCameras = emptySet()
        synchronized(lock) { callActivity.value = false }
        endSpeechProtection()
        updateMicrophoneCapture(emptyList())
        _audioActivity.value = DeviceAudioActivity()
        discardProgrammeCapture()
        discardAudioRecording()
        closeLinks()
        localMedia.releaseAll()
        audioRouting.close()
    }

    /**
     * Gives the native stack back. Nothing may touch this engine afterwards.
     *
     * The order is the whole point. Every peer connection has to be closed
     * before the factory that made it is disposed, and the audio device module
     * is nobody's to release but ours.
     */
    fun dispose() {
        synchronized(lock) { callActivity.value = false }
        endSpeechProtection()
        updateMicrophoneCapture(emptyList())
        discardProgrammeCapture()
        discardAudioRecording()
        forwarded?.close()
        closeLinks()
        localMedia.releaseAll()
        audioRouting.close()
        runCatching { factory.dispose() }
        runCatching { audioDevice.release() }
        runCatching { eglBase.release() }
    }

    private fun closeLinks() {
        forwarded?.stop()
        _fleetwingNotice.value = null
        val closing = synchronized(lock) { links.clear() }
        legacyVideoDeliveryBudgets.clear()
        retiring.clear()
        for (link in closing) runCatching { link.close() }
        _remoteTracks.value = emptyList()
        _connections.value = emptyMap()
    }

    // Activation and the roster watcher both open links. A lease can
    // expire during either. Keep the watcher alive for the next roster.
    private fun updateFleetwingNotice() {
        _fleetwingNotice.value = when {
            !callActive -> null
            session.mediaRoster.value.mismatch -> "Some devices cannot exchange media yet. If this continues, update KithMoot on those devices to use signed media."
            !session.requireFleetwing && session.mediaRoster.value.signed.isEmpty() -> null
            fleetwingCounts(false).any { counters -> counters.any { it > 0 } } -> SIGNED_MEDIA_RECEIVED
            else -> SIGNED_MEDIA_WAITING
        }
    }

    private fun bindings() = session.mediaRoster.value.bindings((session.epochState.value as? RoomEpochState.Active)?.epoch)

    private fun reconcileRoster() {
        try {
            reconcile()
            updateFleetwingNotice()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Log.w("KithMootMedia", "roster not reconciled: ${failure::class.java.simpleName}")
        }
    }

    /**
     * Opened under the lock, so two reconciles cannot open one device twice;
     * closed after it, because a close waits for the signalling thread, and
     * the signalling thread must never find this lock held while it waits.
     */
    private fun reconcile() {
        // Retire mismatches before opening anything. A failed replacement must
        // never leave the old attendance or epoch sending in the background.
        val closing = synchronized(lock) {
            if (!callActive) return
            val wanted = bindings()
            links.snapshot().filter { (device, peer) ->
                device !in wanted || peer.cipher?.binding != wanted[device]
            }.onEach { (device, _) -> links.remove(device) }
        }
        for ((device, link) in closing) {
            // The one thing a dropped call's log has to say: the device left
            // the roster, and in what state its connection was.
            Log.i("KithMootMedia", "peer=${device.take(8)} closed: left the roster state=${_connections.value[device]}")
            runCatching { link.close() }
            retiring.remove(device)
            _connections.update { it - device }
            _remoteTracks.update { current -> current.filterNot { it.device == device } }
        }
        synchronized(lock) {
            if (!callActive) return
            for (device in bindings().keys - links.devices) {
                installLink(device, openLink(device))
            }
        }
        applyRung()
    }

    private fun managedLinkFor(device: String): ManagedLink? = links[device]

    /**
     * Throw a pair's connection away and open another.
     *
     * The only repair for a pair whose two ends disagree about which connection
     * they are on (H2), and the ladder's step once an ICE restart has not
     * brought media back. `open` is false when the rebuild was caused by an
     * offer the far end is still retransmitting: the new link answers that,
     * rather than opening a generation of its own and glaring with it.
     */
    private fun installLink(device: String, next: ManagedLink): ManagedLink {
        links.put(device, next)
        next.watchSavedRelayIfNeeded()
        return next
    }

    private fun rebuildLink(
        device: String,
        gen: Long,
        open: Boolean,
        graceMillis: Long = 20_000,
        expected: ManagedLink? = null,
        stillNeeded: () -> Boolean = { true },
    ): ManagedLink? {
        val connected = _connections.value[device] == "connected"
        val (old, replacement) = synchronized(lock) {
            val current = links[device]
            if (!callActive || current == null || expected != null && current !== expected) return null
            if (!stillNeeded()) return null
            if (!current.currentBinding()) return null
            current.legacyRecovery.replaced()
            val next = openLink(device, gen, open, profileTwo = current.profileTwo, legacyRecovery = current.legacyRecovery,
                binding = current.cipher?.binding, health = current.health.replacement())
            installLink(device, next)
            current to next
        }
        retireLink(device, old, replacement, connected, graceMillis)
        return replacement
    }

    private fun retireLink(device: String, old: ManagedLink, replacement: ManagedLink, connected: Boolean, graceMillis: Long) {
        // A rejoin, another rebuild or stop can overtake signalling retirement.
        // Only the exact pair we swapped may share a media grace period.
        if (nodeLease != null) {
            old.link.retire()
            retiring.replace(device, old, replacement, connected, minOf(graceMillis, old.remainingNodeMillis())) { previous, next ->
                callActive && links.isCurrent(device, next) &&
                    previous.cipher?.binding == next.cipher?.binding && next.currentBinding()
            }
        } else {
            val received = old.receivedTracks()
            runCatching { old.close() }
            _remoteTracks.update { tracks -> tracks.filterNot { track -> received.any { it === track.track } } }
        }
    }

    /**
     * The far end rebuilt its connection to this device and is offering from
     * the new one (profile 1). Meet it on a new connection of ours.
     *
     * The old connection cannot take that offer - a fresh session's m-lines do
     * not line up with the old one's - so it goes, and the offer and any
     * candidates that overtook it are applied to its replacement, which
     * answers. The replacement is opened exactly as any other link to this
     * device: the same profile, this device's tracks by the same audience
     * rule. Everything the call holds per person - volume, roles, which of
     * their tracks to play - is keyed by device and read off [remoteTracks],
     * so it carries over to the tracks the new connection brings.
     */
    private suspend fun replaceForRemoteSession(
        device: String,
        stale: ManagedLink,
        offer: SignalEnvelope,
        candidates: List<IceCandidateData>,
    ) {
        val connected = _connections.value[device] == "connected"
        val fresh = synchronized(lock) {
            // Only the device's current link may be replaced this way: an old
            // one finishing a signal after a rebuild has nothing to replace.
            if (!callActive || !links.isCurrent(device, stale)) return
            if (!stale.currentBinding()) return
            stale.legacyRecovery.newRemoteSession()
            installLink(device, openLink(device, profileTwo = stale.profileTwo, legacyRecovery = stale.legacyRecovery,
                binding = stale.cipher?.binding, syncTracks = false))
        }
        Log.i("KithMootMedia", "peer=${device.take(8)} replaced: the far end started a new session")
        retireLink(device, stale, fresh, connected, 20_000)
        finishRemoteSessionReplacement(
            offer = offer,
            candidates = candidates,
            stillCurrent = { callActive && links.isCurrent(device, fresh) },
            applySignal = { fresh.onRemoteSignal(it) },
            candidateEnvelope = { SignalEnvelope(device, SignalType.ICE, offer.roomId, candidate = it.toWire()) },
            syncTracksIfCurrent = {
                synchronized(lock) {
                    if (callActive && links.isCurrent(device, fresh)) fresh.syncLocalTracks(tracksFor(device))
                }
            },
            onOfferFailure = { failure ->
                // Reported against the replacement, since the signal that failed
                // it would otherwise be laid at the door of the link it replaced.
                if (callActive && links.isCurrent(device, fresh)) {
                    Log.w("KithMootMedia", "signal failed peer=${device.take(8)}", failure)
                    _connections.update { it + (device to "failed") }
                }
            },
            onCandidateFailure = { failure ->
                if (callActive && links.isCurrent(device, fresh)) {
                    Log.w("KithMootMedia", "carried candidate failed peer=${device.take(8)}", failure)
                }
            },
        )
    }

    /**
     * The far end is not speaking profile 2 after all. Start the pair again as
     * profile 1.
     *
     * Section 2.3 calls this a downgrade, and it is what a far end reloading
     * into an older build looks like. The connection goes because everything on
     * it was addressed to a session the far end no longer has.
     */
    private fun reopenAsProfileOne(device: String) {
        val old = synchronized(lock) {
            val current = links[device]
            if (!callActive || current == null) return
            if (current.cipher != null || !current.currentBinding()) return
            current.legacyRecovery.replaced()
            installLink(device, openLink(device, profileTwo = false, legacyRecovery = current.legacyRecovery, binding = current.cipher?.binding))
            current
        }
        runCatching { old.close() }
        retiring.remove(device)
        _remoteTracks.update { current -> current.filterNot { it.device == device } }
    }

    /** Never in a room whose node forwards its calls. */
    private fun openLink(
        device: String,
        gen: Long = 0,
        openGeneration: Boolean = true,
        profileTwo: Boolean = CALL_PROFILE_2_ENABLED && device in session.profileTwoDevices.value,
        legacyRecovery: LegacyTransportRecovery = LegacyTransportRecovery(),
        // Only reconciliation may adopt a new join. A repair keeps the
        // checked binding even if a roster update races this construction.
        binding: String? = bindings().getValue(device),
        health: PairHealth = PairHealth(),
        syncTracks: Boolean = true,
    ): ManagedLink {
        check(!session.forwardsCalls && (!session.requireFleetwing || binding != null) && (binding == null || profileTwo))
        val replacement = savedRelayFallback?.replacement(device)
        val servers = nodeLease?.servers() ?: replacement?.servers ?: iceServers

        _connections.update { it + (device to "connecting") }
        // A pair is profile 2 only when both ends say so: this build behind its
        // own switch, the far end in its roster entry (the default above).
        // Either side silent and the pair keeps the add-and-remove path it has
        // always had, which is what every client before this one speaks.
        val managed = ManagedLink(device, profileTwo, gen.coerceAtLeast(1), openGeneration, legacyRecovery, health = health,
            videoDeliveryBudget = if (!profileTwo && binding == null) legacyVideoDeliveryBudgets.forDevice(device) else null,
            nodeRoute = if (nodeLease != null) servers.single().urls.single() else null,
            fallbackLogin = replacement,
            cipher = binding?.let { Fleetwing(it, session.identity.devicePubkey, device, checkNotNull(fleetwingCodecs)) })
        synchronized(microphoneCaptureLock) {
            // Never retain a client recording request while native senders
            // exist: this SDK can call into a released native buffer on stop.
            updateMicrophoneCapture(emptyList())
            nativeMicrophoneOwners.add(managed)
        }
        try {
            val connection = factory.createPeerConnection(managed.rtcConfiguration(servers), managed.observer)
                ?: throw IllegalStateException("could not create a peer connection to \$device")
            managed.attach(connection)
            // Judged per link rather than per publish, so a device that arrives
            // after the rule was set is judged by the same rule.
            if (syncTracks) managed.syncLocalTracks(tracksFor(device))
            return managed
        } catch (failure: Throwable) {
            managed.close()
            throw failure
        }
    }

    /**
     * An arriving body, in the shape the negotiation machine reads.
     *
     * The mirror of [sendEnvelope], field for field. [SignalEnvelope.toDevice]
     * carries the device it came FROM here, which is the device this link is
     * to; nothing downstream reads it, and naming the pair either way names the
     * same pair.
     */
    private fun inboundEnvelope(from: String, body: SignalBody) = SignalEnvelope(
        toDevice = from,
        type = body.type,
        roomId = body.roomId,
        sdp = body.sdp,
        candidate = body.candidate,
        gen = body.gen,
        conn = body.conn,
        peerConn = body.peerConn,
        first = body.first,
        seq = body.seq,
        candidates = body.candidates,
        ack = body.ack,
        re = body.re,
        restart = body.restart,
        slots = body.slots,
        rx = body.rx,
        fleetwing = body.fleetwing,
        fleetwingGrant = body.fleetwingGrant,
        cameraVisible = body.cameraVisible,
    )

    /**
     * Say who this device's media may be sent to, and act on it now.
     *
     * A participant the rule refuses has its senders removed from the
     * connection to it - not muted, removed - so nothing further of this
     * device's camera or microphone reaches them. Called whenever the rule
     * or the roster moves.
     */
    fun setAudience(rule: (String) -> Boolean) {
        audience = rule
        // An agent never has a place in a forwarded call.
        if (forwarded != null) return
        val tracks = localMedia.tracks.value
        synchronized(lock) {
            for ((device, link) in links.snapshot()) link.syncLocalTracks(tracksFor(device, tracks))
            for ((device, link) in retiring.snapshot()) link.syncLocalTracks(tracksFor(device, tracks))
        }
        applyRung()
    }

    /** What the camera sends right now; see [VideoLadder]. */
    @Volatile private var rung: VideoRung = VideoLadder.FULL

    /**
     * Fit the camera to the number of devices it goes to.
     *
     * Called after the links or the audience move, and outside the engine
     * lock: adapting the source and setting sender parameters both wait on
     * libwebrtc's threads, and nothing that waits on them may hold the lock
     * (see [reconcile]). A sender added later is capped as it is added.
     */
    private fun applyRung() {
        val peers = links.devices.count { runCatching { audience(it) }.getOrDefault(false) }
        val next = VideoLadder.rungFor(peers)
        if (next == rung) return
        rung = next
        Log.i("KithMootMedia", "camera rung peers=$peers ${next.width}x${next.height}@${next.fps} maxBitrateBps=${next.maxBitrateBps}")
        localMedia.adaptCamera(next)
        for (link in links.values()) link.capCamera(next.maxBitrateBps)
        for ((_, link) in retiring.snapshot()) link.capCamera(next.maxBitrateBps)
    }

    private fun tracksFor(device: String, tracks: List<LocalTrack> = localMedia.tracks.value): List<LocalTrack> =
        if (runCatching { audience(device) }.getOrDefault(false)) tracks else emptyList()

    /**
     * The one place an outbound signal becomes a wire body.
     *
     * Field for field, in the order `SignalBody.toJson` writes them, so that
     * whatever puts an envelope together - the negotiation machine, or the
     * reliable channel retransmitting one - reaches the relay as the same bytes
     * the web client would have sent.
     */
    private suspend fun sendEnvelope(envelope: SignalEnvelope) {
        session.sendSignal(
            toDevice = envelope.toDevice,
            body = SignalBody(
                type = envelope.type,
                roomId = envelope.roomId,
                sdp = envelope.sdp,
                candidate = envelope.candidate,
                gen = envelope.gen,
                conn = envelope.conn,
                peerConn = envelope.peerConn,
                seq = envelope.seq,
                first = envelope.first,
                candidates = envelope.candidates,
                ack = envelope.ack,
                re = envelope.re,
                restart = envelope.restart,
                slots = envelope.slots,
                rx = envelope.rx,
                fleetwing = envelope.fleetwing,
                fleetwingGrant = envelope.fleetwingGrant,
                cameraVisible = envelope.cameraVisible,
            ),
        )
    }

    private val microphoneCaptureLock = Any()
    private var microphoneCaptureRequested = false
    private var nextMicrophoneCaptureAttempt = 0L
    private val nativeMicrophoneOwners = mutableSetOf<Any>()
    private fun ownMicrophone(owner: Any, held: Boolean) = synchronized(microphoneCaptureLock) {
        if (held) updateMicrophoneCapture(emptyList())
        if (held) nativeMicrophoneOwners.add(owner) else nativeMicrophoneOwners.remove(owner)
        Unit
    }
    /** What this device keeps of a call that the room's node forwards. */
    internal val forwardedKeeper: ForwardedKeeperState? get() = forwarded?.keeps

    internal fun forwardedNetworkChanged() { forwarded?.networkChanged() }
    /** Whether this engine can sit out a change of the room's key: see [ForwardedCallHost.hold]. */
    internal fun holdForwarded(): Boolean { (forwarded ?: return false).hold(); return true }
    internal fun resumeForwarded() { forwarded?.resume() }
    internal val forwards get() = forwarded != null

    private fun updateMicrophoneCapture(tracks: List<LocalTrack>) = synchronized(microphoneCaptureLock) {
        val requested = callActive && nativeMicrophoneOwners.isEmpty() && tracks.any { it.microphoneOn && !it.microphoneMuted }
        if (requested == microphoneCaptureRequested) return@synchronized
        // Preview only while there are no native connections, including
        // retiring ones. Resume after their synchronous disposal, never
        // alongside a native sender's recording lifecycle.
        if (requested) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (now < nextMicrophoneCaptureAttempt) return@synchronized
            nextMicrophoneCaptureAttempt = now + 5_000L
            microphoneCaptureRequested = runCatching { audioDevice.requestStartRecording() }.getOrDefault(false)
            if (!microphoneCaptureRequested) {
                audioDevice.requestStopRecording()
                Log.w("KithMootMedia", "Microphone preview capture could not start")
            }
        } else {
            microphoneCaptureRequested = false
            nextMicrophoneCaptureAttempt = 0L
            audioDevice.requestStopRecording()
            microphoneLevel.drain()
        }
    }

    private suspend fun onLocalTracksChanged(tracks: List<LocalTrack>) {
        updateMicrophoneCapture(tracks)
        forwarded?.let { return it.update() }
        // Tell the room what we are publishing, so a receiver can map an
        // incoming WebRTC track back to the role we said it was for.
        // `muted` rides along: the room needs to tell somebody who is quiet
        // from somebody who has gone, and an absent track cannot say which.
        // `muted` rides along, and only when it is true: the room needs to tell
        // somebody who is quiet from somebody who has gone, and an absent track
        // cannot say which. An unmuted advert carries nothing, so the wire is
        // byte-identical for everyone who never mutes.
        session.setTracks(tracks.map { TrackRef(it.trackId, it.role, if (it.muted) true else null) })
        synchronized(lock) {
            for ((device, link) in links.snapshot()) link.syncLocalTracks(tracksFor(device, tracks))
            for ((device, link) in retiring.snapshot()) link.syncLocalTracks(tracksFor(device, tracks))
        }
    }

    /**
     * One peer connection, its negotiation machine, and the senders we have
     * added to it.
     */
    private inner class ManagedLink(
        val device: String,
        /** Whether this pair speaks fixed media slots. Decided once, at open,
         *  from both ends' roster entries; a pair never changes profile
         *  without the connection being rebuilt. */
        val profileTwo: Boolean,
        /** The generation this connection opens at, if it opens one. */
        private val generation: Long = 1,
        /**
         * Whether this side opens the generation at all.
         *
         * False when the rebuild was caused by an offer the far end is still
         * retransmitting: this connection answers that one rather than opening
         * a generation of its own and glaring with it.
         */
        private val openGeneration: Boolean = true,
        val legacyRecovery: LegacyTransportRecovery = LegacyTransportRecovery(),
        val health: PairHealth,
        private val videoDeliveryBudget: LegacyVideoDeliveryBudget? = null,
        private val nodeRoute: String? = null,
        private val fallbackLogin: SavedRelayFallback.Login? = null,
        val cipher: Fleetwing? = null,
    ) {

        // A login change must retain the frame protection agreed for this
        // pair, including when only the other caller required signed media.
        fun rtcConfiguration(servers: List<PeerConnection.IceServer>) = PeerConnection.RTCConfiguration(servers.also(::assertNodeConfiguration)).apply {
            if (cipher != null) cryptoOptions = org.webrtc.CryptoOptions.builder()
                .setRequireFrameEncryption(true).createCryptoOptions()
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            // Max-bundle with required rtcp-mux means one transport for the
            // whole connection, which is what lets a trickled candidate travel
            // as a bare string with no m-line index attached.
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            // Rollback is done explicitly in PeerLink, where it is tested.
            enableImplicitRollback = false
            // Relay candidates only: the far end sees the relay's address, never this phone's.
            if (relayOnly) iceTransportsType = PeerConnection.IceTransportsType.RELAY
        }

        private val incomingAudio = IncomingAudioHealth()
        @Volatile private var samples = emptyList<CallSample>()
        @Volatile private var signalsStarted = 0
        @Volatile private var signalsCompleted = 0
        @Volatile private var healthReports = 0
        @Volatile private var tracksRestored = 0

        fun diagnosticSnapshot() = CallPeerSnapshot(device, _connections.value[device],
            if (::link.isInitialized) link.generation else generation, signalsStarted, signalsCompleted,
            healthReports, tracksRestored, nodeRecoveryAsked, samples)

        fun incomingAudioWindow(now: Long) = if (closed) null else incomingAudio.window(now)

        @Volatile private var closed = false
        private var connection: PeerConnection? = null
        @Volatile private var connected = false
        @Volatile private var everConnected = false
        @Volatile private var recoveryRequested = false
        private val gathering = nodeRoute?.let { route -> NodeGatheringFallback(
            schedule = { millis, action ->
                val timer = engineScope.launch(MediaDispatcher) { delay(millis); action() }
                val cancel: () -> Unit = { timer.cancel() }
                cancel
            },
            active = { !closed && nodeLease?.permitted() == true && links.isCurrent(device, this) },
            hasLocalDescription = { handle?.localDescription() != null },
            routeWorksElsewhere = ::routeIsLiveElsewhere,
            advanceRoute = {
                nodeLease?.advanceRoute(route) { !closed && !connected && links.isCurrent(device, this) && !routeIsLiveElsewhere() } == true
            },
            recover = {
                if (!closed && !recoveryRequested && nodeLease?.permitted() == true && links.isCurrent(device, this)) {
                    recoveryRequested = true
                    askNodeRecovery("route")
                }
            },
        ) }
        private fun routeIsLiveElsewhere(): Boolean = nodeRoute != null &&
            (links.values() + retiring.snapshot().map { it.second }).any { other ->
                other !== this && !other.closed && other.connected && other.nodeRoute == nodeRoute
            }
        // The end of the login this connection's allocation was made with.
        // Moved only when an in-place rotation passes its re-check.
        @Volatile private var nodeDeadline: Long? = nodeLease?.let { System.nanoTime() + it.remainingMillis() * 1_000_000 }
        fun remainingNodeMillis(): Long = nodeDeadline?.let { ((it - System.nanoTime()) / 1_000_000).coerceAtLeast(0) } ?: 0
        // Set once this link has asked the node call for a per-pair repair,
        // which always replaces it: a rotation in place waits for that.
        @Volatile private var nodeRecoveryAsked = false
        @Volatile private var rotation: Job? = null

        /**
         * Install a scheduled renewal's login on this live connection, restart
         * ICE through the pair's protocol and prove the move, detached from the
         * renewal. False when the link should be replaced instead, as every
         * renewal did before.
         */
        fun rotateInPlace(fresh: List<PeerConnection.IceServer>, freshDeadline: Long, stillCurrent: () -> Boolean): Boolean {
            val lease = nodeLease ?: return false
            // A link keeps its route for its life (`nodeRoute` feeds its
            // gathering fallback), so a moved route still means a new link.
            if (nodeRotationUnprovable || closed || !connected || nodeRecoveryAsked || rotation?.isCompleted == false
                || !::link.isInitialized || !links.isCurrent(device, this)
                || fresh.singleOrNull()?.urls?.singleOrNull() != nodeRoute) return false
            val window = rotationWindow(remainingNodeMillis()) ?: return false
            val installed = synchronized(statsLock) {
                if (closed) return false
                val peer = connection ?: return false
                if (peer.signalingState() != PeerConnection.SignalingState.STABLE
                    || localUfrag(peer.localDescription?.description) == null) return false
                // A connection that refuses the new login is replaced, not closed.
                if (!runCatching { peer.setConfiguration(rtcConfiguration(fresh)) }.getOrDefault(false)) return false
                // Recorded after the new login is in place: any later local ICE
                // generation, ours or one answering the far end, gathers with it.
                localUfrag(peer.localDescription?.description)
            }
            // The restart can briefly disconnect this transport. Treat that as
            // part of this episode rather than mint again; proof or the next
            // `connected` ends it, and a failed proof replaces the link.
            recoveryRequested = true
            val clock = { System.nanoTime() / 1_000_000 }
            val proof = NodeRotationProof(window, installed, clock() + remainingNodeMillis(), clock,
                current = { !closed && callActive && lease.permitted() && links.isCurrent(device, this) },
                superseded = { !stillCurrent() },
                paused = { nodeRecoveryAsked },
                selected = { withTimeoutOrNull(ROTATION_POLL_MS) { selectedLocalCandidate() } },
                currentUfrag = { localUfrag(handle?.localDescription()?.sdp) },
            )
            // The pair's own restart: profile 2 signals it and defers while an
            // offer is outstanding; profile 1 takes its usual offer path.
            engineScope.launch(MediaDispatcher) {
                try { link.restartIce() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { /* Unproven, so it is replaced. */ }
            }
            val job = engineScope.launch(MediaDispatcher, start = kotlinx.coroutines.CoroutineStart.LAZY) {
                val end = try {
                    proof.track {
                        nodeRotatedInPlace.incrementAndGet()
                        // The transport may never have left `connected`: end the
                        // episode here so a later network change is repaired.
                        if (connected) recoveryRequested = false
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { RotationEnd.REPLACE }
                if (proof.unprovable) nodeRotationUnprovable = true
                finishRotation(end, freshDeadline)
            }
            rotation = job
            job.start()
            return true
        }

        private fun finishRotation(end: RotationEnd, freshDeadline: Long) {
            when (end) {
                // A transport that is down at the re-check gets a new link
                // rather than a longer life on this one.
                RotationEnd.KEPT -> if (connected) nodeDeadline = freshDeadline else replaceAfterRotation()
                RotationEnd.REPLACE -> replaceAfterRotation()
                RotationEnd.LEFT -> Unit
            }
        }

        /**
         * Replace this link alone, with the login the scheduled renewal has
         * just installed: `openLink` takes it from the lease, as
         * `replaceNodePeers` already did for every other link. Asking the node
         * call instead would mint yet another login first: that waits behind
         * the renewal's five-second pause, spends another allocation under the
         * node's per-login cap, and can fail, leaving this link on the old
         * login near its end. The fresh one has minutes left.
         */
        private fun replaceAfterRotation() {
            if (closed || nodeLease?.permitted() != true || !links.isCurrent(device, this)) return
            nodeRotationFallbacks.incrementAndGet()
            rebuildLink(device, nextGeneration(link.generation, link.lastRemoteGeneration), true, expected = this)
        }

        /** The selected pair's local candidate, read only for a rotation's
         *  proof. Null when there is no connection or no selected pair. */
        private suspend fun selectedLocalCandidate(): SelectedLocal? = suspendCancellableCoroutine { continuation ->
            val started = synchronized(statsLock) {
                val pc = connection
                !closed && pc != null && runCatching {
                    pc.getStats { report ->
                        val selected = if (closed) null else runCatching {
                            selectedLocal(report.statsMap.values.map { CallRouteStat(it.id, it.type, it.members) })
                        }.getOrNull()
                        if (continuation.isActive) continuation.resume(selected)
                    }
                }.isSuccess
            }
            if (!started && continuation.isActive) continuation.resume(null)
        }

        @Volatile private var loginMove: Job? = null
        private val fallbackWatch = java.util.concurrent.atomic.AtomicReference<Job?>(null)

        fun watchSavedRelayIfNeeded() {
            if (fallbackLogin != null || savedRelayFallback?.hasStalled(device) == true) watchSavedRelay()
        }

        private fun watchSavedRelay() {
            val fallback = savedRelayFallback ?: return
            if (closed || (everConnected && fallbackLogin == null) || fallbackWatch.get() != null) return
            val job = engineScope.launch(MediaDispatcher, start = kotlinx.coroutines.CoroutineStart.LAZY) {
                fallback.follow(
                    device = device,
                    initialLogin = fallbackLogin,
                    current = { !closed && callActive && links.isCurrent(device, this@ManagedLink) },
                    connected = { everConnected || connected },
                    install = ::refreshIce,
                )
            }
            if (fallbackWatch.compareAndSet(null, job)) {
                if (closed) {
                    fallbackWatch.compareAndSet(job, null)
                    job.cancel()
                } else {
                    job.start()
                }
            } else {
                job.cancel()
            }
        }

        fun refreshIce(
            servers: List<PeerConnection.IceServer>,
            wakeResting: Boolean = false,
            withdrawn: Boolean = false,
            previousServers: List<PeerConnection.IceServer> = emptyList(),
        ) {
            val hasRelay = CallIceServers.hasRelay(servers)
            var legacy = false
            var coldOfferToken: Any? = null
            val installed = synchronized(statsLock) {
                if (closed) return
                val peer = connection ?: return
                if (!peer.setConfiguration(rtcConfiguration(servers))) return
                if (!profileTwo) {
                    legacy = true
                    if (!everConnected && !connected && peer.signalingState() == PeerConnection.SignalingState.HAVE_LOCAL_OFFER && ::link.isInitialized) {
                        coldOfferToken = link.activeLocalOfferToken()
                    }
                    null
                } else localUfrag(peer.localDescription?.description)
            }
            if (legacy) {
                val legacyNow = android.os.SystemClock.elapsedRealtime()
                when (decideLegacyIceRefresh(hasRelay, wakeResting, withdrawn, connected, coldOfferToken != null, legacyRecovery, legacyNow)) {
                    IceRefreshAction.REBUILD -> engineScope.launch(MediaDispatcher) {
                        if (shouldRunQueuedRebuild({ !closed && callActive && links.isCurrent(device, this@ManagedLink) }, { connected })) {
                            rebuildLink(device, gen = 1, open = true, expected = this@ManagedLink, stillNeeded = { !closed && !connected })
                        }
                    }
                    IceRefreshAction.REBUILD_COLD_OFFER -> {
                        legacyRecovery.extendTurnAttempt(legacyNow)
                        engineScope.launch(MediaDispatcher) {
                            val offerStillNeedsRepair = {
                                synchronized(statsLock) {
                                    !closed && !connected && !everConnected &&
                                        connection?.signalingState() == PeerConnection.SignalingState.HAVE_LOCAL_OFFER &&
                                        ::link.isInitialized && link.activeLocalOfferToken() === coldOfferToken
                                }
                            }
                            if (shouldRunQueuedRebuild({ !closed && callActive && links.isCurrent(device, this@ManagedLink) }, { connected }, offerStillNeedsRepair)) {
                                rebuildLink(
                                    device,
                                    gen = 1,
                                    open = true,
                                    expected = this@ManagedLink,
                                    stillNeeded = { !closed && !connected && !everConnected && ::link.isInitialized && link.activeLocalOfferToken() === coldOfferToken },
                                )
                            }
                        }
                    }
                    IceRefreshAction.RESTART_ICE -> {
                        if (wakeResting && hasRelay && !connected) legacyRecovery.extendTurnAttempt(legacyNow)
                        synchronized(statsLock) { if (!closed) connection?.restartIce() }
                    }
                    IceRefreshAction.MOVE_TO_RELAY, IceRefreshAction.NONE -> Unit
                }
                return
            }
            // A withdrawal supersedes the last renewal too. A pending
            // restart must not keep trying to move to a removed relay.
            loginMove?.cancel()
            val nowMillis = System.currentTimeMillis()
            val wasConnected = connected
            when (decideProfileTwoIceRefresh(hasRelay, wakeResting, withdrawn, wasConnected, health, nowMillis)) {
                IceRefreshAction.NONE -> return
                IceRefreshAction.REBUILD -> {
                    engineScope.launch(MediaDispatcher) {
                        if (shouldRunQueuedRebuild({ !closed && callActive && links.isCurrent(device, this@ManagedLink) }, { connected })) {
                            rebuildLink(
                                device,
                                nextGeneration(link.generation, link.lastRemoteGeneration),
                                open = true,
                                expected = this@ManagedLink,
                                stillNeeded = { !closed && !connected },
                            )
                        }
                    }
                    return
                }
                IceRefreshAction.MOVE_TO_RELAY, IceRefreshAction.RESTART_ICE, IceRefreshAction.REBUILD_COLD_OFFER -> Unit
            }
            if (wakeResting && hasRelay && !wasConnected) health.extendTurnAttempt(nowMillis)
            val waitMs = relayLoginDelayMs(session.identity.devicePubkey, device, wasConnected, nowMillis)
            val graceMs = if (wasConnected) proofGraceMs(previousServers, waitMs, nowMillis) else 0L
            val baseWaitMs = if (wasConnected) ROTATION_PROOF_MAX_MS else LOGIN_MOVE_MAX_MS
            loginMove = engineScope.launch(MediaDispatcher) {
                delay(waitMs)
                val moved = moveToRelayLogin(
                    installed,
                    android.os.SystemClock::elapsedRealtime,
                    current = { !closed && callActive && links.isCurrent(device, this@ManagedLink) && (withdrawn || connected || !health.resting) },
                    selected = { if (connected || !health.resting) withTimeoutOrNull(ROTATION_POLL_MS) { selectedLocalCandidate() } else null },
                    currentUfrag = { localUfrag(handle?.localDescription()?.sdp) },
                    awaitingFirstConnection = { !everConnected && !health.resting },
                    graceMs = graceMs,
                    baseWaitMs = baseWaitMs,
                    connected = { connected },
                ) {
                    try { link.restartIce() }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { /* Asked again while the call has not moved. */ }
                }
                if (wasConnected && !moved && !closed && callActive && links.isCurrent(device, this@ManagedLink) && CallIceServers.hasRelay(iceServers)) {
                    rebuildLink(
                        device,
                        nextGeneration(link.generation, link.lastRemoteGeneration),
                        open = true,
                        expected = this@ManagedLink,
                    )
                }
            }
        }

        /**
         * Held while a speaking poll starts a statistics read and while
         * [close] marks the link closed, so the poll never calls into a
         * connection that is being disposed. Never taken on a WebRTC
         * callback, and never held across the close itself.
         */
        private val statsLock = Any()

        private val audioLevels = AudioLevels()
        private val activity = TrackAudioActivity(::metersVisible)
        fun activityLevel(tracks: List<AudioTrack>, microphones: List<AudioTrack>): PeerAudioActivity = activity.drain(tracks, microphones)
        // Read outside the engine lock by `capCamera`; written under it.
        private val senders = java.util.concurrent.ConcurrentHashMap<String, RtpSender>()
        private val received = ReceivedTracks<MediaStreamTrack>(
            retain = { id, track ->
                when (track) {
                    is VideoTrack -> RetainedVideoTrack.retain(track, id)
                    // A new receiver starts enabled, even while an old connection
                    // is still playing. Only the room mix may open this track.
                    is AudioTrack -> track.apply { setEnabled(false) }
                    else -> track
                }
            },
            release = { track -> if (track is RetainedVideoTrack) track.dispose() },
            sameSource = { held, incoming ->
                held === incoming || held is RetainedVideoTrack && incoming is VideoTrack && held.refersTo(incoming)
            },
        )
        fun receivedTracks(): List<MediaStreamTrack> = received.values.toList()
        private val videoDelivery = videoDeliveryBudget?.let(::LegacyVideoDeliveryWatch)
        private val videoDeliverySinks = videoDelivery?.let {
            VideoDeliverySinks<VideoTrack, VideoSink>({ onFrame -> VideoSink { _ -> onFrame() } }, { t, s -> t.addSink(s) }, { t, s -> t.removeSink(s) })
        }
        fun armPostRepairVideoDelivery() { videoDelivery?.arm(postRepair = true); refreshRemoteTracks() }
        private var handle: WebRtcPeerConnection? = null
        lateinit var link: PeerLink
            private set

        val observer = object : PeerConnection.Observer {
            // currentDirection settling is driven by WebRtcPeerConnection's
            // `onDescriptionApplied` hook below, which fires right after
            // setRemoteDescription and, on the answering side, after our own
            // setLocalDescription applies the answer - earlier and more
            // precisely than waiting for `stable`, which the answerer's own
            // offer application never reaches until it has answered. See
            // refreshRemoteTracks.
            override fun onSignalingChange(state: PeerConnection.SignalingState?) {
                if (state != null) traceNodeRepair("signalling", state.name)
                if (state == PeerConnection.SignalingState.STABLE) watchSavedRelay()
            }
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
                if (state != null) {
                    if (state in setOf(PeerConnection.IceConnectionState.DISCONNECTED, PeerConnection.IceConnectionState.FAILED, PeerConnection.IceConnectionState.CLOSED)) {
                        videoDelivery?.onConnectionState("disconnected", 0L)
                    }
                    updateConnectionState(state.name.lowercase())
                }
            }
            /**
             * The transport's own verdict, which used to be recorded and
             * otherwise ignored.
             *
             * It is one of the ladder's two inputs: a connection that says it
             * is `disconnected` for six seconds has told us something the
             * statistics would take longer to, and `connected` restarts every
             * grace, because nothing was ever going to arrive before it.
             */
            override fun onConnectionChange(state: PeerConnection.PeerConnectionState?) {
                if (closed || state == null) return
                val name = state.name.lowercase()
                connected = name == "connected"
                traceNodeRepair("transport", state.name)
                updateConnectionState(name)
                engineScope.launch(MediaDispatcher) {
                    gathering?.connectionState(name == "connected")
                    if (name == "failed") gathering?.transportFailed()
                }
                if (name == "connected") {
                    everConnected = true; recoveryRequested = false
                    if (links.isCurrent(device, this@ManagedLink)) {
                        savedRelayFallback?.clearStalled(device)
                        engineScope.launch(MediaDispatcher) {
                            if (links.isCurrent(device, this@ManagedLink)) {
                                refreshRemoteTracksNow()
                                retiring.connected(device, this@ManagedLink)
                            }
                        }
                    }
                } else if (name in setOf("disconnected", "failed") && everConnected && !recoveryRequested &&
                    nodeLease != null && links.isCurrent(device, this@ManagedLink)) {
                    recoveryRequested = true
                    askNodeRecovery(name)
                }
                if (profileTwo) health.onConnectionState(name, System.currentTimeMillis())
                else videoDelivery?.onConnectionState(name, android.os.SystemClock.elapsedRealtime())
            }
            override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
            /**
             * Ends a description's wait for candidates early; see
             * [CANDIDATE_GATHER_MS]. With continual gathering libwebrtc never
             * reports COMPLETE, so today the window simply runs out, but a
             * connection built without it gets the early end for free. On
             * the signalling thread: no engine lock, nothing that suspends.
             */
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {
                engineScope.launch(MediaDispatcher) {
                    when (state) {
                        PeerConnection.IceGatheringState.GATHERING -> gathering?.gatheringStarted()
                        PeerConnection.IceGatheringState.COMPLETE -> gathering?.gatheringComplete()
                        else -> Unit
                    }
                }
                if (state == PeerConnection.IceGatheringState.COMPLETE && this@ManagedLink::link.isInitialized) {
                    link.onIceGatheringComplete()
                }
            }
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) = Unit
            override fun onAddStream(stream: MediaStream?) = Unit
            override fun onRemoveStream(stream: MediaStream?) = Unit
            override fun onDataChannel(channel: org.webrtc.DataChannel?) = Unit

            override fun onIceCandidate(candidate: IceCandidate?) {
                val value = candidate ?: return
                engineScope.launch(MediaDispatcher) {
                    if (Regex("(?:^|\\s)typ relay(?:\\s|$)").containsMatchIn(value.sdp)) gathering?.relayCandidate()
                    link.onLocalCandidate(IceCandidateData(value.sdp, value.sdpMid, value.sdpMLineIndex))
                }
            }

            override fun onIceCandidateError(event: org.webrtc.IceCandidateErrorEvent?) {
                event?.let { engineScope.launch(MediaDispatcher) { gathering?.error(it.errorCode) } }
            }

            override fun onRenegotiationNeeded() {
                scope.launch {
                    try { link.onNegotiationNeeded() }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { updateConnectionState("failed") }
                }
            }

            // Only feeds `received` - the disposal-safe store `refreshRemoteTracks`
            // reads from, see its own doc - never writes `_remoteTracks`
            // directly, so every write goes through the one place that also
            // knows mid and currentDirection.
            override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {
                if (closed) return
                val track = receiver?.track() ?: return
                received[track.id()] = track
                refreshRemoteTracks()
            }

            override fun onRemoveTrack(receiver: RtpReceiver?) {
                if (closed) return
                val id = receiver?.track()?.id() ?: return
                received.remove(id)
                refreshRemoteTracks()
            }

            // Unified Plan delivers the receiver here. Do not rely on the
            // older onAddTrack callback also firing: refreshRemoteTracks reads
            // the separately owned objects in `received`, because a fresh
            // getTransceivers() snapshot disposes its previous Java wrappers.
            override fun onTrack(transceiver: RtpTransceiver?) {
                if (closed) return
                transceiver?.receiver?.track()?.let { received[it.id()] = it }
                refreshRemoteTracks()
            }
        }

        private var recordingEnabled = true

        fun attach(connection: PeerConnection) {
            this.connection = connection
            // Reserved send slots can start Android's recorder during negotiation.
            // Decide before creating the slots, including for audible listeners.
            syncRecording()
            val handle = WebRtcPeerConnection(
                connection,
                ::refreshRemoteTracks,
                // Profile 1 adds and removes senders on the connection
                // directly, so this map is the only thing that can say
                // whether a repeated offer would be answered the same way.
                localMedia = { runCatching { senders.keys.toSet() }.getOrNull() },
                cameraBitrate = { rung.maxBitrateBps },
                speechCamera = { effectiveCamera() },
            )
            handle.fleetwing = cipher
            this.handle = handle
            link = PeerLink(
                localDevice = session.identity.devicePubkey,
                remoteDevice = device,
                connection = handle,
                roomId = session.room.roomId,
                send = { envelope ->
                    if (!closed && currentBinding()) {
                        sendEnvelope(if (cipher == null) envelope else envelope.copy(
                            fleetwing = cipher.binding,
                            fleetwingGrant = if (envelope.type in listOf("offer", "answer")) cipher.grant() else null,
                        ))
                    }
                },
                acceptFleetwingGrant = cipher?.let { it::accept },
                wantsCamera = { device !in offPageCameras },
                onCameraView = { visible ->
                    val hidden = !visible
                    if (!closed && cameraOffPage != hidden) {
                        cameraOffPage = hidden
                        applyCameraPolicy()
                    }
                },
                callProfile = if (profileTwo) CALL_PROFILE_2 else 1,
                scope = engineScope,
                onRebuild = { generation, open -> rebuildLink(device, generation, open, expected = this@ManagedLink) },
                onDowngrade = {
                    // The far end reloaded into a build that does not speak
                    // this profile. Everything from here would be addressed to
                    // a connection it no longer has, so the pair starts again
                    // as profile 1 - which its roster entry will now say, and
                    // which is the path every client before this work speaks.
                    if (cipher == null) reopenAsProfileOne(device)
                },
                onHealthSignal = { rx ->
                    healthReports++
                    val expected = if (effectiveCamera().paused) rx - Roles.CAMERA else rx
                    carry(health.onHealth(expected, System.currentTimeMillis()))
                },
                onRemoteRestart = { offer, candidates -> replaceForRemoteSession(device, this@ManagedLink, offer, candidates) },
                nextOfferSequence = { legacyOffers.computeIfAbsent(device) { java.util.concurrent.atomic.AtomicLong() }.incrementAndGet() },
                onLegacyRollback = videoDelivery?.let { watch -> { watch.arm(); refreshRemoteTracks() } },
            )
            // Initially the polite side waits for an offer. After a route or
            // credential repair either endpoint must be able to open the next
            // generation. Answering an adopted generation still starts empty;
            // simultaneous explicit repairs use the tested glare rules.
            if (profileTwo && opensLocalGeneration(generation, openGeneration, link.polite)) {
                scope.launch {
                    try {
                        link.openSlots(
                            tracks = tracksFor(device).map { it.slot() },
                            // The ladder already chose the number; only a
                            // first open has none to carry.
                            gen = generation,
                        )
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { updateConnectionState("failed") }
                }
            }
        }

        /**
         * Publish state only while this is still the device's current link.
         * Native WebRTC callbacks can arrive after close/rebuild; without the
         * identity check an old callback can overwrite the new link's state.
         *
         * Never under the engine lock. This runs on libwebrtc's signalling
         * thread, and closing a connection waits for that thread: taking the
         * lock here while the engine held it through a close was the deadlock
         * behind every freeze on 0.6.9.
         */
        private fun updateConnectionState(state: String) {
            if (!closed && callActive && links.isCurrent(device, this)) {
                _connections.update { it + (device to state) }
            }
        }

        suspend fun updateCameraView() {
            if (!closed && profileTwo && ::link.isInitialized && links.isCurrent(device, this)) {
                try {
                    link.updateCameraView()
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // A replacement link will send the current page in its description.
                    Log.w("KithMootMedia", "Could not update the camera view")
                }
            }
        }

        /**
         * One sample of this pair's health, and whatever it decided.
         *
         * A slot nobody is sending on is not a slot that has failed, so the
         * roster's adverts say which of the four are expected to carry
         * anything.
         */
        suspend fun sampleHealth() {
            if (closed || !::link.isInitialized || !callActive || !links.isCurrent(device, this)) return
            if (!profileTwo) {
                val state = _connections.value[device] ?: return
                when (legacyRecovery.sample(state, android.os.SystemClock.elapsedRealtime())) {
                    LegacyTransportRecovery.Action.RESTART_ICE -> if (nodeLease != null) askNodeRecovery("legacy restart")
                        else link.restartIce()
                    LegacyTransportRecovery.Action.REBUILD -> if (nodeLease != null) askNodeRecovery("legacy rebuild")
                        else rebuildLink(device, gen = 1, open = true)
                    null -> sampleLegacyVideoDelivery(state)
                }
                return
            }
            val slots = link.slotMap ?: return
            val live = session.participants.value
                .asSequence()
                .flatMap { it.tracks.asSequence() }
                .filter { it.device == device }
                .map { it.role }
                .toSet()
            val progress = runCatching { link.stats() }.getOrDefault(emptyList())
            if (closed || !links.isCurrent(device, this)) return
            val actions = health.sample(
                System.currentTimeMillis(), slots, live, progress,
                openingNodeConnection = nodeLease != null && !everConnected,
                receivingCamera = link.receivingCamera,
                sendingCamera = !effectiveCamera().paused,
            )
            carry(actions)
        }

        private suspend fun sampleLegacyVideoDelivery(initialState: String) {
            val watch = videoDelivery ?: return
            val sinks = videoDeliverySinks ?: return
            // Remove counters through the usual binding refresh. A concurrent
            // rollback may already have armed the next watch by then.
            if (!watch.isArmed) {
                if (sinks.hasTracks) refreshRemoteTracks()
                return
            }
            if (!connected || !isConnectedState(initialState)) { watch.onConnectionState("disconnected", 0L); return }
            if (!sinks.hasTracks) { watch.sample(android.os.SystemClock.elapsedRealtime(), true, emptyList(), emptyMap()); return }
            val decodedByMid = withTimeoutOrNull(1_500L) { inboundVideoFramesDecoded() }.orEmpty()
            if (closed || !callActive || !links.isCurrent(device, this)) return
            if (!connected || !isConnectedState(_connections.value[device])) { watch.onConnectionState("disconnected", 0L); return }
            val adverts = session.participants.value.asSequence().flatMap { it.tracks.asSequence() }.filter { it.device == device }.toList()
            val active = resolveActiveLegacyVideoTracks(device, sinks.snapshot(), adverts) { track ->
                runCatching { track.state() == MediaStreamTrack.State.LIVE && track.enabled() && track.shouldReceive() }.getOrDefault(false)
            }
            val now = android.os.SystemClock.elapsedRealtime()
            val fault = watch.sample(now, connected = true, activeTracks = active, decodedByMid = decodedByMid)
            if (!watch.isArmed && sinks.hasTracks) refreshRemoteTracks()
            if (fault != null) repairLegacyVideoDelivery(fault, now)
        }

        private fun repairLegacyVideoDelivery(fault: LegacyVideoDeliveryFault, now: Long) {
            val watch = videoDelivery ?: return
            val eligible = !profileTwo && cipher == null && forwarded == null && !session.forwardsCalls &&
                callActive && !closed && links.isCurrent(device, this) && currentBinding() && connected && isConnectedState(_connections.value[device])
            var rebuilt: ManagedLink? = null
            val action = executeLegacyVideoRepair(
                fault, now, watch, eligible = eligible, canOffer = tracksFor(device).isNotEmpty(),
                nodeManaged = nodeLease != null, nodeReady = nodeLease?.permitted() == true && onNodeRecovery != null && !recoveryRequested,
                askNodeRecovery = { askNodeRecovery("legacy video delivery") },
                rebuildLegacy = {
                    rebuildLink(device, gen = 1, open = true, expected = this, stillNeeded = {
                        !closed && connected && isConnectedState(_connections.value[device]) && links.isCurrent(device, this) && tracksFor(device).isNotEmpty()
                    })?.also { rebuilt = it } != null
                },
                logRepair = { path, repairs ->
                    Log.i("KithMootMedia", "legacy video delivery repair role=${fault.role} mid=${fault.mid} decodedDelta=${fault.decodedDelta} delivered=${fault.deliveredFrames} stalledMs=${fault.stalledMs} path=$path repairs=$repairs")
                },
            )
            if (action == LegacyVideoRepairAction.LEGACY_REBUILD) rebuilt?.armPostRepairVideoDelivery()
        }

        private suspend fun inboundVideoFramesDecoded(): Map<String, Long>? = suspendCancellableCoroutine { continuation ->
            val started = synchronized(statsLock) {
                val pc = connection
                !closed && pc != null && runCatching {
                    pc.getStats { report ->
                        val decoded = if (closed) null else runCatching {
                            inboundVideoFramesDecoded(report.statsMap.values.asSequence().map { StatsEntry(it.type, it.members) })
                        }.getOrNull()
                        if (continuation.isActive) continuation.resume(decoded)
                    }
                }.isSuccess
            }
            if (!started && continuation.isActive) continuation.resume(null)
        }

        // An operator may enable this tag on a disposable device to correlate a
        // repair with the native offer and transport states of that same link.
        // The local link number lasts only for this object in this process.
        private fun traceNodeRepair(event: String, value: String) {
            if (nodeLease != null && Log.isLoggable("KithMootRepair", Log.DEBUG)) {
                Log.d("KithMootRepair", "link=${System.identityHashCode(this)} $event=$value")
            }
        }

        /** Ask the node call for a fresh lease and a rebuild, and say why. */
        private fun askNodeRecovery(reason: String) {
            nodeRecoveryAsked = true
            traceNodeRepair("reason", reason)
            Log.i("KithMootMedia", "node recovery asked peer=${device.take(8)} reason=$reason")
            onNodeRecovery?.invoke(device)
        }

        private fun askNodeHealthRecovery(reason: String) {
            if (recoveryRequested) return
            if (!everConnected) gathering?.connectionTimedOut(handle?.hasNegotiatedDescriptions() == true)
            if (!recoveryRequested) askNodeRecovery(reason)
        }

        /** Carry out what the ladder decided. */
        private suspend fun carry(actions: List<HealthAction>) {
            for (action in actions) {
                if (closed || !links.isCurrent(device, this)) return
                when (action) {
                    // One dead slot on a transport that is plainly fine. The
                    // far end puts the track back; every other slot on this
                    // connection carries on undisturbed.
                    is HealthAction.ReportDead -> link.reportHealth(action.roles.associateWith { "dead" })
                    is HealthAction.RefreshSlot -> if (link.refreshSlot(action.role)) tracksRestored++
                    HealthAction.RestartIce -> {
                        if (nodeLease != null) askNodeHealthRecovery("health restart")
                        else {
                            Log.i("KithMootMedia", "health restart peer=${device.take(8)} gen=${link.generation}")
                            link.restartIce()
                        }
                    }
                    HealthAction.Rebuild -> if (nodeLease != null) askNodeHealthRecovery("health rebuild")
                        else rebuildLink(device, nextGeneration(link.generation, link.lastRemoteGeneration), open = true, expected = this)
                }
            }
        }

        /**
         * The loudest microphone this device is sending us, on libwebrtc's
         * peak-based scale, and this device's own microphone as the send
         * side measures it; null when there is no connection. A screen
         * share's own sound is left out of the first: a video playing on
         * somebody's laptop is not them speaking. It is in the third, which is
         * everything this device plays: what its loudspeaker can echo.
         */
        suspend fun speechLevel(includeSenders: Boolean): SpeechReading? = suspendCancellableCoroutine { continuation ->
            val started = synchronized(statsLock) {
                val pc = connection
                !closed && pc != null && runCatching {
                    val requestedAt = android.os.SystemClock.elapsedRealtime()
                    pc.getStats { report ->
                        val reading = runCatching {
                            if (!closed && continuation.isActive) incomingAudio.update(requestedAt,
                                report.statsMap.values.asSequence().map { CallRouteStat(it.id, it.type, it.members) })
                            if (!metersVisible()) {
                                // The first visible level should not average speech over time away.
                                audioLevels.clear()
                                return@runCatching null
                            }
                            val (speech, playing) = incomingLevelsFrom(report)
                            val outgoing = if (includeSenders) report.statsMap.values.map { stat ->
                                SpeechStat(stat.id, stat.type, stat.timestampUs.toLong() / 1000, stat.members)
                            } else null
                            SpeechReading(speech, localLevelFrom(report), playing, outgoing)
                        }.getOrNull()
                        if (continuation.isActive) continuation.resume(reading)
                    }
                }.isSuccess
            }
            if (!started && continuation.isActive) continuation.resume(null)
        }

        suspend fun connectionDetails(): CallConnection? = suspendCancellableCoroutine { continuation ->
            val started = synchronized(statsLock) {
                val pc = connection
                !closed && pc != null && runCatching {
                    pc.getStats { report ->
                        val details = if (closed) null else observedCallConnection(_connections.value[device] ?: "connecting",
                            report.statsMap.values.map { CallRouteStat(it.id, it.type, it.members) })
                        if (continuation.isActive) continuation.resume(details)
                    }
                }.isSuccess
            }
            if (!started && continuation.isActive) continuation.resume(null)
        }

        /**
         * This device's loudest speech, and the loudest of everything it plays
         * here, screen-share sound included: the loudspeaker echoes both.
         * Each entry is read once, because a read moves its energy baseline.
         */
        private fun incomingLevelsFrom(report: org.webrtc.RTCStatsReport): Pair<Double?, Double?> {
            if (closed) return null to null
            val remote = _remoteTracks.value.filter { it.device == device }
            val adverts = session.participants.value.asSequence()
                .flatMap { it.tracks.asSequence() }
                .filter { it.device == device }
                .associate { it.trackId to it.role }
            var loudest: Double? = null
            var playing: Double? = null
            for (stats in report.statsMap.values) {
                if (stats.type != "inbound-rtp") continue
                val members = stats.members
                if ((members["kind"] ?: members["mediaType"]) != "audio") continue
                val mid = members["mid"] as? String
                val bound = remote.firstOrNull { mid != null && it.mid == mid }
                val advertised = bound?.trackId ?: members["trackIdentifier"] as? String
                val role = bound?.role ?: advertised?.let { adverts[it] }
                    ?: advertised?.takeIf { it.startsWith("${Roles.SCREEN_AUDIO}-") }?.let { Roles.SCREEN_AUDIO }
                val level = audioLevels.read(stats.id, stats.members) ?: continue
                playing = maxOf(playing ?: 0.0, level)
                if (role == Roles.SCREEN_AUDIO) continue
                loudest = maxOf(loudest ?: 0.0, level)
            }
            return loudest to playing
        }

        /**
         * This device's microphone as the send side measures it, which is
         * after the echo canceller has taken the loudspeaker out. Null until
         * a connection has a send stream to report on.
         */
        private fun localLevelFrom(report: org.webrtc.RTCStatsReport): Double? {
            if (closed) return null
            var loudest: Double? = null
            for (stats in report.statsMap.values) {
                if (stats.type != "media-source" || (stats.members["kind"] ?: stats.members["mediaType"]) != "audio") continue
                val level = audioLevels.read(stats.id, stats.members) ?: continue
                loudest = maxOf(loudest ?: 0.0, level)
            }
            return loudest
        }

        fun reportMediaProgress() {
            val acceptedFrames = cipher?.counters(false)
            synchronized(statsLock) {
                if (closed) return
                connection?.getStats { report ->
                    if (closed) return@getStats
                    val relevant = report.statsMap.values
                        .filter { it.type == "inbound-rtp" || it.type == "outbound-rtp" }
                        .map { StatsEntry(it.type, it.members) }
                    samples = samples.takeLast(1) + callSample(System.currentTimeMillis(), relevant, acceptedFrames)
                    val summary = summariseMediaProgress(relevant)
                    // No SDP, network addresses, credentials or message contents.
                    val videos = _remoteTracks.value.count { it.device == device && it.track is VideoTrack }
                    Log.i("KithMootMedia", "peer=${device.take(8)} state=${_connections.value[device]} videoTracks=$videos $summary")
                }
            }
        }

        /**
         * Rebuilds this device's entries in [_remoteTracks] from the
         * connection's negotiated transceivers, resolved through
         * [remoteTracksFor].
         *
         * Two fixes to the same root problem (H5, call reliability spec
         * section 4) layered together here: [remoteTracksFor] recovers each
         * transceiver's sender-advertised track id by parsing the negotiated
         * SDP - a receiver's own `track.id()` can differ from the far end's
         * once libwebrtc reuses a receiver across a renegotiation - and reads
         * the actual [MediaStreamTrack] out of [received] rather than off a
         * fresh `connection.transceivers` snapshot, because `getTransceivers()`
         * disposes the Java wrapper objects a previous call returned. On top
         * of that, mid and `currentDirection`: a transceiver that is not
         * actually receiving is the stale-muted-receiver shape H5 describes -
         * the far end has moved this slot on and the transceiver already
         * says so, even though the receiver and its track linger.
         */
        private fun refreshRemoteTracks() {
            if (closed) return
            // onTrack/onAddTrack run on libwebrtc's signalling thread. Reading
            // transceivers waits for that thread, so its callbacks must never
            // wait for the peer monitor held by a JNI caller.
            dispatchPeerCallback(engineScope) { refreshRemoteTracksNow() }
        }

        private fun refreshRemoteTracksNow() {
            if (closed) return
            val pc = connection ?: return
            synchronized(pc) {
                if (closed) return
                val current = links.isCurrent(device, this)
                if (!current && (!retiring.owns(device, this) || _connections.value[device] == "connected")) return
                if (current && retiring.snapshot().any { it.first == device } && _connections.value[device] != "connected") return
                val slotMap = if (profileTwo && ::link.isInitialized) link.slotMap else null
                val bindings = remoteTracksFor(device, pc, received.values.toList(), slotMap)
                activity.setTracks(bindings.filter { it.receiving }.mapNotNull { it.track as? AudioTrack })
                videoDeliverySinks?.sync(
                    if (videoDelivery?.isArmed != true) emptyList()
                    else bindings.mapNotNull { binding ->
                        val video = binding.track as? VideoTrack ?: return@mapNotNull null
                        val mid = binding.mid?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                        if (!binding.receiving) return@mapNotNull null
                        VideoDeliveryTrack(mid = mid, trackId = binding.trackId, track = video)
                    },
                )
                _remoteTracks.update { current -> current.filterNot { it.device == device } + bindings }
                val aliases = bindings.count { it.trackId != it.track.id() }
                val videos = bindings.count { it.track is VideoTrack }
                Log.i("KithMootMedia", "peer=${device.take(8)} negotiatedTracks=${bindings.size} receiverAliases=$aliases videoTracks=$videos")
            }
        }

        fun addLocalTrack(track: LocalTrack) {
            val connection = connection ?: return
            if (senders.containsKey(track.trackId)) return
            // A single stream id for everything this device sends, so a receiver
            // can tell one device's tracks from another's even before the roster
            // catches up.
            runCatching { connection.addTrack(track.track, listOf(STREAM_ID)) }
                .getOrNull()
                ?.let { sender ->
                    senders[track.trackId] = sender
                    if (track.role == Roles.CAMERA) handle?.capLegacyCamera(sender, rung.maxBitrateBps)
                }
        }

        /**
         * Bound what this pair's camera sender may spend; see [VideoLadder].
         *
         * A profile-1 pair's senders are the ones `addLocalTrack` kept; a
         * profile-2 pair's live in its slots, which the handle reads.
         */
        fun capCamera(maxBitrateBps: Int): Boolean {
            if (closed) return false
            val peer = handle ?: return false
            if (profileTwo) return peer.capCameraSenders(maxBitrateBps)
            val cameras = senders.filterKeys(::isCameraTrackId)
            return cameras.isNotEmpty() && cameras.values.all { peer.capLegacyCamera(it, maxBitrateBps) }
        }

        // The policy may survive a mute. Never retain a disposed link through it.
        val speechGeneration = Any()
        @Volatile private var speechCamera = SpeechCamera()
        @Volatile private var cameraOffPage = false
        private fun effectiveCamera(): SpeechCamera = if (cameraOffPage) SpeechCamera(paused = true) else speechCamera
        @Volatile var pendingCameraChange = false
            private set

        fun setSpeechCamera(camera: SpeechCamera): Boolean {
            if (speechCamera == camera && !pendingCameraChange) return true
            speechCamera = camera
            return applyCameraPolicy()
        }

        private fun applyCameraPolicy(): Boolean {
            // A camera published later takes the latest policy when bound.
            pendingCameraChange = !capCamera(rung.maxBitrateBps) && localMedia.localCameraTrack != null
            return !pendingCameraChange
        }

        fun syncRecording() {
            // A queued track update can outlive the call that sent it. Only a
            // current mic or an explicit audio share may start capture here.
            if (!callActive) return
            // Playback alone needs no input. A muted mic still owns its
            // track and an explicit app-audio share uses the same input path.
            val capture = tracksFor(device).any { it.microphoneOn || it.role == Roles.SCREEN_AUDIO }
            if (capture == recordingEnabled) return
            synchronized(statsLock) {
                if (closed) return
                val peer = connection ?: return
                peer.setAudioRecording(capture)
                recordingEnabled = capture
            }
        }

        /**
         * Publish this set of tracks to this peer.
         *
         * On a profile-2 pair every change is a `setTrack` into a slot that
         * already exists: a camera toggle, a share, a microphone pipeline swap
         * and an audience narrowing are all the same act, and none of them
         * renegotiates, so none of them has an answer that can be lost (D1).
         *
         * On a profile-1 pair it is the add-and-remove path exactly as it has
         * always been, because that is what every far end from before this work
         * speaks - including every Android build so far.
         */
        fun syncLocalTracks(tracks: List<LocalTrack>) {
            syncRecording()
            if (profileTwo) {
                if (!::link.isInitialized) return
                engineScope.launch { runCatching { link.applyTracks(tracks.map { it.slot() }) } }
                return
            }
            val wanted = tracks.associateBy { it.trackId }
            for (track in tracks) addLocalTrack(track)
            for (id in senders.keys.toList() - wanted.keys) {
                senders.remove(id)?.let { sender -> runCatching { connection?.removeTrack(sender) } }
            }
        }

        fun currentBinding(): Boolean {
            val current = bindings()
            return device in current && current[device] == cipher?.binding
        }

        suspend fun onRemoteSignal(body: SignalEnvelope) {
            if (closed || !currentBinding() || body.fleetwing != cipher?.binding) return
            signalsStarted++
            link.onRemoteSignal(body)
            signalsCompleted++
        }

        fun close() {
            synchronized(statsLock) { if (closed) return; closed = true }
            cipher?.close()
            rotation?.cancel(); loginMove?.cancel(); fallbackWatch.getAndSet(null)?.cancel()
            activity.close()
            videoDeliverySinks?.close()
            videoDelivery?.clear()
            gathering?.close()
            senders.clear()
            received.close()
            try {
                if (::link.isInitialized) link.close() else connection?.let { it.dispose() }
            } finally {
                connection = null
                synchronized(microphoneCaptureLock) { nativeMicrophoneOwners.remove(this) }
            }
        }
    }

}

/**
 * The one stream id everything this device sends belongs to, whether it went
 * on with `addTrack` or into a fixed slot.
 *
 * A receiver can tell one device's media from another's by it, even before the
 * roster catches up.
 */
internal const val STREAM_ID: String = "kithmoot"

/**
 * How often a profile-2 pair's statistics are read.
 *
 * Two seconds is the spec's, and it is the sampling interval every threshold in
 * section 3.4 is expressed against: a six second silence is three samples, not
 * a stopwatch.
 */
internal const val HEALTH_SAMPLE_MS: Long = 2_000

/**
 * How often who-is-speaking is read: five times a second. Fast enough that a
 * cue arrives with the first word, slow enough that a statistics report per
 * connection is not a cost anybody notices.
 */
internal const val SPEAKING_SAMPLE_MS: Long = 200

/** What one statistics read says about speech: other devices' sound, and our own microphone after echo cancellation. */
internal data class SpeechReading(val remote: Double?, val local: Double?, val playing: Double? = null,
    val stats: List<SpeechStat>? = null)

/** Dispatcher the engine's own work runs on. WebRTC callbacks arrive on their own threads. */
internal val MediaDispatcher = Dispatchers.Default

/** Convenience for the audio path: mute without tearing the track down. */
fun AudioTrack.mute(muted: Boolean) {
    setEnabled(!muted)
}

/** Convenience for the video path: pause without tearing the capturer down. */
fun VideoTrack.pause(paused: Boolean) {
    setEnabled(!paused)
}
