package dev.pocketkvm.session

import dev.pocketkvm.core.Credentials
import dev.pocketkvm.core.FatImage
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
import dev.pocketkvm.media.MediaState
import dev.pocketkvm.media.CameraSource
import dev.pocketkvm.media.Hardware
import dev.pocketkvm.media.HardwareState
import dev.pocketkvm.media.PicturePlayer
import dev.pocketkvm.media.RealCamera
import dev.pocketkvm.media.VideoScreen
import dev.pocketkvm.media.WebRtcConfig
import dev.pocketkvm.media.WebRtcPlayer
import dev.pocketkvm.system.Clip
import dev.pocketkvm.system.Desktop
import dev.pocketkvm.ui.size as fileSize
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
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.imageio.ImageIO
import kotlin.io.path.createDirectories
import kotlin.io.path.writeBytes
import kotlinx.coroutines.NonCancellable

/** One open device. Lives on while its window is closed. */
class ActiveSession(
    override val device: Device,
    private val devices: DeviceStore,
    private val settingsStore: SettingsStore,
    private val macroStore: MacroStore,
    private val plugged: Hardware,
    cameras: CameraSource = RealCamera,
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
    private val _micMuted = MutableStateFlow(false)
    override val micMuted: StateFlow<Boolean> = _micMuted
    override val hardware: StateFlow<HardwareState> = plugged.state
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

    val screen = VideoScreen()
    val webrtc = WebRtcPlayer(client, screen, cameras) { change -> _media.update(change) }
    private val pictures = PicturePlayer(client, screen) { change -> _media.update(change) }

    /** False while the window is closed and nothing needs the stream. */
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
        // Someone who turns the microphone on expects to be heard
        scope.launch { settings.map { it.mic }.distinctUntilChanged().collect { if (!it) setMicMuted(false) } }
        scope.launch { settings.map { it.mic || it.camera }.distinctUntilChanged().collect { if (it) dismissLastCall() } }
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
        // What is plugged in matters too: with a new default speaker, sound should move there
        val plans = combine(settings, combine(streaming, videoRetry, plugged.state, ::Triple), link, state) { s, (on, retry, hw), l, st ->
            if (!on || l != Link.Online || st.streamer == null) return@combine null
            val h264 = st.streamer!!.features.h264
            val mode = if (h264) s.videoMode else VideoMode.MJPEG
            Plan(
                mode,
                if (mode == VideoMode.WEBRTC) WebRtcConfig(
                    s.orientation, s.sound && s.volume > 0, s.mic, s.micRaw, s.camera,
                    speakerId = if (s.sound) present(s.speakerId, hw.speakers, hw.defaultSpeaker) else "",
                    micId = if (s.mic) present(s.micId, hw.microphones, hw.defaultMicrophone) else "",
                    cameraId = if (s.camera) present(s.cameraId, hw.cameras, hw.cameras.firstOrNull()?.id) else "",
                )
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
                        VideoMode.DIRECT -> pictures.direct(plan.rtc.orientation)
                        VideoMode.MJPEG -> pictures.mjpeg()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) { // Libraries with machine code also throw errors, and the next try may still work
                    _media.update { it.copy(live = false, problem = e.unwrapped().message ?: e.javaClass.simpleName) }
                    delay(1000)
                }
                delay(300)
            }
        }
    }

    /** The chosen device, or while it is unplugged the usual one, so its return is noticed. */
    private fun present(id: String, all: List<dev.pocketkvm.media.Plugged>, usual: String?): String = if (all.any { it.id == id }) id else usual.orEmpty()

    private var resting: Job? = null

    /** With the window closed, a picture nobody sees isn't worth the traffic, unless sound, microphone or camera come with it. */
    fun setVisible(visible: Boolean) {
        resting?.cancel()
        if (visible) { streaming.value = true; return }
        input.releaseAll()
        resting = scope.launch {
            delay(10_000) // Closing and reopening quickly shouldn't start the video over
            settings.map { it.videoMode == VideoMode.WEBRTC && (it.sound || it.mic || it.camera) }.distinctUntilChanged().collect { streaming.value = it }
        }
    }

    /** Waits until [close] is through, so the program can end. */
    fun awaitClosed() = kotlinx.coroutines.runBlocking { withTimeoutOrNull(4000) { scope.coroutineContext.job.join() } }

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

    override fun setMicMuted(on: Boolean) {
        _micMuted.value = on
        webrtc.setMicMuted(on)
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

    override fun recognize(left: Int, top: Int, right: Int, bottom: Int, onText: (String) -> Unit) {
        launchReporting("Text recognition") {
            val langs = state.value.ocr?.langs
            val lang = settings.value.ocrLang?.takeIf { it in langs?.available.orEmpty() }
            val text = client.ocr(lang?.let(::listOf) ?: langs?.default.orEmpty().ifEmpty { listOf("eng") }, left, top, right, bottom)
            onText(text.trim())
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

    /** PiKVM can't change its storage while the other computer uses it. */
    private fun driveInUse(): Boolean = (state.value.msd?.drive?.connected == true).also { if (it) notice("Unplug the virtual drive first, then upload") }

    override fun upload(file: File, partition: String) {
        if (driveInUse()) return
        val name = file.name
        val size = file.length()
        if (!file.isFile || size <= 0) return notice("$name can't be read")
        val free = state.value.msd?.storage?.parts?.get(partition)?.free
        if (free != null && size > free) return notice("$name is bigger than the free space on PiKVM")
        transfer(Transfer("Upload", name, 0, size), "Uploaded") { progress ->
            client.uploadImage(name, size, partition, { file.inputStream() }) { progress(it, size) }
        }
    }

    override fun uploadFiles(stick: FatImage, name: String, partition: String, swap: Sticks.Swap?) {
        if (swap?.plugged != true && driveInUse()) return
        val old = swap?.old
        val free = state.value.msd?.storage?.parts?.get(partition)?.free?.let { it + if (swap?.firstDelete == true) old!!.size else 0 }
        if (free != null && stick.size > free) return notice("The USB stick needs ${fileSize(stick.size)}, which is more than PiKVM has free")
        val image = Sticks.nameFor(name)
        transfer(Transfer("Upload", image, 0, stick.size), if (swap?.plugged == true) "Plugged in:" else "Ready to plug in:") { progress ->
            // PiKVM changes nothing in its storage while the other computer has the drive
            if (swap?.plugged == true) client.setDriveConnected(false)
            var gone = false
            try {
                if (swap?.firstDelete == true) { client.removeImage(old!!.name); gone = true }
                client.uploadImage(image, stick.size, partition, stick::open) { progress(it, stick.size) }
                client.selectImage((if (partition.isEmpty()) "" else "$partition/") + image)
                client.setCdrom(false)
            } catch (e: Throwable) {
                if (swap?.plugged == true && !gone) withContext(NonCancellable) { plugBackIn(old!!.name) }
                throw e
            }
            val left = if (old == null || gone) null else runCatching { client.removeImage(old.name) }.exceptionOrNull()
            if (swap?.plugged == true) client.setDriveConnected(true)
            if (left != null) throw IOException("the new stick is there, but the old one couldn't be deleted (${left.message})")
        }
    }

    /** After an upload that was cut off, PiKVM can be busy for a moment. */
    private suspend fun plugBackIn(image: String) {
        repeat(15) {
            if (runCatching { client.selectImage(image); client.setDriveConnected(true) }.isSuccess) return
            delay(400)
        }
        notice("The old USB stick is still on PiKVM, but unplugged")
    }

    override fun uploadUrl(url: String, partition: String) =
        transfer(Transfer("Download to PiKVM", url.substringBefore('?').substringAfterLast('/')), "PiKVM downloaded") { client.uploadFromUrl(url, partition, it) }

    override fun download(image: String, to: File) =
        transfer(Transfer("Download", image, 0, state.value.msd?.storage?.images?.get(image)?.size ?: 0), "Saved") { progress ->
            // Under another name until it is whole, so half an image is never mistaken for one
            val part = File(to.path + ".part")
            try {
                part.outputStream().use { client.downloadImage(image, it, progress) }
                java.nio.file.Files.move(part.toPath(), to.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            } finally {
                part.delete()
            }
        }

    override fun copyPicture(left: Float, top: Float, right: Float, bottom: Float) {
        launchReporting("Copy") {
            val part = withContext(Dispatchers.IO) { screen.part(left, top, right, bottom)?.also(Clip::set) }
            notice(if (part == null) "There is no picture to copy" else "Picture copied, ${part.width} × ${part.height}")
        }
    }

    override fun screenshot() {
        launchReporting("Screenshot") {
            val jpeg = client.snapshot()
            withContext(Dispatchers.IO) {
                val folder = Desktop.pictures().resolve("Pocket KVM").createDirectories()
                folder.resolve("${device.title.replace(Regex("[^\\p{L}\\p{N}._ -]"), "_")} ${SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.US).format(Date())}.jpg").writeBytes(jpeg)
                ImageIO.read(ByteArrayInputStream(jpeg))?.let(Clip::set)
            }
            notice("Screenshot copied, and saved in Pictures")
        }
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

    override fun importMacro(file: File) {
        launchReporting("Import") {
            val text = withContext(Dispatchers.IO) { file.readText() }
            _macros.update { it.copy(current = Macro.fromJson(text)) }
        }
    }

    override fun exportMacro(file: File) {
        launchReporting("Export") {
            withContext(Dispatchers.IO) { file.writeText(_macros.value.current.toJson()) }
        }
    }

}
