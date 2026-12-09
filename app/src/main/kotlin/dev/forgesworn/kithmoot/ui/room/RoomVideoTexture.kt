package dev.forgesworn.kithmoot.ui.room

import android.content.Context
import android.graphics.SurfaceTexture
import android.view.TextureView
import java.util.concurrent.CountDownLatch
import org.webrtc.EglBase
import org.webrtc.EglRenderer
import org.webrtc.GlRectDrawer
import org.webrtc.ThreadUtils
import org.webrtc.VideoFrame
import org.webrtc.VideoSink

/** A picture composited with the room so its last buffer moves and scales with the view. */
internal class RoomVideoTexture(context: Context, eglBase: EglBase) :
    TextureView(context), VideoSink, TextureView.SurfaceTextureListener {
    private val renderer = EglRenderer("KithMoot video texture")

    init {
        renderer.init(eglBase.eglBaseContext, EglBase.CONFIG_PLAIN, GlRectDrawer())
        surfaceTextureListener = this
        isOpaque = false
    }

    override fun onFrame(frame: VideoFrame) = renderer.onFrame(frame)

    fun setMirror(mirror: Boolean) = renderer.setMirror(mirror)

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        onSurfaceTextureSizeChanged(texture, width, height)
        renderer.createEglSurface(texture)
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
        texture.setDefaultBufferSize(width.coerceAtLeast(1), height.coerceAtLeast(1))
        renderer.setLayoutAspectRatio(width.toFloat() / height.coerceAtLeast(1))
    }

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        val released = CountDownLatch(1)
        renderer.releaseEglSurface { released.countDown() }
        ThreadUtils.awaitUninterruptibly(released)
        return true
    }

    fun release() = renderer.release()
}
