package dev.forgesworn.kithmoot.media

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import dev.forgesworn.kithmoot.crypto.Entropy
import dev.forgesworn.kithmoot.crypto.Schnorr
import dev.forgesworn.kithmoot.crypto.toHex
import dev.forgesworn.kithmoot.node.NodeTurnLogin
import dev.forgesworn.kithmoot.protocol.*
import dev.forgesworn.kithmoot.session.Roles
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.webrtc.*
import org.webrtc.audio.JavaAudioDeviceModule

/** Three synthetic participants on one disposable emulator. The local
 * keeper signs the synthetic roster. A separate operator receives opaque
 * publications and offers. No private keys leave the emulator.
 * The test keeper owns a synthetic room. The JNI transforms, peer, TURN,
 * signed negotiation and receiving sinks are the actual trial code. */
class ForwardedRtpEmulatorTest {
    private fun id(n: Int = 16) = Entropy.bytes(n).toHex()
    /** Only aggregate categories and implementation locations. Never send
     * raw native messages, addresses, events or application data to the host. */
    private object NetworkCounts : Loggable {
        private val tags = listOf("turnport", "turn port", "allocate", "error", "failure", "failed", "timeout",
            "skipping", "ignored", "no network", "network changed", "networkmonitor", "unreachable",
            "machine has no networks", "network manager has started", "trying to connect to turn server",
            "attempt to start allocation without", "incompatible", "ignored, allocation failed",
            "network list", "turn_port", "invalid", "bind", "create port", "no available",
            "failed to create", "port allocation", "network manager", "unable to", "interface",
            "permission denied", "candidate pair", "gathering", "network cost", "no usable", "no valid")
        private val totals = java.util.concurrent.ConcurrentHashMap<String, AtomicInteger>()
        private val site = Regex("""(?:^|\()([a-z_]{2,45}\.cc(?::\d{1,5})?)\b""")
        override fun onLogMessage(message: String, level: Logging.Severity, tag: String) {
            for (term in tags) if (message.contains(term, ignoreCase = true))
                totals.getOrPut(term) { AtomicInteger() }.incrementAndGet()
            if (level == Logging.Severity.LS_WARNING || level == Logging.Severity.LS_ERROR) {
                val name = site.find(message)?.groupValues?.get(1) ?: site.find(tag)?.groupValues?.get(1) ?: level.name
                totals.getOrPut(name) { AtomicInteger() }.incrementAndGet()
            }
        }
        fun snapshot() = JSONObject(totals.mapValues { it.value.get() })
    }

    private class Description : SdpObserver {
        val done = CompletableDeferred<Unit>()
        override fun onSetSuccess() { done.complete(Unit) }
        override fun onCreateSuccess(sdp: SessionDescription?) = error("Unexpected create")
        override fun onCreateFailure(message: String?) = onSetFailure(message)
        override fun onSetFailure(message: String?) {
            done.completeExceptionally(IllegalStateException("Description failed"))
        }
    }

    private class Connection : PeerConnection.Observer {
        val gathered = CompletableDeferred<Unit>()
        private val attempts = AtomicInteger()
        suspend fun settled(
            slots: ForwardedRtpSlots, beforeRelease: ((JSONObject) -> Unit)? = null,
        ): Pair<JSONObject, Result<String>> {
            gathered.await()
            val start = SystemClock.elapsedRealtime()
            val initial = relays.get()
            fun report() = summary().put("first", initial).put("completions", attempts.get())
                .put("waitMs", SystemClock.elapsedRealtime() - start)
            val offer = runCatching { slots.initialOffer(beforeRelease?.let { release -> { release(report()) } }) }
            currentCoroutineContext().ensureActive()
            return report() to offer
        }
        val connected = CompletableDeferred<Unit>()
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {
            if (state == PeerConnection.IceGatheringState.COMPLETE) {
                attempts.incrementAndGet()
                gathered.complete(Unit)
            }
        }
        override fun onConnectionChange(state: PeerConnection.PeerConnectionState?) {
            if (state == PeerConnection.PeerConnectionState.CONNECTED) connected.complete(Unit)
            if (state == PeerConnection.PeerConnectionState.FAILED)
                connected.completeExceptionally(IllegalStateException("Peer failed"))
        }
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) = Unit
        override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
        override fun onSignalingChange(state: PeerConnection.SignalingState?) = Unit
        private val relays = AtomicInteger()
        private val other = AtomicInteger()
        private val errors = java.util.concurrent.ConcurrentLinkedQueue<Int>()
        override fun onIceCandidate(candidate: IceCandidate?) {
            if (candidate?.sdp?.contains(" typ relay") == true) {
                relays.incrementAndGet()
            }
            else other.incrementAndGet()
        }
        override fun onIceCandidateError(event: IceCandidateErrorEvent?) {
            event?.let { errors.add(it.errorCode) }
        }
        fun summary() = JSONObject().put("relays", relays.get()).put("other", other.get())
            .put("errors", JSONArray(errors.toList()))
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) = Unit
        override fun onAddStream(stream: MediaStream?) = Unit
        override fun onRemoveStream(stream: MediaStream?) = Unit
        override fun onDataChannel(channel: DataChannel?) = Unit
        override fun onRenegotiationNeeded() = Unit
    }

    /** Monochrome generated slide. Both viewers compare the decoded text with
     * this source before compression. Never sample the device display. */
    private class Slide(index: Int) {
        private val plane = ByteArray(1280 * 720) { 235.toByte() }
        private val neutral = ByteArray(640 * 360) { 128.toByte() }
        val reference: String

        init {
            val row = Bitmap.createBitmap(600, 24, Bitmap.Config.ARGB_8888)
            val paint = Paint().apply {
                color = Color.BLACK
                typeface = Typeface.MONOSPACE
                textSize = 18f
            }
            Canvas(row).apply {
                drawColor(Color.WHITE)
                drawText("Presenter $index    Shared document    0123456789    AaBbCc", 0f, 19f, paint)
            }
            reference = buildString {
                for (y in 0 until 24) for (x in 0 until 600) {
                    val ink = Color.red(row.getPixel(x, y)) < 128
                    if (ink) plane[(72 + y) * 1280 + x + 20] = 16
                    append(if (ink) '1' else '0')
                }
            }
            row.recycle()
            check(reference.count { it == '1' } > 500)
            // Preserve the per-presenter identification patch used by the normal probe.
            for (y in 0 until 48) plane.fill((124 + index * 36).toByte(), y * 1280, y * 1280 + 48)
        }

        fun render(tick: Int): JavaI420Buffer {
            val left = 672 + tick % 47 * 12
            for (y in 220 until 280) {
                val start = 1280 * y
                plane.fill(235.toByte(), start + 660, start + 1280)
                plane.fill(50, start + left, start + left + 24)
            }
            return JavaI420Buffer.allocate(1280, 720).apply {
                dataY.put(plane)
                dataU.put(neutral)
                dataV.put(neutral)
            }
        }
    }

    private class Picture(
        factory: PeerConnectionFactory, index: Int, val role: String, private val slide: Slide? = null,
    ) : AutoCloseable {
        private val source = factory.createVideoSource(role == Roles.SCREEN)
        val track = factory.createVideoTrack("fixture-$role-$index", source)
        private val shade = 24 + index * 36 + if (role == Roles.SCREEN) 100 else 0
        init { source.capturerObserver.onCapturerStarted(true) }
        fun send(tick: Int) {
            val buffer = slide?.render(tick) ?: JavaI420Buffer.allocate(320, 240).apply {
                dataY.put(ByteArray(320 * 240) { (shade + (it / 320 + tick) % 24).toByte() })
                dataU.put(ByteArray(160 * 120) { 115 })
                dataV.put(ByteArray(160 * 120) { 125 })
            }
            val frame = VideoFrame(buffer, 0, SystemClock.elapsedRealtimeNanos())
            try { source.capturerObserver.onFrameCaptured(frame) } finally { frame.release() }
        }
        override fun close() {
            source.capturerObserver.onCapturerStopped()
            track.dispose()
            source.dispose()
        }
    }

    @Test fun relayOnly() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.containsKey("rtpPort"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "dev.forgesworn.kithmoot.callprobe")
        check(Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish")
        val token = requireNotNull(args.getString("rtpToken"))
        require(Regex("[0-9a-f]{48}").matches(token))
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context)
            .setInjectableLogger(NetworkCounts, Logging.Severity.LS_INFO).createInitializationOptions())
        // setAudioRecording affects the shared native audio device.
        // Independent participants must own independent devices and factories.
        val devices = mutableListOf<JavaAudioDeviceModule>()
        val factories = mutableListOf<PeerConnectionFactory>()
        try {
            repeat(3) {
                val audio = JavaAudioDeviceModule.builder(context)
                    .setUseHardwareAcousticEchoCanceler(false)
                    .setUseHardwareNoiseSuppressor(false)
                    .createAudioDeviceModule()
                devices.add(audio)
                audio.setMicrophoneMute(true)
                audio.setSpeakerMute(true)
                factories.add(PeerConnectionFactory.builder()
                    .setAudioDeviceModule(audio)
                    .setVideoEncoderFactory(SoftwareVideoEncoderFactory())
                    .setVideoDecoderFactory(SoftwareVideoDecoderFactory())
                    .createPeerConnectionFactory())
            }
            Socket("127.0.0.1", requireNotNull(args.getString("rtpPort")).toInt()).use { socket ->
                socket.soTimeout = 25_000
                val input = socket.getInputStream().bufferedReader()
                val output = socket.getOutputStream().bufferedWriter()
                fun exchange(message: String): JSONObject {
                    output.write(message)
                    output.newLine()
                    output.flush()
                    return JSONObject(checkNotNull(input.readLine()))
                }
                runBlocking {
                    withTimeout(130_000) { exercise(factories, exchange(token), ::exchange) }
                }
            }
        } finally {
            factories.forEach { it.dispose() }
            devices.forEach { it.release() }
        }
    }

    private suspend fun CoroutineScope.exercise(
        factories: List<PeerConnectionFactory>, config: JSONObject, exchange: (String) -> JSONObject,
    ) {
        val at = System.currentTimeMillis() / 1000
        val node = checkNotNull(NodeRooms.read(Json.parseToJsonElement(config.getJSONObject("event").toString()),
            at, config.getString("authority")))
        check(node.origin == if (config.optBoolean("paired")) "https://node.example" else "https://forwarded.example")
        RtpProbeRooms(node, config, at).use { rooms ->
            if (config.optBoolean("mixed")) mixed(factories.first(), config, exchange, at, node, rooms)
            else inRoom(factories, config, exchange, at, node, rooms)
        }
    }

    /** Compare only the generated test chart. Expected pixels come from
     * the original presenter canvas, before compression. Store only counts. */
    private class Chart {
        private val score = AtomicInteger(-1)
        private val frames = AtomicInteger()
        private val columns = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()
        @Volatile private var expected: String? = null

        fun reset(reference: String) {
            require(reference.length == 600 * 24 && reference.all { it == '0' || it == '1' })
            expected = reference
            score.set(-1)
            frames.set(0)
            columns.clear()
        }

        fun observe(frame: VideoFrame) {
            val ref = expected ?: return
            if (frame.rotation != 0 || frame.rotatedWidth != 1280 || frame.rotatedHeight != 720) return
            val image = frame.buffer.toI420() ?: return
            try {
                val stride = image.strideY
                val luma = image.dataY
                var common = 0
                var union = 0
                for (y in 0 until 24) for (x in 0 until 600) {
                    val dark = (luma.get((72 + y) * stride + x + 20).toInt() and 255) < 141
                    val ink = ref[y * 600 + x] == '1'
                    if (dark && ink) common++
                    if (dark || ink) union++
                }
                // The pointer is a dark bar to the right of the text.
                val left = (660..1248).firstOrNull { x ->
                    (luma.get(250 * stride + x).toInt() and 255) < 170
                }
                if (left != null) columns.add(left / 12)
                score.set(if (union > 0) 1000 * common / union else 0)
                frames.incrementAndGet()
            } finally { image.release() }
        }

        fun sample() = JSONObject().put("overlapPermille", score.get())
            .put("pointerPositions", columns.size).put("hdFrames", frames.get())
    }

    /** The web and packaged desktop participants publish both screen shares.
     * Their grants and this endpoint's leave travel on the real room socket. */
    private suspend fun CoroutineScope.mixed(
        factory: PeerConnectionFactory, config: JSONObject, exchange: (String) -> JSONObject,
        at: Long, node: NodeRoomRecord, rooms: RtpProbeRooms,
    ) {
        val first = rooms.join(exchange)
        val calls = rooms.sessions.single().signedRtpCall()
        try {
            val remain = config.optBoolean("remain")
            val retiredScreens = mutableSetOf<String>()
            val previous = mixedGroup(factory, config, exchange, at, node, rooms, calls, first, remain, retiredScreens)
            if (remain) {
                val active = checkNotNull(previous)
                rooms.milestone("release")
                val current = rooms.afterRemoval()
                check(current.devices == first.devices.filterKeys { it in current.devices } && current.epoch == first.epoch + 1)
                check(!active.current() && active.binding.isNotEmpty())
                val recovery = rooms.sessions.single().resumeSignedRtp(active) { setOf(Roles.MIC, Roles.CAMERA) }
                try {
                    check(mixedGroup(factory, config, exchange, at, node, rooms, calls, current, false, retiredScreens, recovery) == null)
                } finally { recovery.close() }
            } else check(previous == null)
        } finally { calls.close() }
    }

    private suspend fun CoroutineScope.mixedGroup(
        factory: PeerConnectionFactory, config: JSONObject, exchange: (String) -> JSONObject,
        at: Long, node: NodeRoomRecord, rooms: RtpProbeRooms, calls: SignedRtpCall, presence: RtpPresence,
        beforeRemoval: Boolean, retiredScreens: MutableSet<String>, recovery: RtpRemoval? = null,
    ): SignedRtpCall.Active? {
        val key = rooms.keys.single()
        val me = Schnorr.publicKeyHex(key)
        val tracks = mapOf(Roles.MIC to id(), Roles.CAMERA to id())
        val operator = config.getString("operator")
        val handshake = JSONObject().put("listening", true).put("continuing", recovery != null)
            .put("presenceWindowMs", rooms.presenceWindowMs)
        if (recovery != null) handshake.put("nativeMs", rooms.removalTimings())
        check(exchange(handshake.toString()).getBoolean("challenged"))
        val invitation = rooms.next()
        val prompt = if (recovery == null) requireNotNull(
            readRtpChallenge(node, presence, operator, 0L, tracks.keys, invitation, key)) else null
        val request = if (recovery != null) recovery.request(invitation, key) else {
            check(prompt != null && prompt.serial == 1L && rooms.sessions.single().signedRtpPresence() == presence)
            requestRtpSlots(node, presence, operator, prompt.serial, prompt.nonce, tracks, key)
        }
        rooms.publish(listOf(request))
        check(exchange(JSONObject().put("requested", true).toString()).getBoolean("approved"))
        val pending = PendingRtpGrants(me) { rooms.sessions.single().signedRtpPresence() }
        val decision = withTimeout(15_000) {
            var accepted: RtpDecision? = null
            while (accepted == null) {
                val event = rooms.next()
                accepted = readRtpDecision(node, event, key)
                if (accepted == null) pending.stage(event, key)
            }
            accepted
        }
        val plan = decision.plan
        check(plan.members.size == (if (beforeRemoval) 4 else 3) && plan.members[2].device == me)
        if (prompt != null) check(plan.nonce == prompt.nonce && plan.serial == prompt.serial && plan.members[2].tracks == tracks)
        val mic = plan.members[2].tracks.getValue(Roles.MIC)
        val camera = plan.members[2].tracks.getValue(Roles.CAMERA)
        val remote = plan.members.filter { it.device != me }
        val roles = listOf(Roles.MIC, Roles.CAMERA, Roles.SCREEN_AUDIO, Roles.SCREEN)
        val order = plan.members.flatMap { m -> roles.mapNotNull { m.tracks[it] } }
        // The muted test recorder still supplies real signed transport.
        // The two desktop clients decide which remote sounds to play.
        rooms.sessions.single().claimTogether(setOf(Roles.MIC, Roles.MONITOR))
        val approval = recovery?.accept(decision) ?: calls.open(plan, decision.permit, operator)
        val tcp = config.optBoolean("nativeTcp")
        if (tcp) check(config.optBoolean("paired"))
        val required = if (tcp) node.turnUrls.single { it.startsWith("turn:") && it.endsWith("?transport=tcp") } else null
        val lease = NodeCallLease(node, me, { true }, requiredTurnUrl = required)
        if (config.optBoolean("paired")) {
            lease.install(requireNotNull(rooms.pairedLogin))
        } else {
            val login = config.getJSONArray("logins").getJSONObject(0)
            val user = login.getString("username")
            lease.install(NodeTurnLogin(node.event.id, me, node.turnUrls, user, login.getString("credential"),
                user.substringBefore(':').toLong(), at + 3600))
        }
        val slots = ForwardedRtpSlots(approval, node, lease) { ms, fn ->
            val job = launch { delay(ms); fn() }
            AutoCloseable { job.cancel() }
        }
        val source = factory.createAudioSource(MediaConstraints())
        val audio = factory.createAudioTrack("native-mic", source)
        val picture = Picture(factory, 2, Roles.CAMERA)
        try {
            val watcher = slots.watchRoom(this, rooms.sessions.single())
            val connection = Connection()
            val gatheringStart = SystemClock.elapsedRealtime()
            val prepared = if (recovery != null && config.optBoolean("prepareRelay"))
                slots.prepareRelay(factory, connection) else null
            check(slots.publishGrants().keys == remote.map { it.device }.toSet())
            val report = JSONObject().put("published", true).put("buffered", pending.size)
            check(exchange(report.toString()).getBoolean("published"))
            val remaining = remote.map { it.device }.toMutableSet()
            fun receive(event: NostrEvent) {
                val sender = slots.receiveFrom(event, key) ?: return
                check(remaining.remove(sender))
            }
            pending.drain(approval, ::receive)
            withTimeout(12_000) { while (remaining.isNotEmpty()) receive(rooms.next()) }
            check(remaining.isEmpty())
            val local = Description()
            val opening = SystemClock.elapsedRealtime()
            if (prepared == null) slots.open(factory, connection, order, local)
            else prepared(order, local)
            withTimeout(18_000) { local.done.await(); connection.gathered.await() }
            var announced = false
            fun announce(summary: JSONObject) {
                announced = true
                summary.put("prepareMs", SystemClock.elapsedRealtime() - opening)
                if (prepared != null) summary.put("grantOverlapMs", opening - gatheringStart)
                val gathering = JSONObject().put("gathered", summary).put("network", NetworkCounts.snapshot())
                check(exchange(gathering.toString()).getBoolean("recorded"))
            }
            val (observed, offer) = connection.settled(slots, ::announce)
            if (!announced) announce(observed)
            val info = JSONObject().put("digest", approval.binding)
                .put("label", approval.label).put("sdp", offer.getOrThrow())
            val sent = SystemClock.elapsedRealtime()
            val reply = exchange(info.toString())
            val received = SystemClock.elapsedRealtime()
            val observer = Description()
            slots.answer(reply.getJSONObject("answer").getString("sdp"), reply.getString("proof"), observer)
            val protocol = withTimeout(18_000) { observer.done.await(); connection.connected.await(); slots.verifyRoute() }
            if (tcp) check(protocol == "tcp") { "Unconfirmed native TURN/TCP" }
            val verification = JSONObject().put("verified", true).put("relayProtocol", protocol).put("answerMs", received - sent)
                .put("verifyMs", SystemClock.elapsedRealtime() - received)
            check(exchange(verification.toString()).getBoolean("confirmed"))
            val cameras = remote.map { it.tracks.getValue(Roles.CAMERA) }
            val screens = remote.mapNotNull { it.tracks[Roles.SCREEN] }
            val sound = remote.flatMap { listOfNotNull(it.tracks.getValue(Roles.MIC), it.tracks[Roles.SCREEN_AUDIO]) }
            // The same joins can still have adverts from the retired
            // presentation. Require fresh references for both new shares.
            val session = rooms.sessions.single()
            fun roomRoles() = slots.roomRoles()
            var sawRetired = false
            val startedWith = withTimeout(6000) {
                var roles: ForwardedRtpAudio
                do {
                    val advertised = forwardedRtpAudio(session.identity.devicePubkey, presence,
                        approval.tracks, session.participants.value)
                    if (advertised.presentations.values.any { it in retiredScreens }) sawRetired = true
                    // The adapter alone decides what can play. Keep the
                    // previous references here only to check its result.
                    roles = roomRoles()
                    check(roles.presentations.values.none { it in retiredScreens })
                    if (roles.audible != sound.toSet()) delay(25)
                } while (roles.audible != sound.toSet())
                screens.map(roles.presentations::getValue)
            }
            check(startedWith.distinct().size == 2)
            if (beforeRemoval) retiredScreens.addAll(startedWith)
            val decoded = (cameras + screens).associateWith { AtomicInteger() }
            val charts = screens.associateWith { Chart() }
            val width = screens.associateWith { AtomicInteger() }
            val cleared = screens.associateWith { AtomicInteger() }
            val sinks = decoded.mapValues { (id, count) ->
                object : ForwardedPresentationSink {
                    override fun onFrame(frame: VideoFrame) {
                        count.incrementAndGet()
                        width[id]?.set(frame.rotatedWidth)
                        charts[id]?.observe(frame)
                    }
                    override fun clearPresentation() { cleared[id]?.incrementAndGet() }
                }
            }
            val localTracks = listOf(LocalTrack(audio, Roles.MIC, microphoneOn = true), LocalTrack(picture.track, Roles.CAMERA))
            var tick = 0
            suspend fun generate(n: Int) {
                repeat(n) { picture.send(tick); tick += 3; delay(100) }
            }
            fun gallery(index: Int, size: Int, pin: String? = null): Map<String, VideoSink> {
                val page = slots.cameraPage(index, size, pin)
                return (page.ids + screens).associateWith(sinks::getValue)
            }
            if (beforeRemoval) {
                val choice = checkNotNull(slots.syncRoomMedia(localTracks,
                    gains = sound.associateWith { 0.5 }, video = gallery(0, 4)))
                check(choice.label == approval.label && choice.ids == cameras && choice.sequence == 1L)
                val firstPage = JSONObject().put("seq", choice.sequence).put("ids", JSONArray(choice.ids))
                check(exchange(firstPage.toString()).getBoolean("selected"))
                // A first keyframe may precede attachment. Bound feedback
                // to three requests without extending the warm-up frame count.
                val pictures = cameras + screens
                repeat(3) {
                    generate(4)
                    val missing = pictures.indices.filter { decoded.getValue(pictures[it]).get() == 0 }
                    if (missing.isNotEmpty() && slots.reception().relayConfirmed) {
                        val request = JSONObject().put("missingInitial", JSONArray(missing))
                        check(exchange(request.toString()).getBoolean("requested"))
                    }
                }
                generate(10)
                val start = slots.frameCounts()
                val prior = decoded.mapValues { it.value.get() }
                generate(18)
                val signed = slots.frameCounts().mapValues { (name, n) -> n - start.getValue(name) }
                val visible = decoded.mapValues { (name, n) -> n.get() - prior.getValue(name) }
                val observation = JSONObject().put("signed", JSONArray(order.map(signed::getValue)))
                    .put("decoded", JSONArray((cameras + screens).map(visible::getValue))).put("sounds", sound.size)
                val (reception, feedback) = slots.receptionAndFeedback()
                val counters = feedback.counters
                val audioComplete = counters.keys == sound.toSet()
                observation.put("pairStatus", reception.pairStatus.name)
                    .put("counterCount", counters.size).put("audioComplete", audioComplete)
                if (!reception.relayConfirmed || !audioComplete) {
                    // Report counts to the isolated controller, then fail closed
                    // even if it incorrectly lets the withdrawal proceed.
                    exchange(observation.toString())
                    error("Incomplete initial transport or sound evidence")
                }
                rooms.withdrawing()
                check(exchange(observation.toString()).getBoolean("removing"))
                rooms.milestone("ack")
                check(signed.size == 12 && signed.values.all { it > 0 } && visible.size == 5 && visible.values.all { it > 0 })
                // Leave the live call alone. The authenticated epoch change
                // must retire the peer, transforms, sources and presentations.
                withTimeout(12_000) { watcher.join() }
                rooms.milestone("retired")
                check(!approval.current())
                check(cleared.size == 2 && cleared.values.all { it.get() > 0 })
                check(session.removedParticipants().contains(plan.members.last().participant))
                return approval
            }
            // Keep the second camera pinned through the pressure test.
            val pinned = gallery(0, 2, cameras.last())
            for (phase in 0..2) {
                val page = when (phase) {
                    0 -> gallery(0, 2)
                    1 -> gallery(1, 1)
                    else -> pinned
                }
                val choice = checkNotNull(slots.syncRoomMedia(localTracks,
                    gains = sound.associateWith { 0.5 }, video = page))
                check(choice.label == approval.label)
                val message = JSONObject().put("phase", phase).put("ids", JSONArray(choice.ids)).put("seq", choice.sequence)
                val ready = exchange(message.toString())
                check(ready.getBoolean("ready"))
                if (phase == 0 && ready.optBoolean("pictureFeedback")) {
                    // Request only a missing first picture, after the new
                    // sinks are attached. Never extend the 18-frame warm-up.
                    val pictures = screens + cameras
                    repeat(3) {
                        generate(4)
                        val missing = pictures.indices.filter {
                            pictures[it] in page && decoded.getValue(pictures[it]).get() == 0
                        }
                        if (missing.isNotEmpty()) {
                            check(slots.reception().relayConfirmed)
                            val request = JSONObject().put("missingPictures", JSONArray(missing))
                            check(exchange(request.toString()).getBoolean("requested"))
                        }
                    }
                    generate(6)
                } else generate(18)
                val references = ready.getJSONArray("charts")
                screens.forEachIndexed { i, id -> charts.getValue(id).reset(references.getString(i)) }
                val start = slots.frameCounts()
                val initial = decoded.mapValues { it.value.get() }
                val first = slots.reception()
                val since = System.nanoTime()
                generate(32)
                val delta = slots.frameCounts().mapValues { (id, n) -> n - start.getValue(id) }
                val frames = decoded.mapValues { (id, n) -> n.get() - initial.getValue(id) }
                val durationMs = (System.nanoTime() - since) / 1_000_000
                val end = slots.reception()
                val result = JSONObject().put("phase", phase)
                    .put("durationMs", durationMs)
                    .put("relayConfirmed", JSONArray(listOf(first.relayConfirmed, end.relayConfirmed)))
                    .put("pairStatus", JSONArray(listOf(first.pairStatus.name, end.pairStatus.name)))
                    .put("incomingPackets", JSONArray((sound + cameras + screens).map {
                        end.receivedSince(first, it) ?: JSONObject.NULL
                    }))
                    .put("audioFrames", JSONArray(sound.map(delta::getValue)))
                    .put("signedVideo", JSONArray((cameras + screens).map(delta::getValue)))
                    .put("decodedVideo", JSONArray((cameras + screens).map(frames::getValue)))
                    .put("charts", JSONArray(screens.map { charts.getValue(it).sample() }))
                    .put("screenWidths", JSONArray(screens.map { width.getValue(it).get() }))
                    .put("sawRetired", sawRetired)
                    .put("initialScreenFrames", JSONArray(screens.map(initial::getValue)))
                    .put("screenClears", JSONArray(screens.map { cleared.getValue(it).get() }))
                    .put("sameScreens", screens.map { roomRoles().presentations[it] } == startedWith)
                    .put("outAudio", delta.getValue(mic)).put("outVideo", delta.getValue(camera))
                check(exchange(JSONObject().put("sample", result).toString()).getBoolean("recorded"))
                check(sound.all { delta.getValue(it) > 0 } && page.keys.all { frames.getValue(it) > 0 })
                if (phase == 1) check(frames.getValue(cameras.first()) == 0 && delta.getValue(cameras.first()) == 0L)
            }
            // Only affect the first incoming microphone at this one
            // listener. The controller never dictates a reduced page.
            var last = slots.audioFeedback().counters
            check(exchange(JSONObject().put("impaired", true).toString()).getBoolean("ready"))
            var restored = false
            var uploadTrial = false
            var quietPage = false
            for (second in 1..26) {
                val before = slots.frameCounts()
                val pictures = screens.map { decoded.getValue(it).get() }
                generate(10)
                val after = slots.frameCounts()
                val update = JSONObject().put("second", second)
                    .put("sound", JSONArray(sound.map { after.getValue(it) - before.getValue(it) }))
                    .put("slides", JSONArray(screens.mapIndexed { i, id -> decoded.getValue(id).get() - pictures[i] }))
                val feedback = slots.audioFeedback()
                val reports = sound.map { id ->
                    val prior = last[id]
                    val current = feedback.counters[id]
                    val row = JSONObject()
                    if (current != null && prior != null && current.receiver == prior.receiver) {
                        row.put("samples", current.total - prior.total)
                        row.put("concealed", current.lost - prior.lost)
                        if (current.packets != null && prior.packets != null)
                            row.put("received", current.packets - prior.packets)
                        if (current.missing != null && prior.missing != null)
                            row.put("missing", current.missing - prior.missing)
                        if (current.energy != null && prior.energy != null)
                            row.put("signal", current.energy!! > prior.energy!!)
                    }
                    row
                }
                update.put("progress", JSONArray(reports))
                last = feedback.counters
                if (feedback.changed) {
                    val choice = slots.syncRoomMedia(localTracks, gains = sound.associateWith { 0.5 }, video = pinned)
                    if (choice != null) {
                        check(choice.label == approval.label)
                        update.put("seq", choice.sequence).put("ids", JSONArray(choice.ids))
                        if (choice.ids.isEmpty()) quietPage = true
                        if (quietPage && choice.ids.size == 2) restored = true
                    }
                }
                val receipt = exchange(JSONObject().put("feedback", update).toString())
                check(receipt.getBoolean("recorded"))
                if (restored) {
                    uploadTrial = receipt.optBoolean("uploadTrial")
                    break
                }
            }
            check(restored)
            generate(18)
            val seen = decoded.mapValues { it.value.get() }
            generate(12)
            check(decoded.all { (id, n) -> n.get() > seen.getValue(id) })
            if (uploadTrial) {
                check(config.optBoolean("paired"))
                slots.audioFeedback()
                check(exchange(JSONObject().put("uploadReady", true).toString()).getBoolean("ready"))
                var complete = false
                for (second in 1..62) {
                    val before = slots.frameCounts()
                    val pictures = screens.map { decoded.getValue(it).get() }
                    generate(10)
                    val after = slots.frameCounts()
                    val (reception, feedback) = slots.receptionAndFeedback()
                    if (feedback.changed) {
                        check(slots.syncRoomMedia(localTracks, gains = sound.associateWith { 0.5 }, video = pinned) == null)
                    }
                    val mode = when {
                        feedback.upload.paused -> "PAUSED"
                        else -> feedback.upload.limit?.name ?: "NORMAL"
                    }
                    val report = JSONObject().put("second", second).put("mode", mode)
                        .put("relay", reception.relayConfirmed).put("loss", feedback.reportedLoss ?: -1L)
                        .put("voice", after.getValue(mic) - before.getValue(mic))
                        .put("camera", after.getValue(camera) - before.getValue(camera))
                        .put("sounds", JSONArray(sound.map { after.getValue(it) - before.getValue(it) }))
                        .put("slides", JSONArray(screens.mapIndexed { i, id -> decoded.getValue(id).get() - pictures[i] }))
                    val response = exchange(JSONObject().put("upload", report).toString())
                    check(response.getBoolean("recorded"))
                    if (response.getBoolean("complete")) {
                        complete = true
                        break
                    }
                }
                check(complete)
            }
            // Only the presenter gets a stop command. Let the room watcher
            // clear the surface and withdraw sound before any UI refresh.
            val original = roomRoles().presentations.getValue(screens.first())
            check(cleared.values.all { it.get() == 0 })
            check(exchange(JSONObject().put("observing", true).toString()).getBoolean("observe"))
            val started = System.nanoTime()
            val expected = sound.toSet() - sound[1]
            withTimeout(4000) {
                while (cleared.getValue(screens.first()).get() == 0 || slots.audioFeedback().counters.keys != expected) delay(20)
            }
            val detachMs = (System.nanoTime() - started) / 1_000_000
            check(screens.first() !in roomRoles().presentations)
            val baseline = screens.map { decoded.getValue(it).get() }
            val prior = slots.frameCounts()
            generate(8)
            val continued = slots.frameCounts()
            val frames = screens.mapIndexed { i, id -> decoded.getValue(id).get() - baseline[i] }
            check(frames.first() == 0 && frames.last() > 0 && cleared.getValue(screens.last()).get() == 0)
            check(expected.all { continued.getValue(it) > prior.getValue(it) })
            val withdrawal = JSONObject().put("detachMs", detachMs).put("pictures", JSONArray(frames))
                .put("sound", JSONArray(expected.map { continued.getValue(it) - prior.getValue(it) }))
            val fresh = exchange(JSONObject().put("observed", withdrawal).toString()).getString("chart")
            withTimeout(4000) {
                while (roomRoles().audible != sound.toSet()) delay(20)
            }
            check(roomRoles().presentations.getValue(screens.first()) != original)
            check(slots.audioFeedback().counters.keys == expected && decoded.getValue(screens.first()).get() == baseline.first())
            charts.getValue(screens.first()).reset(fresh)
            slots.syncRoomMedia(localTracks, gains = sound.associateWith { 0.5 }, video = pinned)
            val initialFeedback = slots.audioFeedback().counters
            val beforeReplace = screens.map { decoded.getValue(it).get() }
            generate(18)
            val recovered = slots.audioFeedback().counters
            val signals = sound.map { id ->
                val a = initialFeedback.getValue(id)
                val b = recovered.getValue(id)
                a.receiver == b.receiver && checkNotNull(b.energy) > checkNotNull(a.energy)
            }
            val replacement = JSONObject().put("cleared", JSONArray(screens.map { cleared.getValue(it).get() }))
                .put("pictures", JSONArray(screens.mapIndexed { i, id -> decoded.getValue(id).get() - beforeReplace[i] }))
                .put("charts", JSONArray(screens.map { charts.getValue(it).sample() }))
                .put("signals", JSONArray(signals))
            check(exchange(JSONObject().put("replacement", replacement).toString()).getBoolean("recorded"))
            // Withdraw the two claims in turn. The watcher must enforce
            // both changes with no UI sync and no withdrawal of the camera.
            check(slots.audioFeedback().counters.keys == sound.toSet())
            session.release(Roles.MONITOR)
            withTimeout(2500) {
                while (session.localRoles.value.holdsMonitor || slots.audioFeedback().counters.isNotEmpty()) delay(25)
            }
            check(session.localRoles.value.holdsMic)
            val sending = slots.frameCounts()
            generate(5)
            check(slots.frameCounts().getValue(mic) > sending.getValue(mic))
            session.release(Roles.MIC)
            withTimeout(2500) { while (session.localRoles.value.holdsMic) delay(25) }
            generate(4)
            check(exchange(JSONObject().put("released", true).toString()).getBoolean("ready"))
            val stopped = slots.frameCounts()
            generate(7)
            val still = slots.frameCounts()
            val muted = still.getValue(mic) - stopped.getValue(mic)
            check(muted == 0L && still.getValue(camera) > stopped.getValue(camera))
            check(slots.audioFeedback().counters.isEmpty())
            check(exchange(JSONObject().put("mutedFrames", muted).toString()).getBoolean("recorded"))
            session.claimTogether(setOf(Roles.MIC, Roles.MONITOR))
            withTimeout(2500) {
                while (!session.localRoles.value.holdsMic || !session.localRoles.value.holdsMonitor) delay(25)
            }
            // A claim by itself cannot restore a previously detached source.
            generate(3)
            check(slots.frameCounts().getValue(mic) == still.getValue(mic) && slots.audioFeedback().counters.isEmpty())
            slots.syncRoomMedia(localTracks, gains = sound.associateWith { 0.5 }, video = pinned)
            generate(11)
            val resumed = slots.frameCounts().getValue(mic) - still.getValue(mic)
            check(resumed > 0L && slots.audioFeedback().counters.keys == sound.toSet())
            val guestRemovalRequest = exchange(JSONObject().put("resumedFrames", resumed).toString())
            check(guestRemovalRequest.getBoolean("recorded"))
            if (guestRemovalRequest.optBoolean("liveWithdrawal")) {
                // Leave the generated sources and sinks attached. Neither the test nor
                // the operator stops media to make a withdrawn allocation look quiet.
                check(config.optBoolean("paired") && lease.permitted())
                generate(8)
                val tracks = sound + cameras + screens
                val before = slots.frameCounts()
                check(tracks.all { before.getValue(it) > 0 })
                val watching = exchange(JSONObject().put("watching", true).toString())
                check(watching.getBoolean("ready"))
                generate(12)
                val after = slots.frameCounts()
                val advanced = tracks.count { after.getValue(it) > before.getValue(it) }
                check(advanced == 0 && lease.permitted())
                val blocked = JSONObject().put("incomingAdvanced", advanced).put("incomingTracks", tracks.size)
                check(exchange(blocked.toString()).getBoolean("recorded"))
            }
            session.setCall(null)
            withTimeout(2500) { watcher.join() }
            check(!approval.current())
            val retirement = exchange(JSONObject().put("retired", true).toString())
            if (config.optBoolean("paired")) {
                check(retirement.getBoolean("withdrawn"))
                lease.close()
                check(!lease.permitted())
                val refusal = rooms.checkWithdrawal()
                check(exchange(JSONObject().put("refused", refusal).toString()).getBoolean("complete"))
            } else check(retirement.getBoolean("complete"))
            return null
        } finally {
            pending.close()
            slots.close()
            lease.close()
            picture.close()
            audio.dispose()
            source.dispose()
        }
    }

    private suspend fun CoroutineScope.inRoom(
        factories: List<PeerConnectionFactory>, config: JSONObject, exchange: (String) -> JSONObject,
        at: Long, node: NodeRoomRecord, rooms: RtpProbeRooms,
    ) {
        val presence = rooms.join(exchange)
        val keys = rooms.keys
        val members = keys.mapIndexed { i, key ->
            val roles = mutableListOf(Roles.MIC, Roles.CAMERA)
            if (i < 2) roles.addAll(listOf(Roles.SCREEN_AUDIO, Roles.SCREEN))
            val device = Schnorr.publicKeyHex(key)
            val live = presence.devices.getValue(device)
            RtpEndpoint(device, live.participant, live.sid, live.join, "signed-rtp-v1", roles.associateWith { id() })
        }
        val request = JSONArray(members.map { member ->
            JSONObject().put("device", member.device).put("participant", member.participant).put("sid", member.sid)
                .put("join", member.join).put("profile", member.profile).put("tracks", JSONObject(member.tracks))
        })
        val wraps = exchange(JSONObject().put("members", request).toString()).getJSONArray("wraps")
        check(wraps.length() == members.size)
        val delivered = rooms.approvals(keys.indices.map { i ->
            NostrEvent.fromJson(Json.parseToJsonElement(wraps.getJSONObject(i).toString()))
        })
        val decisions = keys.mapIndexed { i, secret ->
            val wrap = delivered[i]
            check(readRtpDecision(node, wrap, keys[(i + 1) % keys.size]) == null)
            checkNotNull(readRtpDecision(node, wrap, secret)).also { approved ->
                check(approved.plan.members == members && approved.plan.room == node.room && approved.plan.epoch == presence.epoch)
                check(approved.plan.call == config.getString("call") && approved.plan.operator == config.getString("operator"))
            }
        }
        check(decisions.map { it.digest }.distinct().size == 1)
        val calls = rooms.sessions.map { it.signedRtpCall() }
        val slots = mutableListOf<ForwardedRtpSlots>()
        val pictures = mutableListOf<Picture>()
        val mics = mutableListOf<AudioTrack>()
        val audioSources = mutableListOf<AudioSource>()
        try {
            val sources = JSONArray()
            val order = members.flatMap { it.tracks.values }
            val active = calls.mapIndexed { i, call ->
                val member = members[i]
                val approved = call.open(decisions[i].plan, decisions[i].permit, config.getString("operator"))
                val login = config.getJSONArray("logins").getJSONObject(i)
                val username = login.getString("username")
                val lease = NodeCallLease(node, member.device, { true })
                lease.install(NodeTurnLogin(node.event.id, member.device, node.turnUrls, username, login.getString("credential"),
                    username.substringBefore(':').toLong(), at + 3600))
                slots.add(ForwardedRtpSlots(approved, node, lease) { ms, fn ->
                    val job = launch { delay(ms); fn() }
                    AutoCloseable { job.cancel() }
                })
                fun binding(role: String) = JSONObject().put("sender", approved.label).put("id", member.tracks.getValue(role))
                fun pair(audio: String, video: String) = JSONObject().put("sender", approved.label).put("role", video)
                    .put("audio", binding(audio)).put("video", binding(video))
                val list = JSONArray().put(pair(Roles.MIC, Roles.CAMERA))
                if (i < 2) list.put(pair(Roles.SCREEN_AUDIO, Roles.SCREEN))
                sources.put(list)
                approved
            }
            val watchers = slots.mapIndexed { i, slot -> slot.watchRoom(this, rooms.sessions[i]) }
            val receipts = slots.map { it.publishGrants() }
            rooms.grants(receipts, slots)
            val observers = slots.map { Connection() }
            val local = slots.mapIndexed { i, slot ->
                Description().also { slot.open(factories[i], observers[i], order, it) }
            }
            val offers = JSONArray()
            withTimeout(18_000) {
                for (i in slots.indices) {
                    local[i].done.await()
                    observers[i].gathered.await()
                }
            }
            val settled = observers.mapIndexed { i, observer -> async { observer.settled(slots[i]) } }.awaitAll()
            val gathering = JSONObject().put("gathered", JSONArray(settled.map { it.first }))
                .put("network", NetworkCounts.snapshot())
            check(exchange(gathering.toString()).getBoolean("recorded"))
            for (i in slots.indices)
                offers.put(JSONObject().put("digest", active[i].binding).put("sdp", settled[i].second.getOrThrow()))
            val answers = exchange(JSONObject().put("sources", sources).put("offers", offers).toString()).getJSONArray("answers")
            val remote = slots.mapIndexed { i, slot ->
                val result = answers.getJSONObject(i)
                Description().also { slot.answer(result.getJSONObject("answer").getString("sdp"), result.getString("proof"), it) }
            }
            withTimeout(18_000) {
                for (i in slots.indices) {
                    remote[i].done.await()
                    observers[i].connected.await()
                    slots[i].verifyRoute()
                }
            }

            check(exchange(JSONObject().put("verified", true).toString()).getBoolean("confirmed"))
            val slides = if (config.optBoolean("presenterUpload")) {
                members.indices.filter { Roles.SCREEN in members[it].tracks }.associateWith { Slide(it) }
            } else emptyMap()
            val tracks = members.indices.map { i ->
                val factory = factories[i]
                val source = factory.createAudioSource(MediaConstraints()).also { audioSources.add(it) }
                val mic = factory.createAudioTrack("mic-$i", source).also { mics.add(it) }
                buildList {
                    add(LocalTrack(mic, Roles.MIC, microphoneOn = true))
                    for (role in listOf(Roles.CAMERA, Roles.SCREEN)) if (role in members[i].tracks) {
                        val picture = Picture(factory, i, role, if (role == Roles.SCREEN) slides[i] else null)
                        pictures.add(picture)
                        add(LocalTrack(picture.track, role))
                    }
                }
            }
            val decoded = mutableMapOf<Pair<Int, String>, AtomicInteger>()
            val wrong = AtomicInteger()
            val charts = mutableMapOf<Pair<Int, String>, Chart>()
            val sinks = members.indices.map { viewer ->
                buildMap {
                    for (i in members.indices) if (i != viewer) {
                        for (role in listOf(Roles.CAMERA, Roles.SCREEN)) {
                            val publication = members[i].tracks[role] ?: continue
                            val count = AtomicInteger()
                            decoded[viewer to publication] = count
                            val shade = 24 + i * 36 + if (role == Roles.SCREEN) 100 else 0
                            val chart = if (role == Roles.SCREEN) slides[i]?.let { slide ->
                                Chart().also {
                                    it.reset(slide.reference)
                                    charts[viewer to publication] = it
                                }
                            } else null
                            put(publication, VideoSink { frame ->
                                chart?.observe(frame)
                                val buffer = frame.buffer.toI420() ?: return@VideoSink
                                try {
                                    val tone = buffer.dataY.get(0).toInt() and 255
                                    if (tone in (shade - 5)..(shade + 28)) count.incrementAndGet()
                                    else wrong.incrementAndGet()
                                } finally { buffer.release() }
                            })
                        }
                    }
                }
            }
            val viewer = slots.lastIndex
            val hidden = members[0].tracks.getValue(Roles.CAMERA)
            val microphones = members.map { it.tracks.getValue(Roles.MIC) }
            val unused = members.mapNotNull { it.tracks[Roles.SCREEN_AUDIO] }
            fun select(i: Int, page: Boolean) = checkNotNull(slots[i].syncMedia(tracks[i], true, true,
                gains = (microphones - microphones[i]).associateWith { 0.5 },
                video = if (page) sinks[i] - hidden else sinks[i]))
            val selected = JSONArray()
            for (i in slots.indices) {
                val choice = select(i, false)
                check(choice.label == active[i].label && choice.ids.size == 2 && choice.sequence == 1L)
                selected.put(JSONObject().put("seq", choice.sequence).put("ids", JSONArray(choice.ids)))
            }
            var tick = 0
            suspend fun frames(n: Int) {
                repeat(n) {
                    for (picture in pictures) picture.send(tick)
                    tick += 3
                    delay(100)
                }
            }
            val phases = JSONArray()
            for (phase in 0..4) {
                val message = JSONObject().put("phase", phase)
                if (phase == 0) message.put("initial", selected)
                if (phase >= 3) {
                    // Same physical recording source and screen, only the
                    // first speaker's microphone claim is withdrawn.
                    val update = slots[0].syncMedia(tracks[0], phase == 4, true,
                        gains = microphones.drop(1).associateWith { 0.5 }, video = sinks[0])
                    check(update == null)
                }
                if (phase in 1..2) {
                    val selection = select(viewer, phase == 1)
                    check(selection.label == active[viewer].label && selection.sequence == phase + 1L)
                    message.put("seq", selection.sequence).put("ids", JSONArray(selection.ids))
                }
                check(exchange(message.toString()).getBoolean("ready"))
                frames(12)
                // Ignore in-flight packets before checking the muted speaker.
                if (phase == 3) check(exchange(JSONObject().put("drained", phase).toString()).getBoolean("ready"))
                val before = slots.map { it.frameCounts() }
                val initial = decoded.mapValues { it.value.get() }
                frames(32)
                val video = decoded.mapValues { (key, value) -> value.get() - initial.getValue(key) }
                val visible = video.filterKeys { phase != 1 || it != (viewer to hidden) }
                val counts = slots.mapIndexed { i, slot ->
                    slot.frameCounts().mapValues { (pub, count) -> count - before[i].getValue(pub) }
                }
                val expected = if (phase == 3) microphones.drop(1) else microphones
                val audio = counts.flatMapIndexed { i, values -> (expected - microphones[i]).map(values::getValue) }
                val muted = if (phase == 3) counts.sumOf { it.getValue(microphones.first()) } else 0L
                val signed = visible.keys.map { (i, pub) -> counts[i].getValue(pub) }
                val result = JSONObject().put("phase", phase).put("micPaths", audio.size).put("videoPaths", visible.size)
                    .put("minMicFrames", audio.min()).put("minVideoFrames", signed.min())
                    .put("mutedFrames", muted)
                    .put("unusedFrames", counts.sumOf { row -> unused.sumOf { row.getValue(it) } })
                    .put("minDecoded", visible.values.min()).put("wrongPicture", wrong.get())
                    .put("hiddenDecoded", if (phase == 1) video.getValue(viewer to hidden) else 0)
                    .put("hiddenSigned", if (phase == 1) counts[viewer].getValue(hidden) else 0)
                check(exchange(JSONObject().put("sample", result).toString()).getBoolean("recorded"))
                check(muted == 0L && audio.size == 2 * expected.size && audio.min() >= 10 && signed.min() >= 5 && visible.values.min() >= 5)
                check(wrong.get() == 0 && counts.all { values -> unused.all { values.getValue(it) == 0L } })
                if (phase == 1) {
                    check(video.getValue(viewer to hidden) == 0)
                    check(counts[viewer].getValue(hidden) == 0L)
                }
                phases.put(result)
            }
            if (slides.isNotEmpty()) {
                check(slides.size == 2 && charts.size == 4)
                val presenter = slots.first()
                presenter.audioFeedback()
                check(exchange(JSONObject().put("presenterReady", true).toString()).getBoolean("ready"))
                var complete = false
                for (second in 1..62) {
                    val before = slots.map { it.frameCounts() }
                    val views = decoded.mapValues { it.value.get() }
                    val priorHd = charts.mapValues { it.value.sample().getInt("hdFrames") }
                    frames(10)
                    val counts = slots.mapIndexed { i, slot ->
                        slot.frameCounts().mapValues { (id, n) -> n - before[i].getValue(id) }
                    }
                    val (reception, feedback) = presenter.receptionAndFeedback()
                    if (feedback.changed) {
                        check(presenter.syncMedia(tracks.first(), true, true,
                            gains = microphones.drop(1).associateWith { 0.5 }, video = sinks.first()) == null)
                    }
                    val mode = if (feedback.upload.paused) "PAUSED" else feedback.upload.limit?.name ?: "NORMAL"
                    val video = decoded.mapValues { (key, value) -> value.get() - views.getValue(key) }
                    val audio = counts.flatMapIndexed { i, values -> (microphones - microphones[i]).map(values::getValue) }
                    val others = video.filterKeys { it.second != hidden }
                    val camera = video.filterKeys { it.second == hidden }
                    check(wrong.get() == 0 && counts.all { row -> unused.all { row.getValue(it) == 0L } })
                    check(audio.size == 6 && camera.size == 2 && others.size == 8)
                    val samples = charts.map { (key, chart) ->
                        val sample = chart.sample()
                        sample.put("hdFrames", sample.getInt("hdFrames") - priorHd.getValue(key))
                    }
                    val report = JSONObject().put("second", second).put("mode", mode)
                        .put("relay", reception.relayConfirmed).put("loss", feedback.reportedLoss ?: -1L)
                        .put("voice", audio.min()).put("charts", JSONArray(samples))
                        .put("otherDecoded", others.values.min())
                        .put("otherSigned", others.keys.minOf { (i, pub) -> counts[i].getValue(pub) })
                        .put("cameraDecoded", JSONArray(camera.values))
                        .put("cameraSigned", JSONArray(camera.keys.map { (i, pub) -> counts[i].getValue(pub) }))
                    val response = exchange(JSONObject().put("presenter", report).toString())
                    check(response.getBoolean("recorded"))
                    if (response.optBoolean("measurePointer")) {
                        // Count distinct positions only while the camera is paused.
                        for ((index, slide) in slides) {
                            val id = members[index].tracks.getValue(Roles.SCREEN)
                            charts.filterKeys { it.second == id }.values.forEach { it.reset(slide.reference) }
                        }
                    }
                    if (response.getBoolean("complete")) {
                        complete = true
                        break
                    }
                }
                check(complete)
            }
            val leaving = SystemClock.elapsedRealtime()
            rooms.depart()
            withTimeout(2500L) { watchers.joinAll() }
            val retiredMs = SystemClock.elapsedRealtime() - leaving
            for (slot in slots) {
                check(runCatching { slot.syncMedia(emptyList(), false, false) }.isFailure)
            }
            check(active.none { it.current() })
            check(exchange(JSONObject().put("retired", slots.size).put("retiredMs", retiredMs).put("phases", phases.length()).toString())
                .getBoolean("complete"))
        } finally {
            slots.forEach { it.close() }
            calls.forEach { it.close() }
            pictures.forEach { it.close() }
            mics.forEach { it.dispose() }
            audioSources.forEach { it.dispose() }
        }
    }
}
