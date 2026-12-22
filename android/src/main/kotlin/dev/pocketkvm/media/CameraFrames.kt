package dev.pocketkvm.media

import android.graphics.Matrix
import org.webrtc.VideoFrame
import org.webrtc.VideoProcessor
import org.webrtc.VideoSink

/** Largest centred area with the target's proportions. */
internal data class Crop(val x: Int, val y: Int, val width: Int, val height: Int) {
    companion object {
        fun of(srcW: Int, srcH: Int, dstW: Int, dstH: Int): Crop {
            // Even numbers only: colour is stored at half resolution
            fun even(v: Long) = (v and 1L.inv()).toInt().coerceAtLeast(2)
            return if (srcW.toLong() * dstH > srcH.toLong() * dstW) {
                val w = even(srcH.toLong() * dstW / dstH)
                Crop(((srcW - w) / 2) and 1.inv(), 0, w, srcH)
            } else {
                val h = even(srcW.toLong() * dstH / dstW)
                Crop(0, ((srcH - h) / 2) and 1.inv(), srcW, h)
            }
        }
    }
}

/**
 * PiKVM drops webcam frames that are not exactly the size the remote computer asked for, and can't
 * rotate them. So every frame is turned upright, cropped to the right shape and scaled here,
 * whichever way the phone is held.
 */
internal class ExactSizeProcessor(private val width: Int, private val height: Int) : VideoProcessor {
    @Volatile private var sink: VideoSink? = null

    override fun setSink(s: VideoSink?) { sink = s }
    override fun onCapturerStarted(success: Boolean) {}
    override fun onCapturerStopped() {}

    // WebRTC would like to shrink frames when bandwidth is short. That breaks the webcam, so only its
    // frame dropping is honoured.
    override fun onFrameCaptured(frame: VideoFrame, p: VideoProcessor.FrameAdaptationParameters) {
        if (!p.drop) onFrameCaptured(frame)
    }

    override fun onFrameCaptured(frame: VideoFrame) {
        val out = sink ?: return
        val upright = upright(frame)
        val c = Crop.of(upright.width, upright.height, width, height)
        val scaled = upright.cropAndScale(c.x, c.y, c.width, c.height, width, height)
        upright.release()
        val exact = VideoFrame(scaled, 0, frame.timestampNs)
        out.onFrame(exact)
        exact.release()
    }

    private fun upright(frame: VideoFrame): VideoFrame.Buffer {
        val b = frame.buffer
        if (frame.rotation == 0) return b.also { it.retain() }
        val turned = frame.rotation % 180 != 0
        val w = if (turned) b.height else b.width
        val h = if (turned) b.width else b.height
        if (b is VideoFrame.TextureBuffer) {
            // Texture coordinates run bottom-up, hence the sign
            val m = Matrix().apply {
                preTranslate(0.5f, 0.5f)
                preRotate(frame.rotation.toFloat())
                preTranslate(-0.5f, -0.5f)
            }
            return b.applyTransformMatrix(m, w, h)
        }
        val i420 = b.toI420()!!
        val out = org.webrtc.JavaI420Buffer.allocate(w, h)
        org.webrtc.YuvHelper.I420Rotate(
            i420.dataY, i420.strideY, i420.dataU, i420.strideU, i420.dataV, i420.strideV,
            out.dataY, out.strideY, out.dataU, out.strideU, out.dataV, out.strideV, i420.width, i420.height, frame.rotation,
        )
        i420.release()
        return out
    }
}
