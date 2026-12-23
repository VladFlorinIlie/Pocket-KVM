package dev.pocketkvm.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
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
import okio.ByteString
import okio.ByteString.Companion.toByteString

data class Credentials(val user: String, val password: String, val twoFactor: Boolean = false)

sealed interface Link {
    data object Connecting : Link
    data object Online : Link
    /** Lost, and retrying by itself. */
    data class Retrying(val reason: String) : Link
    /** Needs the user: [twoFactor] asks for a code, otherwise the credentials were refused. */
    data class NeedsLogin(val twoFactor: Boolean, val message: String? = null) : Link
    data class NeedsTrust(val problem: UntrustedCertificateException) : Link
    data object Stopped : Link
}

/**
 * The control connection: signs in, keeps `/api/ws` open, reconnects when it drops, and folds
 * incoming events into [state].
 */
class KvmSession(
    val client: KvmClient,
    private val credentials: () -> Credentials,
    private val scope: CoroutineScope,
    /** Called with each new login token so it can outlive the process (null once it is rejected). */
    private val onToken: (String?) -> Unit = {},
) {
    private val _link = MutableStateFlow<Link>(Link.Stopped)
    val link: StateFlow<Link> = _link
    private val _state = MutableStateFlow(KvmState())
    val state: StateFlow<KvmState> = _state

    private val reducer = StateReducer()
    @Volatile private var ws: WebSocket? = null
    private var job: Job? = null
    private var code: String? = null

    fun start() {
        if (job?.isActive == true) return
        job = scope.launch { loop() }
    }

    fun stop() {
        job?.cancel()
        job = null
        _link.value = Link.Stopped
    }

    /** Continues after [Link.NeedsLogin] with a 2FA code or corrected credentials. */
    fun signIn(twoFactorCode: String? = null) {
        code = twoFactorCode
        stop()
        start()
    }

    fun send(event: HidEvent): Boolean =
        _link.value == Link.Online && ws?.send(HidProtocol.encode(event).toByteString()) == true

    private suspend fun loop() {
        var failures = 0
        while (scope.isActive) {
            if (_link.value !is Link.Retrying) _link.value = Link.Connecting
            try {
                if (!authenticate()) return
                runSocket { failures = 0 }
                _link.value = Link.Retrying("Connection closed")
            } catch (e: CancellationException) {
                throw e
            } catch (e: UntrustedCertificateException) {
                _link.value = Link.NeedsTrust(e)
                return
            } catch (e: Exception) {
                _link.value = Link.Retrying(e.message ?: e.javaClass.simpleName)
            }
            _state.value = KvmState()
            reducer.reset()
            client.forgetDrive()
            delay(minOf(8000L, 500L shl minOf(failures++, 4)))
        }
    }

    /** True once signed in; false when it takes the user to go on. */
    private suspend fun authenticate(): Boolean {
        try {
            client.checkAuth()
            return true
        } catch (e: KvmException) {
            if (!e.authFailed) throw e
        }
        client.cookies.token = null
        val c = credentials()
        val otp = code
        code = null
        if (c.user.isBlank() || (c.twoFactor && otp.isNullOrBlank())) {
            _link.value = Link.NeedsLogin(twoFactor = c.twoFactor && c.user.isNotBlank())
            return false
        }
        try {
            client.login(c.user, c.password, otp.orEmpty())
        } catch (e: KvmException) {
            if (!e.authFailed && e.status != 400) throw e
            onToken(null)
            _link.value = Link.NeedsLogin(
                c.twoFactor,
                if (c.twoFactor) "Wrong user name, password or code" else "Wrong user name or password",
            )
            return false
        }
        client.checkAuth()
        onToken(client.cookies.token)
        return true
    }

    private suspend fun runSocket(onOpen: () -> Unit): Unit = coroutineScope {
        val closed = CompletableDeferred<Unit>()
        val events = Channel<Pair<String, JsonObject>>(Channel.UNLIMITED)
        val opened = CompletableDeferred<Unit>()
        val alive = MutableStateFlow(0)
        val socket = client.patient.newWebSocket(client.request("api/ws"), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                ws = webSocket
                opened.complete(Unit)
                onOpen()
                _link.value = Link.Online
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                val o = runCatching { KvmJson.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
                val type = o["event_type"]?.jsonPrimitive?.contentOrNull ?: return
                (o["event"] as? JsonObject)?.let { events.trySend(type to it) }
            }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (bytes.size > 0 && (bytes[0].toInt() and 0xFF) == HidProtocol.PONG) alive.update { it + 1 }
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { closed.complete(Unit) }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                closed.completeExceptionally(response?.let { KvmException.of(it) } ?: t.unwrapped())
            }
        })
        val reader = launch { for ((type, event) in events) {
            _state.update { reducer.reduce(it, type, event) }
            if (type == "msd") _state.value.msd?.let { client.noticeDrive(it.drive) }
        } }
        val pinger = launch {
            // The certificate and login are checked by now, so this is only a server that takes the call and then says nothing
            if (withTimeoutOrNull(OPEN_MS) { opened.await() } == null) {
                closed.completeExceptionally(java.io.IOException("PiKVM doesn't answer"))
                return@launch
            }
            var seen = -1
            var missed = 0
            while (isActive) {
                delay(1000)
                missed = if (alive.value != seen) 0 else missed + 1
                seen = alive.value
                if (missed >= MISSED_PONGS) {
                    closed.completeExceptionally(java.io.IOException("PiKVM stopped responding"))
                    break
                }
                socket.send(HidProtocol.PING.toByteString())
            }
        }
        var stopped = true
        try {
            closed.await()
            stopped = false
        } catch (e: Exception) {
            stopped = e is CancellationException
            throw e
        } finally {
            reader.cancel()
            pinger.cancel()
            events.close()
            // Closing first sends what is still waiting, such as the release of held keys. A broken connection is just dropped.
            if (!(stopped && ws === socket && socket.close(1000, null))) socket.cancel()
            if (ws === socket) ws = null
        }
    }

    /** Waits until the link is up. */
    suspend fun awaitOnline(timeoutMs: Long): Boolean = withTimeoutOrNull(timeoutMs) {
        while (_link.value != Link.Online) delay(20)
        true
    } ?: false

    private companion object { const val MISSED_PONGS = 10; const val OPEN_MS = 30_000L }
}
