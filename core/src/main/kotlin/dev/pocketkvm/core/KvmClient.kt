package dev.pocketkvm.core

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.SequenceInputStream
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay

/** A refusal from the server, with its own explanation as the message. */
class KvmException(val status: Int, message: String) : IOException(message) {
    val authFailed: Boolean get() = status == 401 || status == 403

    companion object {
        fun of(r: Response): KvmException {
            val body = runCatching { r.peekBody(64 * 1024).string() }.getOrDefault("")
            val detail = runCatching {
                val result = KvmJson.parseToJsonElement(body).jsonObject["result"]?.jsonObject
                result?.get("error_msg")?.jsonPrimitive?.contentOrNull
            }.getOrNull()
            val text = when {
                detail != null -> detail
                r.code == 401 || r.code == 403 -> "Not signed in"
                r.code == 409 -> "The device is busy with another operation"
                r.code == 502 || r.code == 503 -> "The service on PiKVM is not running (HTTP ${r.code})"
                else -> "HTTP ${r.code}"
            }
            return KvmException(r.code, text)
        }
    }
}

/** Accepts `pikvm`, `10.0.0.5:8443`, `https://host/prefix/`; HTTPS unless http:// is spelled out. */
fun parseDeviceUrl(input: String): HttpUrl? {
    val t = input.trim().ifEmpty { return null }
    val url = (if ("://" in t) t else "https://$t").toHttpUrlOrNull() ?: return null
    // A page address copied from the browser should work too
    val path = url.encodedPath.trimEnd('/').removeSuffix("/kvm").removeSuffix("/login").trimEnd('/')
    return url.newBuilder().encodedPath("$path/").query(null).fragment(null).build()
}

/** Holds the login cookie, and only for the device it came from. */
class DeviceCookies(private val base: HttpUrl) : CookieJar {
    private val cookies = LinkedHashMap<String, Cookie>()

    var token: String?
        get() = synchronized(this) { cookies[TOKEN]?.value }
        set(v) = synchronized(this) {
            if (v == null) cookies.remove(TOKEN)
            else cookies[TOKEN] = Cookie.Builder().name(TOKEN).value(v).hostOnlyDomain(base.host).path("/").build()
        }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = synchronized(this) {
        if (url.host == base.host) cookies.forEach { this.cookies[it.name] = it }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> = synchronized(this) {
        if (url.host == base.host) cookies.values.filter { it.path == "/" || it.matches(url) } else emptyList()
    }

    private companion object { const val TOKEN = "auth_token" }
}

/** PiKVM's HTTP API. Every call suspends and throws [KvmException] when the device refuses. */
class KvmClient(val base: HttpUrl, pin: String? = null, builder: OkHttpClient.Builder = OkHttpClient.Builder()) {
    companion object {
        /** What Zstandard data starts with. */
        private val ZSTD = byteArrayOf(0x28, 0xB5.toByte(), 0x2F, 0xFD.toByte())
        /** The switch in PiKVM's USB cable. */
        const val USB_CABLE = "__v3_usb_breaker__"
        /** The name `kvmd-otgconf --make-gpio-config` gives it. */
        const val DRIVE_SWITCH = "mass_storage.usb0"
        // PiKVM's names for these on its USB port
        const val SECOND_MOUSE = "hid.usb2"
        const val MICROPHONE = "uac2.usb0"
        const val CAMERA = "uvc.usb0"
    }

    val cookies = DeviceCookies(base)

    /** Files that the other computer sees at the same time, on a PiKVM that has the add-on for it. */
    val folder = SharedFolder(this)

    val http: OkHttpClient = builder
        .cookieJar(cookies)
        .followSslRedirects(false) // Never carry a password from https to http
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .apply { if (base.isHttps) pinnedTo(pin) }
        .build()

    /** For uploads, logs and video, which may be silent for long stretches. */
    val patient: OkHttpClient = http.newBuilder()
        .readTimeout(0, TimeUnit.SECONDS)
        .writeTimeout(0, TimeUnit.SECONDS)
        .build()

    fun url(path: String, vararg query: Pair<String, Any?>): HttpUrl =
        base.newBuilder().addPathSegments(path).apply {
            query.forEach { (k, v) ->
                if (v != null) addQueryParameter(k, if (v is Boolean) (if (v) "1" else "0") else v.toString())
            }
        }.build()

    fun request(path: String, vararg query: Pair<String, Any?>): Request = Request.Builder().url(url(path, *query)).build()

    // ---- Auth -----------------------------------------------------------------------------------

    suspend fun checkAuth() { get("api/auth/check") }

    /** [code] is the current 2FA code; PiKVM expects it glued to the end of the password. */
    suspend fun login(user: String, password: String, code: String = "", expireSeconds: Long = 0) {
        val form = FormBody.Builder().add("user", user).add("passwd", password + code)
            .add("expire", expireSeconds.toString()).build()
        post("api/auth/login", body = form)
    }

    suspend fun logout() {
        post("api/auth/logout")
        cookies.token = null
    }

    // ---- Keyboard and mouse -----------------------------------------------------------------------

    suspend fun setHidParams(keyboard: String? = null, mouse: String? = null, jiggler: Boolean? = null) =
        post("api/hid/set_params", "keyboard_output" to keyboard, "mouse_output" to mouse, "jiggler" to jiggler)
    suspend fun setHidConnected(on: Boolean) = post("api/hid/set_connected", "connected" to on)
    suspend fun resetHid() = post("api/hid/reset")

    /** Types text on the host through one of PiKVM's keymaps. Returns once it has all been typed. */
    suspend fun print(text: String, keymap: String? = null, delayMs: Int? = null, slow: Boolean? = null) {
        val req = Request.Builder().url(
            url("api/hid/print", "limit" to 0, "keymap" to keymap, "slow" to slow, "delay" to delayMs?.let { it / 1000.0 }),
        ).post(text.toRequestBody("text/plain; charset=utf-8".toMediaType())).build()
        run(req, patient)
    }

    // ---- Power ------------------------------------------------------------------------------------

    suspend fun atxClick(button: String) = post("api/atx/click", "button" to button)

    // ---- Video ------------------------------------------------------------------------------------

    suspend fun setStreamParams(
        fps: Int? = null, quality: Int? = null, resolution: String? = null, bitrate: Int? = null, gop: Int? = null,
    ) = post(
        "api/streamer/set_params", "desired_fps" to fps, "quality" to quality, "resolution" to resolution,
        "h264_bitrate" to bitrate, "h264_gop" to gop,
    )

    suspend fun resetStreamer() = post("api/streamer/reset")

    suspend fun snapshot(maxWidth: Int? = null): ByteArray = bytes(
        if (maxWidth == null) request("api/streamer/snapshot", "allow_offline" to true)
        else request(
            "api/streamer/snapshot", "allow_offline" to true, "preview" to true,
            "preview_max_width" to maxWidth, "preview_max_height" to maxWidth, "preview_quality" to 70,
        ),
    )

    suspend fun ocr(langs: List<String>, left: Int, top: Int, right: Int, bottom: Int): String {
        val req = request(
            "api/streamer/snapshot", "allow_offline" to true, "ocr" to true, "ocr_langs" to langs.joinToString(","),
            "ocr_left" to left, "ocr_top" to top, "ocr_right" to right, "ocr_bottom" to bottom,
        )
        return bytes(req, http.newBuilder().readTimeout(60, TimeUnit.SECONDS).build()).decodeToString()
    }

    // ---- Virtual drive ------------------------------------------------------------------------------

    suspend fun selectImage(name: String) = post("api/msd/set_params", "image" to name)
    suspend fun setCdrom(on: Boolean) = post("api/msd/set_params", "cdrom" to on)
    suspend fun setWritable(on: Boolean) = post("api/msd/set_params", "rw" to on)

    /** Attaches an image that stays on another server (http, smb, nfs, ...). The password goes in the body, not the URL. */
    suspend fun bindRemote(imageUrl: String, user: String, password: String, verify: Boolean) {
        val body = FormBody.Builder().add("passwd", password).build()
        val req = Request.Builder()
            .url(url("api/msd/set_params", "image" to imageUrl, "user" to user, "verify" to if (verify) "true" else "false"))
            .post(body).build()
        run(req, http.newBuilder().readTimeout(60, TimeUnit.SECONDS).build())
    }

    suspend fun setDriveConnected(on: Boolean) = post("api/msd/set_connected", "connected" to on)

    /** What the computer took the drive for when USB was last connected, true for a CD drive. Null while that isn't known. */
    @Volatile private var seenAsCd: Boolean? = null

    /** PiKVM may have restarted meanwhile, and then the computer has seen its drive anew. */
    internal fun forgetDrive() { seenAsCd = null }

    /** Somebody may plug in the other kind from another app or the web interface, with or without reconnecting USB. */
    internal fun noticeDrive(d: MsdDrive) { if (d.connected && seenAsCd != d.cdrom) seenAsCd = null }

    /**
     * Plugs the drive in. A computer looks only once, when USB gets connected, whether it is a CD drive or a USB stick. So after a
     * change of that, USB has to be reconnected, which takes the keyboard, mouse, sound and camera away for two seconds.
     * [cable] is [KvmState.usbCable].
     */
    suspend fun plugDriveIn(cdrom: Boolean, cable: String?) {
        setDriveConnected(true)
        if (cable == null || seenAsCd == cdrom) return
        // From here on nobody may stop it: PiKVM can have turned the cable off already when it is cancelled, or when its answer gets lost
        withContext(NonCancellable) {
            val refused = try { gpioSwitch(cable, false); null } catch (e: Exception) { e }
            if (refused == null) delay(1500)
            // Whatever happens, the computer must get its keyboard back
            var last: Exception? = null
            for (i in 1..8) {
                last = try { gpioSwitch(cable, true); null } catch (e: Exception) { e }
                if (last == null) break
                delay(700)
            }
            last?.let { throw KvmException(500, "PiKVM's USB cable is still off. Turn it on under Keyboard and mouse. (${it.message})") }
            refused?.let { throw it }
        }
        seenAsCd = cdrom
    }

    /**
     * Shows the drive to the computer or hides it, where [KvmState.driveSwitch] exists. PiKVM reconnects USB for that, and does nothing
     * with images while the drive is hidden.
     */
    suspend fun startDrive() {
        seenAsCd = null
        // With more than the port has room for, PiKVM would lose all of it, the keyboard included
        // Most have no add-on that could count, and nothing about it may keep the drive from starting
        val port = try { withTimeoutOrNull(3000) { folder.port() } } catch (_: IOException) { null }
        port?.drive?.let { if (!it.plugged) port.refusal(it)?.let { why -> throw KvmException(409, why) } }
        withContext(NonCancellable) {
            try { gpioSwitch(DRIVE_SWITCH, true, wait = true) } catch (e: Exception) {
                // When the kernel refuses, the whole port is off. Hiding the drive again turns it on. A clear no from PiKVM changed nothing
                if (e is KvmException && e.status < 500) throw e
                runCatching { gpioSwitch(DRIVE_SWITCH, false, wait = true) }
                throw if (e is KvmException) IOException("PiKVM couldn't start the drive, and its log says why. There may be no room on its USB port") else e
            }
        }
    }
    suspend fun stopDrive(connected: Boolean) { if (connected) setDriveConnected(false); gpioSwitch(DRIVE_SWITCH, false) }

    suspend fun removeImage(name: String) = post("api/msd/remove", "image" to name)
    suspend fun resetDrive() = post("api/msd/reset")

    /**
     * PiKVM does one thing with its images at a time. It refuses an upload in the meantime by hanging up, which looks like a broken
     * connection. That happens easily after cancelling one, because putting it away takes PiKVM a moment.
     */
    private suspend fun waitForStorage() {
        for (i in 0..40) {
            val busy = try {
                KvmJson.parseToJsonElement(text(url("api/msd"))).jsonObject["result"]?.jsonObject?.get("busy")?.jsonPrimitive?.contentOrNull == "true"
            } catch (_: IOException) { false } catch (_: IllegalArgumentException) { false } // Then the upload will show what is wrong
            if (!busy) return
            delay(250)
        }
        throw KvmException(409, "PiKVM is busy with another image. Try again when that is done")
    }

    suspend fun uploadImage(name: String, size: Long, partition: String, open: () -> InputStream, progress: (Long) -> Unit) {
        waitForStorage()
        val body = object : RequestBody() {
            override fun contentType() = "application/octet-stream".toMediaType()
            override fun contentLength() = size
            override fun isOneShot() = true
            override fun writeTo(sink: BufferedSink) {
                open().use { input ->
                    val buf = ByteArray(128 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        sink.write(buf, 0, n)
                        total += n
                        progress(total)
                    }
                }
            }
        }
        val u = url("api/msd/write", "prefix" to partition, "activate" to true, "remove_incomplete" to true, "image" to name)
        run(Request.Builder().url(u).post(body).build(), patient)
    }

    /** Has PiKVM download an image itself. Reports written and total bytes. */
    suspend fun uploadFromUrl(imageUrl: String, partition: String, progress: (Long, Long) -> Unit) {
        val u = url("api/msd/write_remote", "prefix" to partition, "activate" to true, "remove_incomplete" to true, "url" to imageUrl)
        val call = patient.newCall(Request.Builder().url(u).post(ByteArray(0).toRequestBody()).build())
        call.await().use { r ->
            cancellable(call) {
                // Success or failure is only known from the last line; the status was sent long before
                while (true) {
                    val line = r.body.source().readUtf8Line() ?: break
                    if (line.isBlank()) continue
                    val o = KvmJson.parseToJsonElement(line).jsonObject
                    val result = o["result"]?.jsonObject
                    if (o["ok"]?.jsonPrimitive?.contentOrNull == "false") {
                        throw KvmException(400, result?.get("error_msg")?.jsonPrimitive?.contentOrNull ?: "Download failed")
                    }
                    val img = result?.get("image")?.jsonObject ?: continue
                    fun n(k: String) = img[k]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0
                    progress(n("written"), n("size"))
                }
            }
        }
    }

    /** With [unzstd], which unpacks Zstandard, PiKVM packs the image for the way. The size is unknown then. An old PiKVM may still send it plain. */
    suspend fun downloadImage(name: String, out: OutputStream, unzstd: ((InputStream) -> InputStream)? = null, progress: (Long, Long) -> Unit) {
        val call = patient.newCall(if (unzstd == null) request("api/msd/read", "image" to name) else request("api/msd/read", "image" to name, "compress" to "zstd"))
        call.await().use { r ->
            cancellable(call) {
                var size = r.body.contentLength()
                val buf = ByteArray(128 * 1024)
                var total = 0L
                var from = r.body.byteStream()
                if (unzstd != null) {
                    val start = from.readNBytes(4)
                    val all = SequenceInputStream(start.inputStream(), from)
                    from = if (start.contentEquals(ZSTD)) unzstd(all).also { size = 0 } else all
                }
                from.use { input ->
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        total += n
                        progress(total, size)
                    }
                }
            }
        }
    }

    // ---- GPIO ---------------------------------------------------------------------------------------

    /** With [wait] it returns when that is done, and fails if it can't be. */
    suspend fun gpioSwitch(channel: String, on: Boolean, wait: Boolean = false) = post("api/gpio/switch", "channel" to channel, "state" to on, "wait" to wait.takeIf { it })
    suspend fun gpioPulse(channel: String) = post("api/gpio/pulse", "channel" to channel)

    // ---- PiKVM Switch ---------------------------------------------------------------------------------

    suspend fun switchPort(port: Int) = post("api/switch/set_active", "port" to port)
    suspend fun switchStep(next: Boolean) = post("api/switch/set_active_${if (next) "next" else "prev"}")
    suspend fun switchBeacon(on: Boolean, port: Int? = null, uplink: Int? = null, downlink: Int? = null) =
        post("api/switch/set_beacon", "state" to on, "port" to port, "uplink" to uplink, "downlink" to downlink)
    suspend fun switchPortParams(port: Int, name: String, edidId: String, dummy: Boolean?, delays: ClickDelays) = post(
        "api/switch/set_port_params", "port" to port, "name" to name, "edid_id" to edidId, "dummy" to dummy,
        "atx_click_power_delay" to delays.power, "atx_click_power_long_delay" to delays.powerLong,
        "atx_click_reset_delay" to delays.reset,
    )
    /** A null [color] restores the default. */
    suspend fun switchColor(role: String, color: SwitchColor?) = post("api/switch/set_colors", role to (color?.wire() ?: "default"))
    suspend fun switchAtxClick(port: Int, button: String) = post("api/switch/atx/click", "port" to port, "button" to button)
    suspend fun createEdid(name: String, hex: String) = post("api/switch/edids/create", "name" to name, "data" to hex)
    suspend fun removeEdid(id: String) = post("api/switch/edids/remove", "id" to id)

    // ---- Misc -----------------------------------------------------------------------------------------

    suspend fun acknowledgeAlert(name: String) = post("api/alerts/ack", "alerts" to name)

    /** The journal, line by line, following new entries until the collector stops. */
    fun log(seekSeconds: Int = 3600): Flow<String> = flow {
        val call = patient.newCall(request("api/log", "seek" to seekSeconds, "follow" to true))
        call.await().use { r ->
            while (true) emit(cancellable(call) { r.body.source().readUtf8Line() } ?: break)
        }
    }.flowOn(Dispatchers.IO)

    // ---- Plumbing ---------------------------------------------------------------------------------------

    private suspend fun get(path: String, vararg query: Pair<String, Any?>) = run(request(path, *query))

    private suspend fun post(path: String, vararg query: Pair<String, Any?>, body: RequestBody = ByteArray(0).toRequestBody()) =
        run(Request.Builder().url(url(path, *query)).post(body).build())

    private suspend fun run(req: Request, client: OkHttpClient = http) { client.newCall(req).await().close() }

    private suspend fun bytes(req: Request, client: OkHttpClient = http): ByteArray {
        val call = client.newCall(req)
        return call.await().use { r -> cancellable(call) { r.body.bytes() } }
    }

    internal suspend fun send(req: Request, patient: Boolean = false) = run(req, if (patient) this.patient else http)

    internal suspend fun text(url: HttpUrl): String = bytes(Request.Builder().url(url).build()).decodeToString()

    /** Returns the size and when the file was changed, as the server says it. */
    internal suspend fun copy(req: Request, out: OutputStream, progress: (Long) -> Unit): Pair<Long, String?> {
        val call = patient.newCall(req)
        return call.await().use { r ->
            cancellable(call) {
                val buf = ByteArray(128 * 1024)
                var total = 0L
                r.body.byteStream().use { input ->
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        total += n
                        progress(total)
                    }
                }
                total to r.header("Last-Modified")
            }
        }
    }

    internal suspend fun head(req: Request): Pair<Long, String?> = http.newCall(req).await().use { r -> (r.header("Content-Length")?.toLongOrNull() ?: -1) to r.header("Last-Modified") }

    private suspend fun <T> cancellable(call: Call, block: () -> T): T = call.interruptible(block)
}

/** Runs blocking reads of a call's body, aborting them if the coroutine is cancelled. */
internal suspend fun <T> Call.interruptible(block: () -> T): T = withContext(Dispatchers.IO) {
    coroutineScope {
        var done = false
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { if (!done) this@interruptible.cancel() }
        }
        try {
            block().also { done = true }
        } catch (e: IOException) {
            coroutineContext.ensureActive() // A cancelled read surfaces as an IOException; report the cancellation
            throw e
        } finally {
            watcher.cancel()
        }
    }
}

/** Awaits a response, throwing [KvmException] for any non-2xx status. */
suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) { if (cont.isActive) cont.resumeWithException(e.unwrapped()) }
        override fun onResponse(call: Call, response: Response) {
            if (response.isSuccessful) cont.resume(response) { _, r, _ -> r.close() }
            else {
                val e = KvmException.of(response)
                response.close()
                if (cont.isActive) cont.resumeWithException(e)
            }
        }
    })
}

/**
 * Digs out the certificate problem that TLS stacks bury a few causes deep. When a name has several addresses, it can
 * also be a side note to another address refusing the connection, but it is still the one the user has to decide on.
 */
fun Throwable.unwrapped(): Throwable {
    val seen = ArrayList<Throwable>()
    val next = ArrayDeque(listOf(this))
    while (next.isNotEmpty() && seen.size < 50) {
        val e = next.removeFirst()
        if (e is UntrustedCertificateException) return e
        if (seen.any { it === e }) continue
        seen += e
        e.cause?.let(next::add)
        next.addAll(e.suppressed)
    }
    return this
}
