package dev.pocketkvm

import android.graphics.Matrix
import dev.pocketkvm.media.ExactSizeProcessor
import dev.pocketkvm.media.FrameHub
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.webrtc.VideoFrame
import org.webrtc.VideoSink

/** An uncompressed picture is over a megabyte, so a forgotten one 30 times a second fills the phone in no time. */
@RunWith(RobolectricTestRunner::class)
class CameraFramesTest {
    private val made = ArrayList<Picture>()

    /** Counts its owners like the real ones do. A new one belongs to whoever asked for it. */
    private inner class Picture(private val w: Int, private val h: Int) : VideoFrame.TextureBuffer {
        var owners = 1
        init { made += this }
        override fun getWidth() = w
        override fun getHeight() = h
        override fun retain() { check(owners > 0) { "used after it was freed" }; owners++ }
        override fun release() { check(owners > 0) { "freed twice" }; owners-- }
        override fun cropAndScale(x: Int, y: Int, cw: Int, ch: Int, sw: Int, sh: Int): VideoFrame.Buffer = Picture(sw, sh)
        override fun applyTransformMatrix(m: Matrix, newW: Int, newH: Int): VideoFrame.TextureBuffer = Picture(newW, newH)
        override fun toI420(): VideoFrame.I420Buffer? = error("not needed")
        override fun getType() = VideoFrame.TextureBuffer.Type.OES
        override fun getTextureId() = 0
        override fun getTransformMatrix() = Matrix()
    }

    private fun send(p: ExactSizeProcessor, rotation: Int) {
        val frame = VideoFrame(Picture(1280, 960), rotation, 0)
        p.onFrameCaptured(frame)
        frame.release() // The camera gives up its own share
    }

    @Test fun `every camera frame is freed, whichever way the phone is held`() {
        val p = ExactSizeProcessor(1280, 720)
        val sizes = ArrayList<String>()
        p.setSink { sizes += "${it.buffer.width}x${it.buffer.height}" }
        for (rotation in listOf(0, 90, 180, 270)) repeat(30) { send(p, rotation) }
        assertEquals(List(120) { "1280x720" }, sizes)
        assertEquals(emptyList<Int>(), made.map { it.owners }.filter { it != 0 })
    }

    @Test fun `frames are freed when nobody takes them`() {
        val p = ExactSizeProcessor(640, 480)
        repeat(30) { send(p, 90) }
        assertEquals(emptyList<Int>(), made.map { it.owners }.filter { it != 0 })
    }

    @Test fun `showing the picture keeps no frames`() {
        val hub = FrameHub()
        var seen = 0
        val view = VideoSink { seen++ }
        hub.add(view)
        repeat(30) { VideoFrame(Picture(1280, 720), 0, 0).also(hub::onFrame).release() }
        hub.remove(view)
        VideoFrame(Picture(1280, 720), 0, 0).also(hub::onFrame).release()
        assertEquals(30, seen)
        assertEquals(emptyList<Int>(), made.map { it.owners }.filter { it != 0 })
    }
}
