package dev.forgesworn.kithmoot.media

import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.media.projection.MediaProjection
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowManager
import dev.forgesworn.kithmoot.media.effects.BackgroundChoice
import dev.forgesworn.kithmoot.media.effects.BackgroundPreference
import dev.forgesworn.kithmoot.media.effects.BackgroundProcessor
import dev.forgesworn.kithmoot.media.effects.FrameCompositor
import dev.forgesworn.kithmoot.media.effects.ReducedMotion
import dev.forgesworn.kithmoot.session.Roles
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.EglBase
import org.webrtc.MediaConstraints
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnectionFactory
import org.webrtc.ScreenCapturerAndroid
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoCapturer
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import java.util.UUID

/** One track this device is publishing, and what it is for. */
data class LocalTrack(
    val track: MediaStreamTrack,
    val role: String,
    /**
     * This device silenced the track at the source: `setEnabled(false)`, not a
     * listener's own volume choice.
     *
     * It travels on the roster so the room can show who is muted without
     * guessing from an absent track - a device with everything switched off
     * looks exactly like a device that is muted, and only one of them is still
     * in the conversation. Mute is deliberately not the same act as releasing
     * the microphone: the track stays live, so the slot carrying it keeps
     * progressing and the health ladder has something to measure.
     */
    val muted: Boolean = false,
    val microphoneOn: Boolean = false,
    val microphoneMuted: Boolean = false,
) {
    val trackId: String get() = track.id()
}

/** The same track, as the fixed-slot machine wants it: a role and something to
 *  hand the sender. See `SlotTrack`. */
fun LocalTrack.slot(): SlotTrack = SlotTrack(role = role, media = track)

/**
 * Camera, microphone and screen capture.
 *
 * Screen capture is the reason this application exists at all. Mobile browsers
 * cannot share a screen - `getDisplayMedia` is simply absent on iOS Safari and
 * unreliable on Android Chrome - so a room where somebody needs to show
 * something from a phone has to be joined from an app. Everything else here
 * could have stayed in the browser.
 */
class LocalMedia(
    private val context: Context,
    private val factory: PeerConnectionFactory,
    private val eglBase: EglBase,
    private val playbackAudio: PlaybackAudio = PlaybackAudio(),
) {

    private val _tracks = MutableStateFlow<List<LocalTrack>>(emptyList())
    val tracks: StateFlow<List<LocalTrack>> = _tracks.asStateFlow()

    internal data class RecordingSource(val track: LocalTrack, val revision: Long)
    @Volatile internal var recordingSources: Map<String, RecordingSource> = emptyMap()
        private set
    private var recordingSourceRevision = 0L

    private var microphoneRequested = false
    private var audioSource: AudioSource? = null
    private var audioTrack: AudioTrack? = null

    private var cameraCapturer: CameraVideoCapturer? = null
    private var cameraSource: VideoSource? = null
    private class CameraCapture {
        @Volatile var failed = false
    }
    @Volatile private var cameraCapture: CameraCapture? = null

    /** What the camera source hands the encoders; see [VideoLadder]. */
    private var cameraRung: VideoRung = VideoLadder.FULL
    private val power = context.getSystemService(PowerManager::class.java)
    private val cooling = CameraCooling()
    private var powerSave = false
    private var appliedFormat: CameraFormat? = null
    private var cameraTrack: VideoTrack? = null
    private var cameraHelper: SurfaceTextureHelper? = null
    private var frontFacing = true
    internal fun usesFrontCamera(): Boolean = frontFacing

    /**
     * What is drawn behind the person, when anything is.
     *
     * Made with the camera and destroyed with it, which is most of the battery
     * answer: a segmentation model is not left loaded for a camera that is off.
     * Held here rather than in the view model because the processor belongs to
     * the `VideoSource`, and the source's life is this class's business.
     */
    private var background: BackgroundProcessor? = null
    // The dark fill until told otherwise: a camera started before the room's
    // choice arrives must not go out on the room.
    private var backgroundChoice = BackgroundPreference.DEFAULT
    private val visible = MutableStateFlow(true)
    internal val appVisibility: StateFlow<Boolean> = visible.asStateFlow()
    private val appVisible get() = visible.value

    /** Told when the compositor has given up on a run of frames. */
    var onBackgroundTrouble: ((String) -> Unit)? = null
    var onFacePrivacyStatus: ((dev.forgesworn.kithmoot.media.effects.FacePrivacyMode, String) -> Unit)? = null

    private var screenCapturer: VideoCapturer? = null
    private var screenSource: VideoSource? = null
    private var screenTrack: VideoTrack? = null
    private var screenHelper: SurfaceTextureHelper? = null
    @Volatile internal var screenRedaction: ScreenShareRedaction? = null
        private set

    /** Set when the screen capturer's projection is torn down by the system. */
    var onScreenShareStopped: (() -> Unit)? = null
    var onScreenContent: ((width: Int, height: Int, visible: Boolean) -> Unit)? = null
    private var screenGeneration = 0
    private var capturedWidth = 0
    private var capturedHeight = 0
    private var capturedVisible = true
    private val screenCallbacks = android.os.Handler(android.os.Looper.getMainLooper())


    /** Set when the camera stops for a reason this application did not choose. */
    var onCameraLost: (() -> Unit)? = null

    /**
     * The camera can be taken away without being asked for.
     *
     * Another application or a system policy can take it away. A freeze can
     * also be a frame-rate warning, and ordinary stops close the device.
     */
    private val cameraEvents = object : CameraVideoCapturer.CameraEventsHandler {
        private fun lost() {
            val capture = cameraCapture ?: return
            capture.failed = true
            onCameraLost?.invoke()
        }

        override fun onCameraError(error: String?) = lost()
        override fun onCameraDisconnected() = lost()
        override fun onCameraFreezed(error: String?) = Unit
        override fun onCameraOpening(name: String?) = Unit
        override fun onFirstFrameAvailable() = Unit
        override fun onCameraClosed() = Unit
    }

    val microphoneTrack: AudioTrack? get() = audioTrack?.takeIf { microphoneRequested }
    val localCameraTrack: VideoTrack? get() = cameraTrack
    internal val cameraCaptureFailed: Boolean get() = cameraCapture?.failed == true
    val localScreenTrack: VideoTrack? get() = screenTrack

    /**
     * Starts the microphone. [muted] starts it silenced at the source, so a
     * microphone moved here from a device where it was muted never sends a
     * moment of sound before the mute lands.
     */
    @Synchronized
    fun startMicrophone(muted: Boolean = false): AudioTrack? {
        microphoneRequested = true
        micMuted = muted
        playbackAudio.microphone = !muted
        val track = ensureAudioTrack()
        track.setEnabled(playbackAudio.active || !muted)
        publish()
        return track
    }

    private fun ensureAudioTrack(): AudioTrack {
        audioTrack?.let { return it }
        val constraints = MediaConstraints().apply {
            // WebRTC's software processing, which the audio device module
            // leaves in charge by declining the handset's built-in effects.
            mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl", "true"))
        }
        val source = factory.createAudioSource(constraints)
        val track = factory.createAudioTrack(trackId(Roles.MIC), source)
        audioSource = source
        audioTrack = track
        return track
    }

    @Synchronized
    fun stopMicrophone() {
        microphoneRequested = false
        playbackAudio.microphone = false
        micMuted = false
        if (!playbackAudio.active) releaseAudioTrack()
        publish()
    }

    private fun releaseAudioTrack() {
        audioTrack?.let { runCatching { it.setEnabled(false) } }
        audioTrack = null
        audioSource?.let { runCatching { it.dispose() } }
        audioSource = null
        publish()
    }

    @Synchronized
    fun startCamera(): VideoTrack? {
        cameraTrack?.let { return it }
        if (!appVisible) return null
        val capturer = createCameraCapturer() ?: return null
        val helper = SurfaceTextureHelper.create("camera-capture", eglBase.eglBaseContext)
        val source = factory.createVideoSource(false)
        // Set before the capturer starts, so there is no window in which a
        // frame reaches the encoder without having been through the rule in
        // `routeFor`. With no scene chosen it forwards frames untouched.
        source.setVideoProcessor(newBackgroundProcessor())
        capturer.initialize(helper, context, source.capturerObserver)
        val track = RetainedVideoTrack.adopt(factory.createVideoTrack(trackId(Roles.CAMERA), source))

        cameraCapturer = capturer
        cameraHelper = helper
        cameraSource = source
        cameraTrack = track
        startCameraCapture(capturer)
        publish()
        return track
    }

    private fun startCameraCapture(capturer: CameraVideoCapturer) {
        // Keep one capture session across quality and privacy changes.
        applyCameraFormat()
        cameraCapture = CameraCapture()
        capturer.startCapture(CAMERA_WIDTH, CAMERA_HEIGHT, CAMERA_FPS)
    }

    private fun pauseCameraCapture() {
        if (cameraCapture == null) return
        cameraCapture = null
        runCatching { cameraCapturer?.stopCapture() }
    }

    /**
     * Fit the camera to a call of this size.
     *
     * One downscale at the source, so a phone on a four-way call encodes
     * 640 by 360 three times rather than 720p three times. Takes effect on
     * the next frame, or when the camera next starts.
     */
    @Synchronized
    fun adaptCamera(rung: VideoRung) {
        cameraRung = rung
        refreshCameraFormat()
    }

    /** Reuse the existing call health tick. No new timer, camera restart or
     * power service query while the sensor is stopped. */
    @Synchronized
    internal fun refreshCameraFormat() {
        if (cameraCapture != null) applyCameraFormat()
    }

    private fun applyCameraFormat() {
        val source = cameraSource ?: return
        // Treat missing readings independently. A failed power query must
        // neither stop the call health tick nor count as a cooler sample.
        val thermalStatus = runCatching { power?.currentThermalStatus }.getOrNull()
        powerSave = runCatching { power?.isPowerSaveMode }.getOrNull() ?: powerSave
        val limit = cooling.update(thermalStatus, SystemClock.elapsedRealtime())
        val format = cameraRung.cameraFormat(backgroundChoice.on, powerSave, limit)
        if (format == appliedFormat) return
        runCatching { source.adaptOutputFormat(format.width, format.height, format.fps) }
            .onSuccess { appliedFormat = format }
    }

    @Synchronized
    fun stopCamera() {
        pauseCameraCapture()
        // The view can detach on a later Compose frame, after factory teardown.
        // Remove its native sinks now; the guarded wrapper makes that late
        // detach a no-op.
        runCatching { cameraTrack?.dispose() }
        runCatching { cameraCapturer?.dispose() }
        runCatching { cameraHelper?.dispose() }
        // The source has to go before the processor: a frame arriving after the
        // compositor has given its bitmaps back would find nothing to draw on.
        runCatching { cameraSource?.setVideoProcessor(null) }
        runCatching { cameraSource?.dispose() }
        runCatching { background?.close() }
        background = null
        cameraCapturer = null
        cameraHelper = null
        cameraSource = null
        appliedFormat = null
        cameraTrack = null
        publish()
    }

    @Synchronized
    fun switchCamera() {
        frontFacing = !frontFacing
        background?.setFrontFacing(frontFacing)
        cameraCapturer?.switchCamera(null)
    }

    /**
     * Put a sea behind the person, or take it away again.
     *
     * Remembered even with the camera off, so turning the camera back on comes
     * up with the background the person last chose rather than with their room.
     */
    @Synchronized
    fun setBackground(choice: BackgroundChoice) {
        if (backgroundChoice != choice) invalidateRecordingSource(Roles.CAMERA)
        backgroundChoice = choice
        background?.setChoice(choice)
        refreshCameraFormat()
    }

    @Synchronized
    fun background(): BackgroundChoice = backgroundChoice

    /**
     * The application is, or is not, in front of the person.
     *
     * Release the sensor while hidden and retain the requested track. The
     * same sender gets frames again when the call returns to view.
     */
    @Synchronized
    fun setAppVisible(visible: Boolean) {
        if (appVisible == visible) return
        invalidateRecordingSource(Roles.CAMERA)
        this.visible.value = visible
        background?.setVisible(visible)
        val capturer = cameraCapturer ?: return
        if (visible) startCameraCapture(capturer) else pauseCameraCapture()
    }

    private fun newBackgroundProcessor(): BackgroundProcessor {
        val compositor = FrameCompositor(
            context = context,
            openSegmenter = dev.forgesworn.kithmoot.media.effects.MediaPipeSegmenter::open,
            reducedMotion = ReducedMotion(context)::on,
            onFacePrivacyStatus = { mode, message -> onFacePrivacyStatus?.invoke(mode, message) },
        )
        val made = BackgroundProcessor(
            composer = compositor,
            onTrouble = { message -> onBackgroundTrouble?.invoke(message) },
        )
        made.setChoice(backgroundChoice)
        made.setFrontFacing(frontFacing)
        made.setVisible(appVisible)
        background = made
        return made
    }

    /**
     * Starts sharing the screen from the consent the user just gave.
     *
     * [permission] is the intent handed back by the MediaProjection consent
     * dialog. It is single-use: the projection it creates dies with the capturer,
     * and sharing again means asking again. A foreground service with the
     * `mediaProjection` type must already be running or the platform refuses to
     * create the projection at all.
     */
    @Synchronized
    fun startScreenShare(permission: Intent, shareAudio: Boolean = true, redact: Boolean = false, composeAreas: Boolean = false): VideoTrack? {
        screenTrack?.let { return it }
        val generation = ++screenGeneration
        capturedWidth = 0; capturedHeight = 0; capturedVisible = true
        // Screencast encoders favour text sharpness over frame rate.
        val source = factory.createVideoSource(true)
        val protectedShare = redact || composeAreas
        val redaction = if (protectedShare) {
            val displays = context.getSystemService(DisplayManager::class.java)
            ScreenShareRedaction(
                source.capturerObserver,
                readDisplayRotation = { displays?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation },
                composeAreas = composeAreas,
                // An idle screen may have no new frames to paint. Ask WebRTC
                // to refresh the cover or sample its current texture on cue.
                refreshCapture = { delay ->
                    screenCallbacks.postDelayed({
                        synchronized(this) {
                            if (generation == screenGeneration) screenHelper?.forceFrame()
                        }
                    }, delay)
                },
            )
        } else null
        screenSource = source
        screenRedaction = redaction
        val callback = object : MediaProjection.Callback() {
            override fun onStop() {
                redaction?.hide()
                screenCallbacks.post { synchronized(this@LocalMedia) {
                    if (generation == screenGeneration) onScreenShareStopped?.invoke()
                } }
            }
            override fun onCapturedContentResize(width: Int, height: Int) {
                val revision = redaction?.sourceChanging()
                screenCallbacks.post { synchronized(this@LocalMedia) {
                    if (generation != screenGeneration || width <= 0 || height <= 0) return@synchronized
                    capturedWidth = width; capturedHeight = height
                    val size = dev.forgesworn.kithmoot.drawing.drawingCaptureSize(width, height)
                    // Resize the existing virtual display and texture together:
                    // a one-app capture must not retain display-shaped bars.
                    runCatching { screenCapturer?.changeCaptureFormat(size.first, size.second, SCREEN_FPS) }
                        .onSuccess { if (revision != null) redaction.sourceReady(revision, size) }
                        .onFailure { onScreenShareStopped?.invoke() }
                    onScreenContent?.invoke(width, height, capturedVisible)
                } }
            }
            override fun onCapturedContentVisibilityChanged(isVisible: Boolean) {
                screenCallbacks.post { synchronized(this@LocalMedia) {
                    if (generation != screenGeneration) return@synchronized
                    capturedVisible = isVisible
                    onScreenContent?.invoke(capturedWidth, capturedHeight, isVisible)
                } }
            }
        }
        val capturer = ScreenCapturerAndroid(permission, callback).also { screenCapturer = it }
        val track = try {
            val helper = SurfaceTextureHelper.create("screen-capture", eglBase.eglBaseContext).also { screenHelper = it }
            capturer.initialize(helper, context, redaction ?: source.capturerObserver)
            val size = screenSize()
            if (redaction != null && Build.VERSION.SDK_INT < 34) redaction.sourceReady(redaction.sourceChanging(), size)
            capturer.startCapture(size.first, size.second, SCREEN_FPS)
            RetainedVideoTrack.adopt(factory.createVideoTrack(trackId(Roles.SCREEN), source))
        } catch (failure: Exception) { stopScreenShare(); throw failure }
        screenTrack = track
        val captureAudio = shareAudio && !protectedShare
        if (captureAudio && androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            try {
                playbackAudio.start(checkNotNull(capturer.mediaProjection))
                ensureAudioTrack().setEnabled(true)
            } catch (_: Exception) {
                playbackAudio.stop()
                onBackgroundTrouble?.invoke("Screen shared without sound: Android could not start app audio capture.")
            }
        } else if (captureAudio) onBackgroundTrouble?.invoke("Screen shared without sound. Allow audio recording to share app sound.")
        publish()
        return track
    }

    @Synchronized
    fun stopScreenShare() {
        ++screenGeneration
        screenRedaction?.hide()
        screenRedaction = null
        onScreenContent?.invoke(0, 0, false)
        playbackAudio.stop()
        if (!microphoneRequested) releaseAudioTrack() else audioTrack?.setEnabled(!micMuted)
        runCatching { screenCapturer?.stopCapture() }
        runCatching { screenTrack?.dispose() }
        runCatching { screenCapturer?.dispose() }
        runCatching { screenHelper?.dispose() }
        runCatching { screenSource?.dispose() }
        screenCapturer = null
        screenHelper = null
        screenSource = null
        screenTrack = null
        publish()
    }

    @Synchronized
    fun releaseAll() {
        stopScreenShare()
        stopCamera()
        stopMicrophone()
    }

    /**
     * Silence or unsilence this device's microphone without releasing it.
     *
     * Returns false when there is no microphone running to mute. The track
     * stays attached and advertised, which is what tells the room the person is
     * still here and quiet rather than gone - and, on a profile-2 pair, what
     * keeps the slot carrying it alive for the health ladder to measure.
     */
    @Synchronized
    fun setMicrophoneMuted(muted: Boolean): Boolean {
        val track = microphoneTrack ?: return false
        if (micMuted == muted) return true
        micMuted = muted
        playbackAudio.microphone = !muted
        runCatching { track.setEnabled(playbackAudio.active || !muted) }
        // Republished at once, so the roster says so on this mute rather than
        // on the next thing that happens to change.
        publish()
        return true
    }

    /** Whether this device's microphone is silenced at the source. */
    @get:Synchronized
    var micMuted: Boolean = false
        private set

    private fun invalidateRecordingSource(role: String) {
        val previous = recordingSources[role] ?: return
        recordingSources = recordingSources + (role to previous.copy(revision = ++recordingSourceRevision))
    }

    // Snapshot ids while the native tracks still belong to us. A stats callback
    // may arrive after disposal and must never call track.id() then.
    @Volatile internal var speechTracks: SpeechTracks? = null
        private set

    @Synchronized private fun publish() {
        val mic = audioTrack
        val camera = cameraTrack
        speechTracks = if (microphoneRequested && !micMuted && mic != null && camera != null)
            SpeechTracks(mic.id(), camera.id()) else null
        val next = buildList {
            audioTrack?.let { add(LocalTrack(it,
                if (playbackAudio.active) Roles.SCREEN_AUDIO else Roles.MIC,
                muted = micMuted && !playbackAudio.active,
                microphoneOn = microphoneRequested, microphoneMuted = micMuted)) }
            cameraTrack?.let { add(LocalTrack(it, Roles.CAMERA)) }
            screenTrack?.let { add(LocalTrack(it, Roles.SCREEN)) }
        }
        val previous = recordingSources
        recordingSources = next.associate { track ->
            val old = previous[track.role]
            track.role to if (old != null && old.track == track) old else RecordingSource(track, ++recordingSourceRevision)
        }
        _tracks.value = next
    }

    private fun createCameraCapturer(): CameraVideoCapturer? {
        val enumerator = Camera2Enumerator(context)
        val names = enumerator.deviceNames
        val preferred = names.firstOrNull { enumerator.isFrontFacing(it) == frontFacing }
            ?: names.firstOrNull()
            ?: return null
        return enumerator.createCapturer(preferred, cameraEvents)
    }

    @Suppress("DEPRECATION")
    private fun screenSize(): Pair<Int, Int> {
        val metrics = DisplayMetrics()
        val windows = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        windows.defaultDisplay.getRealMetrics(metrics)
        // Halved, and rounded to an even number of pixels. A full-resolution
        // handset screen is more than any encoder will keep up with, and an odd
        // dimension breaks the chroma planes of every codec here.
        val width = (metrics.widthPixels / 2) and 1.inv()
        val height = (metrics.heightPixels / 2) and 1.inv()
        return width.coerceAtLeast(320) to height.coerceAtLeast(320)
    }

    private fun trackId(role: String): String = "$role-${UUID.randomUUID()}"

    private companion object {
        const val CAMERA_WIDTH = 1280
        const val CAMERA_HEIGHT = 720
        const val CAMERA_FPS = 30
        const val SCREEN_FPS = 15
    }
}
