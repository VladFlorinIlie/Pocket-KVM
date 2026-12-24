package dev.pocketkvm.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

@Serializable data class CameraRequest(val resolution: Resolution = Resolution(1280, 720), val fps: Int = 30)
@Serializable data class CameraFeature(val enabled: Boolean = false, val request: CameraRequest? = null)
@Serializable data class IceFeature(val url: String? = null)
@Serializable data class JanusFeatures(
    val audio: Boolean = false, val mic: Boolean = false, val camera: CameraFeature = CameraFeature(),
    val ice: IceFeature = IceFeature(),
)

/** Messages of PiKVM's `janus.plugin.ustreamer`. */
sealed interface JanusEvent {
    data class Features(val features: JanusFeatures) : JanusEvent
    data class Offer(val sdp: String) : JanusEvent
    /**
     * One of Janus's own addresses. PiKVM runs Janus in "full trickle" mode, so none are in the offer.
     * A busy Janus sends the first ones without [mid]; WebRTC then goes by [index].
     */
    data class Candidate(val mid: String?, val index: Int, val sdp: String) : JanusEvent
    data object Started : JanusEvent
    data object Stopped : JanusEvent
    /** The remote computer started or stopped using the emulated webcam. */
    data class Camera(val action: String) : JanusEvent
    data class Error(val code: Int, val message: String) : JanusEvent
    data class Hangup(val reason: String) : JanusEvent
    data class Closed(val cause: Throwable?) : JanusEvent
}

/** Janus signalling over its WebSocket transport: one session, one plugin handle, no media. */
class JanusClient(
    private val http: OkHttpClient,
    private val request: Request,
    private val scope: CoroutineScope,
    private val timeoutMs: Long = 10_000,
    private val onEvent: (JanusEvent) -> Unit,
) {
    private var ws: WebSocket? = null
    private var keepalive: Job? = null
    private var sessionId = 0L
    private var handleId = 0L
    private val pending = ConcurrentHashMap<String, CompletableDeferred<JsonObject>>()
    private val counter = java.util.concurrent.atomic.AtomicInteger()
    @Volatile private var closed = false

    /** Opens the session and attaches the plugin. */
    suspend fun open() {
        val opened = CompletableDeferred<Unit>()
        ws = http.newWebSocket(
            request.newBuilder().header("Sec-WebSocket-Protocol", "janus-protocol").build(),
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) { opened.complete(Unit) }
                override fun onMessage(webSocket: WebSocket, text: String) = receive(text)
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = lost(null)
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    val cause = response?.let { KvmException.of(it) } ?: t
                    if (!opened.completeExceptionally(cause)) lost(cause)
                }
            },
        )
        opened.inTime()
        sessionId = call("create").id()
        handleId = call("attach") {
            put("plugin", PLUGIN)
            put("opaque_id", "pocketkvm-${System.nanoTime().toString(36)}")
        }.id()
        keepalive = scope.launch {
            while (isActive) {
                delay(KEEPALIVE_MS)
                post("keepalive", handle = false)
            }
        }
    }

    fun requestFeatures() = message(buildJsonObject { put("request", "features") })

    fun watch(audio: Boolean, mic: Boolean, camera: Boolean, orientation: Int) = message(buildJsonObject {
        put("request", "watch")
        putJsonObject("params") {
            put("orientation", orientation)
            put("audio", audio)
            put("mic", mic)
            put("camera", camera)
        }
    })

    fun start(answerSdp: String) = message(
        buildJsonObject { put("request", "start") },
        buildJsonObject { put("type", "answer"); put("sdp", answerSdp) },
    )

    fun requestKeyframe() = message(buildJsonObject { put("request", "key_required") })
    fun stop() = message(buildJsonObject { put("request", "stop") })

    fun trickle(mid: String?, index: Int, candidate: String) = post("trickle") {
        putJsonObject("candidate") {
            put("candidate", candidate)
            put("sdpMid", mid)
            put("sdpMLineIndex", index)
        }
    }

    fun trickleDone() = post("trickle") { putJsonObject("candidate") { put("completed", true) } }

    fun close() {
        if (closed) return
        closed = true
        keepalive?.cancel()
        if (sessionId != 0L) post("destroy", handle = false)
        ws?.close(1000, null)
        failPending(IOException("Closed"))
    }

    // ---------------------------------------------------------------------------------------------

    private fun message(body: JsonObject, jsep: JsonObject? = null) = post("message") {
        put("body", body)
        jsep?.let { put("jsep", it) }
    }

    private fun transaction() = "t${counter.incrementAndGet()}"

    private fun build(verb: String, tx: String, handle: Boolean, extra: JsonObjectBuilder.() -> Unit) = buildJsonObject {
        put("janus", verb)
        put("transaction", tx)
        if (sessionId != 0L) put("session_id", sessionId)
        if (handle && handleId != 0L) put("handle_id", handleId)
        extra()
    }.toString()

    private fun post(verb: String, handle: Boolean = true, extra: JsonObjectBuilder.() -> Unit = {}) {
        ws?.send(build(verb, transaction(), handle, extra))
    }

    private suspend fun call(verb: String, extra: JsonObjectBuilder.() -> Unit = {}): JsonObject {
        val tx = transaction()
        val reply = CompletableDeferred<JsonObject>()
        pending[tx] = reply
        try {
            ws?.send(build(verb, tx, false, extra))
            return reply.inTime()
        } finally {
            pending.remove(tx)
        }
    }

    /** Too late is a failure like any other. What coroutines throw by themselves looks like a cancellation, and nobody would try again. */
    private suspend fun <T : Any> CompletableDeferred<T>.inTime(): T =
        withTimeoutOrNull(timeoutMs) { await() } ?: throw IOException("PiKVM's video service doesn't answer")

    private fun JsonObject.id(): Long =
        this["data"]?.jsonObject?.get("id")?.jsonPrimitive?.longOrNull ?: throw IOException("Unexpected Janus reply")

    private fun lost(cause: Throwable?) {
        keepalive?.cancel()
        failPending(cause ?: IOException("Janus connection closed"))
        if (!closed) {
            closed = true
            onEvent(JanusEvent.Closed(cause))
        }
    }

    private fun failPending(cause: Throwable) {
        pending.values.forEach { it.completeExceptionally(cause) }
        pending.clear()
    }

    internal fun receive(text: String) {
        val msg = runCatching { KvmJson.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
        val waiting = msg["transaction"]?.text()?.let { pending[it] }
        when (msg["janus"]?.text()) {
            "success" -> waiting?.complete(msg)
            "error" -> {
                val e = msg["error"] as? JsonObject
                val text2 = e?.get("reason")?.text() ?: "Janus error"
                if (waiting != null) waiting.completeExceptionally(IOException(text2))
                else onEvent(JanusEvent.Error(e?.get("code")?.jsonPrimitive?.longOrNull?.toInt() ?: 0, text2))
            }
            "event" -> plugin(msg)
            "trickle" -> {
                val c = msg["candidate"] as? JsonObject
                val sdp = c?.get("candidate")?.text()
                if (!sdp.isNullOrBlank()) {
                    onEvent(JanusEvent.Candidate(c["sdpMid"]?.text(), c["sdpMLineIndex"]?.jsonPrimitive?.longOrNull?.toInt() ?: 0, sdp))
                } // Otherwise it only says "completed"
            }
            "hangup" -> onEvent(JanusEvent.Hangup(msg["reason"]?.text().orEmpty()))
            "timeout", "detached" -> lost(null)
        }
    }

    private fun plugin(msg: JsonObject) {
        val data = (msg["plugindata"] as? JsonObject)?.get("data") as? JsonObject
        val error = data?.get("error")?.text()
        if (error != null) {
            return onEvent(JanusEvent.Error(data["error_code"]?.jsonPrimitive?.longOrNull?.toInt() ?: 0, error))
        }
        val result = data?.get("result") as? JsonObject
        when (result?.get("status")?.text()) {
            "features" -> result["features"]?.let {
                onEvent(JanusEvent.Features(KvmJson.decodeFromJsonElement(it)))
            }
            "camera" -> (result["camera"] as? JsonObject)?.get("action")?.text()?.let { onEvent(JanusEvent.Camera(it)) }
            "stopped" -> onEvent(JanusEvent.Stopped)
            "started" -> if (msg["jsep"] == null) onEvent(JanusEvent.Started)
        }
        val jsep = msg["jsep"] as? JsonObject
        if (jsep?.get("type")?.text() == "offer") jsep["sdp"]?.text()?.let { onEvent(JanusEvent.Offer(it)) }
    }

    private fun JsonElement.text(): String? = (this as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull

    companion object {
        const val PLUGIN = "janus.plugin.ustreamer"
        private const val KEEPALIVE_MS = 25_000L
    }
}
