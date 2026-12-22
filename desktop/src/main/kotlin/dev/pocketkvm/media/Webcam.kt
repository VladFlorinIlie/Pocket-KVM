package dev.pocketkvm.media

import dev.onvoid.webrtc.media.MediaDevices
import dev.onvoid.webrtc.media.video.VideoCapture
import dev.onvoid.webrtc.media.video.VideoCaptureCapability
import dev.onvoid.webrtc.media.video.VideoFrame
import dev.pocketkvm.core.CameraRequest
import java.io.IOException
import kotlin.math.abs

/** Where the camera's pictures come from. Tests put something else here than a real camera. */
fun interface CameraSource {
    /** Starts, and calls back with every frame, which is only valid during the call. The result stops it. Throws when the camera can't be used. */
    fun start(id: String, want: CameraRequest, onFrame: (VideoFrame) -> Unit): AutoCloseable
}

object RealCamera : CameraSource {
    override fun start(id: String, want: CameraRequest, onFrame: (VideoFrame) -> Unit): AutoCloseable {
        val all = MediaDevices.getVideoCaptureDevices()
        val device = all.firstOrNull { it.descriptor == id } ?: all.firstOrNull() ?: throw IOException("This computer has no camera")
        val mode = bestMode(MediaDevices.getVideoCaptureCapabilities(device).orEmpty(), want.resolution.width, want.resolution.height, want.fps)
            ?: VideoCaptureCapability(want.resolution.width, want.resolution.height, want.fps)
        val capture = VideoCapture()
        try {
            capture.setVideoCaptureDevice(device)
            capture.setVideoCaptureCapability(mode)
            capture.setVideoSink { f -> try { onFrame(f) } finally { f.release() } }
            capture.start()
        } catch (e: Throwable) {
            capture.dispose()
            throw IOException("${device.name} can't be used. Another program may have it open.", e)
        }
        return AutoCloseable {
            runCatching { capture.stop() }
            capture.dispose()
        }
    }
}

/** The smallest picture the camera offers that is big enough, in the right shape if there is one, at the wanted speed if it can. */
internal fun bestMode(modes: List<VideoCaptureCapability>, width: Int, height: Int, fps: Int): VideoCaptureCapability? {
    fun shape(m: VideoCaptureCapability) = abs(m.width * height - m.height * width) <= m.height * width / 100
    return modes.filter { it.width > 0 && it.height > 0 }.minWithOrNull(
        compareBy(
            { it.width < width || it.height < height },
            { it.frameRate < fps - 1 },
            { !shape(it) },
            // Among those too small, the biggest; among those big enough, the smallest
            { if (it.width < width || it.height < height) -it.width * it.height else it.width * it.height },
            { abs(it.frameRate - fps) },
        ),
    )
}

/** Cuts and scales to exactly the size the remote computer asked for, because PiKVM passes frames on unchanged. */
internal fun fit(frame: VideoFrame, width: Int, height: Int): VideoFrame {
    val b = frame.buffer
    val (cw, ch) = if (b.width.toLong() * height > b.height.toLong() * width) (b.height * width / height) to b.height else b.width to (b.width * height / width)
    val w = cw and 1.inv()
    val h = ch and 1.inv()
    return VideoFrame(b.cropAndScale(((b.width - w) / 2) and 1.inv(), ((b.height - h) / 2) and 1.inv(), w, h, width, height), 0, frame.timestampNs)
}

/** Skips frames that come faster than asked for. */
internal class Pace(fps: Int) {
    private val gap = 1_000_000_000L / fps.coerceIn(1, 60)
    private var next = Long.MIN_VALUE

    fun take(now: Long): Boolean {
        if (next == Long.MIN_VALUE) next = now
        if (now < next - gap / 4) return false
        next = maxOf(next + gap, now - gap)
        return true
    }
}

