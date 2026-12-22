package dev.pocketkvm.media

import android.graphics.BitmapFactory
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.view.Surface
import dev.pocketkvm.core.DirectVideo
import dev.pocketkvm.core.H264
import dev.pocketkvm.core.KvmClient
import dev.pocketkvm.core.Mjpeg
import dev.pocketkvm.core.Resolution
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.ByteString
import java.util.concurrent.atomic.AtomicInteger

/** Decodes "Direct H.264" straight onto the screen, and "MJPEG" through a bitmap. */
class SurfacePlayer(
    private val client: KvmClient,
    private val update: ((MediaState) -> MediaState) -> Unit,
) {
    /** The view to draw on; null while the app is off screen. */
    val target = MutableStateFlow<SurfaceTexture?>(null)

    /** A view that is gone leaves its texture, and the pictures in it, to us. */
    private fun letGo(texture: SurfaceTexture) { if (target.value !== texture) texture.release() }

    suspend fun direct(orientation: Int, size: Resolution): Unit = target.collectLatest { texture ->
        if (texture == null) return@collectLatest
        val video = DirectVideo(client)
        val surface = Surface(texture)
        val decoder = Decoder(surface, orientation, size, video::requestKeyframe, update)
        try {
            coroutineScope {
                val stats = launch { decoder.report() }
                video.run(decoder::feed)
                stats.cancel()
            }
        } finally {
            decoder.close()
            surface.release()
            letGo(texture)
            update { it.copy(live = false, fps = 0, kbps = 0) }
        }
    }

    suspend fun mjpeg(): Unit = target.collectLatest { texture ->
        if (texture == null) return@collectLatest
        val surface = Surface(texture)
        val frames = AtomicInteger()
        val bytes = AtomicInteger()
        try {
            coroutineScope {
                val stats = launch { reportRates(frames, bytes, update) }
                Mjpeg.run(client) { jpeg ->
                    val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return@run
                    texture.setDefaultBufferSize(bmp.width, bmp.height)
                    if (!surface.isValid) return@run
                    val canvas = surface.lockHardwareCanvas()
                    canvas.drawBitmap(bmp, null, Rect(0, 0, canvas.width, canvas.height), null)
                    surface.unlockCanvasAndPost(canvas)
                    frames.incrementAndGet()
                    bytes.addAndGet(jpeg.size)
                    update { it.copy(live = true, width = bmp.width, height = bmp.height, problem = null) }
                }
                stats.cancel()
            }
        } finally {
            surface.release()
            letGo(texture)
            update { it.copy(live = false, fps = 0, kbps = 0) }
        }
    }
}

private suspend fun reportRates(frames: AtomicInteger, bytes: AtomicInteger, update: ((MediaState) -> MediaState) -> Unit) {
    while (true) {
        delay(1000)
        val f = frames.getAndSet(0)
        val b = bytes.getAndSet(0)
        update { it.copy(fps = f, kbps = b / 125) }
    }
}

private class Decoder(
    private val surface: Surface,
    private val orientation: Int,
    private var size: Resolution,
    private val needKeyframe: () -> Unit,
    private val update: ((MediaState) -> MediaState) -> Unit,
) {
    private var codec: MediaCodec? = null
    private var waitingForKey = true
    @Volatile private var closed = false
    private val frames = AtomicInteger()
    private val bytes = AtomicInteger()

    /** Called on the socket's thread, one frame at a time. */
    @Synchronized fun feed(data: ByteString, key: Boolean) {
        if (closed || (waitingForKey && !key)) return
        bytes.addAndGet(data.size)
        if (key) H264.size(data)?.let {
            // Not every decoder copes with a new resolution halfway, but all of them start with the right one
            if (it != size) { reset(); size = it }
        }
        try {
            val c = codec ?: open().also { codec = it }
            val i = c.dequeueInputBuffer(20_000)
            if (i < 0) { // Too slow: drop up to the next keyframe instead of falling behind
                waitingForKey = true
                needKeyframe()
                return
            }
            waitingForKey = false
            val buf = c.getInputBuffer(i)!!
            if (data.size > buf.capacity()) {
                c.queueInputBuffer(i, 0, 0, 0, 0)
                waitingForKey = true
                needKeyframe()
                return
            }
            buf.clear()
            buf.put(data.asByteBuffer())
            c.queueInputBuffer(i, 0, data.size, System.nanoTime() / 1000, if (key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
        } catch (e: IllegalStateException) { // Includes CodecException: start over with a clean decoder
            reset()
            needKeyframe()
        }
    }

    private fun open(): MediaCodec {
        val w = size.width.takeIf { it > 0 } ?: 1920
        val h = size.height.takeIf { it > 0 } ?: 1080
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_MAX_WIDTH, maxOf(w, 1920))
            setInteger(MediaFormat.KEY_MAX_HEIGHT, maxOf(h, 1200))
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 4 * 1024 * 1024)
            setInteger(MediaFormat.KEY_PRIORITY, 0)
            // PiKVM counts orientation counterclockwise, MediaCodec clockwise
            setInteger(MediaFormat.KEY_ROTATION, (360 - orientation) % 360)
            if (Build.VERSION.SDK_INT >= 30) setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
        }
        val c = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        c.configure(format, surface, null, 0)
        c.start()
        Thread({ drain(c) }, "h264-out").start()
        return c
    }

    private fun drain(c: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        try {
            while (!closed && codec.let { it == null || it === c }) {
                val i = c.dequeueOutputBuffer(info, 50_000)
                if (i >= 0) {
                    c.releaseOutputBuffer(i, true)
                    frames.incrementAndGet()
                } else if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = c.outputFormat
                    fun has(k: String) = f.containsKey(k)
                    val w = if (has("crop-right")) f.getInteger("crop-right") - f.getInteger("crop-left") + 1 else f.getInteger(MediaFormat.KEY_WIDTH)
                    val h = if (has("crop-bottom")) f.getInteger("crop-bottom") - f.getInteger("crop-top") + 1 else f.getInteger(MediaFormat.KEY_HEIGHT)
                    val turned = orientation % 180 != 0
                    update { it.copy(live = true, width = if (turned) h else w, height = if (turned) w else h, problem = null) }
                }
            }
        } catch (_: IllegalStateException) {
            // The decoder was closed from the other thread
        }
    }

    suspend fun report() = withContext(Dispatchers.Default) { if (isActive) reportRates(frames, bytes, update) }

    private fun reset() {
        val c = codec
        codec = null
        waitingForKey = true
        runCatching { c?.stop() }
        runCatching { c?.release() }
    }

    @Synchronized fun close() {
        closed = true
        reset()
    }
}
