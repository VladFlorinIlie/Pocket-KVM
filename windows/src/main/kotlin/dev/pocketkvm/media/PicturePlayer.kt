package dev.pocketkvm.media

import dev.pocketkvm.core.DirectVideo
import dev.pocketkvm.core.KvmClient
import dev.pocketkvm.core.Mjpeg
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okio.ByteString
import org.bytedeco.ffmpeg.avcodec.AVCodecContext
import org.bytedeco.ffmpeg.avcodec.AVPacket
import org.bytedeco.ffmpeg.avutil.AVFrame
import org.bytedeco.ffmpeg.global.avcodec
import org.bytedeco.ffmpeg.global.avutil
import org.bytedeco.ffmpeg.global.swscale
import org.bytedeco.ffmpeg.swscale.SwsContext
import org.bytedeco.javacpp.BytePointer
import org.bytedeco.javacpp.DoublePointer
import org.bytedeco.javacpp.IntPointer
import org.bytedeco.javacpp.PointerPointer
import org.jetbrains.skia.Image
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger

/** "Direct H.264" and "MJPEG": pictures that come without WebRTC. */
class PicturePlayer(private val client: KvmClient, private val screen: VideoScreen, private val update: ((MediaState) -> MediaState) -> Unit) {
    private val frames = AtomicInteger()
    private val bytes = AtomicInteger()

    /** PiKVM counts [orientation] counterclockwise. */
    suspend fun direct(orientation: Int) = playing {
        val video = DirectVideo(client)
        val rotation = (360 - orientation) % 360
        H264Decoder { w, h, fill ->
            screen.show(w, h, rotation, fill)
            shown(if (rotation % 180 != 0) h else w, if (rotation % 180 != 0) w else h)
        }.use { d ->
            var waitingForKey = true
            video.run { data, key ->
                bytes.addAndGet(data.size)
                if (waitingForKey && !key) return@run
                waitingForKey = !d.decode(data, screen.watched)
                if (waitingForKey) video.requestKeyframe()
            }
        }
    }

    suspend fun mjpeg() = playing {
        Mjpeg.run(client) { jpeg ->
            bytes.addAndGet(jpeg.size)
            val i = runCatching { Image.makeFromEncoded(jpeg) }.getOrNull() ?: return@run
            val w = i.width
            val h = i.height
            screen.show(i)
            shown(w, h)
        }
    }

    private fun shown(w: Int, h: Int) {
        frames.incrementAndGet()
        update { if (it.live && it.width == w && it.height == h) it else it.copy(live = true, width = w, height = h, problem = null) }
    }

    private suspend fun playing(run: suspend () -> Unit) = try {
        coroutineScope {
            val stats = launch {
                while (true) {
                    delay(1000)
                    val f = frames.getAndSet(0)
                    val b = bytes.getAndSet(0)
                    update { it.copy(fps = f, kbps = b / 125) }
                }
            }
            run()
            stats.cancel()
        }
    } finally {
        update { it.copy(live = false, fps = 0, kbps = 0) }
    }
}

/** FFmpeg's H.264 decoder, set up to give back each picture at once. Closing waits for a frame in progress. */
class H264Decoder(private val onPicture: (width: Int, height: Int, fill: (ByteBuffer) -> Unit) -> Unit) : AutoCloseable {
    private val context: AVCodecContext
    private val packet: AVPacket = avcodec.av_packet_alloc()
    private val frame: AVFrame = avutil.av_frame_alloc()
    private var scaler: SwsContext? = null
    private var buffer = BytePointer(1L shl 20)
    private var closed = false

    init {
        avutil.av_log_set_level(avutil.AV_LOG_QUIET)
        val codec = avcodec.avcodec_find_decoder(avcodec.AV_CODEC_ID_H264)
        context = avcodec.avcodec_alloc_context3(codec)
        context.flags(context.flags() or avcodec.AV_CODEC_FLAG_LOW_DELAY)
        // Decoding several frames at once would be faster, but shows each of them later
        context.thread_type(AVCodecContext.FF_THREAD_SLICE)
        context.thread_count(4)
        if (avcodec.avcodec_open2(context, codec, null as org.bytedeco.ffmpeg.avutil.AVDictionary?) < 0) throw IOException("The H.264 decoder didn't start")
    }

    /** False when the stream is broken and only a keyframe helps. */
    @Synchronized fun decode(data: ByteString, show: Boolean): Boolean {
        if (closed) return true
        val room = data.size + avcodec.AV_INPUT_BUFFER_PADDING_SIZE.toLong()
        if (buffer.capacity() < room) { buffer.close(); buffer = BytePointer(room * 2) }
        buffer.position(0).asBuffer().put(data.asByteBuffer())
        packet.data(buffer)
        packet.size(data.size)
        if (avcodec.avcodec_send_packet(context, packet) < 0) {
            avcodec.avcodec_flush_buffers(context)
            return false
        }
        while (avcodec.avcodec_receive_frame(context, frame) >= 0) if (show) picture()
        return true
    }

    private fun picture() {
        val w = frame.width()
        val h = frame.height()
        onPicture(w, h) { to ->
            scaler = swscale.sws_getCachedContext(
                scaler, w, h, frame.format(), w, h, avutil.AV_PIX_FMT_BGRA, swscale.SWS_BILINEAR, null, null, null as DoublePointer?,
            )
            BytePointer(to).use { p ->
                PointerPointer<BytePointer>(p, null, null, null).use { planes ->
                    IntPointer(w * 4, 0, 0, 0).use { strides -> swscale.sws_scale(scaler, frame.data(), frame.linesize(), 0, h, planes, strides) }
                }
            }
        }
    }

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        swscale.sws_freeContext(scaler)
        packet.data(null)
        packet.size(0)
        avcodec.av_packet_free(packet)
        avutil.av_frame_free(frame)
        avcodec.avcodec_free_context(context)
        buffer.close()
    }
}
