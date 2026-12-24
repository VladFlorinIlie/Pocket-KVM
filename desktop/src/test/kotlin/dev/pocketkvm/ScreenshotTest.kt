package dev.pocketkvm

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Density
import androidx.compose.ui.use
import dev.pocketkvm.core.CameraRequest
import dev.pocketkvm.core.Link
import dev.pocketkvm.core.Resolution
import dev.pocketkvm.core.StreamerInfo
import dev.pocketkvm.core.UntrustedCertificateException
import dev.pocketkvm.data.Device
import dev.pocketkvm.data.KeyboardPlace
import dev.pocketkvm.data.Settings
import dev.pocketkvm.session.LastCall
import dev.pocketkvm.session.Transfer
import dev.pocketkvm.session.ViewState
import dev.pocketkvm.ui.AppHooks
import dev.pocketkvm.ui.AppSettingsScreen
import dev.pocketkvm.ui.DevicesScreen
import dev.pocketkvm.ui.EditDeviceScreen
import dev.pocketkvm.ui.FilePicker
import dev.pocketkvm.ui.Hooks
import dev.pocketkvm.ui.KvmScreen
import dev.pocketkvm.ui.LocalFiles
import dev.pocketkvm.ui.MiniScreen
import dev.pocketkvm.ui.Panel
import dev.pocketkvm.ui.PocketTheme
import dev.pocketkvm.ui.panels.FullScreen
import dev.pocketkvm.ui.panels.LogScreen
import dev.pocketkvm.ui.panels.TerminalModel
import dev.pocketkvm.ui.panels.TerminalView
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.junit.Test
import java.io.File

object NoFiles : FilePicker {
    override fun open(title: String, then: (File) -> Unit) {}
    override fun openSeveral(title: String, then: (List<File>) -> Unit) {}
    override fun save(title: String, name: String, then: (File) -> Unit) {}
}

/** Pictures of the real screens, written to `desktop/screenshots`, to be looked at. The README's are copies in `docs/images`. */
class ScreenshotTest {
    init { dev.pocketkvm.data.Here.windows = true }

    private val desktop = Image.makeFromEncoded(FakeKvm::class.java.getResource("/desktop.jpg")!!.readBytes()).toComposeImageBitmap()

    private fun shot(name: String, width: Int = 1320, height: Int = 820, scale: Float = 1f, pointer: Offset? = null, size: Int = 100, content: @Composable () -> Unit) {
        ImageComposeScene((width * scale).toInt(), (height * scale).toInt(), Density(scale)) {
            CompositionLocalProvider(LocalFiles provides NoFiles) { PocketTheme(size) { Surface(Modifier.fillMaxSize()) { content() } } }
        }.use { scene ->
            var t = 0L
            fun settle() = repeat(8) { scene.render(t); t += 100_000_000; Thread.sleep(8) }
            settle()
            if (pointer != null) { scene.sendPointerEvent(PointerEventType.Move, pointer); settle() }
            val png = scene.render(t).encodeToData(EncodedImageFormat.PNG)!!.bytes
            assert(png.size > 5000) { "$name is empty" }
            File("screenshots").apply { mkdirs() }.resolve("$name.png").writeBytes(png)
        }
    }

    private fun session(
        name: String, panel: Panel? = null, keyboard: Boolean = false, kvm: FakeKvm = FakeKvm(), full: Boolean = false, width: Int = 1320, height: Int = 820,
        scale: Float = 1f, pointer: Offset? = null, size: Int = 100,
    ) = shot(name, width, height, scale, pointer, size) {
        KvmScreen(
            kvm, remember { MutableStateFlow(ViewState()) }, Hooks(app = hooks), isFullScreen = full, startPanel = panel, startKeyboard = keyboard,
            selfView = { Box(it.background(Color(0xFF3A5068))) },
        ) { m -> Image(desktop, null, m, contentScale = ContentScale.FillBounds) }
    }

    private val devices = listOf(Device(id = "1", name = "Workstation", address = "https://pikvm.local/"), Device(id = "2", address = "https://100.84.12.7/"))
    private val hooks = AppHooks(devices = { devices }, canStartWithWindows = true, startsWithWindows = { true })

    private fun talking(muted: Boolean = false) = FakeKvm().apply {
        settings.value = settings.value.copy(mic = true, camera = true)
        media.value = media.value.copy(micLive = true, cameraLive = true, micLevel = if (muted) 0f else .2f, soundLevel = .1f, cameraRequest = CameraRequest(Resolution(1280, 720), 30))
        micMuted.value = muted
    }

    @Test fun main() = session("main")
    @Test fun menu() = session("menu", Panel.MENU, kvm = FakeKvm(4))
    @Test fun sound() = session("sound", Panel.SOUND, kvm = talking(), height = 1100)
    @Test fun soundMuted() = session("sound-muted", Panel.SOUND, kvm = talking(muted = true))
    @Test fun soundBlocked() = session("sound-blocked", Panel.SOUND, kvm = talking().apply { hardware.value = hardware.value.copy(micBlocked = true, cameraBlocked = true); media.value = media.value.copy(cameraLive = false, cameraProblem = "HD Webcam C920 can't be used. Another program may have it open.") }, height = 1100)
    @Test fun drive() = session("drive", Panel.DRIVE, height = 1000)
    private fun exchanging(t: dev.pocketkvm.session.Turn) = FakeKvm().apply {
        settings.value = settings.value.copy(exchange = true)
        exchange.value = exchange.value.copy(turn = t, image = dev.pocketkvm.core.MsdImage(dev.pocketkvm.session.Exchange.NAME, 1 shl 27))
    }
    @Test fun exchangeMemory() = session("exchange-memory", Panel.EXCHANGE, kvm = exchanging(dev.pocketkvm.session.Turn.HERE).apply { exchange.value = exchange.value.copy(inMemory = true, image = null, lost = true) }, height = 1000)
    @Test fun driveSwitch() = session("drive-switch", Panel.DRIVE, kvm = FakeKvm().apply {
        val g = state.value.gpio!!
        state.value = state.value.copy(gpio = g.copy(state = g.state.copy(outputs = g.state.outputs + (dev.pocketkvm.core.KvmClient.DRIVE_SWITCH to dev.pocketkvm.core.GpioChannel(online = true, state = true)))))
    })
    @Test fun exchangeHere() = session("exchange-here", Panel.EXCHANGE, kvm = exchanging(dev.pocketkvm.session.Turn.HERE))
    @Test fun exchangeThere() = session("exchange-there", Panel.EXCHANGE, kvm = exchanging(dev.pocketkvm.session.Turn.THERE))
    @Test fun exchangeWaiting() = session("exchange-waiting", Panel.EXCHANGE, kvm = exchanging(dev.pocketkvm.session.Turn.WAITING))
    private fun sharing(on: Boolean, port: dev.pocketkvm.core.UsbPort?) = FakeKvm().apply { settings.value = settings.value.copy(shared = true, exchange = true); this.port = port; withFolderSwitch(on) }
    @Test fun sharedOn() = session("shared-on", Panel.SHARED, kvm = sharing(true, usbPort(folder = true, mouse = false)))
    @Test fun sharedOff() = session("shared-off", Panel.SHARED, kvm = sharing(false, usbPort()))
    @Test fun sharedNoRoom() = session("shared-no-room", Panel.SHARED, kvm = sharing(false, usbPort(drive = true)))
    @Test fun usbPanel() = session("usb-port", Panel.USB, kvm = sharing(false, usbPort()))
    @Test fun sharedMissing() = session("shared-missing", Panel.SHARED, kvm = sharing(false, null))
    @Test fun sharedMenu() = session("shared-menu", Panel.MENU, kvm = sharing(true, usbPort(folder = true)))
    @Test fun sharedSetting() = session("shared-setting", Panel.APP, kvm = sharing(true, null))
    @Test fun upload() = session("upload", Panel.DRIVE, kvm = FakeKvm().apply { transfer.value = Transfer("Upload", "ubuntu-26.04-desktop-amd64.iso", 2_100_000_000, 6_300_000_000) })
    @Test fun text() = session("text", Panel.TEXT)
    @Test fun shortcuts() = session("shortcuts", Panel.SHORTCUTS)
    @Test fun power() = session("power", Panel.POWER)
    @Test fun switch() = session("switch", Panel.SWITCH, kvm = FakeKvm(4), height = 1000)
    @Test fun gpio() = session("gpio", Panel.GPIO)
    @Test fun macros() = session("macros", Panel.MACROS)
    @Test fun video() = session("video", Panel.VIDEO, height = 1000)
    @Test fun input() = session("input", Panel.INPUT, height = 1500)
    @Test fun about() = session("about", Panel.ABOUT, height = 1000)
    @Test fun settings() = session("settings", Panel.APP)

    @Test fun keyboardBelow() = session("keyboard-below", keyboard = true)
    @Test fun keyboardFloating() = session("keyboard-floating", keyboard = true, kvm = keyboard(KeyboardPlace.FLOATING))
    @Test fun keyboardSeeThrough() = session("keyboard-see-through", keyboard = true, kvm = keyboard(KeyboardPlace.SEE_THROUGH))
    private fun keyboard(k: KeyboardPlace) = FakeKvm().apply { settings.value = settings.value.copy(keyboardPlace = k) }

    @Test fun fullScreen() = session("full-screen", full = true, kvm = talking(), width = 1920, height = 1080)
    @Test fun small() = session("window-small", kvm = talking(), width = 720, height = 460)
    @Test fun highDpi() = session("window-150-percent", Panel.MENU, scale = 1.5f, width = 1100, height = 700)
    @Test fun size80() = session("size-80", Panel.MENU, size = 80)
    @Test fun size150() = session("size-150", Panel.APP, size = 150)
    @Test fun size200() = session("size-200", Panel.MENU, kvm = talking(), size = 200)
    @Test fun size200Keyboard() = session("size-200-keyboard", keyboard = true, size = 200, width = 1920, height = 1080)
    @Test fun size200Small() = session("size-200-small", Panel.APP, kvm = talking(), size = 200, width = 720, height = 460)
    @Test fun replaceStick() = shot("replace-stick", 900, 600) {
        dev.pocketkvm.ui.Ask(remember { mutableStateOf<dev.pocketkvm.ui.Question?>(null) }.also { q ->
            val kvm = remember { FakeKvm().apply {
                val m = state.value.msd!!
                val old = m.storage.images.values.first().copy(name = "holiday photos 2026-12-22 10.00.00.img", removable = true)
                state.value = state.value.copy(msd = m.copy(drive = m.drive.copy(image = old, connected = true, cdrom = false, rw = true), storage = m.storage.copy(images = mapOf(old.name to old))))
            } }
            LaunchedEffect(Unit) { dev.pocketkvm.ui.askToPack(kvm, listOf(File("src/test/resources/desktop.jpg")), "", {}) { q.value = it } }
        }.value) {}
    }
    @Test fun mini() = shot("mini", 420, 236, pointer = Offset(200f, 100f)) {
        MiniScreen(talking(), remember { MutableStateFlow(ViewState()) }, {}, {}, { it() }) { m -> Image(desktop, null, m, contentScale = ContentScale.FillBounds) }
    }

    @Test fun lastCall() = session("last-time", kvm = FakeKvm().apply { lastCall.value = LastCall(mic = true, camera = true) })
    @Test fun trust() = session("trust", kvm = FakeKvm().apply { link.value = Link.NeedsTrust(UntrustedCertificateException((1..32).joinToString(":") { "%02X".format(it * 7 % 256) }, "CN=localhost", false)) })
    @Test fun twoFactor() = session("two-factor", kvm = FakeKvm().apply { link.value = Link.NeedsLogin(twoFactor = true) })
    @Test fun reconnecting() = session("reconnecting", kvm = FakeKvm().apply { link.value = Link.Retrying("PiKVM stopped responding"); media.value = media.value.copy(live = false) })
    @Test fun noSignal() = session("no-signal", kvm = FakeKvm().apply { state.value = state.value.copy(streamer = state.value.streamer!!.copy(streamer = StreamerInfo())) })

    @Test fun devices() = shot("devices", 1100, 640) { DevicesScreen(devices, {}, {}, {}) }
    @Test fun devicesEmpty() = shot("devices-empty", 1100, 640) { DevicesScreen(emptyList(), {}, {}, {}) }
    @Test fun editDevice() = shot("device-edit", 1100, 720) { EditDeviceScreen(devices[0].copy(password = "x"), { _, _ -> }, {}, {}) }
    @Test fun appSettings() = shot("app-settings", 1100, 640) { AppSettingsScreen(Settings(), hooks, {}, {}) }
    @Test fun log() = shot("log", 1100, 500) {
        LogScreen(FakeKvm(address = "https://127.0.0.1:1"), {}, listOf("[2026-12-21 18:00:00 kvmd.service] --- kvmd.apps INFO --- Started kvmd 4.246", "[2026-12-21 18:00:03 kvmd-otg.service] --- WARNING --- UDC reattached", "[2026-12-21 18:00:05 kvmd-janus.service] --- ERROR --- STUN server not reachable"))
    }
    @Test fun terminal() = shot("terminal", 900, 420) {
        val m = remember {
            TerminalModel {}.apply {
                resize(100, 20)
                feed("\u001b[1;32m[root@pikvm ~]#\u001b[0m kvmd -m | head -4\r\nkvmd:\r\n    auth:\r\n        \u001b[34menabled\u001b[0m: \u001b[33mtrue\u001b[0m\r\n\u001b[7m reverse \u001b[0m \u001b[4munderlined\u001b[0m \u001b[41;97m on red \u001b[0m ăîșț 日本 ┌──┐\r\n\u001b[1;32m[root@pikvm ~]#\u001b[0m ".toByteArray())
                Thread.sleep(200)
            }
        }
        FullScreen("Terminal on PiKVM", {}) { TerminalView(m, {}, Modifier.weight(1f)) { _, _ -> } }
    }
}
