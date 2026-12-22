package dev.pocketkvm.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.BufferedSource
import okio.ByteString
import okio.ByteString.Companion.encodeUtf8
import okio.ByteString.Companion.toByteString
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/** "Direct H.264": Annex B frames over `/api/media/ws`, for networks where WebRTC can't get through. */
class DirectVideo(private val client: KvmClient) {
    @Volatile private var ws: WebSocket? = null

    /** Runs until cancelled or the connection breaks. [onFrame] gets each frame and whether it is a keyframe. */
    suspend fun run(onFrame: (ByteString, Boolean) -> Unit): Unit = coroutineScope {
        val closed = CompletableDeferred<Unit>()
        val opened = CompletableDeferred<Unit>()
        val missed = AtomicInteger()
        val socket = client.patient.newWebSocket(client.request("api/media/ws"), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { opened.complete(Unit) }
            override fun onMessage(webSocket: WebSocket, text: String) {
                val o = runCatching { KvmJson.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
                if (o["event_type"]?.jsonPrimitive?.contentOrNull != "media") return
                val video = (o["event"] as? JsonObject)?.get("video") as? JsonObject
                if (video?.get("h264") == null) {
                    closed.completeExceptionally(IOException("This PiKVM has no H.264 stream"))
                } else {
                    webSocket.send("""{"event_type":"start","event":{"type":"video","format":"h264"}}""")
                }
            }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (bytes.size == 0) return
                when (bytes[0].toInt() and 0xFF) {
                    HidProtocol.PONG -> missed.set(0)
                    1 -> if (bytes.size > 2) onFrame(bytes.substring(2), bytes[1].toInt() != 0)
                }
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { closed.complete(Unit) }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                closed.completeExceptionally(response?.let { KvmException.of(it) } ?: t)
            }
        })
        ws = socket
        val pinger = launch {
            // Connecting over a slow link can take longer than an answer may later
            if (withTimeoutOrNull(OPEN_MS) { opened.await() } == null) {
                closed.completeExceptionally(IOException("Video doesn't start"))
                return@launch
            }
            while (isActive) {
                delay(1000)
                if (missed.incrementAndGet() > 6) closed.completeExceptionally(IOException("Video stopped responding"))
                socket.send(HidProtocol.PING.toByteString())
            }
        }
        try {
            closed.await()
        } finally {
            pinger.cancel()
            ws = null
            socket.cancel()
        }
    }

    fun requestKeyframe() { ws?.send(byteArrayOf(1).toByteString()) }

    private companion object { const val OPEN_MS = 30_000L }
}

/** Splits uStreamer's `multipart/x-mixed-replace` stream into JPEG images. */
object Mjpeg {
    suspend fun run(client: KvmClient, onImage: (ByteArray) -> Unit) {
        val call = client.patient.newCall(client.request("streamer/stream", "key" to System.nanoTime().toString(36)))
        call.await().use { r ->
            call.interruptible { while (true) onImage(nextImage(r.body.source()) ?: break) }
        }
    }

    /** Next image, or null at the end of the stream. */
    fun nextImage(src: BufferedSource): ByteArray? {
        var length = -1L
        var inHeaders = false
        while (true) {
            val line = src.readUtf8Line() ?: return null
            when {
                line.startsWith("--") -> { inHeaders = true; length = -1 }
                line.startsWith("Content-Length:", ignoreCase = true) -> length = line.substringAfter(':').trim().toLongOrNull() ?: -1
                line.isEmpty() && inHeaders -> {
                    if (length == 0L) { inHeaders = false; continue }
                    if (length in 1..MAX_IMAGE) return src.readByteArray(length)
                    // Without a length, the next boundary marks the end
                    val end = src.indexOf(BOUNDARY)
                    return if (end < 0) null else src.readByteArray(end)
                }
            }
        }
    }

    private const val MAX_IMAGE = 64L * 1024 * 1024
    private val BOUNDARY: ByteString = "\r\n--".encodeUtf8()
}

/** Client for ttyd, the web terminal PiKVM ships. */
class TerminalSocket(private val client: KvmClient, private val path: String) {
    @Volatile private var ws: WebSocket? = null

    suspend fun run(cols: Int, rows: Int, onOutput: (ByteArray) -> Unit, onTitle: (String) -> Unit) {
        val closed = CompletableDeferred<Unit>()
        val req = client.request(path.trim('/') + "/ws").newBuilder().header("Sec-WebSocket-Protocol", "tty").build()
        val socket = client.patient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                ws = webSocket
                webSocket.send("""{"AuthToken":"","columns":$cols,"rows":$rows}""".encodeUtf8())
            }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (bytes.size == 0) return
                when (bytes[0].toInt().toChar()) {
                    '0' -> onOutput(bytes.substring(1).toByteArray())
                    '1' -> onTitle(bytes.substring(1).utf8())
                }
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { closed.complete(Unit) }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                closed.completeExceptionally(response?.let { KvmException.of(it) } ?: t)
            }
        })
        try {
            closed.await()
        } finally {
            ws = null
            socket.close(1000, null)
        }
    }

    fun input(data: ByteArray) { ws?.send(("0".encodeUtf8().toByteArray() + data).toByteString()) }
    fun resize(cols: Int, rows: Int) { ws?.send("""1{"columns":$cols,"rows":$rows}""".encodeUtf8()) }
}
