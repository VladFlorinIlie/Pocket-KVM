package dev.pocketkvm.session

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import dev.pocketkvm.core.Credentials
import dev.pocketkvm.core.HidEvent
import dev.pocketkvm.core.HidInput
import dev.pocketkvm.core.KvmClient
import dev.pocketkvm.core.KvmSession
import dev.pocketkvm.core.KvmState
import dev.pocketkvm.core.Link
import dev.pocketkvm.core.Macro
import dev.pocketkvm.core.MacroFormatException
import dev.pocketkvm.core.MacroHost
import dev.pocketkvm.core.MacroRecorder
import dev.pocketkvm.core.MacroStep
import dev.pocketkvm.core.Resolution
import dev.pocketkvm.core.UsbControl
import dev.pocketkvm.core.UsbFunction
import dev.pocketkvm.core.parseDeviceUrl
import dev.pocketkvm.core.play
import dev.pocketkvm.core.unwrapped
import dev.pocketkvm.data.Device
import dev.pocketkvm.data.DeviceStore
import dev.pocketkvm.data.MacroStore
import dev.pocketkvm.data.SavedMacro
import dev.pocketkvm.data.Settings
import dev.pocketkvm.data.SettingsStore
import dev.pocketkvm.data.VideoMode
import dev.pocketkvm.media.AudioRoute
import dev.pocketkvm.media.MediaState
import dev.pocketkvm.media.SurfacePlayer
import dev.pocketkvm.media.WebRtcConfig
import dev.pocketkvm.media.WebRtcPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One open device. Lives in the process, not in a screen, so rotation and app switching don't end it. */
class ActiveSession(
    private val context: Context,
    override val device: Device,
    private val devices: DeviceStore,
    private val settingsStore: SettingsStore,
    private val macroStore: MacroStore,
    /** The video of the session this one takes over from. */
    after: Job? = null,
) : Kvm {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val address = parseDeviceUrl(device.address) ?: parseDeviceUrl("invalid.invalid")!!
    override val client = KvmClient(address, device.pin).apply { cookies.token = devices.token(device) }
    private val session = KvmSession(
        client,
        { Credentials(device.user, devices.password(device), device.twoFactor) },
        scope,
        onToken = { devices.setToken(device.id, it) },
    )
    override val link: StateFlow<Link> = session.link
    override val state: StateFlow<KvmState> = session.state
    override val settings: StateFlow<Settings> = settingsStore.flow

    private val _media = MutableStateFlow(MediaState())
    override val media: StateFlow<MediaState> = _media
    private val _muted = MutableStateFlow(false)
    override val muted: StateFlow<Boolean> = _muted
    private val _transfer = MutableStateFlow<Transfer?>(null)
    override val transfer: StateFlow<Transfer?> = _transfer
    private val _macros = MutableStateFlow(MacroUi())
    override val macros: StateFlow<MacroUi> = _macros
    private val notices = Channel<String>(16, kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)
    override val messages: Flow<String> = notices.receiveAsFlow()

    override val input = HidInput(
        scope,
        options = { settings.value.inputOptions(_muted.value) },
        capsLed = { state.value.hid?.keyboard?.leds?.caps },
    ) { session.send(it) }

    /** Zoom and pointer, see [ViewState]. */
    val view = MutableStateFlow(ViewState())

    val route = AudioRoute(context)
    val webrtc = WebRtcPlayer(context, client, route) { change -> _media.update(change) }
    val surface = SurfacePlayer(client) { change -> _media.update(change) }

    /** False while the app is in the background and nothing needs the stream. */
    private val streaming = MutableStateFlow(true)
    private val videoRetry = MutableStateFlow(0)

    private val _lastCall = MutableStateFlow(settings.value.let { if (it.mic || it.camera) LastCall(it.mic, it.camera) else null })
    override val lastCall: StateFlow<LastCall?> = _lastCall
    override fun dismissLastCall() { _lastCall.value = null }

    val videoJob: Job

    init {
        // Connecting must never put someone on camera by itself
        settingsStore.update { it.copy(mic = false, camera = false) }
        session.start()
        scope.launch { macroStore.macros.collect { list -> _macros.update { it.copy(saved = list) } } }
        scope.launch { settings.map { if (it.sound) it.volume else 0 }.distinctUntilChanged().collect(webrtc::setVolume) }
        videoJob = scope.launch {
            // Two at once would fight over the microphone and camera
            withTimeoutOrNull(4000) { after?.join() }
            runVideo()
        }
        // PiKVM forgets what is held down when the connection drops, and so must we
        scope.launch { link.collect { if (it != Link.Online) input.releaseAll() } }
    }

    private data class Plan(val mode: VideoMode, val rtc: WebRtcConfig, val h264: Boolean, val retry: Int)

    private suspend fun runVideo() {
        val plans = combine(settings, streaming, link, state, videoRetry) { s, on, l, st, retry ->
            if (!on || l != Link.Online || st.streamer == null) return@combine null
            val h264 = st.streamer!!.features.h264
            val mode = if (h264) s.videoMode else VideoMode.MJPEG
            Plan(
                mode,
                if (mode == VideoMode.WEBRTC) WebRtcConfig(s.orientation, s.sound && s.volume > 0, s.mic, s.micRaw, s.camera, s.cameraFront)
                else WebRtcConfig(orientation = s.orientation),
                h264, retry,
            )
        }.distinctUntilChanged()
        plans.collectLatest { plan ->
            if (plan == null) return@collectLatest
            _media.update { MediaState(mode = plan.mode, width = it.width, height = it.height, features = it.features.takeIf { _ -> plan.mode == VideoMode.WEBRTC }) }
            while (true) {
                try {
                    when (plan.mode) {
                        VideoMode.WEBRTC -> webrtc.run(plan.rtc)
                        VideoMode.DIRECT -> surface.direct(plan.rtc.orientation, state.value.streamer?.streamer?.source?.resolution ?: Resolution())
                        VideoMode.MJPEG -> surface.mjpeg()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _media.update { it.copy(live = false, problem = e.unwrapped().message ?: e.javaClass.simpleName) }
                    delay(1000)
                }
                delay(300)
            }
        }
    }

    /** True while something would break if the app were frozen in the background. */
    val busyInBackground: Flow<Boolean> = combine(settings, media, transfer, macros, link) { s, m, t, mac, l ->
        // Judged by what the user wants, not by what is live, so a call also survives a short network loss
        val calling = (s.mic && m.features?.mic == true) || (s.camera && m.features?.camera?.enabled == true)
        val open = l == Link.Online || l == Link.Connecting || l is Link.Retrying
        t != null || mac.playing != null || (open && (s.keepInBackground || calling))
    }.distinctUntilChanged()

    private var shown = true

    /** Called when either changes. */
    fun setVisible(visible: Boolean, keepGoing: Boolean) {
        if (!visible) input.releaseAll()
        streaming.value = visible || keepGoing
        // Only on coming back. While it waits for a login or a certificate nothing may start it but the user, or it would ask PiKVM over and over
        if (visible) { if (!shown) session.start() } else if (!keepGoing) session.stop()
        shown = visible
    }

    fun close() {
        scope.coroutineContext.job.invokeOnCompletion { webrtc.close() }
        input.releaseAll()
        session.stop()
        scope.launch {
            // Frees the microphone and camera at once, and says goodbye to Janus
            withTimeoutOrNull(3000) { videoJob.cancelAndJoin() }
            scope.cancel()
        }
    }

    // ---- Kvm ------------------------------------------------------------------------------------------

    override fun configure(change: (Settings) -> Settings) = settingsStore.update(change)

    override fun setMuted(on: Boolean) {
        if (on) input.releaseAll()
        _muted.value = on
    }

    override fun request(what: String, block: suspend KvmClient.() -> Unit) { launchReporting(what) { client.block() } }

    private fun launchReporting(what: String, block: suspend () -> Unit): Job = scope.launch {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            notice("$what: ${e.unwrapped().message ?: "failed"}")
        }
    }

    override fun notice(text: String) { notices.trySend(text) }
    override fun signIn(code: String?) = session.signIn(code)
    override fun trust(fingerprint: String) = devices.setPin(device.id, fingerprint)
    override fun retryVideo() { videoRetry.update { it + 1 } }

    private val typing = Mutex()

    override fun typeText(text: String) {
        if (!settings.value.typeWithHostKeymap && text.all { dev.pocketkvm.core.Keys.forChar(it) != null }) {
            input.type(text)
            return
        }
        // Order matters when characters go through two different routes, so take turns
        launchReporting("Typing") {
            typing.withLock {
                val rest = if (settings.value.typeWithHostKeymap && input.latches.value.isEmpty()) text else input.type(text)
                if (rest.isNotEmpty() && !_muted.value) client.print(rest, keymap())
            }
        }
    }

    private fun keymap(): String? = settings.value.keymap?.takeIf { it in state.value.keymaps?.available.orEmpty() } ?: state.value.keymaps?.default

    override fun shortcut(codes: List<String>) { scope.launch { input.shortcut(codes) } }

    override fun paste(text: String) {
        val delayMs = settings.value.pasteDelayMs
        val map = keymap()
        launchReporting("Paste") {
            client.print(text, map, delayMs)
            recorder?.add(MacroStep.Print(text, map, delayMs))
        }
    }

    override fun atx(button: String) {
        launchReporting("Power") { client.atxClick(button) }
        recorder?.add(MacroStep.Atx(button))
    }

    override fun gpioSwitch(channel: String, on: Boolean) {
        launchReporting("GPIO") { client.gpioSwitch(channel, on) }
        recorder?.add(MacroStep.GpioSwitch(channel, on))
    }

    override fun gpioPulse(channel: String) {
        launchReporting("GPIO") { client.gpioPulse(channel) }
        recorder?.add(MacroStep.GpioPulse(channel))
    }

    // ---- USB port -------------------------------------------------------------------------------------

    private val usbControl = UsbControl(client) { state.value }
    override val usb = object : UsbLook {
        override suspend fun port() = usbControl.port()
        override fun canSwitch(f: UsbFunction) = usbControl.canSwitch(f)
    }
    private val _usbBusy = MutableStateFlow(false)
    override val usbBusy: StateFlow<Boolean> = _usbBusy

    override fun turnUsb(name: String, on: Boolean) {
        if (!_usbBusy.compareAndSet(false, true)) return
        launchReporting("USB port") { try { usbControl.turn(name, on) } finally { _usbBusy.value = false } }
    }

    override fun recognize(left: Int, top: Int, right: Int, bottom: Int, onText: (String) -> Unit) {
        launchReporting("Text recognition") {
            val langs = state.value.ocr?.langs
            val lang = settings.value.ocrLang?.takeIf { it in langs?.available.orEmpty() }
            val text = client.ocr(lang?.let(::listOf) ?: langs?.default.orEmpty().ifEmpty { listOf("eng") }, left, top, right, bottom)
            withContext(Dispatchers.Main) { onText(text.trim()) }
        }
    }

    // ---- Transfers ------------------------------------------------------------------------------------

    private var transferJob: Job? = null

    private fun transfer(first: Transfer, done: String, block: suspend ((Long, Long) -> Unit) -> Unit) {
        if (_transfer.value != null) return notice("Another transfer is still running")
        _transfer.value = first
        transferJob = scope.launch {
            var shown = 0L
            try {
                block { n, total ->
                    val now = System.currentTimeMillis()
                    if (now - shown > 200 || n == total) {
                        shown = now
                        _transfer.update { it?.copy(done = n, total = if (total > 0) total else it.total) }
                    }
                }
                notice("$done ${first.name}")
            } catch (e: CancellationException) {
                notice("${first.title} cancelled")
                throw e
            } catch (e: Exception) {
                notice("${first.title}: ${e.unwrapped().message ?: "failed"}")
            } finally {
                _transfer.value = null
            }
        }
    }

    override fun upload(uri: Uri, partition: String) {
        val cr = context.contentResolver
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "image.iso"
        var size = -1L
        // Files come from other apps, and what those throw must not end this one
        runCatching {
            cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    c.getString(0)?.let { name = it }
                    if (!c.isNull(1)) size = c.getLong(1)
                }
            }
        }
        if (size < 0) size = runCatching { cr.openAssetFileDescriptor(uri, "r")?.use { it.length } }.getOrNull() ?: -1
        if (size <= 0) return notice("Can't tell how big $name is, so PiKVM won't accept it")
        val free = state.value.msd?.storage?.parts?.get(partition)?.free
        if (free != null && size > free) return notice("$name is bigger than the free space on PiKVM")
        transfer(Transfer("Upload", name, 0, size), "Uploaded") { progress ->
            client.uploadImage(name, size, partition, { cr.openInputStream(uri) ?: throw java.io.IOException("Can't open the file") }) { progress(it, size) }
        }
    }

    override fun uploadUrl(url: String, partition: String) =
        transfer(Transfer("Download to PiKVM", url.substringBefore('?').substringAfterLast('/')), "PiKVM downloaded") { client.uploadFromUrl(url, partition, it) }

    override fun download(image: String, to: Uri) =
        transfer(Transfer("Download", image, 0, state.value.msd?.storage?.images?.get(image)?.size ?: 0), "Saved") { progress ->
            (context.contentResolver.openOutputStream(to, "wt") ?: throw java.io.IOException("Can't write there")).use { client.downloadImage(image, it, progress = progress) }
        }

    override fun cancelTransfer() { transferJob?.cancel() }

    // ---- Macros ---------------------------------------------------------------------------------------

    private var recorder: MacroRecorder? = null
    private var playJob: Job? = null

    override fun record() {
        stopMacro()
        val r = MacroRecorder()
        recorder = r
        input.recorder = {
            r.add(MacroStep.Input(it))
            _macros.update { m -> m.copy(recorded = r.size) }
        }
        _macros.update { it.copy(recording = true, recorded = 0, current = Macro(emptyList())) }
    }

    override fun stopMacro() {
        playJob?.cancel()
        val r = recorder ?: return
        recorder = null
        input.recorder = null
        _macros.update { it.copy(recording = false, current = r.build()) }
    }

    override fun play() {
        if (_macros.value.recording) stopMacro()
        playJob?.cancel()
        playJob = launchReporting("Macro") {
            val m = _macros.value
            try {
                m.current.play(host, m.loop, settings.value.badLink) { i -> _macros.update { it.copy(playing = i) } }
            } finally {
                _macros.update { it.copy(playing = null) }
            }
        }
    }

    private val host = object : MacroHost {
        override fun input(event: HidEvent) { session.send(event) }
        override suspend fun print(step: MacroStep.Print) = client.print(step.text, step.keymap, step.delayMs, step.slow)
        override suspend fun atx(button: String) { client.atxClick(button) }
        override suspend fun gpioSwitch(channel: String, on: Boolean) { client.gpioSwitch(channel, on) }
        override suspend fun gpioPulse(channel: String) { client.gpioPulse(channel) }
    }

    override fun setLoop(on: Boolean) = _macros.update { it.copy(loop = on) }
    override fun clearMacro() = _macros.update { it.copy(current = Macro(emptyList())) }

    override fun loadMacro(m: SavedMacro) {
        try {
            _macros.update { it.copy(current = Macro.fromJson(m.json)) }
        } catch (e: MacroFormatException) {
            notice(e.message!!)
        }
    }

    override fun saveMacro(name: String) = macroStore.save(SavedMacro(name, _macros.value.current.toJson()))
    override fun deleteMacro(name: String) = macroStore.remove(name)

    override fun importMacro(uri: Uri) {
        launchReporting("Import") {
            val text = withContext(Dispatchers.IO) { context.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() } }
            _macros.update { it.copy(current = Macro.fromJson(text)) }
        }
    }

    override fun exportMacro(uri: Uri) {
        launchReporting("Export") {
            withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(_macros.value.current.toJson().toByteArray()) } }
        }
    }

}
