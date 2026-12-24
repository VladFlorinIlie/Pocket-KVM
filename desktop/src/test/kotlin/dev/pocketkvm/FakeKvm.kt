package dev.pocketkvm

import dev.pocketkvm.core.CameraFeature
import dev.pocketkvm.core.HidEvent
import dev.pocketkvm.core.HidInput
import dev.pocketkvm.core.JanusFeatures
import dev.pocketkvm.core.KvmClient
import dev.pocketkvm.core.KvmJson
import dev.pocketkvm.core.KvmState
import dev.pocketkvm.core.Link
import dev.pocketkvm.core.StateReducer
import dev.pocketkvm.core.parseDeviceUrl
import dev.pocketkvm.data.Device
import dev.pocketkvm.data.SavedMacro
import dev.pocketkvm.data.Settings
import dev.pocketkvm.data.VideoMode
import dev.pocketkvm.media.HardwareState
import dev.pocketkvm.media.MediaState
import dev.pocketkvm.media.Plugged
import dev.pocketkvm.session.Kvm
import dev.pocketkvm.session.LastCall
import dev.pocketkvm.session.MacroUi
import dev.pocketkvm.session.Transfer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import java.io.File

/** A connected session with nothing behind it. Records what the UI asks for. */
class FakeKvm(ports: Int = 0, address: String = "https://pikvm.local") : Kvm {
    val sent = ArrayList<HidEvent>()
    val calls = ArrayList<String>()

    override val device = Device(id = "1", name = "Workstation", address = address)
    override val client = KvmClient(parseDeviceUrl(address)!!)
    override val link = MutableStateFlow<Link>(Link.Online)
    override val state = MutableStateFlow(demoState(ports))
    override val settings = MutableStateFlow(Settings())
    override val media = MutableStateFlow(
        MediaState(VideoMode.WEBRTC, live = true, width = 1280, height = 720, fps = 60, kbps = 4200, rttMs = 9, features = JanusFeatures(audio = true, mic = true, camera = CameraFeature(true))),
    )
    override val muted = MutableStateFlow(false)
    override val micMuted = MutableStateFlow(false)
    override val hardware = MutableStateFlow(
        HardwareState(
            microphones = listOf(Plugged("m1", "Headset Microphone (Arctis Nova Pro)"), Plugged("m2", "Microphone (Webcam)")),
            speakers = listOf(Plugged("s1", "Speakers (Realtek Audio)"), Plugged("s2", "Headphones (Arctis Nova Pro)")),
            cameras = listOf(Plugged("c1", "HD Webcam C920"), Plugged("c2", "OBS Virtual Camera")),
            defaultMicrophone = "m1", defaultSpeaker = "s2",
        ),
    )
    override val transfer = MutableStateFlow<Transfer?>(null)
    override val macros = MutableStateFlow(MacroUi(saved = listOf(SavedMacro("Unlock disk", "[]"), SavedMacro("Wake and log in", "[]"))))
    override val messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    override val lastCall = MutableStateFlow<LastCall?>(null)
    override val input = HidInput(CoroutineScope(Dispatchers.Unconfined), { settings.value.inputOptions(muted.value).copy(mouseIntervalMs = 0) }) { sent += it }

    override fun configure(change: (Settings) -> Settings) = settings.update(change)
    override fun setMuted(on: Boolean) { muted.value = on }
    override fun setMicMuted(on: Boolean) { micMuted.value = on }
    override fun copyPicture(left: Float, top: Float, right: Float, bottom: Float) { calls += "copy %.2f %.2f %.2f %.2f".format(java.util.Locale.US, left, top, right, bottom) }
    override fun screenshot() { calls += "screenshot" }
    override fun request(what: String, block: suspend KvmClient.() -> Unit) { calls += what; runBlocking { runCatching { client.block() } } }
    override fun notice(text: String) { messages.tryEmit(text) }
    override fun signIn(code: String?) { calls += "signIn $code" }
    override fun trust(fingerprint: String) { calls += "trust $fingerprint" }
    override fun retryVideo() {}
    override fun dismissLastCall() { lastCall.value = null }
    override fun shortcut(codes: List<String>) { calls += codes.joinToString("+") }
    override fun paste(text: String) { calls += "paste $text" }
    override fun atx(button: String) { calls += "atx $button" }
    override fun gpioSwitch(channel: String, on: Boolean) { calls += "gpio $channel=$on" }
    override fun gpioPulse(channel: String) { calls += "pulse $channel" }
    override fun recognize(left: Int, top: Int, right: Int, bottom: Int, onText: (String) -> Unit) { calls += "ocr $left,$top,$right,$bottom" }
    override fun upload(file: File, partition: String) { calls += "upload ${file.name}" }
    override fun uploadFiles(stick: dev.pocketkvm.core.FatImage, partition: String) { calls += "stick with ${stick.fileCount} files" }
    override val exchange = MutableStateFlow(dev.pocketkvm.session.ExchangeState(folder = "C:\\Users\\me\\Pocket KVM exchange\\Workstation"))
    var contents = dev.pocketkvm.session.FolderContents(3, 12_600_000)
    override suspend fun exchangeContents() = contents
    override fun openExchange() { calls += "open folder" }
    override fun addToExchange(files: List<File>) { calls += "add ${files.joinToString { it.name }}" }
    override fun give(replace: Boolean) { calls += if (replace) "give instead" else "give" }
    override fun takeBack() { calls += "take back" }
    override fun keepInMemory(on: Boolean) { calls += if (on) "memory" else "card" }
    override fun deleteExchange() { calls += "delete stick" }
    override fun uploadUrl(url: String, partition: String) { calls += "url $url" }
    /** Keyboard, two mice, microphone, camera and maybe the drive, on a port for nine. Null for a PiKVM without the folder. */
    var port: dev.pocketkvm.core.UsbPort? = usbPort()
    var folders = mapOf(emptyList<String>() to listOf(
        dev.pocketkvm.core.SharedItem("screenshots", true), dev.pocketkvm.core.SharedItem("driver-setup.exe", false, 48_300_000, java.time.Instant.parse("2026-12-23T18:20:00Z")),
        dev.pocketkvm.core.SharedItem("notes.txt", false, 812, java.time.Instant.parse("2026-12-23T18:24:00Z")),
    ), listOf("screenshots") to listOf(dev.pocketkvm.core.SharedItem("one.png", false, 91_000)))
    override val shared = object : dev.pocketkvm.session.SharedLook {
        override suspend fun view(path: List<String>) = folders[path]?.let { dev.pocketkvm.core.SharedList(it, 256L shl 20, 207_000_000) }
    }
    override val sharedPath = MutableStateFlow(emptyList<String>())
    override fun turnUsb(name: String, on: Boolean) { calls += "$name $on" }
    override val usbBusy = MutableStateFlow(false)
    var switches = setOf("hid.usb2", "mass_storage.usb0", "uac2.usb0", "uvc.usb0", "ffs.usb0")
    override val usb = object : dev.pocketkvm.session.UsbLook {
        override suspend fun port() = port
        override fun canSwitch(f: dev.pocketkvm.core.UsbFunction) = f.name in switches
    }
    override fun addToShared(files: List<File>) { calls += "share ${files.joinToString { it.name }} in ${sharedPath.value.joinToString("/")}" }
    override fun takeFromShared(item: dev.pocketkvm.core.SharedItem, to: File) { calls += "take ${item.name} to ${to.name}" }
    override fun deleteFromShared(item: dev.pocketkvm.core.SharedItem) { calls += "delete ${item.name}" }
    fun withFolderSwitch(on: Boolean) {
        val g = state.value.gpio!!
        state.value = state.value.copy(gpio = g.copy(state = g.state.copy(outputs = g.state.outputs + (dev.pocketkvm.core.SharedFolder.SWITCH to dev.pocketkvm.core.GpioChannel(online = true, state = on)))))
    }

    override fun download(image: String, to: File) { calls += "download $image to ${to.name}" }
    override fun cancelTransfer() { calls += "cancel" }
    override fun record() { macros.update { it.copy(recording = true) } }
    override fun stopMacro() { macros.update { it.copy(recording = false, playing = null) } }
    override fun play() { calls += "play" }
    override fun setLoop(on: Boolean) { macros.update { it.copy(loop = on) } }
    override fun loadMacro(m: SavedMacro) { calls += "load ${m.name}" }
    override fun saveMacro(name: String) { calls += "save $name" }
    override fun deleteMacro(name: String) {}
    override fun importMacro(file: File) { calls += "import ${file.name}" }
    override fun exportMacro(file: File) { calls += "export ${file.name}" }
    override fun clearMacro() {}
}

/** Captured from kvmd's own output, shortened. */
fun demoState(ports: Int = 0): KvmState {
    val r = StateReducer()
    var s = KvmState()
    fun ev(type: String, json: String) { s = r.reduce(s, type, KvmJson.parseToJsonElement(json).jsonObject) }
    ev("hid", """{"online":true,"busy":false,"connected":true,"jiggler":{"enabled":true,"active":false,"interval":60},"keyboard":{"online":true,"leds":{"caps":false,"scroll":false,"num":true},"outputs":{"available":["usb","disabled"],"active":"usb"}},"mouse":{"online":true,"absolute":true,"outputs":{"available":["usb","usb_win98","usb_rel","disabled"],"active":"usb"}}}""")
    ev("atx", """{"enabled":true,"busy":false,"leds":{"power":true,"hdd":false}}""")
    val iso = """{"name":"debian-13.2.0-amd64-netinst.iso","size":828375040,"complete":true,"in_storage":true,"removable":true,"writable":false,"cdromable":true,"proto":"storage","mod_ts":1764700000}"""
    ev("msd", """{"enabled":true,"online":true,"busy":false,"drive":{"image":$iso,"connected":false,"cdrom":true,"rw":false},"storage":{"images":{"debian-13.2.0-amd64-netinst.iso":$iso,"memtest86-usb.img":{"name":"memtest86-usb.img","size":536870912,"writable":true,"mod_ts":1760000000},"Win11_25H2_English_x64.iso":{"name":"Win11_25H2_English_x64.iso","size":7654604800,"mod_ts":1765900000}},"parts":{"":{"size":31138512896,"free":18253611008,"writable":true}},"uploading":null,"downloading":null}}""")
    ev("streamer", """{"features":{"quality":true,"resolution":false,"h264":true},"limits":{"desired_fps":{"min":0,"max":70},"h264_bitrate":{"min":25,"max":20000},"h264_gop":{"min":0,"max":60}},"applied":{"quality":80,"desired_fps":60,"h264_bitrate":5000,"h264_gop":30},"params":{},"streamer":{"source":{"online":true,"resolution":{"width":1280,"height":720}}}}""")
    ev("ocr", """{"enabled":true,"langs":{"default":["eng"],"available":["eng","ron"]}}""")
    ev("hid_keymaps", """{"keymaps":{"default":"en-us","available":["de","en-us","ro"]}}""")
    ev("gpio", """{"model":{"scheme":{"inputs":{},"outputs":{"lamp":{"switch":true,"pulse":{"delay":0}},"door":{"switch":false,"pulse":{"delay":0.1}},"__wol__":{"switch":false,"pulse":{"delay":0.1}},"__v4_locator__":{"switch":true,"pulse":{"delay":0}},"__v3_usb_breaker__":{"switch":true,"pulse":{"delay":0}}}},"view":{"header":{"title":[{"type":"label","text":"Rack"}]},"table":[[{"type":"label","text":"Shelf light"},{"type":"output","channel":"lamp","text":"","confirm":false}],null,[{"type":"label","text":"Door"},{"type":"input","channel":"led","color":"green"},{"type":"output","channel":"door","text":"Open","confirm":true}]]}},"state":{"inputs":{"led":{"online":true,"state":true}},"outputs":{"lamp":{"online":true,"state":true,"busy":false},"door":{"online":true,"state":false,"busy":false},"__v4_locator__":{"online":true,"state":false},"__v3_usb_breaker__":{"online":true,"state":true}}}}""")
    ev("info", """{"node":{"host":"pikvm"},"health":{"temp":{"cpu":47.7},"cpu":{"percent":12},"mem":{"percent":21.4},"throttling":{"ignore_past":true,"parsed_flags":{"undervoltage":{"now":false,"past":false},"freq_capped":{"now":false,"past":false},"throttled":{"now":false,"past":false}}}},"fan":{"monitored":false,"state":null},"extras":{"webterm":{"name":"Terminal","path":"extras/webterm/ttyd","enabled":true,"started":true}},"system":{"kvmd":{"version":"4.246"},"streamer":{"app":"ustreamer","version":"6.60","features":{"WITH_JANUS":true}},"kernel":{"system":"Linux","release":"6.12.61-rpi","machine":"aarch64"},"platform":{"type":"rpi","base":"Raspberry Pi Compute Module 4 Rev 1.1","serial":"0000000000000000","model":"v4mini","video":"hdmi","board":"rpi4"}}}""")
    if (ports > 0) {
        val names = listOf("Desktop", "Laptop", "", "Lab box")
        val p = (0 until ports).joinToString(",") { """{"unit":0,"channel":$it,"name":"${names[it]}","id":"${it + 1}"}""" }
        ev("switch", """{"model":{"firmware":{"version":8},"units":[{"firmware":{"version":8}}],"ports":[$p]},"summary":{"active_port":0,"active_id":"1"},"edids":{"all":{"default":{"name":"Default","data":"00FF","parsed":{"mfc_id":"LNX","product_id":30579,"serial":1,"monitor_name":"PiKVM","audio":true}}},"used":["default","default","default","default"]},"colors":{"active":{"red":0,"green":255,"blue":0,"brightness":191},"inactive":{"red":255,"green":0,"blue":0,"brightness":191}},"video":{"links":[true,true,false,false]},"usb":{"links":[true,true,false,false]},"beacons":{"uplinks":[false],"downlinks":[false],"ports":[false,false,false,false]},"atx":{"busy":[false,false,false,false],"leds":{"power":[true,false,false,false],"hdd":[false,false,false,false]}}}""")
    }
    return s
}

/** What PiKVM may have on its USB port. */
fun usbPort(drive: Boolean = false, folder: Boolean = false, mouse: Boolean = true, media: Boolean = true) = dev.pocketkvm.core.UsbPort(
    listOf(
        dev.pocketkvm.core.UsbFunction("hid.usb0", "Keyboard", 1, true), dev.pocketkvm.core.UsbFunction("hid.usb1", "Absolute Mouse", 1, true),
        dev.pocketkvm.core.UsbFunction("hid.usb2", "Relative Mouse", 1, mouse, secondMouse = true), dev.pocketkvm.core.UsbFunction("mass_storage.usb0", "Mass Storage Drive", 2, drive),
        dev.pocketkvm.core.UsbFunction("uac2.usb0", "Microphone", 2, media), dev.pocketkvm.core.UsbFunction("uvc.usb0", "Camera", 2, media),
        dev.pocketkvm.core.UsbFunction("ffs.usb0", "Shared folder (MTP)", 3, folder),
    ), 9,
)
