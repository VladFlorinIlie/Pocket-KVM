package dev.pocketkvm

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.down
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.moveBy
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.up
import dev.pocketkvm.core.HidEvent
import dev.pocketkvm.core.Link
import dev.pocketkvm.core.MouseButton
import dev.pocketkvm.core.TouchMode
import dev.pocketkvm.core.UntrustedCertificateException
import dev.pocketkvm.data.VideoMode
import dev.pocketkvm.session.ViewState
import dev.pocketkvm.ui.Hooks
import dev.pocketkvm.ui.KvmScreen
import dev.pocketkvm.ui.Panel
import dev.pocketkvm.ui.PocketTheme
import dev.pocketkvm.ui.Typing
import kotlinx.coroutines.flow.MutableStateFlow
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/** Touches the real screens and checks what reaches the computer and the PiKVM API. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = android.app.Application::class, qualifiers = "w411dp-h891dp-port-420dpi")
class KvmUiTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val server = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request.target
                return MockResponse(body = """{"ok":true,"result":{}}""")
            }
        }
        start()
    }
    private val view = MutableStateFlow(ViewState())

    @After fun stop() = server.close()

    private fun open(panel: Panel? = null, typing: Typing = Typing.NONE, hooks: Hooks = Hooks(), ports: Int = 0, setup: FakeKvm.() -> Unit = {}): FakeKvm {
        val kvm = FakeKvm(ports, server.url("/").toString()).apply(setup)
        rule.setContent { PocketTheme { KvmScreen(kvm, view, hooks, startPanel = panel, startTyping = typing) { Box(it) } } }
        rule.waitForIdle()
        return kvm
    }

    private fun tag(text: String) = rule.onNodeWithText(text)
    private fun icon(name: String) = rule.onNodeWithContentDescription(name)
    private fun FakeKvm.moves() = sent.filterIsInstance<HidEvent.Move>()

    @Test fun `tapping the picture clicks exactly there`() {
        val kvm = open()
        icon("Remote screen").performTouchInput { down(Offset(width * .25f, height * .5f)); up() }
        rule.waitForIdle()
        val m = kvm.moves().last()
        assertTrue("$m", abs(m.x + 16384) < 150 && abs(m.y) < 300)
        assertEquals(listOf(HidEvent.Button(MouseButton.LEFT, true), HidEvent.Button(MouseButton.LEFT, false)), kvm.sent.filterIsInstance<HidEvent.Button>())
    }

    @Test fun `touchpad moves the pointer without clicking`() {
        val kvm = open()
        icon("Touchpad").performTouchInput { down(center); repeat(10) { moveBy(Offset(10f, 0f)) }; up() }
        rule.waitForIdle()
        assertTrue(kvm.moves().last().x > 0)
        assertTrue(kvm.sent.none { it is HidEvent.Button })
        assertTrue(view.value.pointerX > .5f)
    }

    @Test fun `tap to click can be turned off`() {
        val kvm = open(Panel.INPUT)
        tag("Tap to click").performScrollTo().performClick()
        assertFalse(kvm.settings.value.tapToClick)
    }

    @Test fun `with tap to click off only the buttons click`() {
        val kvm = open { settings.value = settings.value.copy(tapToClick = false) }
        icon("Touchpad").performTouchInput { down(center); up() }
        rule.waitForIdle()
        assertTrue(kvm.sent.none { it is HidEvent.Button })
        icon("Left mouse button").performTouchInput { down(center); up() }
        rule.waitForIdle()
        assertEquals(2, kvm.sent.count { it is HidEvent.Button })
    }

    @Test fun `touchpad sends relative movement when the host mouse is relative`() {
        val kvm = open { state.value = state.value.copy(hid = state.value.hid!!.copy(mouse = state.value.hid!!.mouse.copy(absolute = false))) }
        icon("Touchpad").performTouchInput { down(center); repeat(5) { moveBy(Offset(0f, 20f)) }; up() }
        rule.waitForIdle()
        assertTrue(kvm.moves().isEmpty())
        assertTrue(kvm.sent.filterIsInstance<HidEvent.Relative>().flatMap { it.deltas }.sumOf { it.y } > 0)
    }

    @Test fun `mouse buttons hold while pressed`() {
        val kvm = open()
        icon("Right mouse button").performTouchInput { down(center) }
        assertEquals(HidEvent.Button(MouseButton.RIGHT, true), kvm.sent.last())
        icon("Right mouse button").performTouchInput { up() }
        assertEquals(HidEvent.Button(MouseButton.RIGHT, false), kvm.sent.last())
    }

    @Test fun `scroll strip follows the finger`() {
        val kvm = open()
        icon("Scroll").performTouchInput { down(center); repeat(4) { moveBy(Offset(0f, -60f)) }; up() }
        assertTrue(kvm.sent.filterIsInstance<HidEvent.Wheel>().sumOf { it.delta.y } < 0)
    }

    @Test fun `scroll arrows can be tapped`() {
        val kvm = open()
        icon("Scroll").performTouchInput { down(Offset(width / 2f, height * .2f)); up() }
        icon("Scroll").performTouchInput { down(Offset(width / 2f, height * .8f)); up() }
        rule.waitForIdle()
        assertEquals(listOf(1, -1), kvm.sent.filterIsInstance<HidEvent.Wheel>().map { it.delta.y })
    }

    @Test fun `plain key presses are typed as well`() {
        val got = ArrayList<String>()
        val v = dev.pocketkvm.ui.ImeView(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        v.onText = { got += it }
        v.onKey = { got += "<$it>" }
        for (k in listOf(android.view.KeyEvent.KEYCODE_H, android.view.KeyEvent.KEYCODE_ENTER, android.view.KeyEvent.KEYCODE_DEL, android.view.KeyEvent.KEYCODE_F5)) {
            v.onKeyDown(k, android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, k))
        }
        assertEquals(listOf("h", "<Enter>", "<Backspace>", "<F5>"), got)
    }

    private val pictureHeight get() = icon("Remote screen").fetchSemanticsNode().size.height

    @Test @Config(qualifiers = LANDSCAPE)
    fun `landscape keyboard lies over the picture without shrinking it`() {
        val kvm = open()
        val before = pictureHeight
        icon("Keyboard").performClick()
        rule.waitForIdle()
        assertEquals(before, pictureHeight)
        icon("A").performTouchInput { down(center); up() }
        rule.waitForIdle()
        assertEquals(listOf(HidEvent.Key("KeyA", true), HidEvent.Key("KeyA", false)), kvm.sent)
        icon("See-through: 40%").performClick()
        assertEquals(70, kvm.settings.value.keyboardOpacity)
        icon("Close keyboard").performClick()
        icon("A").assertDoesNotExist()
    }

    @Test @Config(qualifiers = LANDSCAPE)
    fun `floating keyboard moves and stays where it was put`() {
        val kvm = open(typing = Typing.PC)
        icon("Floating keyboard").performClick()
        rule.waitForIdle()
        val before = icon("A").fetchSemanticsNode().boundsInRoot
        icon("Move keyboard").performTouchInput { down(center); repeat(10) { moveBy(Offset(-20f, -30f)) }; up() }
        rule.waitForIdle()
        val after = icon("A").fetchSemanticsNode().boundsInRoot
        assertTrue("$before $after", after.left < before.left - 50 && after.top < before.top - 50)
        assertTrue(kvm.settings.value.run { keyboardX < .5f && keyboardY < 1f })
        assertTrue("moving it must not touch the computer", kvm.sent.isEmpty())
        val width = after.width
        icon("Resize keyboard").performTouchInput { down(center); repeat(10) { moveBy(Offset(-20f, 0f)) }; up() }
        rule.waitForIdle()
        assertTrue(icon("A").fetchSemanticsNode().boundsInRoot.width > width)
        icon("F-keys and more").performClick()
        icon("F11").performTouchInput { down(center); up() }
        rule.waitForIdle()
        assertEquals(listOf(HidEvent.Key("F11", true), HidEvent.Key("F11", false)), kvm.sent)
    }

    @Test @Config(qualifiers = LANDSCAPE)
    fun `keyboard can stay below the picture`() {
        open { settings.value = settings.value.copy(landscapeKeyboard = dev.pocketkvm.data.LandscapeKeyboard.BELOW) }
        val before = pictureHeight
        icon("Keyboard").performClick()
        rule.waitForIdle()
        assertTrue(pictureHeight < before)
    }

    @Test fun `sticky ctrl applies to the next key only`() {
        val kvm = open(typing = Typing.PC)
        icon("Ctrl").performClick()
        icon("C").performClick()
        icon("A").performClick()
        assertEquals("ControlLeft+ KeyC+ KeyC- ControlLeft- KeyA+ KeyA-", kvm.sent.filterIsInstance<HidEvent.Key>().joinToString(" ") { it.code + if (it.down) "+" else "-" })
    }

    @Test fun `power asks first and does nothing on cancel`() {
        val kvm = open(Panel.POWER)
        tag("Hold power to force off").performClick()
        tag("Cancel").performClick()
        assertTrue(kvm.calls.isEmpty())
        tag("Hold power to force off").performClick()
        tag("Force off").performClick()
        assertEquals(listOf("atx power_long"), kvm.calls)
    }

    @Test fun `power without asking when that is turned off`() {
        val kvm = open(Panel.POWER) { settings.value = settings.value.copy(askPower = false) }
        rule.onNodeWithText("Reset").performClick()
        assertEquals(listOf("atx reset"), kvm.calls)
    }

    @Test fun `drive talks to the right endpoints`() {
        open(Panel.DRIVE)
        tag("Plug into the computer").performClick()
        tag("USB stick").performClick()
        tag("memtest86-usb.img").performScrollTo().performClick()
        val cable = "/api/gpio/switch?channel=__v3_usb_breaker__"
        assertEquals(listOf("/api/msd/set_connected?connected=1", "$cable&state=0", "$cable&state=1", "/api/msd/set_params?cdrom=0", "/api/msd/set_params?image=memtest86-usb.img"), requests.toList())
    }

    private fun FakeKvm.withDriveSwitch(on: Boolean) {
        val g = state.value.gpio!!
        val outputs = g.state.outputs + (dev.pocketkvm.core.KvmClient.DRIVE_SWITCH to dev.pocketkvm.core.GpioChannel(online = true, state = on))
        state.value = state.value.copy(gpio = g.copy(state = g.state.copy(outputs = outputs)), msd = state.value.msd!!.copy(online = on))
    }

    @Test fun `the drive can be stopped`() {
        open(Panel.DRIVE) { withDriveSwitch(true) }
        tag("Stop the drive").performScrollTo().performClick()
        assertEquals(listOf("/api/gpio/switch?channel=mass_storage.usb0&state=0"), requests.toList())
    }

    private fun row(title: String) = rule.onNode(androidx.compose.ui.test.hasText(title) and androidx.compose.ui.test.hasText("slot", substring = true))

    @Test fun `the USB menu is there once PiKVM can do it`() {
        val kvm = open(Panel.MENU)
        tag("USB port").assertDoesNotExist()
        kvm.withFolderSwitch()
        rule.waitForIdle()
        tag("USB port").performScrollTo().performClick()
        tag("7 of 9 slots in use").assertExists()
    }

    @Test fun `it shows what everything takes and turns it on and off, but shares no folder`() {
        val kvm = open(Panel.USB)
        rule.onNodeWithText("1 slot, for games and BIOS screens").assertExists()
        row("Shared folder").assertDoesNotExist()
        row("Camera").performScrollTo().performClick()
        assertEquals(listOf("uvc.usb0 false"), kvm.calls)
        rule.onNodeWithText("2 slots, off. Has its own menu").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Images on PiKVM").assertExists()
        assertEquals("a way there, not a switch", listOf("uvc.usb0 false"), kvm.calls)
    }

    @Test fun `a folder shared from a computer counts, and can be turned off`() {
        val kvm = open(Panel.USB) { port = usbPort(folder = true) }
        tag("9 of 9 slots in use").assertExists()
        rule.onNodeWithText("1 slot, 1 is missing").assertExists()
        rule.onNodeWithText("2 slots, off. Has its own menu").assertExists()
        row("Shared folder").performScrollTo().performClick()
        assertEquals(listOf("ffs.usb0 false"), kvm.calls)
    }

    @Test fun `the drive leads there when there is no room`() {
        open(Panel.DRIVE) { withDriveSwitch(false); port = usbPort(folder = true); withFolderSwitch() }
        rule.onNodeWithText("Virtual drive needs 2 slots", substring = true).assertExists()
        tag("Start the drive").assertIsNotEnabled()
        tag("Open USB port").performClick()
        rule.waitForIdle()
        tag("9 of 9 slots in use").assertExists()
    }

    @Test fun `what is turned off there is not offered elsewhere`() {
        val kvm = open(Panel.SOUND)
        val g = kvm.state.value.gpio!!
        kvm.state.value = kvm.state.value.copy(gpio = g.copy(state = g.state.copy(outputs = g.state.outputs + listOf("uac2.usb0", "uvc.usb0", "hid.usb2").associateWith { dev.pocketkvm.core.GpioChannel(online = true) })))
        rule.waitForIdle()
        rule.onNodeWithText("PiKVM's microphone is turned off", substring = true).assertExists()
        rule.onNodeWithText("PiKVM's camera is turned off", substring = true).assertExists()
        tag("Send my microphone").assertIsNotEnabled()
    }

    @Test fun `without the add-on it says so`() {
        open(Panel.USB) { port = null }
        rule.onNodeWithText("This PiKVM doesn't have the add-on", substring = true).assertExists()
    }

    @Test fun `and started again`() {
        open(Panel.DRIVE) { withDriveSwitch(false) }
        tag("Start the drive").performScrollTo().performClick()
        assertEquals(listOf("/mtp-api/state", "/api/gpio/switch?channel=mass_storage.usb0&state=1&wait=1"), requests.toList())
        rule.onNodeWithText("Images on PiKVM").assertDoesNotExist()
    }

    @Test fun `a PiKVM without H264 has no sound, and nothing to switch to`() {
        open(Panel.SOUND) { state.value = state.value.copy(streamer = state.value.streamer!!.run { copy(features = features.copy(h264 = false)) }) }
        rule.onNodeWithText("This PiKVM has no H.264", substring = true).assertExists()
        tag("Switch to WebRTC").assertDoesNotExist()
        tag("Play sound").assertDoesNotExist()
    }

    @Test fun `power has one place for its question, also with a PiKVM Switch`() {
        open(Panel.POWER, ports = 4)
        tag("Send Wake-on-LAN").assertExists()
        tag("Ask before pressing").assertDoesNotExist()
        rule.onNodeWithText("PiKVM has no power wiring", substring = true).assertDoesNotExist()
    }

    @Test fun `without PiKVM's switch the drive can't be stopped`() {
        open(Panel.DRIVE)
        tag("Stop the drive").assertDoesNotExist()
    }

    @Test fun `image can't be changed while plugged in`() {
        open(Panel.DRIVE) { state.value = state.value.copy(msd = state.value.msd!!.copy(drive = state.value.msd!!.drive.copy(connected = true))) }
        tag("Unplug").assertExists()
        rule.onNodeWithText("memtest86-usb.img").performScrollTo().assertIsNotEnabled()
    }

    @Test fun `deleting an image needs a yes`() {
        open(Panel.DRIVE)
        tag("Delete").performScrollTo().performClick()
        assertTrue(requests.isEmpty())
        rule.onAllNodes(androidx.compose.ui.test.hasText("Delete"))[1].performClick()
        assertEquals("/api/msd/remove?image=debian-13.2.0-amd64-netinst.iso", requests.single())
    }

    @Test fun `the desktop app's exchange isn't deleted by accident`() {
        open(Panel.DRIVE) {
            val m = state.value.msd!!
            val stick = m.storage.images.values.first().copy(name = "memory/Pocket KVM exchange.img", inStorage = true, removable = true)
            state.value = state.value.copy(msd = m.copy(drive = m.drive.copy(image = stick), storage = m.storage.copy(images = m.storage.images + (stick.name to stick))))
        }
        tag("Delete").performScrollTo().performClick()
        rule.onNodeWithText("weren't taken back", substring = true).assertExists()
        assertTrue(requests.isEmpty())
    }

    @Test fun `typing text confirms and sends`() {
        val kvm = open(Panel.TEXT)
        rule.onNodeWithText("Text to type").performTextInput("sudo reboot")
        tag("Type it").performClick()
        tag("Type 11 characters?").assertExists()
        tag("Type").performClick()
        assertEquals(listOf("paste sudo reboot"), kvm.calls)
    }

    @Test fun `gpio button marked for confirmation asks`() {
        val kvm = open(Panel.GPIO)
        tag("Open").performClick()
        assertTrue(kvm.calls.isEmpty())
        tag("Yes").performClick()
        assertEquals(listOf("pulse door"), kvm.calls)
    }

    @Test fun `switching ports warns when the drive is in use`() {
        open(Panel.SWITCH, ports = 4) { state.value = state.value.copy(msd = state.value.msd!!.copy(drive = state.value.msd!!.drive.copy(connected = true))) }
        tag("Laptop").performClick()
        assertTrue(requests.isEmpty())
        rule.onAllNodes(androidx.compose.ui.test.hasText("Switch")).let { it[it.fetchSemanticsNodes().lastIndex].performClick() }
        assertEquals("/api/switch/set_active?port=1", requests.single())
    }

    @Test fun `video settings reach the streamer`() {
        val kvm = open(Panel.VIDEO)
        tag("Direct H.264").performClick()
        assertEquals(VideoMode.DIRECT, kvm.settings.value.videoMode)
        tag("90°").performScrollTo().performClick()
        assertEquals(90, kvm.settings.value.orientation)
    }

    @Test fun `mute stops input from the pad`() {
        val kvm = open(Panel.INPUT)
        tag("Don't send any input").performClick()
        tag("Don't send any input").assertIsOn()
        icon("Remote screen").performTouchInput { down(center); up() }
        rule.waitForIdle()
        assertTrue(kvm.sent.isEmpty())
    }

    @Test fun `menu shows state and hides what the device lacks`() {
        open(Panel.MENU) { state.value = state.value.copy(gpio = null, atx = null, info = state.value.info.copy(extras = null)) }
        tag("debian-13.2.0-amd64-netinst.iso, not plugged in").assertExists()
        tag("Power").assertDoesNotExist()
        tag("Terminal").assertDoesNotExist()
        tag("Switch").assertDoesNotExist()
    }

    @Test fun `unknown certificate - nothing is trusted until the button is pressed`() {
        var trusted: String? = null
        open(hooks = Hooks(trust = { trusted = it })) { link.value = Link.NeedsTrust(UntrustedCertificateException("AA:BB", "CN=x", changed = true)) }
        tag("This PiKVM's certificate has changed").assertExists()
        assertEquals(null, trusted)
        tag("Trust the new one").performClick()
        assertEquals("AA:BB", trusted)
    }

    private class FakeLock(var problem: String? = null, var answer: Boolean = true) : dev.pocketkvm.ui.LockAccess {
        val asked = ArrayList<String>()
        override fun problem() = problem
        override fun confirm(title: String, onResult: (Boolean) -> Unit) { asked += title; onResult(answer) }
    }

    @Test fun `fingerprint lock is confirmed both ways`() {
        val lock = FakeLock(answer = false)
        val kvm = open(Panel.APP, hooks = Hooks(lock = lock))
        tag("Fingerprint lock").performClick()
        assertFalse("a refused finger must not turn it on", kvm.settings.value.lock)
        lock.answer = true
        tag("Fingerprint lock").performClick()
        assertTrue(kvm.settings.value.lock)
        lock.answer = false
        tag("Fingerprint lock").performClick()
        assertTrue("nor off", kvm.settings.value.lock)
        assertEquals(listOf("Turn on the lock", "Turn on the lock", "Turn off the lock"), lock.asked)
    }

    @Test fun `fingerprint lock needs a screen lock on the device`() {
        val kvm = open(Panel.APP, hooks = Hooks(lock = FakeLock(problem = "Set up a screen lock in Android's settings first.")))
        tag("Fingerprint lock").performClick()
        tag("Set up a screen lock in Android's settings first.").assertExists()
        assertFalse(kvm.settings.value.lock)
    }

    @Test fun `lock screen opens only for the right finger`() {
        val lock = FakeLock(answer = false)
        var open = 0
        rule.setContent { PocketTheme { dev.pocketkvm.ui.LockScreen(lock) { open++ } } }
        rule.waitForIdle()
        assertEquals("asks by itself", 1, lock.asked.size)
        assertEquals(0, open)
        lock.answer = true
        tag("Unlock").performClick()
        assertEquals(1, open)
    }

    @Test fun `two-factor code`() {
        val kvm = open { link.value = Link.NeedsLogin(twoFactor = true) }
        tag("Sign in").assertIsNotEnabled()
        rule.onNodeWithText("Code").performTextInput("123 456")
        tag("Sign in").performClick()
        assertEquals(listOf("signIn 123456"), kvm.calls)
    }

    @Test @Config(qualifiers = "w891dp-h411dp-land-420dpi")
    fun `sideways, the picture is a touchpad until switched to direct`() {
        val kvm = open()
        icon("Remote screen").performTouchInput { down(Offset(width * .1f, height * .1f)); up() }
        rule.waitForIdle()
        assertTrue("a touchpad tap clicks without moving", kvm.moves().isEmpty())
        icon("Touchpad mode, tap for direct touch").performClick()
        assertEquals(TouchMode.DIRECT, kvm.settings.value.touchMode)
        icon("Remote screen").performTouchInput { down(Offset(width * .5f, height * .5f)); up() }
        rule.waitForIdle()
        assertFalse(kvm.moves().isEmpty())
    }

    @Test fun `text marking maps to picture pixels`() {
        val kvm = open(Panel.TEXT)
        tag("Select an area").performScrollTo().performClick()
        icon("Drag over the text to copy").performTouchInput { down(Offset(width * .25f, height * .25f)); moveBy(Offset(width * .1f, height * .1f)); moveBy(Offset(width * .4f, height * .4f)); up() }
        tag("Copy text").performClick()
        val (l, t, r, b) = kvm.calls.single().removePrefix("ocr ").split(",").map(String::toInt)
        assertTrue("$l $t $r $b", abs(l - 320) < 4 && abs(t - 180) < 4 && abs(r - 960) < 4 && abs(b - 540) < 4)
    }
}

private const val LANDSCAPE = "w891dp-h411dp-land-420dpi"
