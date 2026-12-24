package dev.pocketkvm.session

import dev.pocketkvm.core.Credentials
import dev.pocketkvm.core.FatImage
import dev.pocketkvm.core.FatStick
import dev.pocketkvm.core.HidEvent
import dev.pocketkvm.core.HidInput
import dev.pocketkvm.core.KvmClient
import dev.pocketkvm.core.KvmException
import dev.pocketkvm.core.KvmSession
import dev.pocketkvm.core.KvmState
import dev.pocketkvm.core.Link
import dev.pocketkvm.core.Macro
import dev.pocketkvm.core.MacroFormatException
import dev.pocketkvm.core.MacroHost
import dev.pocketkvm.core.MacroRecorder
import dev.pocketkvm.core.MacroStep
import dev.pocketkvm.core.MsdImage
import dev.pocketkvm.core.MsdState
import dev.pocketkvm.core.SharedItem
import dev.pocketkvm.core.UsbControl
import dev.pocketkvm.core.UsbFunction
import dev.pocketkvm.core.parseDeviceUrl
import dev.pocketkvm.core.play
import dev.pocketkvm.core.unwrapped
import dev.pocketkvm.core.usbCable
import dev.pocketkvm.data.Device
import dev.pocketkvm.data.DeviceStore
import dev.pocketkvm.data.ExchangeNote
import dev.pocketkvm.data.ExchangeStore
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
import io.airlift.compress.zstd.ZstdInputStream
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
import java.nio.file.Path
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.imageio.ImageIO
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteRecursively
import kotlin.io.path.writeBytes
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn

@OptIn(ExperimentalPathApi::class)
/** One open device. Lives on while its window is closed. */
class ActiveSession(
    override val device: Device,
    private val devices: DeviceStore,
    private val settingsStore: SettingsStore,
    private val macroStore: MacroStore,
    private val plugged: Hardware,
    private val exchanges: ExchangeStore,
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

    private fun transfer(first: Transfer, done: String?, block: suspend ((Long, Long) -> Unit) -> Unit) {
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
                if (done != null) notice("$done ${first.name}")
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

    override fun uploadFiles(stick: FatImage, partition: String) {
        val msd = state.value.msd
        val old = Sticks.old(msd)
        if (old?.plugged != true && driveInUse()) return
        val freed = old?.images.orEmpty().filter { it.name.substringBeforeLast('/', "") == partition }.sumOf { it.size }
        val free = msd?.storage?.parts?.get(partition)?.free
        if (free != null && stick.size > free + freed) return notice("The USB stick needs ${fileSize(stick.size)}, which is more than PiKVM has free")
        transfer(Transfer("Upload", Sticks.NAME, 0, stick.size), if (old?.plugged == true) "Plugged in:" else "Ready to plug in:") { progress ->
            // PiKVM changes nothing in its storage while the other computer has the drive
            if (old?.plugged == true) client.setDriveConnected(false)
            if (old != null) clear { Sticks.old(it)?.images.orEmpty() }
            uploadStick(stick, Sticks.NAME, partition, { Sticks.old(it)?.images.orEmpty() }, progress)
            client.setCdrom(false) // The upload has already chosen it
            if (old?.plugged == true) client.plugDriveIn(cdrom = false, state.value.usbCable)
        }
    }

    /**
     * Deletes the images that [which] finds and returns once their names are free. PiKVM takes a second to notice what changed in its
     * storage. Until then it can't delete a new image, still lists one that is gone, and refuses another with that name.
     */
    private suspend fun clear(which: (MsdState?) -> List<MsdImage>) {
        val deleted = mutableSetOf<String>()
        var refused: KvmException? = null
        withTimeoutOrNull(10_000) {
            while (true) {
                val there = which(state.value.msd).ifEmpty { break }
                for (i in there) if (i.name !in deleted) try {
                    client.removeImage(i.name)
                    deleted += i.name
                } catch (e: KvmException) {
                    refused = e
                }
                delay(200)
            }
        } ?: refused?.let { throw it }
    }

    private suspend fun uploadStick(stick: FatImage, name: String, partition: String, old: (MsdState?) -> List<MsdImage>, progress: (Long, Long) -> Unit) {
        suspend fun upload() = client.uploadImage(name, stick.size, partition, stick::open) { progress(it, stick.size) }
        try {
            upload()
        } catch (e: KvmException) {
            // An upload cancelled in its first second stays there in part, and is listed only later
            if ("exist" !in e.message.orEmpty() || withTimeoutOrNull(3000) { state.first { old(it.msd).isNotEmpty() } } == null) throw e
            clear(old)
            upload()
        }
    }

    // ---- File exchange --------------------------------------------------------------------------------

    private val note = MutableStateFlow(exchanges.of(device))
    override val exchange: StateFlow<ExchangeState> = combine(state.map { it.msd }.distinctUntilChanged(), note, Exchange::state)
        .stateIn(scope, SharingStarted.Eagerly, Exchange.state(null, note.value))
    private val folder: Path get() = Path.of(note.value.folder)

    /** One change after the other. Two at the same moment, such as from the menu and at the end of a transfer, must not undo each other. */
    private fun remember(change: (ExchangeNote) -> ExchangeNote = { it }) = synchronized(note) { note.value = change(note.value); exchanges.save(device.id, note.value) }
    private fun stamp() = "${settings.value.exchangeMb} ${Exchange.stamp(folder)}"

    override suspend fun exchangeContents(): FolderContents = withContext(Dispatchers.IO) { Exchange.contents(folder) }

    override fun openExchange() {
        launchReporting("Folder") { withContext(Dispatchers.IO) { folder.createDirectories(); remember(); Desktop.openFolder(folder) } }
    }

    override fun addToExchange(files: List<File>) {
        if (Exchange.state(state.value.msd, note.value).turn != Turn.HERE) return notice("Take the files back first, then add more")
        launchReporting("Add") {
            withContext(Dispatchers.IO) { folder.createDirectories(); remember(); files.forEach { Exchange.copy(it.toPath(), folder) } }
            notice(if (files.size == 1) "${files[0].name} added" else "${files.size} items added")
        }
    }

    /** How it stands this very moment. Null, with a notice, when nothing can be done now. */
    private fun exchangeNow(): ExchangeState? = Exchange.state(state.value.msd, note.value).takeIf { x -> x.obstacle?.let(::notice) == null }

    override fun give(replace: Boolean) {
        val now = exchangeNow() ?: return
        if (now.turn == Turn.THERE && !replace) return
        transfer(Transfer("Exchange", Exchange.NAME), null) { progress ->
            folder.createDirectories()
            val stamp = stamp()
            val place = Exchange.place(state.value.msd, note.value)
            val name = if (place.isEmpty()) Exchange.NAME else "$place/${Exchange.NAME}"
            val upload = when {
                now.turn != Turn.HERE -> replace
                else -> now.image?.complete != true || note.value.stamp != stamp || now.image.name != name
            }
            if (upload) {
                val room = settings.value.exchangeMb.toLong() shl 20
                val stick = FatImage(folder.toFile().listFiles()?.toList().orEmpty(), room = room)
                if (stick.size > room) throw IOException("the files need ${fileSize(stick.size)}, but the stick has ${fileSize(room)}. App settings can make it bigger")
                Exchange.tooBig(state.value.msd, place, stick.size)?.let { throw IOException(it) }
                if (now.turn == Turn.THERE) client.setDriveConnected(false)
                // From here on, a missing stick is no surprise
                remember { it.copy(stamp = null) }
                clear(Exchange::sticks)
                uploadStick(stick, Exchange.NAME, place, Exchange::sticks, progress)
            } else client.selectImage(now.image!!.name)
            client.setCdrom(false)
            client.setWritable(true)
            // From here on the other computer may change it, whatever happens to this app
            remember { it.copy(stamp = stamp, changed = null, wasInMemory = if (upload) place == Exchange.MEMORY else now.image!!.name.startsWith(Exchange.MEMORY)) }
            client.plugDriveIn(cdrom = false, state.value.usbCable)
            notice("The remote computer has the files now")
        }
    }

    override fun keepInMemory(on: Boolean) {
        if (Exchange.state(state.value.msd, note.value).turn == Turn.HERE) remember { it.copy(memory = on) }
    }

    override fun deleteExchange() {
        launchReporting("Delete") {
            clear(Exchange::sticks)
            // It is gone because someone wanted that
            remember { it.copy(stamp = null, changed = null) }
        }
    }

    override fun takeBack() {
        val now = exchangeNow() ?: return
        val image = now.image ?: return notice("There is no exchange stick on PiKVM")
        transfer(Transfer("Take back", Exchange.NAME, 0, image.size), null) { progress ->
            if (now.turn == Turn.THERE) client.setDriveConnected(false)
            val unplugged = System.currentTimeMillis()
            // A new image can be read only once PiKVM lists it
            withTimeoutOrNull(10_000) { state.first { image.name in it.msd?.storage?.images.orEmpty() } }
            // The next image shouldn't be writable just because this one was
            client.setWritable(false)
            folder.createDirectories()
            val work = folder.resolveSibling(".${folder.fileName} taking back")
            work.deleteRecursively()
            work.resolve("files").createDirectories()
            try {
                val img = work.resolve("stick.img").toFile()
                img.outputStream().buffered(1 shl 20).use { out -> client.downloadImage(image.name, out, ::ZstdInputStream) { n, _ -> progress(n, image.size) } }
                val job = currentCoroutineContext()
                val (copied, ejected) = FatStick(img).use { s -> s.copyTo(work.resolve("files").toFile()) { job.ensureActive() } to s.ejected }
                img.delete()
                withContext(NonCancellable) {
                    Exchange.swap(folder, work.resolve("files"))
                    // PiKVM needs a second to see that the image was changed
                    delay(maxOf(0, unplugged + 2500 - System.currentTimeMillis()))
                    val changed = state.value.msd?.storage?.images?.get(image.name)?.modTs
                    val sound = ejected && copied.damaged.isEmpty()
                    // Without a stamp, the next time brings a new stick and not this one again
                    val stamp = if (sound) stamp() else null
                    remember { it.copy(stamp = stamp, changed = changed) }
                    // Frees PiKVM's memory. Unless something may be missing: then the stick is worth another look
                    if (image.name != Exchange.NAME && sound) runCatching { clear(Exchange::sticks) }
                }
                notice(listOfNotNull(
                    if (copied.files == 1) "1 file is back" else "${copied.files} files are back",
                    if (copied.damaged.isEmpty()) null else "Damaged and left out: " + copied.damaged.take(3).joinToString() + (if (copied.damaged.size > 3) " and ${copied.damaged.size - 3} more" else ""),
                    if (ejected) null else "The stick wasn't ejected over there, so the last changes may be missing",
                ).joinToString(". "))
            } finally {
                runCatching { work.deleteRecursively() }
            }
        }
    }

    // ---- USB port, shared folder ----------------------------------------------------------------------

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

    override val shared = Shared(client)
    override val sharedPath = MutableStateFlow(emptyList<String>())

    override fun addToShared(files: List<File>) {
        if (files.isEmpty()) return
        val into = sharedPath.value
        transfer(Transfer("Share", files.singleOrNull()?.name ?: "${files.size} items"), "Shared") { progress -> shared.add(files, into, progress) }
    }

    override fun takeFromShared(item: SharedItem, to: File) {
        val path = sharedPath.value
        transfer(Transfer("Save", item.name, 0, item.size), "Saved") { progress -> shared.take(path, item, to, progress) }
    }

    override fun deleteFromShared(item: SharedItem) {
        val path = sharedPath.value
        launchReporting("Delete") { shared.delete(path, item) }
    }

    override fun uploadUrl(url: String, partition: String) =
        transfer(Transfer("Download to PiKVM", url.substringBefore('?').substringAfterLast('/')), "PiKVM downloaded") { client.uploadFromUrl(url, partition, it) }

    override fun download(image: String, to: File) =
        transfer(Transfer("Download", image, 0, state.value.msd?.storage?.images?.get(image)?.size ?: 0), "Saved") { progress ->
            // Under another name until it is whole, so half an image is never mistaken for one
            val part = File(to.path + ".part")
            try {
                part.outputStream().use { client.downloadImage(image, it, progress = progress) }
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
