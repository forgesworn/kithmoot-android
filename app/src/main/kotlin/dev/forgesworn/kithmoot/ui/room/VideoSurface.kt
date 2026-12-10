package dev.forgesworn.kithmoot.ui.room

import android.graphics.Outline
import android.view.View
import android.view.ViewOutlineProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline as ComposeOutline
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.viewinterop.AndroidView
import org.webrtc.EglBase
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoSink
import org.webrtc.VideoTrack
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * One video track on screen.
 *
 * The renderer is tied to the track by [DisposableEffect] rather than by the
 * `AndroidView` update block: a sink that is added twice renders twice as fast
 * and a sink that is never removed keeps the track - and the peer connection
 * behind it - alive after the tile has gone. Both are silent leaks.
 */
@Composable
fun VideoSurface(
    track: VideoTrack,
    eglBase: EglBase,
    modifier: Modifier = Modifier,
    mirror: Boolean = false,
    isScreenShare: Boolean = false,
    fitCamera: Boolean = false,
    onFirstFrame: () -> Unit = {},
    onAspectChanged: ((Float) -> Unit)? = null,
    /** Drawn over the picture itself, in the box the frame is fitted to
     *  rather than across the whole tile, so it lines up with the image
     *  however the tile's shape differs from the frame's. */
    pictureOverlay: (@Composable BoxScope.() -> Unit)? = null,
    compactCamera: Boolean = false,
    shape: Shape = RectangleShape,
    /** Keep featured and floating pictures in the same layer as the room layout. */
    useTexture: Boolean = false,
) {
    val renderer: View = if (useTexture) {
        val context = LocalContext.current
        val texture = remember(eglBase) { RoomVideoTexture(context, eglBase, usePresentationTimestamp = true) }
        SideEffect { texture.setMirror(mirror) }
        DisposableEffect(texture) { onDispose { texture.release() } }
        texture
    } else rememberRenderer(eglBase, mirror)
    val renderVideo = renderer as VideoSink
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val pictureOutline = remember(shape, direction, density) {
        object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                when (val frame = shape.createOutline(Size(view.width.toFloat(), view.height.toFloat()), direction, density)) {
                    is ComposeOutline.Rectangle -> outline.setRect(0, 0, view.width, view.height)
                    is ComposeOutline.Rounded -> outline.setRoundRect(0, 0, view.width, view.height, frame.roundRect.topLeftCornerRadius.x)
                    is ComposeOutline.Generic -> outline.setPath(frame.path.asAndroidPath())
                }
            }
        }
    }
    val aspect = remember(renderer) { mutableFloatStateOf(0f) }
    val firstFrame = rememberUpdatedState(onFirstFrame)
    val aspectChanged = rememberUpdatedState(onAspectChanged)
    DisposableEffect(track, renderer) {
        val active = AtomicBoolean(true)
        val texture = renderer as? RoomVideoTexture
        val firstSubmitted = AtomicLong(Long.MAX_VALUE)
        texture?.onPicturePresented = { time ->
            if (active.get() && time >= firstSubmitted.get()) {
                texture.onPicturePresented = null
                firstFrame.value()
            }
        }
        var reported = false
        var lastAspect = 0f
        val sink = VideoSink { frame ->
            val presentationTimeNs = if (texture != null) System.nanoTime() else 0L
            if (!active.get()) return@VideoSink
            val ratio = frame.rotatedWidth.toFloat() / frame.rotatedHeight.coerceAtLeast(1)
            val first = !reported
            if (texture != null) {
                // Compare local presentation times across track changes.
                // A pending buffer from the old source must not clear the
                // replacement's placeholder or its recovery timer.
                if (first) firstSubmitted.set(presentationTimeNs)
                texture.present(frame, presentationTimeNs)
            } else renderVideo.onFrame(frame)
            if (ratio != lastAspect || first) {
                lastAspect = ratio
                reported = true
                renderer.post {
                    if (active.get()) {
                        aspect.floatValue = ratio
                        aspectChanged.value?.invoke(ratio)
                        if (first && texture == null) firstFrame.value()
                    }
                }
            }
        }
        runCatching { track.addSink(sink) }
        onDispose {
            active.set(false)
            texture?.onPicturePresented = null
            runCatching { track.removeSink(sink) }
        }
    }

    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        // Compose supplies exact dimensions to AndroidView. The renderer's
        // SCALE_ASPECT_FIT only changes its preferred measurement, which
        // cannot letterbox a view forced to fill a square tile. Fit the view
        // itself to the decoded frame. Keep a single AndroidView as the size
        // changes so orientation and framing updates keep the same renderer.
        val (width, height) = if (isScreenShare || fitCamera) fitPicture(maxWidth.value, maxHeight.value, aspect.floatValue)
            else frameCamera(maxWidth.value, maxHeight.value, aspect.floatValue, compactCamera)
        Box(Modifier.size(width.dp, height.dp)) {
            AndroidView(factory = { renderer }, modifier = Modifier.fillMaxSize(), update = { view ->
                // Clip the live surface at its own bounds, including when
                // the portrait picture is narrower than the stage.
                view.outlineProvider = pictureOutline
                view.clipToOutline = shape != RectangleShape
            })
            pictureOverlay?.invoke(this)
        }
    }
}

@Composable
private fun rememberRenderer(eglBase: EglBase, mirror: Boolean): SurfaceViewRenderer {
    val context = LocalContext.current
    val renderer = remember(eglBase) {
        SurfaceViewRenderer(context).apply {
            runCatching { init(eglBase.eglBaseContext, null) }
            // The surface stays at the view's size. With the hardware scaler
            // on, every change in the incoming frame size (a sender stepping
            // its resolution with bandwidth, or this phone's own camera, whose
            // preview carries the adapted frames) reallocates the surface, and
            // for a few frames the picture is drawn shrunk with a black band
            // beside it: the call "flash" seen on 1 December 2026. The
            // renderer still crops each frame to the view in GL.
            setEnableHardwareScaler(false)
            setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL)
        }
    }
    SideEffect { renderer.setMirror(mirror) }
    DisposableEffect(renderer) {
        onDispose { runCatching { renderer.release() } }
    }
    return renderer
}
