package dev.pocketkvm.media

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.SurfaceTexture
import android.view.TextureView
import org.webrtc.EglRenderer
import org.webrtc.GlRectDrawer
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import java.util.concurrent.CountDownLatch

/*
 * Both views are TextureViews whose buffer has the video's own resolution, not the view's. That
 * keeps text sharp when the picture is zoomed in, which matters more here than the frame or so of
 * latency a SurfaceView would save.
 */

/** Shows WebRTC frames from a [FrameHub] for as long as it is attached. */
@SuppressLint("ViewConstructor")
class WebRtcView(context: Context, private val hub: FrameHub) : TextureView(context), TextureView.SurfaceTextureListener, VideoSink {
    private val renderer = EglRenderer("WebRtcView")
    private var bufferW = 0
    private var bufferH = 0

    init {
        isOpaque = false
        surfaceTextureListener = this
        renderer.init(WebRtcPlayer.egl.eglBaseContext, org.webrtc.EglBase.CONFIG_PLAIN, GlRectDrawer())
    }

    override fun onFrame(frame: VideoFrame) {
        val w = frame.rotatedWidth
        val h = frame.rotatedHeight
        if (w != bufferW || h != bufferH) {
            bufferW = w
            bufferH = h
            surfaceTexture?.setDefaultBufferSize(w, h)
        }
        renderer.onFrame(frame)
    }

    override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
        if (bufferW > 0) st.setDefaultBufferSize(bufferW, bufferH)
        renderer.createEglSurface(st)
        hub.add(this)
    }

    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
        if (bufferW > 0) st.setDefaultBufferSize(bufferW, bufferH) // The view just reset it to its own size
    }

    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
        hub.remove(this)
        val done = CountDownLatch(1)
        renderer.releaseEglSurface(done::countDown)
        done.await()
        return true
    }

    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}

    fun dispose() {
        hub.remove(this)
        renderer.release()
    }
}

/** Lends its surface to a [SurfacePlayer]. */
@SuppressLint("ViewConstructor")
class PlayerView(context: Context, private val player: SurfacePlayer) : TextureView(context), TextureView.SurfaceTextureListener {
    init {
        isOpaque = false
        surfaceTextureListener = this
    }

    override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) { player.target.value = st }
    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {}
    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
        player.target.compareAndSet(st, null)
        return false // The player may still be drawing; it lets go of the texture itself
    }
}
