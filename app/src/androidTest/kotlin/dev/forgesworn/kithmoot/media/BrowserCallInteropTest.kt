package dev.forgesworn.kithmoot.media

import android.annotation.SuppressLint
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.SystemClock
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import dev.forgesworn.kithmoot.MainActivity
import dev.forgesworn.kithmoot.media.recording.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.webrtc.*
import org.webrtc.audio.JavaAudioDeviceModule
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Real native RTP and the actual PWA Peer inside Chromium, on a disposable emulator only. */
class BrowserCallInteropTest {
    private enum class VideoCase { BROWSER_REOFFER, UNSIGNALLED }
    private enum class ScreenProtection { REDACTION, COMPOSITION }

    private enum class BrowserPeer(val argument: String, val script: String, val source: String) {
        RELEASED("released", "browser-peer-current.js", "source-current.json"),
        LEGACY("legacy", "browser-peer.js", "source.json"),
    }

    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)
    @Test fun browserAndNativeExchangeMediaWithNativePolite() = exchange(true)
    @Test fun browserAndNativeExchangeMediaWithNativeImpolite() = exchange(false)
    @Test fun audioActivitySurvivesMutedPlayback() = exchange(true, activityProbe = true)

    @Test fun browserAndNativeExchangeMediaThroughTurn() = exchange(true, true)

    @Test fun nativeRecordingExportsBothSidesOfTheBrowserCall() = exchange(true, captureAudio = true)
    @Test fun nativeVideoRecordingExportsBothSidesOfTheBrowserCall() = exchange(true, captureAudio = true, captureVideo = true)
    @Test fun browserDecodesTheMaskedNativeMicrophone() =
        exchange(true, browserPeer = BrowserPeer.RELEASED, maskVoice = true)

    @Test fun browserDecodesOnlyTheApprovedScreenRegions() =
        exchange(true, browserPeer = BrowserPeer.RELEASED, screenProtection = ScreenProtection.REDACTION)

    @Test fun browserDecodesOnlyTheComposedScreenAreas() =
        exchange(true, browserPeer = BrowserPeer.RELEASED, screenProtection = ScreenProtection.COMPOSITION)

    @Test fun nativeVideoContinuesAfterBrowserReoffer() = exchange(true, videoCase = VideoCase.BROWSER_REOFFER)
    @Test fun nativeReceivesVideoWithoutSdpSsrc() = exchange(true, videoCase = VideoCase.UNSIGNALLED)

    /** Opt-in, emulator-only endurance check; ordinary CI keeps its short exchanges. */
    @Test fun browserAndNativeSustainMediaAcrossRecovery() {
        val arguments = InstrumentationRegistry.getArguments()
        val seconds = arguments.getString("callSoakSeconds")?.toIntOrNull()
        org.junit.Assume.assumeTrue("Set callSoakSeconds for an explicit endurance run", seconds != null)
        val duration = requireNotNull(seconds)
        require(duration in 60..2700) { "callSoakSeconds must be between 60 and 2700" }
        val peerName = arguments.getString("callSoakBrowserPeer") ?: BrowserPeer.RELEASED.argument
        val browserPeer = requireNotNull(BrowserPeer.entries.find { it.argument == peerName }) {
            "callSoakBrowserPeer must be released or legacy"
        }
        exchange(true, soakSeconds = duration, browserPeer = browserPeer)
    }

    /**
     * Bug 2 regression (call-media-2026-09-26 handover, section "Bug 2"): a
     * transceiver's `currentDirection` only settles once an answer is
     * applied. Native here never offers - it only answers the browser's
     * offers - so every remote track it sees only ever settles through
     * [WebRtcPeerConnection.setLocalDescription] applying our own answer,
     * never through [WebRtcPeerConnection.setRemoteDescription]. Without the
     * fix, the `onDescriptionApplied` hook never fires for that answer, so
     * the engine's published remote-track bindings (what `RoomViewModel` and
     * `RemoteTiles.kt` actually see) are stuck at whatever `receiving` was
     * when the offer's own `setRemoteDescription` last ran - `false`.
     *
     * This does not re-read `remoteTracksFor` itself to check the outcome -
     * that call always reads `currentDirection` fresh off the transceiver and
     * so would pass with or without the fix, proving nothing. Instead it
     * gives [WebRtcPeerConnection] an `onDescriptionApplied` hook that snapshots
     * `remoteTracksFor` at the moment the hook fires - the same event and the
     * same data `WebRtcEngine.refreshRemoteTracks` publishes to the rest of
     * the app - and asserts on that stored snapshot, taken immediately after
     * each answer and never refreshed afterwards. Without the fix the hook
     * simply never runs a second time, so the snapshot is never replaced with
     * one where `receiving` is true.
     *
     * Covers both shapes from the note: (a) the browser's first offer, with
     * its camera already attached, and (b) the browser removing and
     * re-adding its camera (`changeCamera`), a second far-end offer on the
     * same connection.
     */
    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    @Test fun nativeMarksBrowserTracksReceivingAfterAnsweringOnly() {
        assertTrue(android.os.Build.HARDWARE in setOf("ranchu", "goldfish"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val failure = AtomicReference<String?>(null)
        val nativeVideo = AtomicInteger()
        val expectedCamera = AtomicReference("")
        val incoming = Channel<JsonObject>(Channel.UNLIMITED)
        lateinit var view: WebView
        lateinit var link: PeerLink
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context).createInitializationOptions())
        val egl = EglBase.create()
        val factory = PeerConnectionFactory.builder().setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext)).createPeerConnectionFactory()
        val configuration = PeerConnection.RTCConfiguration(emptyList()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
            enableImplicitRollback = false
        }
        val received = java.util.concurrent.ConcurrentHashMap<String, MediaStreamTrack>()
        var monitoredVideo: VideoTrack? = null
        val videoSink = VideoSink { nativeVideo.incrementAndGet() }
        // "22"..repeat(32): the browser's device id, matching `begin(true, ...)` below.
        val remoteDeviceId = "22".repeat(32)
        val observer = object : PeerConnection.Observer {
            override fun onSignalingChange(state: PeerConnection.SignalingState?) = Unit
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) = Unit
            override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) = Unit
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) = Unit
            override fun onAddStream(stream: MediaStream?) = Unit
            override fun onRemoveStream(stream: MediaStream?) = Unit
            override fun onDataChannel(channel: DataChannel?) = Unit
            override fun onIceCandidate(candidate: IceCandidate?) {
                candidate ?: return
                scope.launch { link.onLocalCandidate(IceCandidateData(candidate.sdp, candidate.sdpMid, candidate.sdpMLineIndex)) }
            }
            // Native adds no local media and never calls onNegotiationNeeded,
            // so nothing here should ever ask to renegotiate; if libwebrtc
            // still fires this it is not this connection's business to act on.
            override fun onRenegotiationNeeded() = Unit
            override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) { receiver?.track()?.let { received[it.id()] = it } }
            override fun onTrack(transceiver: RtpTransceiver?) { transceiver?.receiver?.track()?.let { received[it.id()] = it } }
        }
        val pc = requireNotNull(factory.createPeerConnection(configuration, observer))
        // What the engine would have published to the rest of the app the
        // last time `onDescriptionApplied` fired - never re-read afterwards.
        // This is the only thing the assertions below look at.
        var lastPublished: List<RemoteTrack> = emptyList()
        link = PeerLink(
            // "11"..repeat(32): native's own device id, matching `begin(true, ...)` below.
            localDevice = "11".repeat(32),
            remoteDevice = remoteDeviceId,
            connection = WebRtcPeerConnection(
                pc,
                onDescriptionApplied = { lastPublished = remoteTracksFor(remoteDeviceId, pc, received.values.toList()) },
            ),
            roomId = "33".repeat(32),
            send = { signal ->
                val body = buildJsonObject { put("type", signal.type); put("roomId", signal.roomId); signal.sdp?.let { put("sdp", it) }; signal.candidate?.let { put("candidate", it) }; signal.seq?.let { put("seq", it) }; signal.re?.let { put("re", it) } }
                withContext(Dispatchers.Main) { view.evaluateJavascript("window.receive($body)", null) }
            },
        )
        scope.launch {
            for (body in incoming) runCatching {
                link.onRemoteSignal(SignalEnvelope("", body.getValue("type").jsonPrimitive.content,
                    body.getValue("roomId").jsonPrimitive.content,
                    sdp = body["sdp"]?.jsonPrimitive?.content,
                    candidate = body["candidate"]?.jsonPrimitive?.content,
                    seq = body["seq"]?.jsonPrimitive?.longOrNull,
                    re = body["re"]?.jsonPrimitive?.longOrNull))
            }.onFailure { failure.set(it.toString()) }
        }
        // Frame-counting plumbing only, unrelated to the regression check
        // below: `remoteTracksFor` is used here purely to pick the mid whose
        // receiver track is currently live, exactly as bindReceivedVideo does
        // in `exchange()`, so the test can tell when the browser's camera is
        // actually decoding. Nothing here is asserted on.
        fun bindReceivedVideo() {
            val track = remoteTracksFor(remoteDeviceId, pc, received.values.toList()).firstOrNull { it.track is VideoTrack }?.track as? VideoTrack
            if (track === monitoredVideo) return
            monitoredVideo?.removeSink(videoSink)
            monitoredVideo = track
            track?.addSink(videoSink)
        }
        // The regression check: the engine-published snapshot taken at
        // `onDescriptionApplied` time, run through the same `receiving` flag
        // and the same filter RemoteTiles.kt's `resolveRemoteByRole` applies
        // (~:50) - never a fresh read.
        fun assertCameraReceiving(snapshot: List<RemoteTrack>, afterWhat: String) {
            val camera = snapshot.firstOrNull { it.track is VideoTrack }
            assertNotNull("a published remote camera binding exists $afterWhat", camera)
            assertTrue("published remote camera is marked receiving $afterWhat", camera!!.receiving)
            val resolved = resolveRemoteByRole(
                remote = snapshot,
                device = { it.device },
                trackId = { it.trackId },
                receiving = { it.receiving },
                roleForTrackId = { _, _ -> "camera" },
                valueFor = { it.track },
            )
            assertTrue("the tile filter keeps the published camera binding $afterWhat", resolved.containsKey(roleKey(remoteDeviceId, "camera")))
        }
        val bridge = object {
            @JavascriptInterface fun signal(body: String) { incoming.trySend(Json.parseToJsonElement(body).jsonObject) }
            @JavascriptInterface fun failure(message: String) { failure.set(message) }
            // Native never offers in this test: nothing to do on readiness.
            @JavascriptInterface fun ready() = Unit
            @JavascriptInterface fun camera(id: String) { expectedCamera.set(id) }
            @JavascriptInterface fun stats(video: Int, audio: Int, state: String) = Unit
        }
        try {
            val code = instrumentation.context.assets.open("browser-peer.js").bufferedReader().use { it.readText() }
            activity.scenario.onActivity {
                view = WebView(it); view.settings.javaScriptEnabled = true
                view.settings.mediaPlaybackRequiresUserGesture = false
                view.addJavascriptInterface(bridge, "Native")
                view.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(v: WebView, url: String) { v.evaluateJavascript("window.begin(true, [], false).catch(e=>Native.failure(String(e)))", null) }
                }
                it.setContentView(view)
                view.loadDataWithBaseURL("https://interop.invalid/", "<html><body><script>$code</script></body></html>", "text/html", "UTF-8", null)
            }
            // (a) the browser's first offer, camera already attached; native only answers.
            val firstDeadline = SystemClock.elapsedRealtime() + 30_000
            while (SystemClock.elapsedRealtime() < firstDeadline) {
                failure.get()?.let { fail(it) }
                bindReceivedVideo()
                if (nativeVideo.get() >= 10) break
                SystemClock.sleep(100)
            }
            assertTrue("native decoded the browser's initial camera: ${nativeVideo.get()}", nativeVideo.get() >= 10)
            // Taken right now, before the camera swap below can fire the hook
            // again and mask a stale-but-passing snapshot from round one.
            assertCameraReceiving(lastPublished, "after the initial browser offer")
            // (b) the browser removes and re-adds its camera: a second far-end
            // offer on the same connection, native still only answering.
            val beforeFrames = nativeVideo.get()
            val originalCamera = expectedCamera.get()
            instrumentation.runOnMainSync { view.evaluateJavascript("window.changeCamera().catch(e=>Native.failure(String(e)))", null) }
            val secondDeadline = SystemClock.elapsedRealtime() + 20_000
            while (SystemClock.elapsedRealtime() < secondDeadline) {
                failure.get()?.let { fail(it) }
                bindReceivedVideo()
                if (expectedCamera.get() != originalCamera && nativeVideo.get() > beforeFrames + 30) break
                SystemClock.sleep(100)
            }
            assertNotEquals("browser created a replacement camera", originalCamera, expectedCamera.get())
            assertTrue("native decoded the replacement camera: ${nativeVideo.get()}", nativeVideo.get() > beforeFrames + 30)
            assertCameraReceiving(lastPublished, "after the far-end camera swap")
        } finally {
            instrumentation.runOnMainSync { view.destroy() }
            monitoredVideo?.removeSink(videoSink)
            scope.cancel(); link.close(); factory.dispose(); egl.release()
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private fun exchange(
        nativeLow: Boolean, relayOnly: Boolean = false, captureAudio: Boolean = false,
        captureVideo: Boolean = false, soakSeconds: Int = 0, activityProbe: Boolean = false,
        videoCase: VideoCase? = null,
        browserPeer: BrowserPeer = if (videoCase == null) BrowserPeer.LEGACY else BrowserPeer.RELEASED,
        maskVoice: Boolean = false,
        screenProtection: ScreenProtection? = null,
    ) {
        assertTrue(android.os.Build.HARDWARE in setOf("ranchu", "goldfish"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val assets = instrumentation.context.assets
        val browserSourceSha256 = if (soakSeconds > 0) {
            val metadata = assets.open(browserPeer.source).bufferedReader().use { it.readText() }
            org.json.JSONObject(metadata).getString("sha256").also { actual ->
                require(actual.matches(Regex("[a-f0-9]{64}"))) { "Invalid browser peer source SHA-256" }
                val expected = InstrumentationRegistry.getArguments().getString("callSoakBrowserPeerSha256")
                require(expected == null || actual == expected) { "Browser peer source SHA-256 mismatch for ${browserPeer.argument}" }
            }
        } else null
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, android.Manifest.permission.RECORD_AUDIO)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val failure = AtomicReference<String?>(null)
        val sectionHistory = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val nativeAnswers = AtomicInteger()
        fun rememberSections(side: String, type: String, sdp: String?) {
            if (sdp == null || type !in setOf(SignalType.OFFER, SignalType.ANSWER)) return
            if (side == "native" && type == SignalType.ANSWER) nativeAnswers.incrementAndGet()
            // Synthetic section shape only, with bounded fields and history.
            // Never retain SDP, ICE addresses/passwords, identities or media.
            val sections = sdp.lineSequence().map { it.trim() }.mapNotNull { line ->
                when {
                    line.startsWith("m=") -> line.substringAfter("m=").substringBefore(' ')
                        .takeIf { it in setOf("audio", "video", "application") }
                    line.startsWith("a=mid:") -> "mid=" + line.substringAfter("a=mid:").take(12)
                        .replace(Regex("[^a-zA-Z0-9_-]"), "?")
                    line in setOf("a=sendrecv", "a=sendonly", "a=recvonly", "a=inactive") -> line.substringAfter("a=")
                    else -> null
                }
            }.take(12).toList()
            sectionHistory.add("$side:$type:${sections.joinToString(",")}")
            while (sectionHistory.size > 16) sectionHistory.poll()
        }
        val nativeVideo = AtomicInteger(); val browserVideo = AtomicInteger(); val browserAudio = AtomicInteger()
        val capturedVideo = AtomicInteger(); val nativeVideoPackets = AtomicInteger(); val nativeDecodedVideo = AtomicInteger()
        val nativeEncodedVideo = AtomicInteger(); val nativeSentVideoPackets = AtomicInteger()
        val expectedCamera = AtomicReference(""); val receivedCamera = AtomicReference("")
        val nativeAudio = AtomicInteger(); val nativeEnergy = AtomicReference(0.0)
        val maskedVoice = AtomicReference<List<Double>?>(null)
        val screenPicture = AtomicReference<String?>(null)
        val screenSamplerReady = AtomicBoolean()
        val incoming = Channel<JsonObject>(Channel.UNLIMITED)
        val scheduler = Executors.newSingleThreadScheduledExecutor()
        // Explicit diagnostic runs only: sampling can affect timing and must
        // never be used as capture qualification. No media or SDP is logged.
        val writerDiagnostics = if (captureVideo && InstrumentationRegistry.getArguments()
                .getString("recordingWorkerDiagnostics") == "true")
            Executors.newSingleThreadScheduledExecutor() else null
        val diagnosticWriter = AtomicReference<Thread?>(null)
        val recording = AtomicReference<dev.forgesworn.kithmoot.media.recording.CallAudioCapture?>(null)
        val recordingScene = AtomicReference<RecordingVideoScene?>(null)
        val recordingDirectory = if (captureAudio) java.io.File(context.cacheDir, "synthetic-recording-${System.nanoTime()}").also { check(it.mkdirs()) } else null
        lateinit var view: WebView
        var viewCreated = false
        lateinit var link: PeerLink
        val ready = AtomicBoolean(false)
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context).createInitializationOptions())
        val egl = EglBase.create()
        var syntheticSample = 0L
        val microphone = if (maskVoice) PlaybackAudio().apply { microphone = true } else null
        val audioModule = if (captureAudio || soakSeconds > 0 || maskVoice) JavaAudioDeviceModule.builder(context).setSampleRate(48_000)
            .setAudioBufferCallback { buffer, format, channels, rate, bytes, timestamp ->
                if (format != android.media.AudioFormat.ENCODING_PCM_16BIT || channels != 1 || rate != 48_000) {
                    failure.set("Unexpected synthetic capture format")
                } else {
                    val samples = buffer.duplicate().order(java.nio.ByteOrder.LITTLE_ENDIAN).apply { clear(); limit(bytes) }
                    repeat(bytes / 2) {
                        samples.putShort((kotlin.math.sin(syntheticSample++ * 2 * Math.PI * 660 / rate) * 4000).toInt().toShort())
                    }
                    samples.flip()
                    microphone?.fill(samples, format, channels, rate, bytes, VoiceMaskPreset.HIGHER)
                    recording.get()?.localSamples(samples, 16, rate, channels, bytes / 2)
                }
                timestamp
            }.createAudioDeviceModule() else null
        val factoryBuilder = PeerConnectionFactory.builder().setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext))
        audioModule?.let { factoryBuilder.setAudioDeviceModule(it) }
        val factory = factoryBuilder.createPeerConnectionFactory()
        // Mirror the app's ICE configuration. Host-only candidates can leave
        // a Chromium/native pair stuck checking (including mDNS/NAT paths),
        // before either side receives any media.
        val servers = runBlocking { CallIceServers.resolve(CallRelayStore(context).read()) }
        if (relayOnly) assertTrue("TURN credential available", servers.any { it.urls.any { url -> url.startsWith("turn:") } })
        val browserIce = buildJsonArray { servers.forEach { server -> add(buildJsonObject {
            put("urls", buildJsonArray { server.urls.forEach { add(it) } }); put("username", server.username); put("credential", server.password)
        }) } }
        val configuration = PeerConnection.RTCConfiguration(servers).apply {
            if (relayOnly) iceTransportsType = PeerConnection.IceTransportsType.RELAY
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
            enableImplicitRollback = false
        }
        // Use the engine's receiver ownership. onAddTrack and onTrack can lend
        // different Java wrappers for the same native track during negotiation;
        // consumers need one retained reference with its own sink lifetime.
        val received = ReceivedTracks<MediaStreamTrack>(
            retain = { id, track -> if (track is VideoTrack) RetainedVideoTrack.retain(track, id) else track },
            release = { track -> if (track is RetainedVideoTrack) track.dispose() },
            sameSource = { held, incoming ->
                held === incoming || held is RetainedVideoTrack && incoming is VideoTrack && held.refersTo(incoming)
            },
        )
        fun observeTrack(track: MediaStreamTrack) {
            received[track.id()] = track
        }
        val observer = object : PeerConnection.Observer {
            override fun onSignalingChange(state: PeerConnection.SignalingState?) = Unit
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) = Unit
            override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) = Unit
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) = Unit
            override fun onAddStream(stream: MediaStream?) = Unit
            override fun onRemoveStream(stream: MediaStream?) = Unit
            override fun onDataChannel(channel: DataChannel?) = Unit
            override fun onIceCandidate(candidate: IceCandidate?) {
                candidate ?: return
                scope.launch { link.onLocalCandidate(IceCandidateData(candidate.sdp, candidate.sdpMid, candidate.sdpMLineIndex)) }
            }
            override fun onRenegotiationNeeded() {
                if (ready.get()) scope.launch { runCatching { link.onNegotiationNeeded() }.onFailure { failure.set(it.toString()) } }
            }
            override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) { receiver?.track()?.let(::observeTrack) }
            override fun onTrack(transceiver: RtpTransceiver?) {
                transceiver?.receiver?.track()?.let(::observeTrack)
            }
        }
        val pc = requireNotNull(factory.createPeerConnection(configuration, observer))
        val videoSource = factory.createVideoSource(screenProtection != null)
        val screenRotation = AtomicInteger()
        val screenSourceChanged = AtomicBoolean()
        val redaction = screenProtection?.let {
            ScreenShareRedaction(videoSource.capturerObserver, screenRotation::get,
                composeAreas = it == ScreenProtection.COMPOSITION)
        }
        val video = factory.createVideoTrack(if (redaction != null) "synthetic-native-screen" else "synthetic-native-camera", videoSource)
        val captureObserver = redaction ?: videoSource.capturerObserver
        val localEndpoint = RecordingEndpointKey("01".repeat(32), (if (nativeLow) "11" else "22").repeat(32))
        val remoteEndpoint = RecordingEndpointKey("02".repeat(32), (if (nativeLow) "22" else "11").repeat(32))
        val recordingPlan = RecordingVideoPlan(RecordingOrigin("33".repeat(32), "44".repeat(16), "Synthetic live call"),
            RecordingVideoLayout.GALLERY, listOf(
                RecordingVideoEndpoint(localEndpoint, "Synthetic native", 2, true, true, false),
                RecordingVideoEndpoint(remoteEndpoint, "Synthetic browser", 2, true, true, false)))
        val audioSource = factory.createAudioSource(MediaConstraints().apply {
            if (maskVoice) {
                // Keep the oscillator audible. This probe isolates the outgoing
                // mask and codec from speech enhancement tuned for human voice.
                for (setting in listOf("googEchoCancellation", "googNoiseSuppression", "googAutoGainControl")) {
                    mandatory.add(MediaConstraints.KeyValuePair(setting, "false"))
                }
            }
        })
        val audio = factory.createAudioTrack("synthetic-native-audio", audioSource)
        val routing = CallAudioRouting(context)
        var monitoredVideo: VideoTrack? = null
        val videoSink = VideoSink { nativeVideo.incrementAndGet() }
        fun bindReceivedVideo() {
            synchronized(pc) {
                val bindings = remoteTracksFor("synthetic-browser", pc, received.values.toList())
                recording.get()?.setInputs(bindings.filter { it.receiving }.mapNotNull { it.track as? org.webrtc.AudioTrack }.associateWith { 1.0 }, local = true)
                val binding = bindings.firstOrNull { it.receiving && it.track is VideoTrack }
                val track = binding?.track as? VideoTrack
                recordingScene.get()?.setPlan(recordingPlan, buildMap {
                    put(RecordingVideoKey(localEndpoint, RecordingVideoRole.CAMERA), video)
                    track?.let { put(RecordingVideoKey(remoteEndpoint, RecordingVideoRole.CAMERA), it) }
                })
                if (monitoredVideo !== track) {
                    monitoredVideo?.removeSink(videoSink)
                    monitoredVideo = track
                    track?.addSink(videoSink)
                }
                receivedCamera.set(binding?.trackId ?: "")
            }
        }
        fun js(script: String) = instrumentation.runOnMainSync { view.evaluateJavascript(script, null) }
        // `send` by name, and every optional argument left alone. PeerLink now
        // takes profile-2 callbacks after it, so a trailing lambda would bind
        // to the last of those instead. This pair is deliberately profile 1:
        // it is what a browser on the other side of a real call speaks today,
        // and proving THAT still works is the whole point of this test.
        link = PeerLink(
            localDevice = (if (nativeLow) "11" else "22").repeat(32),
            remoteDevice = (if (nativeLow) "22" else "11").repeat(32),
            connection = WebRtcPeerConnection(pc, ::bindReceivedVideo,
                // Match the engine's sender-owned media view for answer replay.
                localMedia = { setOf(video.id(), audio.id()) }),
            roomId = "33".repeat(32),
            send = { signal ->
                rememberSections("native", signal.type, signal.sdp)
                val body = buildJsonObject { put("type", signal.type); put("roomId", signal.roomId); signal.sdp?.let { put("sdp", it) }; signal.candidate?.let { put("candidate", it) }; signal.seq?.let { put("seq", it) }; signal.re?.let { put("re", it) } }
                withContext(Dispatchers.Main) { view.evaluateJavascript("window.receive($body)", null) }
            },
        )
        scope.launch {
            for (body in incoming) runCatching {
                rememberSections("browser", body.getValue("type").jsonPrimitive.content,
                    body["sdp"]?.jsonPrimitive?.content)
                link.onRemoteSignal(SignalEnvelope("", body.getValue("type").jsonPrimitive.content,
                    body.getValue("roomId").jsonPrimitive.content,
                    sdp = body["sdp"]?.jsonPrimitive?.content,
                    candidate = body["candidate"]?.jsonPrimitive?.content,
                    seq = body["seq"]?.jsonPrimitive?.longOrNull,
                    re = body["re"]?.jsonPrimitive?.longOrNull))
            }.onFailure { failure.set(it.toString()) }
        }
        val bridge = object {
            @JavascriptInterface fun signal(body: String) { incoming.trySend(Json.parseToJsonElement(body).jsonObject) }
            @JavascriptInterface fun failure(message: String) { failure.set(message) }
            @JavascriptInterface fun ready() { ready.set(true); scope.launch { runCatching { link.onNegotiationNeeded() }.onFailure { failure.set(it.toString()) } } }
            @JavascriptInterface fun camera(id: String) { expectedCamera.set(id) }
            @JavascriptInterface fun stats(video: Int, audio: Int, state: String) { browserVideo.set(video); browserAudio.set(audio) }
            @JavascriptInterface fun screenPicture(result: String) { screenPicture.set(result) }
            @JavascriptInterface fun screenSamplerReady() { screenSamplerReady.set(true) }
            @JavascriptInterface fun maskedVoice(shifted: Double, raw: Double, peakHz: Double, peak: Double) {
                maskedVoice.set(listOf(shifted, raw, peakHz, peak))
            }
        }
        try {
            pc.addTrack(video, listOf("native")); pc.addTrack(audio, listOf("native"))
            routing.setActive(true)
            redaction?.let { it.sourceReady(it.sourceChanging(), 320 to 240) }
            captureObserver.onCapturerStarted(true)
            // Each SDK plane getter returns a fresh ByteBuffer slice. Calling
            // it per pixel creates 115,200 wrappers per frame and can starve
            // the real decoder/recording worker this fixture is qualifying.
            val syntheticY = ByteArray(320 * 240) { offset ->
                val x = offset % 320
                val y = offset / 320
                when (screenProtection) {
                    ScreenProtection.REDACTION -> if (x in 80 until 240 && y in 60 until 180) 235 else 160
                    ScreenProtection.COMPOSITION -> when (x) {
                        in 0 until 80 -> 96
                        in 240 until 320 -> 160
                        else -> 235
                    }
                    null -> 160
                }.toByte()
            }
            // The entire new display uses the private shade so the receiver
            // can distinguish unapproved content from buffered approved frames.
            val changedScreenY = ByteArray(320 * 240) { 235.toByte() }
            val syntheticU = ByteArray(160 * 120) { (if (redaction == null) 90 else 128).toByte() }
            val syntheticV = ByteArray(160 * 120) { (if (redaction == null) 130 else 128).toByte() }
            scheduler.scheduleAtFixedRate({
                val buffer = JavaI420Buffer.allocate(320, 240)
                buffer.dataY.put(if (screenSourceChanged.get()) changedScreenY else syntheticY)
                buffer.dataU.put(syntheticU)
                buffer.dataV.put(syntheticV)
                val frame = VideoFrame(buffer, 0, System.nanoTime())
                try {
                    captureObserver.onFrameCaptured(frame)
                    capturedVideo.incrementAndGet()
                } finally { frame.release() }
            }, 0, 66, TimeUnit.MILLISECONDS)
            val code = assets.open(browserPeer.script).bufferedReader().use { it.readText() }
            activity.scenario.onActivity {
                view = WebView(it); viewCreated = true; view.settings.javaScriptEnabled = true
                view.settings.mediaPlaybackRequiresUserGesture = false
                view.addJavascriptInterface(bridge, "Native")
                view.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(v: WebView, url: String) {
                        val omitVideoSsrc = videoCase == VideoCase.UNSIGNALLED
                        v.evaluateJavascript("window.begin($nativeLow, $browserIce, $relayOnly, $omitVideoSsrc).catch(e=>Native.failure(String(e)))", null)
                    }
                }
                it.setContentView(view)
                view.loadDataWithBaseURL("https://interop.invalid/", "<html><body><script>$code</script></body></html>", "text/html", "UTF-8", null)
            }
            val deadline = SystemClock.elapsedRealtime() + 45_000
            while (SystemClock.elapsedRealtime() < deadline) {
                failure.get()?.let { fail("$it; signal sections=${sectionHistory.toList()}") }
                // SDK track callbacks can follow description application.
                // Observe the current receivers, as the engine's track flow does,
                // rather than keeping a one-off empty description snapshot.
                bindReceivedVideo()
                if (ready.get()) js("window.report && window.report()")
                pc.getStats { report ->
                    val outboundVideo = report.statsMap.values.filter { it.type == "outbound-rtp" && it.members["kind"] == "video" }
                    // A separate RTX record has no framesEncoded. Summing avoids
                    // overwriting the primary encoder's progress with its zero.
                    nativeEncodedVideo.set(outboundVideo.sumOf { (it.members["framesEncoded"] as? Number)?.toInt() ?: 0 })
                    nativeSentVideoPackets.set(outboundVideo.sumOf { (it.members["packetsSent"] as? Number)?.toInt() ?: 0 })
                    report.statsMap.values.filter { it.type == "inbound-rtp" && it.members["kind"] == "video" }.forEach {
                        nativeVideoPackets.set((it.members["packetsReceived"] as? Number)?.toInt() ?: 0)
                        nativeDecodedVideo.set((it.members["framesDecoded"] as? Number)?.toInt() ?: 0)
                    }
                    report.statsMap.values.filter { it.type == "inbound-rtp" && it.members["kind"] == "audio" }.forEach {
                        nativeAudio.set((it.members["packetsReceived"] as? Number)?.toInt() ?: 0)
                        nativeEnergy.set((it.members["totalAudioEnergy"] as? Number)?.toDouble() ?: 0.0)
                    }
                }
                if (nativeVideo.get() >= 10 && browserVideo.get() >= 10 && nativeAudio.get() > 10 && browserAudio.get() > 10 && nativeEnergy.get() > 0) break
                SystemClock.sleep(100)
            }
            assertTrue("Native decoded remote video: ${nativeVideo.get()}; browserVideo=${browserVideo.get()}; " +
                "nativeAudio=${nativeAudio.get()}; browserAudio=${browserAudio.get()}; ice=${pc.iceConnectionState()}; " +
                "capturedVideo=${capturedVideo.get()}; nativeVideoPackets=${nativeVideoPackets.get()}; nativeDecodedVideo=${nativeDecodedVideo.get()}; " +
                "nativeEncodedVideo=${nativeEncodedVideo.get()}; nativeSentVideoPackets=${nativeSentVideoPackets.get()}; " +
                "videoSource=${videoSource.state()}; videoEnabled=${video.enabled()}; remoteEnabled=${monitoredVideo?.enabled()}; remoteReceiving=${monitoredVideo?.shouldReceive()}; " +
                "receivers=${received.values.map { it.kind() }}; cameraBound=${receivedCamera.get().isNotEmpty()}; " +
                "signal sections=${sectionHistory.toList()}", nativeVideo.get() >= 10)
            assertTrue("Browser decoded native video: ${browserVideo.get()}", browserVideo.get() >= 10)
            android.util.Log.i("KithMootRecordingTest", "Production bindings: boundFrames=${nativeVideo.get()} encoded=${nativeEncodedVideo.get()} browserFrames=${browserVideo.get()}")
            assertTrue("Native received audio packets: ${nativeAudio.get()}", nativeAudio.get() > 10)
            assertTrue("Browser received native audio packets: ${browserAudio.get()}", browserAudio.get() > 10)
            assertTrue("Native decoded audible synthetic browser tone: ${nativeEnergy.get()}", nativeEnergy.get() > 0)
            if (maskVoice) {
                js("""
                    (() => {
                      const audio = document.querySelector('audio');
                      if (!audio?.srcObject) return Native.failure('Missing browser audio track');
                      const context = new AudioContext();
                      const analyser = context.createAnalyser();
                      analyser.fftSize = 8192;
                      analyser.smoothingTimeConstant = 0;
                      const source = context.createMediaStreamSource(audio.srcObject);
                      source.connect(analyser);
                      const silent = context.createGain();
                      silent.gain.value = 0;
                      analyser.connect(silent).connect(context.destination);
                      const bins = new Float32Array(analyser.frequencyBinCount);
                      const hzPerBin = context.sampleRate / analyser.fftSize;
                      const peak = hz => {
                        const bin = Math.round(hz / hzPerBin);
                        return Math.max(...bins.subarray(bin - 1, bin + 2));
                      };
                      context.resume().then(() => setTimeout(() => {
                        analyser.getFloatFrequencyData(bins);
                        let strongest = 1;
                        for (let i = 2; i < bins.length; i++) if (bins[i] > bins[strongest]) strongest = i;
                        Native.maskedVoice(peak(660 * Math.pow(2, 4 / 12)), peak(660), strongest * hzPerBin, bins[strongest]);
                        context.close();
                      }, 800)).catch(e => Native.failure(String(e)));
                    })()
                """.trimIndent())
                val spectrumDeadline = SystemClock.elapsedRealtime() + 6_000
                while (maskedVoice.get() == null && SystemClock.elapsedRealtime() < spectrumDeadline) {
                    failure.get()?.let { fail(it) }
                    SystemClock.sleep(50)
                }
                val (shifted, raw, peakHz, peakDb) = checkNotNull(maskedVoice.get()) { "Browser did not analyse the decoded audio." }
                assertTrue("Expected audible masked voice and at least 12 dB rejection of the original. shifted=$shifted raw=$raw peak=$peakHz Hz at $peakDb dB",
                    shifted > -65 && shifted - raw > 12)
            }
            if (redaction != null) {
                val composed = screenProtection == ScreenProtection.COMPOSITION
                fun assertBrowserPicture(phase: String, whileSampling: () -> Unit = {}) {
                    screenPicture.set(null)
                    screenSamplerReady.set(false)
                    js("""
                        (() => {
                          const video = document.querySelector('video');
                          const canvas = document.createElement('canvas');
                          canvas.width = 32; canvas.height = 24;
                          const ctx = canvas.getContext('2d', { willReadFrequently: true });
                          const phase = '$phase';
                          const composed = $composed;
                          const deadline = performance.now() + 4500;
                          let consecutive = 0;
                          const sample = () => {
                            ctx.drawImage(video, 0, 0, canvas.width, canvas.height);
                            const pixels = ctx.getImageData(0, 0, canvas.width, canvas.height).data;
                            const level = (x, y) => pixels[(y * canvas.width + x) * 4];
                            const left = level(6, 12), right = level(26, 12), centre = level(16, 12);
                            let peak = 0;
                            for (let i = 0; i < pixels.length; i += 4) {
                              peak = Math.max(peak, pixels[i], pixels[i + 1], pixels[i + 2]);
                            }
                            const covered = peak < 60;
                            const approved = right >= 135 && right <= 200 &&
                              (composed ? left >= 65 && left <= 125 : left >= 135 && left <= 200 && centre < 60);
                            const detail = ' (left=' + left + ', right=' + right + ', centre=' + centre + ', peak=' + peak + ')';
                            if (peak > 215) return Native.screenPicture('Unapproved content reached the browser' + detail);
                            if (phase === 'approved' ? approved : covered) {
                              consecutive++;
                            } else {
                              const waiting = consecutive === 0 &&
                                ((phase === 'approved' && covered) || (phase === 'after rotation' && approved));
                              if (!waiting) return Native.screenPicture('Unexpected browser picture' + detail);
                            }
                            if (consecutive === 6) return Native.screenPicture('');
                            if (performance.now() >= deadline) return Native.screenPicture('Browser picture did not settle' + detail);
                            video.requestVideoFrameCallback(sample);
                          };
                          video.requestVideoFrameCallback(sample);
                          Native.screenSamplerReady();
                        })()
                    """.trimIndent())
                    val deadline = SystemClock.elapsedRealtime() + 6_000
                    while (!screenSamplerReady.get() && SystemClock.elapsedRealtime() < deadline) {
                        failure.get()?.let { fail(it) }
                        SystemClock.sleep(50)
                    }
                    assertTrue("Browser did not start reading the picture $phase", screenSamplerReady.get())
                    whileSampling()
                    while (screenPicture.get() == null && SystemClock.elapsedRealtime() < deadline) {
                        failure.get()?.let { fail(it) }
                        SystemClock.sleep(50)
                    }
                    assertEquals("Decoded picture $phase", "", screenPicture.get())
                }

                assertBrowserPicture("before approval")
                redaction.requestPreview(delayMillis = 0)
                val previewDeadline = SystemClock.elapsedRealtime() + 3_000
                while (redaction.preview.value == null && SystemClock.elapsedRealtime() < previewDeadline) SystemClock.sleep(50)
                val reference = checkNotNull(redaction.preview.value)
                val areas = if (composed) {
                    listOf(ScreenMask(0f, 0f, .25f, 1f), ScreenMask(.75f, 0f, 1f, 1f))
                } else {
                    listOf(ScreenMask(.25f, .25f, .75f, .75f))
                }
                assertTrue(redaction.approve(reference, areas))
                if (composed) {
                    assertBrowserPicture("awaiting local start")
                    assertTrue(redaction.startComposition())
                }
                assertBrowserPicture("approved")

                // A receiver can still decode previously approved frames while
                // the cover travels. Once covered, it must stay covered.
                assertBrowserPicture("after rotation") {
                    screenRotation.set(1)
                    val resize = redaction.sourceChanging()
                    redaction.sourceReady(resize, 320 to 240)
                    screenSourceChanged.set(true)
                    assertFalse("A prior preview must not authorise the changed capture", redaction.approve(reference, areas))
                }
            }
            if (videoCase == VideoCase.UNSIGNALLED) return
            if (videoCase == VideoCase.BROWSER_REOFFER) {
                fun observeMedia(durationMs: Long) {
                    val until = SystemClock.elapsedRealtime() + durationMs
                    while (SystemClock.elapsedRealtime() < until) {
                        failure.get()?.let { fail(it) }
                        bindReceivedVideo()
                        js("window.report && window.report()")
                        SystemClock.sleep(250)
                    }
                }
                observeMedia(2_500)
                val lastAnswer = sectionHistory.lastOrNull { it.startsWith("native:${SignalType.ANSWER}:") ||
                    it.startsWith("browser:${SignalType.ANSWER}:") }
                assertTrue("Browser answered the preceding offer: $sectionHistory",
                    lastAnswer?.startsWith("browser:${SignalType.ANSWER}:") == true)
                val previousAnswers = nativeAnswers.get()
                js("window.reofferInBrowser()")
                observeMedia(6_000)
                assertTrue("Native answered the browser reoffer: $sectionHistory", nativeAnswers.get() > previousAnswers)
                // Count frames after the old receive stream has drained.
                val previousFrames = nativeVideo.get()
                observeMedia(5_000)
                assertTrue("Native sink still receives video after the browser takes the offer role: $sectionHistory",
                    nativeVideo.get() >= previousFrames + 10)
                return
            }
            if (activityProbe) {
                val tracks = pc.receivers.mapNotNull { it.track() as? org.webrtc.AudioTrack }
                assertTrue("An incoming receiver is available", tracks.isNotEmpty())
                val meter = TrackAudioActivity()
                try {
                    meter.setTracks(tracks)
                    tracks.forEach { it.setVolume(0.0) }
                    val until = SystemClock.elapsedRealtime() + 5_000
                    var level = 0.0
                    while (SystemClock.elapsedRealtime() < until && level < 0.005) {
                        Thread.sleep(100)
                        val reading = meter.drain(tracks)
                        level = reading?.level ?: 0.0
                        if (level > 0.005) {
                            assertEquals("PCM trace stays bounded", 256, reading!!.waveform.size)
                            assertTrue("Received tone has signed peaks", reading.waveform.any { it < 0 } && reading.waveform.any { it > 0 })
                        }
                    }
                    assertTrue("Raw incoming RMS survives zero playback volume: $level", level >= 0.005)
                    meter.setTracks(emptyList())
                    assertNull("Detached sources cannot retain sound", meter.drain(tracks))
                } finally { meter.close(); tracks.forEach { it.setVolume(1.0) } }
                // This case qualifies the decoded audio tap and its teardown.
                // Camera replacement is covered by the ordinary exchange cases.
                return
            }
            // Recording starts on an established call, after native engine
            // initialisation, exactly as the eventual in-call control will.
            recordingDirectory?.let { directory ->
                val capture = if (captureVideo) {
                    val scene = RecordingVideoScene(recordingPlan)
                    CallAudioCapture(java.io.File(directory, "call.mp4"), output = {
                        ComposedAvRecordingFile(it, egl.eglBaseContext, scene)
                    }).also { recordingScene.set(scene) }
                } else CallAudioCapture(java.io.File(directory, "call.wav"))
                capture.setInputs(remoteTracksFor("synthetic-browser", pc, received.values.toList())
                    .filter { it.receiving }.mapNotNull { it.track as? org.webrtc.AudioTrack }.associateWith { 1.0 }, local = true)
                recording.set(capture)
                val traceStart = SystemClock.elapsedRealtime()
                writerDiagnostics?.scheduleAtFixedRate({
                    val worker = diagnosticWriter.get() ?: Thread.getAllStackTraces().keys
                        .singleOrNull { it.name == "KithMootRecording" }
                        ?.also(diagnosticWriter::set)
                    worker?.let {
                        android.util.Log.i("KithMootRecordingTrace", "elapsedMs=${SystemClock.elapsedRealtime() - traceStart} " +
                            "state=${it.state} stack=${it.stackTrace.take(16).joinToString(" <- ")}")
                    }
                }, 0, 200, TimeUnit.MILLISECONDS)
            }
            val originalCamera = expectedCamera.get()
            val beforeFrames = nativeVideo.get()
            js("window.changeCamera().catch(e=>Native.failure(String(e)))")
            val changeDeadline = SystemClock.elapsedRealtime() + 20_000
            while (SystemClock.elapsedRealtime() < changeDeadline) {
                failure.get()?.let { fail("$it; signal sections=${sectionHistory.toList()}") }
                bindReceivedVideo()
                if (expectedCamera.get() != originalCamera && nativeVideo.get() > beforeFrames + 30 && receivedCamera.get() == expectedCamera.get()) break
                SystemClock.sleep(100)
            }
            assertNotEquals("Browser created a replacement camera", originalCamera, expectedCamera.get())
            assertEquals("Camera roster id must resolve to the live native receiver after switching camera", expectedCamera.get(), receivedCamera.get())
            assertTrue("Replacement camera delivers frames", nativeVideo.get() > beforeFrames + 30)
            if (soakSeconds > 0) {
                val report = org.json.JSONObject().put("requestedSeconds", soakSeconds)
                    .put("scope", "emulator native WebRTC and actual browser Peer; synthetic media, local signalling")
                    .put("browserPeer", browserPeer.argument)
                    .put("browserPeerSha256", checkNotNull(browserSourceSha256))
                val samples = org.json.JSONArray()
                report.put("samples", samples)
                val reportFile = java.io.File(context.getExternalFilesDir(null), "call-soak.json")
                val started = SystemClock.elapsedRealtime()
                var previousNativeVideo = nativeVideo.get()
                var previousBrowserVideo = browserVideo.get()
                var previousNativeAudio = nativeAudio.get()
                var previousBrowserAudio = browserAudio.get()
                var actionIndex = 0
                try {
                    while (SystemClock.elapsedRealtime() - started < soakSeconds * 1000L) {
                        // Repeated changes share the existing call: neither peer
                        // is recreated to conceal a failed recovery.
                        val action = when (actionIndex++ % 4) {
                            0 -> "steady"
                            1 -> {
                                video.setEnabled(false)
                                SystemClock.sleep(1500)
                                video.setEnabled(true)
                                "native-camera-mute-resume"
                            }
                            2 -> {
                                js("window.changeCamera().catch(e=>Native.failure(String(e)))")
                                "browser-camera-replacement"
                            }
                            else -> {
                                runBlocking { link.restartIce() }
                                "ice-restart"
                            }
                        }
                        val until = SystemClock.elapsedRealtime() + 30_000
                        while (SystemClock.elapsedRealtime() < until) {
                            failure.get()?.let { fail(it) }
                            bindReceivedVideo()
                            js("window.report && window.report()")
                            pc.getStats { stats ->
                                nativeAudio.set(stats.statsMap.values
                                    .filter { it.type == "inbound-rtp" && it.members["kind"] == "audio" }
                                    .sumOf { (it.members["packetsReceived"] as? Number)?.toInt() ?: 0 })
                            }
                            SystemClock.sleep(500)
                        }
                        val row = org.json.JSONObject()
                            .put("elapsedMs", SystemClock.elapsedRealtime() - started)
                            .put("action", action).put("ice", pc.iceConnectionState().name)
                            .put("nativeVideo", nativeVideo.get()).put("browserVideo", browserVideo.get())
                            .put("nativeAudioPackets", nativeAudio.get()).put("browserAudioPackets", browserAudio.get())
                            .put("javaHeapBytes", Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory())
                            .put("nativeHeapBytes", android.os.Debug.getNativeHeapAllocatedSize())
                        samples.put(row)
                        reportFile.writeText(report.toString(2))
                        assertTrue("Native video stalled after $action: $row", nativeVideo.get() > previousNativeVideo)
                        assertTrue("Browser video stalled after $action: $row", browserVideo.get() > previousBrowserVideo)
                        assertTrue("Native audio stalled after $action: $row", nativeAudio.get() > previousNativeAudio)
                        assertTrue("Browser audio stalled after $action: $row", browserAudio.get() > previousBrowserAudio)
                        assertEquals("Replacement camera must resolve after $action", expectedCamera.get(), receivedCamera.get())
                        previousNativeVideo = nativeVideo.get(); previousBrowserVideo = browserVideo.get()
                        previousNativeAudio = nativeAudio.get(); previousBrowserAudio = browserAudio.get()
                        android.util.Log.i("KithMootCallSoak", row.toString())
                    }
                    report.put("passed", true)
                } finally {
                    report.put("elapsedMs", SystemClock.elapsedRealtime() - started)
                    reportFile.writeText(report.toString(2))
                }
            }
            if (captureAudio) {
                SystemClock.sleep(1200)
                val capture = requireNotNull(recording.getAndSet(null))
                val file = capture.finish()
                if (captureVideo && InstrumentationRegistry.getArguments()
                        .getString("recordingExportDiagnostics") == "true") {
                    // Explicit emulator-only diagnosis, after finalisation:
                    // this fixture contains only generated pictures and tones.
                    file.copyTo(java.io.File(context.cacheDir, "synthetic-gallery-diagnostic.mp4"), overwrite = true)
                }
                val decodedAudio = ArrayList<Short>()
                if (captureVideo) AvRecordingTest().decode(file, android.media.MediaFormat.MIMETYPE_AUDIO_AAC, expectedDurationUs = null) { codec, index, info ->
                    val samples = requireNotNull(codec.getOutputBuffer(index)).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                    samples.position(info.offset); samples.limit(info.offset + info.size)
                    while (samples.remaining() >= 2) decodedAudio += samples.short
                } else {
                    val wav = java.nio.ByteBuffer.wrap(file.readBytes()).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                    assertEquals("48 kHz export", 48_000, wav.getInt(24))
                    for (offset in 44 until wav.capacity() step 2) decodedAudio += wav.getShort(offset)
                }
                val frames = decodedAudio.size
                assertTrue("At least one second was captured", frames >= 48_000)
                val start = frames - 48_000
                for (frequency in listOf(440, 660)) {
                    var sine = 0.0; var cosine = 0.0
                    for (frame in 0 until 48_000) {
                        val sample = decodedAudio[start + frame].toDouble()
                        val phase = frame * 2 * Math.PI * frequency / 48_000
                        sine += sample * kotlin.math.sin(phase); cosine += sample * kotlin.math.cos(phase)
                    }
                    val amplitude = 2 * kotlin.math.hypot(sine, cosine) / 48_000
                    assertTrue("Export includes the ${frequency} Hz ${if (frequency == 440) "remote" else "local"} tone: $amplitude", amplitude > 600)
                }
                if (captureVideo) {
                    val luma = mutableListOf<Pair<Int, Int>>()
                    AvRecordingTest().decode(file, android.media.MediaFormat.MIMETYPE_VIDEO_AVC, expectedDurationUs = null) { codec, index, info ->
                        if (info.size > 0) requireNotNull(codec.getOutputImage(index)).use { image ->
                            val plane = image.planes[0]
                            fun centre(endpoint: RecordingEndpointKey): Int {
                                val slot = recordingPlan.slots.single { it.endpoint?.key == endpoint }
                                val x = slot.bounds.x + slot.bounds.width / 2
                                val y = slot.bounds.y + slot.videoHeight / 2
                                return plane.buffer.get(plane.buffer.position() + y * plane.rowStride + x * plane.pixelStride).toInt() and 255
                            }
                            luma += centre(localEndpoint) to centre(remoteEndpoint)
                        }
                    }
                    assertTrue("At least one second of gallery video decoded: ${luma.size}", luma.size >= 15)
                    val settled = luma.takeLast(15)
                    assertTrue("Native camera appears in export: $settled", settled.all { it.first in 140..180 })
                    assertTrue("Browser camera appears in export: $settled", settled.all { it.second in 60..140 })
                    assertTrue("Live browser picture changes in export: $settled", settled.maxOf { it.second } - settled.minOf { it.second } >= 8)
                    android.util.Log.i("KithMootRecordingTest", "Live gallery export: audioSamples=$frames videoFrames=${luma.size} bytes=${file.length()}")
                }
                val sealed = dev.forgesworn.kithmoot.session.sealFile(file, java.io.File(recordingDirectory, "call.enc"), file.name,
                    if (captureVideo) "video/mp4" else "audio/wav")
                val opened = dev.forgesworn.kithmoot.session.openFileAttachment(sealed.file, java.io.File(recordingDirectory, "opened.wav"),
                    dev.forgesworn.kithmoot.session.ChatAttachment("https://interop.invalid/file", sealed.hash, sealed.key))
                assertArrayEquals(file.readBytes(), opened.file.readBytes())
            }
            val manager = context.getSystemService(AudioManager::class.java)
            assertEquals(AudioManager.MODE_IN_COMMUNICATION, manager.mode)
            assertEquals(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, manager.communicationDevice?.type)
        } catch (error: Throwable) {
            // Capture only after the gate has already failed: periodic stack
            // sampling can change encoder timing and invalidate qualification.
            // Thread names and code locations contain no participant media,
            // account identifiers, room capabilities or SDP.
            if (captureVideo) {
                val workers = Thread.getAllStackTraces().filterKeys { it.name == "KithMootRecording" }
                val trace = workers.entries.joinToString("\n") { (worker, stack) ->
                    "${worker.name} state=${worker.state}\n${stack.joinToString("\n") { "  at $it" }}"
                }
                error.addSuppressed(IllegalStateException("Recording worker at failed live video export:\n$trace"))
            }
            throw error
        } finally {
            writerDiagnostics?.shutdownNow()
            writerDiagnostics?.awaitTermination(2, TimeUnit.SECONDS)
            recording.getAndSet(null)?.discard()
            recordingScene.getAndSet(null)?.dispose()
            ready.set(false); scheduler.shutdownNow(); scheduler.awaitTermination(2, TimeUnit.SECONDS)
            captureObserver.onCapturerStopped()
            instrumentation.runOnMainSync { if (viewCreated) view.destroy() }
            monitoredVideo?.removeSink(videoSink)
            received.close()
            scope.cancel(); link.close(); video.dispose(); videoSource.dispose(); audio.dispose(); audioSource.dispose(); factory.dispose()
            audioModule?.release(); recordingDirectory?.deleteRecursively()
            routing.close(); egl.release()
        }
        assertEquals(AudioManager.MODE_NORMAL, context.getSystemService(AudioManager::class.java).mode)
    }
}
