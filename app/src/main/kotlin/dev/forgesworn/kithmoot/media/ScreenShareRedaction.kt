package dev.forgesworn.kithmoot.media

import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import dev.forgesworn.kithmoot.media.effects.Yuv
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.webrtc.CapturerObserver
import org.webrtc.JavaI420Buffer
import org.webrtc.VideoFrame
import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.floor

/** Coordinates in the upright capture preview, independent of view size. */
internal data class ScreenMask(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val valid: Boolean get() = left >= 0f && left < right && right <= 1f && top >= 0f && top < bottom && bottom <= 1f
}

internal data class ScreenRedactionGeometry(
    val width: Int, val height: Int, val rotation: Int, val displayRotation: Int, val revision: Long,
) {
    val uprightWidth: Int get() = if (rotation % 180 == 0) width else height
    val uprightHeight: Int get() = if (rotation % 180 == 0) height else width
    val aspect: Float get() = uprightWidth.toFloat() / uprightHeight
}

internal data class ScreenRedactionState(
    val geometry: ScreenRedactionGeometry? = null,
    val masks: List<ScreenMask> = emptyList(),
    val showing: Boolean = false,
    val awaitingStart: Boolean = false,
)

internal data class ScreenRedactionPreview(val geometry: ScreenRedactionGeometry, val picture: Bitmap)

/**
 * The only observer handed to the projection during a protected share. The
 * editor can request a private reference frame held in memory. WebRTC, the
 * call preview and recording all use the same processed source.
 */
internal class ScreenShareRedaction(
    private val output: CapturerObserver,
    private val readDisplayRotation: () -> Int?,
    private val refreshCapture: (delayMillis: Long) -> Unit = {},
    val composeAreas: Boolean = false,
    private val elapsedRealtime: () -> Long = SystemClock::elapsedRealtime,
) : CapturerObserver {
    private val _preview = MutableStateFlow<ScreenRedactionPreview?>(null)
    val preview = _preview.asStateFlow()
    private var request: Long? = null
    private var active = false
    private var expectedSize: Pair<Int, Int>? = null
    private var revision = 0L
    private val _state = MutableStateFlow(ScreenRedactionState())
    val state = _state.asStateFlow()

    @Synchronized
    fun sourceChanging(): Long {
        expectedSize = null
        revision++
        val wasShowing = _state.value.showing
        _state.value = _state.value.copy(geometry = null, showing = false, awaitingStart = false,
            masks = if (composeAreas) emptyList() else _state.value.masks)
        _preview.value = null
        if (wasShowing) refreshCapture(0)
        return revision
    }

    @Synchronized
    fun sourceReady(revision: Long, size: Pair<Int, Int>) {
        if (revision == this.revision) expectedSize = size
    }

    @Synchronized
    fun requestPreview(delayMillis: Long = 5_000) {
        if (!active || _state.value.showing || _state.value.awaitingStart) return
        _preview.value = null
        request = elapsedRealtime() + delayMillis
        refreshCapture(delayMillis)
    }

    @Synchronized
    fun clearPreview() {
        request = null
        _preview.value = null
    }

    @Synchronized
    fun hide() {
        val previous = _state.value
        _state.value = previous.copy(showing = false, awaitingStart = false)
        if (previous.showing) refreshCapture(0)
    }

    @Synchronized
    fun approve(reference: ScreenRedactionPreview, masks: List<ScreenMask>): Boolean {
        val geometry = reference.geometry
        if (!active || _preview.value !== reference || geometry != _state.value.geometry ||
            geometry.displayRotation != readDisplayRotation() || masks.size !in 1..MAX_MASKS ||
            masks.any { !it.valid } ||
            (composeAreas && screenComposition(geometry.uprightWidth, geometry.uprightHeight, masks).isEmpty())) return false
        _state.value = ScreenRedactionState(geometry, masks.toList(), showing = !composeAreas, awaitingStart = composeAreas)
        clearPreview()
        if (!composeAreas) refreshCapture(0)
        return true
    }

    @Synchronized
    fun startComposition(): Boolean {
        val approved = _state.value
        val geometry = approved.geometry ?: return false
        if (!active || !approved.awaitingStart || geometry.displayRotation != readDisplayRotation()) return false
        _state.value = approved.copy(showing = true, awaitingStart = false)
        refreshCapture(0)
        return true
    }

    @Synchronized
    fun cancelCompositionStart() {
        _state.value = _state.value.copy(awaitingStart = false)
    }

    @Synchronized
    override fun onCapturerStarted(success: Boolean) {
        active = success
        output.onCapturerStarted(success)
    }

    @Synchronized
    override fun onCapturerStopped() {
        active = false
        clearPreview()
        _state.value = ScreenRedactionState()
        output.onCapturerStopped()
    }

    override fun onFrameCaptured(frame: VideoFrame) {
        val (plan, previewAt) = synchronized(this) {
            if (!active) return
            val raw = frame.buffer
            val (width, height) = expectedSize ?: (0 to 0)
            val displayRotation = readDisplayRotation()
            val geometry = if (displayRotation != null && width == raw.width && height == raw.height &&
                frame.rotation in 0..270 && frame.rotation % 90 == 0) {
                ScreenRedactionGeometry(width, height, frame.rotation, displayRotation, revision)
            } else null
            if (_state.value.geometry != geometry) {
                _state.value = _state.value.copy(geometry = geometry, showing = false, awaitingStart = false,
                    masks = if (composeAreas) emptyList() else _state.value.masks)
                _preview.value = null
            }
            _state.value to request
        }
        if (previewAt != null && plan.geometry != null) {
            val now = elapsedRealtime()
            if (now in previewAt..(previewAt + PREVIEW_WINDOW_MS)) {
                val picture = runCatching { privatePreview(frame) }.getOrNull()
                synchronized(this) {
                    if (active && !plan.showing && _state.value == plan && request == previewAt &&
                        plan.geometry.displayRotation == readDisplayRotation()
                    ) {
                        request = null
                        if (picture != null) _preview.value = ScreenRedactionPreview(plan.geometry, picture)
                    }
                }
            }
        }
        val protectedFrame = try {
            if (composeAreas) compose(frame, plan) else redact(frame, plan)
        } catch (_: Exception) {
            // A frame that could not be processed must never fall through.
            return
        }
        try {
            synchronized(this) {
                // Discard work overtaken by Hide, a source change or teardown.
                if (active && _state.value == plan && (plan.geometry == null ||
                        plan.geometry.displayRotation == readDisplayRotation())) output.onFrameCaptured(protectedFrame)
            }
        } finally {
            protectedFrame.release()
        }
    }

    companion object {
        const val MAX_MASKS = 8
        private const val PREVIEW_WINDOW_MS = 5_000
    }
}

private fun privatePreview(frame: VideoFrame): Bitmap {
    val source = checkNotNull(frame.buffer.toI420())
    try {
        val width = source.width
        val height = source.height
        val cw = (width + 1) / 2
        val ch = (height + 1) / 2
        val pixels = IntArray(width * height)
        Yuv.i420ToArgb(
            packedPlane(source.dataY, source.strideY, width, height), width,
            packedPlane(source.dataU, source.strideU, cw, ch), cw,
            packedPlane(source.dataV, source.strideV, cw, ch), cw,
            pixels, width, height,
        )
        val image = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        if (frame.rotation == 0) return image
        return Bitmap.createBitmap(image, 0, 0, width, height, Matrix().apply { setRotate(frame.rotation.toFloat()) }, false)
    } finally {
        source.release()
    }
}

private fun packedPlane(source: ByteBuffer, stride: Int, width: Int, height: Int): ByteArray {
    val bytes = ByteArray(width * height)
    for (row in 0 until height) {
        source.position(row * stride)
        source.get(bytes, row * width, width)
    }
    return bytes
}

private fun redact(frame: VideoFrame, plan: ScreenRedactionState): VideoFrame {
    val width = frame.buffer.width
    val height = frame.buffer.height
    val buffer = JavaI420Buffer.allocate(width, height)
    try {
        if (plan.showing) {
            val source = checkNotNull(frame.buffer.toI420())
            try {
                copyPlane(source.dataY, source.strideY, buffer.dataY, buffer.strideY, width, height)
                val cw = (width + 1) / 2
                val ch = (height + 1) / 2
                copyPlane(source.dataU, source.strideU, buffer.dataU, buffer.strideU, cw, ch)
                copyPlane(source.dataV, source.strideV, buffer.dataV, buffer.strideV, cw, ch)
            } finally {
                source.release()
            }
        }
        val regions = if (plan.showing) plan.masks else listOf(ScreenMask(0f, 0f, 1f, 1f))
        for (mask in regions) {
            val bounds = when (frame.rotation) {
                90 -> ScreenMask(mask.top, 1f - mask.right, mask.bottom, 1f - mask.left)
                180 -> ScreenMask(1f - mask.right, 1f - mask.bottom, 1f - mask.left, 1f - mask.top)
                270 -> ScreenMask(1f - mask.bottom, mask.left, 1f - mask.top, mask.right)
                else -> mask
            }
            // Pad outwards and cover whole chroma samples, including borders.
            val left = (floor(bounds.left * width).toInt() - 2).coerceAtLeast(0) and 1.inv()
            val top = (floor(bounds.top * height).toInt() - 2).coerceAtLeast(0) and 1.inv()
            val right = ((ceil(bounds.right * width).toInt() + 3) and 1.inv()).coerceAtMost(width)
            val bottom = ((ceil(bounds.bottom * height).toInt() + 3) and 1.inv()).coerceAtMost(height)
            fillPlane(buffer.dataY, buffer.strideY, left, top, right, bottom, 32)
            fillPlane(buffer.dataU, buffer.strideU, left / 2, top / 2, (right + 1) / 2, (bottom + 1) / 2, 128.toByte())
            fillPlane(buffer.dataV, buffer.strideV, left / 2, top / 2, (right + 1) / 2, (bottom + 1) / 2, 128.toByte())
        }
        return VideoFrame(buffer, frame.rotation, frame.timestampNs)
    } catch (failure: Throwable) {
        buffer.release()
        throw failure
    }
}

private fun compose(frame: VideoFrame, plan: ScreenRedactionState): VideoFrame {
    val geometry = plan.geometry
    val layout = if (plan.showing && geometry != null) {
        screenComposition(geometry.uprightWidth, geometry.uprightHeight, plan.masks)
    } else emptyList()
    val width = frame.buffer.width
    val height = frame.buffer.height
    val buffer = JavaI420Buffer.allocate(width, height)
    try {
        fillPlane(buffer.dataY, buffer.strideY, 0, 0, width, height, 32)
        fillPlane(buffer.dataU, buffer.strideU, 0, 0, (width + 1) / 2, (height + 1) / 2, 128.toByte())
        fillPlane(buffer.dataV, buffer.strideV, 0, 0, (width + 1) / 2, (height + 1) / 2, 128.toByte())
        if (layout.isNotEmpty()) {
            val source = checkNotNull(frame.buffer.toI420())
            try {
                for (tile in layout) {
                    val crop = tile.source.inFrame(width, height, frame.rotation)
                    val target = tile.destination.inFrame(width, height, frame.rotation)
                    val scaled = source.cropAndScale(crop.left, crop.top, crop.width, crop.height, target.width, target.height)
                    try {
                        val selected = checkNotNull(scaled.toI420())
                        try {
                            copyPlane(selected.dataY, selected.strideY, buffer.dataY, buffer.strideY,
                                target.width, target.height, target.left, target.top)
                            copyPlane(selected.dataU, selected.strideU, buffer.dataU, buffer.strideU,
                                target.width / 2, target.height / 2, target.left / 2, target.top / 2)
                            copyPlane(selected.dataV, selected.strideV, buffer.dataV, buffer.strideV,
                                target.width / 2, target.height / 2, target.left / 2, target.top / 2)
                        } finally {
                            selected.release()
                        }
                    } finally {
                        scaled.release()
                    }
                }
            } finally {
                source.release()
            }
        }
        return VideoFrame(buffer, frame.rotation, frame.timestampNs)
    } catch (failure: Throwable) {
        buffer.release()
        throw failure
    }
}

private fun copyPlane(source: ByteBuffer, sourceStride: Int, target: ByteBuffer, stride: Int, width: Int, height: Int,
    left: Int = 0, top: Int = 0) {
    for (row in 0 until height) {
        source.limit(row * sourceStride + width).position(row * sourceStride)
        target.position((row + top) * stride + left)
        target.put(source)
    }
}

private fun fillPlane(target: ByteBuffer, stride: Int, left: Int, top: Int, right: Int, bottom: Int, value: Byte) {
    val row = ByteArray(right - left) { value }
    for (y in top until bottom) {
        target.position(y * stride + left)
        target.put(row)
    }
}
