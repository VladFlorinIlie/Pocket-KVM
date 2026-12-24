package dev.pocketkvm

import android.graphics.BitmapFactory
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import dev.pocketkvm.data.LandscapeKeyboard
import dev.pocketkvm.core.CameraRequest
import dev.pocketkvm.core.Link
import dev.pocketkvm.core.Resolution
import dev.pocketkvm.core.UntrustedCertificateException
import dev.pocketkvm.data.Device
import dev.pocketkvm.session.LastCall
import dev.pocketkvm.session.Transfer
import dev.pocketkvm.session.ViewState
import dev.pocketkvm.ui.DevicesScreen
import dev.pocketkvm.ui.EditDeviceScreen
import dev.pocketkvm.ui.Hooks
import dev.pocketkvm.ui.KvmScreen
import dev.pocketkvm.ui.Panel
import dev.pocketkvm.ui.PocketTheme
import dev.pocketkvm.ui.Typing
import dev.pocketkvm.ui.panels.LogScreen
import dev.pocketkvm.ui.panels.TerminalModel
import dev.pocketkvm.ui.panels.TerminalView
import dev.pocketkvm.ui.panels.FullScreen
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val PHONE = "w411dp-h891dp-port-420dpi"
private const val PHONE_WIDE = "w891dp-h411dp-land-420dpi"
/** The same phone with the size of buttons and text set to 150 and 70 percent. */
private const val PHONE_BIG = "w274dp-h594dp-port-630dpi"
private const val PHONE_BIG_WIDE = "w594dp-h274dp-land-630dpi"
private const val PHONE_TINY = "w587dp-h1272dp-port-294dpi"
private const val TABLET = "w1280dp-h800dp-land-240dpi"
private const val TABLET_TALL = "w800dp-h1280dp-port-240dpi"

private val desktop by lazy {
    BitmapFactory.decodeStream(FakeKvm::class.java.classLoader!!.getResourceAsStream("desktop.jpg")).asImageBitmap()
}

/** Pictures of the real screens. `./gradlew :android:recordRoborazziDebug` renews them, `verifyRoborazziDebug` compares. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = android.app.Application::class)
class ScreenshotTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun shot(name: String, size: String = PHONE, content: @Composable () -> Unit) {
        RuntimeEnvironment.setQualifiers(size)
        rule.activityRule.scenario.recreate()
        rule.mainClock.autoAdvance = false
        rule.activityRule.scenario.onActivity { a -> a.setContent { PocketTheme { Surface { content() } } } }
        // Progress circles never settle, so step the clock by hand and let posted work run in between
        repeat(6) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); rule.mainClock.advanceTimeBy(300) }
        rule.onRoot().captureRoboImage("screenshots/$name.png")
    }

    private fun session(name: String, size: String = PHONE, panel: Panel? = null, typing: Typing = Typing.NONE, kvm: FakeKvm = FakeKvm(), view: ViewState = ViewState(pointerX = .42f, pointerY = .5f)) =
        shot(name, size) {
            KvmScreen(kvm, remember { MutableStateFlow(view) }, Hooks(), startPanel = panel, startTyping = typing, selfView = { Box(it.background(androidx.compose.ui.graphics.Color(0xFF3A5068))) }) { m ->
                Image(desktop, null, m, contentScale = ContentScale.FillBounds)
            }
        }

    @Test fun phone() = session("phone")
    @Test fun bigButtons() = session("size-150", PHONE_BIG)
    @Test fun bigMenu() = session("size-150-menu", PHONE_BIG, panel = Panel.MENU)
    @Test fun bigSettings() = session("size-150-settings", PHONE_BIG, panel = Panel.APP)
    @Test fun bigTyping() = session("size-150-typing", PHONE_BIG, typing = Typing.PC)
    @Test fun bigWide() = session("size-150-wide", PHONE_BIG_WIDE)
    @Test fun bigWideTyping() = session("size-150-wide-typing", PHONE_BIG_WIDE, typing = Typing.PC)
    @Test fun bigWideMenu() = session("size-150-wide-menu", PHONE_BIG_WIDE, panel = Panel.MENU)
    @Test fun tinyButtons() = session("size-70", PHONE_TINY)
    @Test fun tinyTyping() = session("size-70-typing", PHONE_TINY, typing = Typing.PC)
    @Test fun phoneTyping() = session("phone-typing", typing = Typing.PHONE)
    @Test fun phonePcKeyboard() = session("phone-pc-keyboard", typing = Typing.PC)
    @Test fun phoneMenu() = session("phone-menu", panel = Panel.MENU, kvm = FakeKvm(4))
    @Test fun phoneShortcuts() = session("phone-shortcuts", panel = Panel.SHORTCUTS)
    @Test fun phoneText() = session("phone-text", panel = Panel.TEXT)
    @Test fun phonePower() = session("phone-power", panel = Panel.POWER)
    @Test fun phoneDrive() = session("phone-drive", panel = Panel.DRIVE)
    @Test fun phoneUsb() = session("phone-usb", panel = Panel.USB)
    @Test fun phoneUpload() = session("phone-upload", panel = Panel.DRIVE, kvm = FakeKvm().apply { transfer.value = Transfer("Upload", "ubuntu-26.04-desktop-amd64.iso", 2_100_000_000, 6_300_000_000) })
    @Test fun phoneGpio() = session("phone-gpio", panel = Panel.GPIO)
    @Test fun phoneSwitch() = session("phone-switch", panel = Panel.SWITCH, kvm = FakeKvm(4))
    @Test fun phoneMacros() = session("phone-macros", panel = Panel.MACROS)
    @Test fun phoneVideo() = session("phone-video", panel = Panel.VIDEO)
    @Test fun phoneInput() = session("phone-input", panel = Panel.INPUT)
    @Test fun phoneAbout() = session("phone-about", panel = Panel.ABOUT)
    @Test fun phoneCall() = session("phone-call", panel = Panel.SOUND, kvm = onCall())
    @Test fun phoneLastCall() = session("phone-last-call", kvm = FakeKvm().apply { lastCall.value = LastCall(mic = true, camera = true) })
    @Test fun phoneTrust() = session("phone-trust", kvm = FakeKvm().apply { link.value = Link.NeedsTrust(UntrustedCertificateException((1..32).joinToString(":") { "%02X".format(it * 7 % 256) }, "CN=localhost", false)) })
    @Test fun phoneTwoFactor() = session("phone-2fa", kvm = FakeKvm().apply { link.value = Link.NeedsLogin(twoFactor = true) })
    @Test fun phoneReconnecting() = session("phone-reconnecting", kvm = FakeKvm().apply { link.value = Link.Retrying("PiKVM stopped responding"); media.value = media.value.copy(live = false) })
    @Test fun phoneNoSignal() = session("phone-no-signal", kvm = FakeKvm().apply { state.value = state.value.copy(streamer = state.value.streamer!!.copy(streamer = dev.pocketkvm.core.StreamerInfo())) })

    @Test fun wide() = session("wide", PHONE_WIDE)
    @Test fun wideMenu() = session("wide-menu", PHONE_WIDE, Panel.MENU)
    @Test fun wideKeyboard() = session("wide-pc-keyboard", PHONE_WIDE, typing = Typing.PC, kvm = keyboard(LandscapeKeyboard.BELOW))
    @Test fun wideSeeThrough() = session("wide-see-through", PHONE_WIDE, typing = Typing.PC)
    @Test fun wideFloating() = session("wide-floating", PHONE_WIDE, typing = Typing.PC, kvm = keyboard(LandscapeKeyboard.FLOATING))
    private fun keyboard(k: LandscapeKeyboard) = FakeKvm().apply { settings.value = settings.value.copy(landscapeKeyboard = k) }
    @Test fun wideTyping() = session("wide-typing", PHONE_WIDE, typing = Typing.PHONE)

    @Test fun tablet() = session("tablet", TABLET)
    @Test fun tabletDrive() = session("tablet-drive", TABLET, Panel.DRIVE)
    @Test fun tabletKeyboard() = session("tablet-keyboard", TABLET, typing = Typing.PC, kvm = onCall())
    @Test fun tabletTall() = session("tablet-tall-menu", TABLET_TALL, Panel.MENU)

    private fun onCall() = FakeKvm().apply {
        settings.value = settings.value.copy(mic = true, camera = true)
        media.value = media.value.copy(micLive = true, cameraLive = true, micLevel = .2f, soundLevel = .1f, cameraRequest = CameraRequest(Resolution(1280, 720), 30))
    }

    private val devices = listOf(Device(name = "Workstation", address = "https://pikvm.local/"), Device(name = "", address = "https://100.84.12.7/"))

    @Test fun devices() = shot("devices") { DevicesScreen(devices, {}, {}, {}) }
    @Test fun devicesEmpty() = shot("devices-empty") { DevicesScreen(emptyList(), {}, {}, {}) }
    @Test fun devicesTablet() = shot("devices-tablet", TABLET) { DevicesScreen(devices, {}, {}, {}) }
    @Test fun lockScreen() = shot("lock") { dev.pocketkvm.ui.LockScreen(object : dev.pocketkvm.ui.LockAccess by dev.pocketkvm.ui.LockAccess.None { override fun problem(): String? = null }) {} }
    @Test fun appSettings() = session("phone-app-settings", panel = Panel.APP, kvm = FakeKvm().apply { settings.value = settings.value.copy(lock = true) })
    @Test fun editDevice() = shot("device-edit") { EditDeviceScreen(devices[0].copy(password = "x"), { _, _ -> }, {}, {}) }
    @Test fun log() = shot("log") {
        LogScreen(FakeKvm(address = "https://127.0.0.1:1"), {}, listOf("[2026-12-21 18:00:00 kvmd.service] --- kvmd.apps INFO --- Started kvmd 4.246", "[2026-12-21 18:00:03 kvmd-otg.service] --- WARNING --- UDC reattached", "[2026-12-21 18:00:05 kvmd-janus.service] --- ERROR --- STUN server not reachable"))
    }
    @Test fun terminal() = shot("terminal") {
        val m = remember {
            TerminalModel({}, {}).apply {
                resize(48, 40)
                feed("\u001b[1;32m[root@pikvm ~]#\u001b[0m kvmd -m | head -4\r\nkvmd:\r\n    auth:\r\n        \u001b[34menabled\u001b[0m: \u001b[33mtrue\u001b[0m\r\n\u001b[7m reverse \u001b[0m \u001b[4munderlined\u001b[0m \u001b[41;97m on red \u001b[0m ăîșț 日本\r\n\u001b[1;32m[root@pikvm ~]#\u001b[0m ".toByteArray())
            }
        }
        FullScreen("Terminal on PiKVM", {}) { TerminalView(m, Modifier.weight(1f), { _, _ -> }, {}) }
    }
}
