package dev.pocketkvm

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.MouseButton as Btn
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import dev.pocketkvm.core.HidEvent
import dev.pocketkvm.core.Link
import dev.pocketkvm.core.MouseButton
import dev.pocketkvm.core.UntrustedCertificateException
import dev.pocketkvm.data.Device
import dev.pocketkvm.data.KeyboardPlace
import dev.pocketkvm.data.MuteHotkey
import dev.pocketkvm.data.OnClose
import dev.pocketkvm.data.SystemKeys
import dev.pocketkvm.data.VideoMode
import dev.pocketkvm.session.ViewState
import dev.pocketkvm.system.AppAction
import dev.pocketkvm.system.Clip
import dev.pocketkvm.ui.AppHooks
import dev.pocketkvm.ui.Ask
import dev.pocketkvm.ui.EditDeviceScreen
import dev.pocketkvm.ui.FilePicker
import dev.pocketkvm.ui.Hooks
import dev.pocketkvm.ui.KvmScreen
import dev.pocketkvm.ui.LocalFiles
import dev.pocketkvm.ui.MiniScreen
import dev.pocketkvm.ui.Panel
import dev.pocketkvm.ui.PocketTheme
import dev.pocketkvm.ui.Question
import dev.pocketkvm.ui.TextFocus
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
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs

/** Uses the real screens with a mouse and checks what reaches the computer and the PiKVM API. */
@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
class KvmUiTest {
    @get:Rule val rule = createComposeRule()
    private val requests = CopyOnWriteArrayList<String>()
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
    private val notes = File.createTempFile("notes", ".txt").apply { writeText("hello"); deleteOnExit() }
    init { dev.pocketkvm.data.Here.windows = true }
    private val files = object : FilePicker {
        override fun open(title: String, then: (File) -> Unit) = then(File("/tmp/my.iso"))
        override fun openSeveral(title: String, then: (List<File>) -> Unit) = then(listOf(notes))
        override fun save(title: String, name: String, then: (File) -> Unit) = then(File("/tmp/$name"))
    }

    @After fun stop() = server.close()

    private fun open(
        panel: Panel? = null, keyboard: Boolean = false, hooks: Hooks = Hooks(), ports: Int = 0, full: Boolean = false, grabbed: Boolean = false, setup: FakeKvm.() -> Unit = {},
    ): FakeKvm {
        val kvm = FakeKvm(ports, server.url("/").toString()).apply(setup)
        rule.setContent {
            CompositionLocalProvider(LocalFiles provides files) {
                Box(Modifier.requiredSize(1000.dp, 760.dp)) { PocketTheme(kvm.settings.collectAsState().value.interfaceSize) { KvmScreen(kvm, view, hooks, full, grabbed, startPanel = panel, startKeyboard = keyboard) { Box(it) } } }
            }
        }
        rule.waitForIdle()
        return kvm
    }

    private fun tag(text: String) = rule.onNodeWithText(text)
    private fun icon(name: String) = rule.onNodeWithContentDescription(name)
    private val screen get() = icon("Remote screen")
    private fun FakeKvm.moves() = sent.filterIsInstance<HidEvent.Move>()
    private fun FakeKvm.keys() = sent.filterIsInstance<HidEvent.Key>().joinToString(" ") { it.code + if (it.down) "+" else "-" }
    private fun relative(kvm: FakeKvm) { kvm.state.value = kvm.state.value.run { copy(hid = hid!!.copy(mouse = hid!!.mouse.copy(absolute = false))) } }

    // ---- Size of buttons and text --------------------------------------------------------------------------------

    @Test fun `picking a size changes everything at once, menus included`() {
        val kvm = open(Panel.APP)
        fun height(text: String): Float { rule.waitForIdle(); return tag(text).fetchSemanticsNode().size.height.toFloat() }
        fun pick(from: String, to: String): Float {
            tag(from).performClick()
            return height("125%").also { tag(to).performClick() }
        }
        val title = height("App settings")
        val menu = pick("100%", "150%")
        assertEquals(1.5f, height("App settings") / title, .06f)
        assertEquals(150, kvm.settings.value.interfaceSize)
        assertEquals("the menu too", 1.5f, pick("150%", "100%") / menu, .06f)
        assertEquals(title, height("App settings"), 1f)
    }

    @Test fun `questions get bigger too`() {
        var size by mutableStateOf(100)
        rule.setContent { PocketTheme(size) { Ask(Question("Power off?", "It stops at once.", "Power off") {}) {} } }
        val before = tag("Power off?").fetchSemanticsNode().size.height
        size = 200
        rule.waitForIdle()
        assertEquals(2f, tag("Power off?").fetchSemanticsNode().size.height / before.toFloat(), .06f)
    }

    @Test fun `clicks land exactly there with big and small buttons`() {
        val kvm = open()
        for (size in listOf(200, 80)) {
            kvm.configure { it.copy(interfaceSize = size) }
            rule.waitForIdle()
            screen.performMouseInput { moveTo(Offset(width * .75f, height * .5f)); click() }
            rule.waitForIdle()
            screen.performMouseInput { moveTo(Offset(width * .75f, height * .5f)); press(); release() }
            rule.waitForIdle()
            val m = kvm.moves().last()
            assertTrue("$size: $m", abs(m.x - 16384) < 200 && abs(m.y) < 300)
        }
    }

    // ---- Mouse ---------------------------------------------------------------------------------------------------

    @Test fun `clicking the picture clicks exactly there`() {
        val kvm = open()
        screen.performMouseInput { moveTo(Offset(width * .25f, height * .5f)); click() }
        rule.waitForIdle()
        screen.performMouseInput { moveTo(Offset(width * .25f, height * .5f)); press(); release() }
        rule.waitForIdle()
        val m = kvm.moves().last()
        assertTrue("$m", abs(m.x + 16384) < 200 && abs(m.y) < 300)
        assertEquals(listOf(HidEvent.Button(MouseButton.LEFT, true), HidEvent.Button(MouseButton.LEFT, false)), kvm.sent.filterIsInstance<HidEvent.Button>().takeLast(2))
    }

    @Test fun `right button, dragging and wheel`() {
        val kvm = open()
        screen.performMouseInput { moveTo(center); press(Btn.Secondary); moveBy(Offset(50f, 0f)) }
        assertEquals(HidEvent.Button(MouseButton.RIGHT, true), kvm.sent.last { it is HidEvent.Button })
        screen.performMouseInput { release(Btn.Secondary) }
        assertEquals(HidEvent.Button(MouseButton.RIGHT, false), kvm.sent.last { it is HidEvent.Button })
        screen.performMouseInput { scroll(1f) }
        assertEquals("wheel down", -1, kvm.sent.filterIsInstance<HidEvent.Wheel>().single().delta.y)
    }

    @Test fun `a relative mouse is grabbed by the first click, which isn't passed on`() {
        var grabs = 0
        val kvm = open(hooks = Hooks(grabMouse = { grabs++ })) { relative(this) }
        screen.performMouseInput { moveTo(center); press(); release() }
        rule.waitForIdle()
        assertEquals(1, grabs)
        assertTrue(kvm.sent.isEmpty())
    }

    @Test fun `the click that grabs the mouse stays here, however long it takes`() {
        var on by androidx.compose.runtime.mutableStateOf(false)
        val kvm = FakeKvm(0, server.url("/").toString()).apply(::relative)
        rule.setContent {
            CompositionLocalProvider(LocalFiles provides files) {
                PocketTheme { Box(Modifier.requiredSize(1000.dp, 760.dp)) { KvmScreen(kvm, view, Hooks(grabMouse = { on = true }), grabbed = on) { Box(it) } } }
            }
        }
        repeat(2) {
            rule.onRoot().performMouseInput { moveTo(Offset(300f, 300f)); press() }
            rule.waitForIdle()
            assertTrue(on)
            rule.onRoot().performMouseInput { moveBy(Offset(3f, 1f)); moveBy(Offset(-2f, 0f)) }
            rule.waitForIdle()
            rule.onRoot().performMouseInput { release(); moveBy(Offset(1f, 1f)) }
            rule.waitForIdle()
            assertEquals(emptyList<HidEvent>(), kvm.sent)
            rule.onRoot().performMouseInput { press(); release() }
            assertEquals(listOf(HidEvent.Button(MouseButton.LEFT, true), HidEvent.Button(MouseButton.LEFT, false)), kvm.sent)
            kvm.sent.clear()
            on = false
            rule.waitForIdle()
        }
    }

    @Test fun `once grabbed, buttons are passed on`() {
        val kvm = open(grabbed = true) { relative(this) }
        screen.performMouseInput { moveTo(center); press(); release() }
        rule.waitForIdle()
        assertEquals(2, kvm.sent.count { it is HidEvent.Button })
        assertTrue(kvm.moves().isEmpty())
    }

    @Test fun `not sending input means nothing is sent`() {
        val kvm = open(Panel.INPUT)
        tag("Don't send any input").performClick()
        tag("Don't send any input").assertIsOn()
        screen.performMouseInput { moveTo(center); press(); release() }
        rule.waitForIdle()
        assertTrue(kvm.sent.isEmpty())
    }

    @Test fun `zoom maps clicks to the enlarged picture`() {
        val kvm = open(Panel.VIDEO)
        tag("2×").performClick()
        rule.waitForIdle()
        assertEquals(2f, view.value.viewport.scale, .01f)
        screen.performMouseInput { moveTo(center) }
        rule.waitForIdle()
        assertTrue(abs(kvm.moves().last().x) < 400)
        tag("Fit").performClick()
        assertFalse(view.value.viewport.zoomed)
    }

    // ---- Keyboard --------------------------------------------------------------------------------------------------

    @Test fun `on-screen keys, and ctrl for the next key only`() {
        val kvm = open(keyboard = true)
        icon("Ctrl").performClick()
        icon("C").performClick()
        icon("A").performClick()
        assertEquals("ControlLeft+ KeyC+ KeyC- ControlLeft- KeyA+ KeyA-", kvm.keys())
    }

    @Test fun `keyboard below makes room, over the picture it doesn't`() {
        val kvm = open()
        fun height() = screen.fetchSemanticsNode().size.height
        val before = height()
        icon("Keyboard").performClick()
        rule.waitForIdle()
        assertTrue(height() < before)
        icon("Floating keyboard").performClick()
        rule.waitForIdle()
        assertEquals(KeyboardPlace.FLOATING, kvm.settings.value.keyboardPlace)
        assertEquals(before, height())
        val a = icon("A").fetchSemanticsNode().boundsInRoot
        icon("Move keyboard").performMouseInput { moveTo(center); press(); repeat(10) { moveBy(Offset(-10f, -15f)) }; release() }
        rule.waitForIdle()
        val b = icon("A").fetchSemanticsNode().boundsInRoot
        assertTrue("$a $b", b.left < a.left - 40 && b.top < a.top - 40)
        assertTrue("moving it must not touch the computer", kvm.sent.none { it is HidEvent.Button || it is HidEvent.Key })
    }

    @Test fun `questions and text fields keep the keyboard here`() {
        open(Panel.TEXT)
        assertFalse(TextFocus.keysStayHere)
        rule.onNodeWithText("Text to type").performTextInput("x")
        assertTrue(TextFocus.keysStayHere)
        screen.performMouseInput { moveTo(center); press(); release() }
        rule.waitForIdle()
        assertFalse("a click on the picture gives it back", TextFocus.keysStayHere)
        tag("Type it").performClick()
        rule.waitForIdle()
        assertTrue(TextFocus.keysStayHere)
        tag("Cancel").performClick()
        rule.waitForIdle()
        assertFalse(TextFocus.keysStayHere)
    }

    @Test fun `who gets alt tab`() {
        val kvm = open(Panel.INPUT)
        assertEquals(SystemKeys.FULL_SCREEN, kvm.settings.value.systemKeys)
        tag("Always").performScrollTo().performClick()
        assertEquals(SystemKeys.ALWAYS, kvm.settings.value.systemKeys)
    }

    // ---- Sound, microphone, camera -----------------------------------------------------------------------------------

    @Test fun `microphone, mute and camera from the side bar`() {
        val kvm = open()
        icon("Mute").assertDoesNotExist()
        icon("Microphone").performClick()
        assertTrue(kvm.settings.value.mic)
        rule.waitForIdle()
        icon("Mute").performClick()
        assertTrue("muted, but still connected", kvm.micMuted.value && kvm.settings.value.mic)
        rule.waitForIdle()
        icon("Muted").performClick()
        assertFalse(kvm.micMuted.value)
        icon("Camera").performClick()
        assertTrue(kvm.settings.value.camera)
    }

    @Test fun `no camera says so`() {
        open(Panel.SOUND) { hardware.value = hardware.value.copy(cameras = emptyList()) }
        tag("None found").performScrollTo().assertExists()
    }

    @Test fun `says when PiKVM is what limits the frame rate`() {
        val kvm = open(Panel.VIDEO)
        val note = rule.onNodeWithText("PiKVM itself sends at most 30 fps", substring = true)
        kvm.media.value = kvm.media.value.copy(width = 1920, height = 1080, fps = 30)
        rule.waitForIdle()
        note.assertExists()
        kvm.media.value = kvm.media.value.copy(fps = 60)
        rule.waitForIdle()
        note.assertDoesNotExist()
    }

    @Test fun `choosing devices`() {
        val kvm = open(Panel.SOUND)
        tag("As in Windows (Headphones (Arctis Nova Pro))").performClick()
        tag("Speakers (Realtek Audio)").performClick()
        assertEquals("s1", kvm.settings.value.speakerId)
        tag("As in Windows (Headset Microphone (Arctis Nova Pro))").performClick()
        tag("Microphone (Webcam)").performClick()
        assertEquals("m2", kvm.settings.value.micId)
        tag("Automatic (HD Webcam C920)").performScrollTo().performClick()
        tag("OBS Virtual Camera").performClick()
        assertEquals("c2", kvm.settings.value.cameraId)
        rule.waitForIdle()
        kvm.hardware.value = kvm.hardware.value.copy(microphones = kvm.hardware.value.microphones.take(1))
        rule.waitForIdle()
        tag("Not plugged in").assertExists()
        assertEquals("the choice is kept for when it returns", "m2", kvm.settings.value.micId)
    }

    @Test fun `last time's microphone needs a yes`() {
        val kvm = open { lastCall.value = dev.pocketkvm.session.LastCall(mic = true, camera = false) }
        tag("Turn on your microphone again?").assertExists()
        assertFalse(kvm.settings.value.mic)
        tag("Turn on").performClick()
        assertTrue(kvm.settings.value.mic && !kvm.settings.value.camera)
        assertEquals(null, kvm.lastCall.value)
    }

    @Test fun `sound needs WebRTC, and says so`() {
        val kvm = open(Panel.SOUND) { media.value = media.value.copy(mode = VideoMode.MJPEG) }
        tag("Switch to WebRTC").performClick()
        assertEquals(VideoMode.WEBRTC, kvm.settings.value.videoMode)
    }

    // ---- Windows -------------------------------------------------------------------------------------------------------

    @Test fun `full screen and small window`() {
        val done = ArrayList<String>()
        open(hooks = Hooks(fullScreen = { done += "full" }, mini = { done += "mini" }))
        icon("Full screen").performClick()
        icon("Small window").performClick()
        assertEquals(listOf("full", "mini"), done)
    }

    @Test fun `in full screen the controls hide and come back at the top edge`() {
        rule.mainClock.autoAdvance = false
        val kvm = FakeKvm()
        rule.setContent { CompositionLocalProvider(LocalFiles provides files) { PocketTheme { KvmScreen(kvm, view, Hooks(), isFullScreen = true) { Box(it) } } } }
        rule.mainClock.advanceTimeBy(200)
        icon("Leave full screen").assertExists()
        rule.mainClock.advanceTimeBy(3000)
        icon("Leave full screen").assertDoesNotExist()
        icon("Full screen controls").performMouseInput { moveTo(center) }
        rule.mainClock.advanceTimeBy(300)
        icon("Leave full screen").assertExists()
    }

    @Test fun `small window mutes and goes back`() {
        val kvm = FakeKvm().apply { settings.value = settings.value.copy(mic = true) }
        var back = 0
        rule.setContent { PocketTheme { Box(Modifier.requiredSize(420.dp, 236.dp)) { MiniScreen(kvm, view, { back++ }, {}, { it() }) { Box(it) } } } }
        icon("Mute").assertDoesNotExist()
        icon("Move the small window").performMouseInput { moveTo(center) }
        rule.waitForIdle()
        icon("Mute").performClick()
        assertTrue(kvm.micMuted.value)
        icon("Back to the big window").performClick()
        assertEquals(1, back)
        assertTrue("it only shows", kvm.sent.isEmpty())
    }

    @Test fun `app settings`() {
        var start = false
        val kvm = open(Panel.APP, hooks = Hooks(app = AppHooks({ listOf(Device(id = "7", name = "Lab")) }, true, { start }, { start = it })))
        tag("Quits").performClick()
        assertEquals(OnClose.QUIT, kvm.settings.value.onClose)
        tag("Ctrl Alt Shift M").performClick()
        tag("Pause").performClick()
        assertEquals(MuteHotkey.PAUSE, kvm.settings.value.muteHotkey)
        tag("Start with Windows").performClick()
        assertTrue(start)
        tag("Nothing").performClick()
        tag("Lab").performClick()
        assertEquals("7", kvm.settings.value.connectAtStart)
    }

    // ---- The rest, as in the Android app -----------------------------------------------------------------------------------

    @Test fun `power asks first and does nothing on cancel`() {
        val kvm = open(Panel.POWER)
        tag("Hold power to force off").performClick()
        tag("Cancel").performClick()
        assertTrue(kvm.calls.isEmpty())
        tag("Hold power to force off").performClick()
        tag("Force off").performClick()
        assertEquals(listOf("atx power_long"), kvm.calls)
    }

    @Test fun `drive talks to the right endpoints`() {
        val kvm = open(Panel.DRIVE)
        tag("Plug into the remote computer").performClick()
        tag("USB stick").performClick()
        tag("memtest86-usb.img").performScrollTo().performClick()
        val cable = "/api/gpio/switch?channel=__v3_usb_breaker__"
        assertEquals(listOf("/api/msd/set_connected?connected=1", "$cable&state=0", "$cable&state=1", "/api/msd/set_params?cdrom=0", "/api/msd/set_params?image=memtest86-usb.img"), requests.toList())
        tag("Upload from this computer").performScrollTo().performClick()
        tag("Download").performScrollTo().performClick()
        assertEquals(listOf("upload my.iso", "download debian-13.2.0-amd64-netinst.iso to debian-13.2.0-amd64-netinst.iso"), kvm.calls.takeLast(2))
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

    @Test fun `and started again`() {
        open(Panel.DRIVE) { withDriveSwitch(false) }
        tag("Start the drive").performScrollTo().performClick()
        assertEquals("after asking what else is on the port", listOf("/mtp-api/state", "/api/gpio/switch?channel=mass_storage.usb0&state=1&wait=1"), requests.toList())
        rule.onNodeWithText("Images on PiKVM").assertDoesNotExist()
    }

    @Test fun `without PiKVM's switch the drive can't be stopped`() {
        open(Panel.DRIVE)
        tag("Stop the drive").assertDoesNotExist()
    }

    // ---- File exchange ------------------------------------------------------------------------------------------

    private fun FakeKvm.turn(t: dev.pocketkvm.session.Turn, obstacle: String? = null) {
        configure { it.copy(exchange = true) }
        exchange.value = exchange.value.copy(turn = t, obstacle = obstacle, image = dev.pocketkvm.core.MsdImage(dev.pocketkvm.session.Exchange.NAME, 1 shl 27))
    }

    @Test fun `the exchange is off until someone turns it on`() {
        val kvm = open(Panel.MENU)
        tag("File exchange").assertDoesNotExist()
        kvm.configure { it.copy(exchange = true) }
        rule.waitForIdle()
        tag("File exchange").performScrollTo().performClick()
        tag("Give to the remote computer").assertExists()
    }

    @Test fun `the settings turn it on, and then ask for its size`() {
        val kvm = open(Panel.APP)
        assertEquals(false to 128, kvm.settings.value.run { exchange to exchangeMb })
        tag("Size of its stick").assertDoesNotExist()
        tag("File exchange").performScrollTo().performClick()
        assertTrue(kvm.settings.value.exchange)
        tag("128 MB").performScrollTo().performClick()
        tag("1 GB").performClick()
        assertEquals(1024, kvm.settings.value.exchangeMb)
    }

    @Test fun `files here can be given`() {
        val kvm = open(Panel.EXCHANGE) { turn(dev.pocketkvm.session.Turn.HERE) }
        tag("Take back").assertDoesNotExist()
        rule.onNodeWithText("3 files", substring = true).assertExists()
        tag("Give to the remote computer").performClick()
        tag("Open the folder").performScrollTo().performClick()
        assertEquals(listOf("give", "open folder"), kvm.calls)
    }

    @Test fun `files there can only be taken back`() {
        val kvm = open(Panel.EXCHANGE) { turn(dev.pocketkvm.session.Turn.THERE) }
        tag("Give to the remote computer").assertDoesNotExist()
        tag("Delete the stick").assertDoesNotExist()
        rule.onNodeWithText("Eject the stick", substring = true).assertExists()
        tag("Take back").performClick()
        tag("Send my files again").performClick()
        tag("Cancel").performClick()
        assertEquals(listOf("take back"), kvm.calls)
        tag("Send my files again").performClick()
        tag("Send again").performClick()
        assertEquals("give instead", kvm.calls.last())
    }

    @Test fun `files that wait are given up only after a yes`() {
        val kvm = open(Panel.EXCHANGE) { turn(dev.pocketkvm.session.Turn.WAITING) }
        tag("Give again").performClick()
        tag("Take back").performClick()
        tag("Replace with the files here").performClick()
        tag("Cancel").performClick()
        assertEquals(listOf("give", "take back"), kvm.calls)
        tag("Replace with the files here").performClick()
        tag("Replace").performClick()
        assertEquals("give instead", kvm.calls.last())
        tag("Delete the stick").performScrollTo().performClick()
        rule.onNodeWithText("They are lost then", substring = true).assertExists()
        tag("Delete").performClick()
        assertEquals("delete stick", kvm.calls.last())
    }

    @Test fun `where the stick is kept can be chosen only when PiKVM has a place in memory`() {
        val kvm = open(Panel.EXCHANGE) { turn(dev.pocketkvm.session.Turn.HERE) }
        tag("SD card").assertDoesNotExist()
        kvm.exchange.value = kvm.exchange.value.copy(inMemory = true)
        rule.waitForIdle()
        rule.onNodeWithText("gone when PiKVM restarts", substring = true).assertExists()
        tag("SD card").performScrollTo().performClick()
        assertEquals("card", kvm.calls.single())
        kvm.exchange.value = kvm.exchange.value.copy(turn = dev.pocketkvm.session.Turn.THERE)
        rule.waitForIdle()
        tag("SD card").performScrollTo().performClick()
        assertEquals("not while it is over there", 1, kvm.calls.size)
    }

    @Test fun `a stick lost in a restart is mentioned`() {
        val kvm = open(Panel.EXCHANGE) { turn(dev.pocketkvm.session.Turn.HERE); exchange.value = exchange.value.copy(image = null, inMemory = true, lost = true) }
        rule.onNodeWithText("gone from PiKVM's memory", substring = true).assertExists()
        tag("Give to the remote computer").performClick()
        assertEquals("give", kvm.calls.single())
    }

    @Test fun `with something in the way nothing can be pressed`() {
        val kvm = open(Panel.EXCHANGE) { turn(dev.pocketkvm.session.Turn.WAITING, "\"debian.iso\" is plugged in as the virtual drive. Unplug it there first.") }
        listOf("Take back", "Give again", "Replace with the files here").forEach { tag(it).assertIsNotEnabled() }
        tag("Open Virtual drive").performClick()
        tag("Images on PiKVM").assertExists()
        assertEquals(emptyList<String>(), kvm.calls)
    }

    @Test fun `and neither while a file is on its way`() {
        open(Panel.EXCHANGE) { turn(dev.pocketkvm.session.Turn.HERE); transfer.value = dev.pocketkvm.session.Transfer("Upload", "debian.iso", 1, 5) }
        tag("Give to the remote computer").assertIsNotEnabled()
    }

    @Test fun `the drive menu says what that stick is`() {
        open(Panel.DRIVE) {
            turn(dev.pocketkvm.session.Turn.THERE)
            val m = state.value.msd!!
            state.value = state.value.copy(msd = m.copy(drive = m.drive.copy(image = m.drive.image!!.copy(name = dev.pocketkvm.session.Exchange.NAME, inStorage = true), connected = true)))
        }
        rule.onNodeWithText("stick of the file exchange", substring = true).assertExists()
    }

    // ---- Shared folder ------------------------------------------------------------------------------------------

    private fun FakeKvm.share(on: Boolean, p: dev.pocketkvm.core.UsbPort? = usbPort(folder = on)) { configure { it.copy(shared = true) }; port = p; withFolderSwitch(on) }

    @Test fun `the shared folder is off until someone turns it on`() {
        val kvm = open(Panel.MENU)
        tag("Shared folder").assertDoesNotExist()
        kvm.configure { it.copy(shared = true) }
        rule.waitForIdle()
        tag("Shared folder").performScrollTo().performClick()
        rule.waitForIdle()
        // The one in the menu says how it stands, the panel starts it
        rule.onNodeWithText("Run the add-on's install.sh again", substring = true).assertExists()
    }

    @Test fun `a setting shows it`() {
        val kvm = open(Panel.APP)
        tag("Shared folder (beta)").performScrollTo().performClick()
        assertTrue(kvm.settings.value.shared)
    }

    @Test fun `a PiKVM without the shared folder says so`() {
        open(Panel.SHARED) { share(false, null) }
        rule.onNodeWithText("This PiKVM doesn't have the add-on", substring = true).assertExists()
        tag("Open the guide").assertIsEnabled()
        tag("Show it to the remote computer").assertDoesNotExist()
        tag("Add files").assertDoesNotExist()
    }

    @Test fun `it starts at once when there is room`() {
        val kvm = open(Panel.SHARED) { share(false, usbPort(media = false)) }
        tag("Open USB port").assertDoesNotExist()
        tag("Show it to the remote computer").performClick()
        assertEquals(listOf("ffs.usb0 true"), kvm.calls)
        kvm.usbBusy.value = true
        rule.waitForIdle()
        tag("Show it to the remote computer").assertIsNotEnabled()
        kvm.usbBusy.value = false
        kvm.share(true)
        rule.waitForIdle()
        tag("Stop sharing").performClick()
        assertEquals(listOf("ffs.usb0 true", "ffs.usb0 false"), kvm.calls)
    }

    @Test fun `without room it leads to where that can be changed`() {
        val kvm = open(Panel.SHARED) { share(false) }
        rule.onNodeWithText("Shared folder needs 3 slots on PiKVM's USB port, and 2 are free.", substring = true).assertExists()
        tag("Show it to the remote computer").assertIsNotEnabled()
        tag("Open USB port").performClick()
        rule.waitForIdle()
        tag("7 of 9 slots in use").assertExists()
        // And back, once something is off
        row("Relative mouse").performScrollTo().performClick()
        assertEquals(listOf("hid.usb2 false"), kvm.calls)
        kvm.port = usbPort(mouse = false); kvm.withFolderSwitch(false); kvm.usbBusy.value = true; rule.waitForIdle(); kvm.usbBusy.value = false
        rule.waitForIdle()
        row("Shared folder").performScrollTo().performClick()
        rule.waitForIdle()
        tag("Show it to the remote computer").assertIsEnabled()
    }

    // ---- USB port -----------------------------------------------------------------------------------------------

    @Test fun `the USB menu is there once PiKVM can do it`() {
        val kvm = open(Panel.MENU)
        tag("USB port").assertDoesNotExist()
        kvm.withFolderSwitch(false)
        rule.waitForIdle()
        tag("USB port").performScrollTo().performClick()
        tag("7 of 9 slots in use").assertExists()
    }

    private fun row(title: String) = rule.onNode(androidx.compose.ui.test.hasText(title) and androidx.compose.ui.test.hasText("slot", substring = true))

    @Test fun `it shows what everything takes, and has switches for what has no menu of its own`() {
        val kvm = open(Panel.USB) { share(false) }
        rule.onNodeWithText("1 slot, for games and BIOS screens").assertExists()
        rule.onAllNodesWithText("Always on").assertCountEquals(2)
        row("Camera").performScrollTo().performClick()
        assertEquals(listOf("uvc.usb0 false"), kvm.calls)
        kvm.usbBusy.value = true
        rule.waitForIdle()
        row("Camera").assertIsNotEnabled()
        rule.onNodeWithText("3 slots, off. Has its own menu").assertExists()
        rule.onNodeWithText("2 slots, off. Has its own menu").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Images on PiKVM").assertExists()
        assertEquals("a way there, not a switch", listOf("uvc.usb0 false"), kvm.calls)
    }

    @Test fun `the drive leads there too when there is no room`() {
        open(Panel.DRIVE) { withDriveSwitch(false); port = usbPort(folder = true); withFolderSwitch(true) }
        rule.onNodeWithText("Virtual drive needs 2 slots", substring = true).assertExists()
        tag("Start the drive").assertIsNotEnabled()
        tag("Open USB port").assertIsEnabled()
    }

    @Test fun `what is turned off there is not offered elsewhere`() {
        fun FakeKvm.off(name: String) { val g = state.value.gpio!!; state.value = state.value.copy(gpio = g.copy(state = g.state.copy(outputs = g.state.outputs + (name to dev.pocketkvm.core.GpioChannel(online = true))))) }
        val kvm = open(Panel.SOUND)
        tag("Open USB port").assertDoesNotExist()
        kvm.off("uac2.usb0"); kvm.off("uvc.usb0"); rule.waitForIdle()
        rule.onNodeWithText("PiKVM's microphone is turned off", substring = true).assertExists()
        rule.onNodeWithText("PiKVM's camera is turned off", substring = true).assertExists()
        rule.onAllNodesWithText("Open USB port").assertCountEquals(2)
        tag("Send my microphone").assertIsNotEnabled(); tag("Send my camera").assertIsNotEnabled()
    }

    @Test fun `no choice between mice when one is turned off`() {
        val kvm = open(Panel.INPUT)
        tag("Relative").assertExists()
        val g = kvm.state.value.gpio!!
        kvm.state.value = kvm.state.value.copy(gpio = g.copy(state = g.state.copy(outputs = g.state.outputs + ("hid.usb2" to dev.pocketkvm.core.GpioChannel(online = true)))))
        rule.waitForIdle()
        tag("Relative").assertDoesNotExist()
        rule.onNodeWithText("Only the absolute mouse is turned on.").assertExists()
        tag("Open USB port").performScrollTo().performClick()
        rule.waitForIdle()
        row("Relative mouse").assertExists()
    }

    @Test fun `without the add-on or a switch it says what to do`() {
        val kvm = open(Panel.USB) { share(false); switches = emptySet() }
        rule.onAllNodesWithText("run the add-on's install.sh again", substring = true).assertCountEquals(3)
        kvm.port = null
        rule.mainClock.advanceTimeBy(11_000)
        rule.waitForIdle()
        rule.onNodeWithText("This PiKVM doesn't have the add-on", substring = true).assertExists()
    }

    @Test fun `files are saved, deleted after a question, and added`() {
        val kvm = open(Panel.SHARED) { share(true) }
        icon("Save notes.txt").performScrollTo().performClick()
        icon("Save screenshots").performScrollTo().performClick()
        icon("Delete notes.txt").performScrollTo().performClick()
        assertEquals(listOf("take notes.txt to notes.txt", "take screenshots to screenshots"), kvm.calls)
        tag("Delete").performClick()
        tag("screenshots").performScrollTo().performClick()
        rule.waitForIdle()
        tag("one.png").assertExists(); tag("notes.txt").assertDoesNotExist()
        tag("Add files").performScrollTo().performClick()
        tag("Back").performScrollTo().performClick()
        rule.waitForIdle()
        tag("notes.txt").assertExists()
        assertEquals(listOf("delete notes.txt", "share ${notes.name} in screenshots"), kvm.calls.drop(2))
    }

    @Test fun `a folder that was deleted over there is left`() {
        val kvm = open(Panel.SHARED) { share(true); sharedPath.value = listOf("screenshots") }
        tag("one.png").assertExists()
        kvm.folders = mapOf(emptyList<String>() to emptyList())
        rule.mainClock.advanceTimeBy(4000)
        rule.waitForIdle()
        assertEquals(emptyList<String>(), kvm.sharedPath.value)
        tag("Empty").assertExists()
    }

    @Test fun `a file that grows is still being written`() {
        val kvm = open(Panel.SHARED) { share(true) }
        icon("Save driver-setup.exe").assertIsEnabled()
        kvm.folders = kvm.folders.mapValues { (_, l) -> l.map { if (it.name == "driver-setup.exe") it.copy(size = it.size + 1) else it } }
        rule.mainClock.advanceTimeBy(1600)
        rule.waitForIdle()
        icon("Save driver-setup.exe").assertIsNotEnabled()
        rule.onNodeWithText("still being written", substring = true).assertExists()
        rule.mainClock.advanceTimeBy(1600)
        rule.waitForIdle()
        icon("Save driver-setup.exe").assertIsEnabled()
    }

    @Test fun `image can't be changed while plugged in`() {
        open(Panel.DRIVE) { state.value = state.value.copy(msd = state.value.msd!!.copy(drive = state.value.msd!!.drive.copy(connected = true))) }
        tag("Unplug").assertExists()
        tag("memtest86-usb.img").performScrollTo().assertIsNotEnabled()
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

    @Test fun `deleting an image needs a yes`() {
        open(Panel.DRIVE)
        tag("Delete").performScrollTo().performClick()
        assertTrue(requests.isEmpty())
        rule.onAllNodes(hasText("Delete"))[1].performClick()
        assertEquals("/api/msd/remove?image=debian-13.2.0-amd64-netinst.iso", requests.single())
    }

    @Test fun `typing text confirms and sends`() {
        val kvm = open(Panel.TEXT)
        rule.onNodeWithText("Text to type").performTextInput("sudo reboot")
        tag("Type it").performClick()
        tag("Type 11 characters?").assertExists()
        tag("Type").performClick()
        assertEquals(listOf("paste sudo reboot"), kvm.calls)
    }

    @Test fun `shortcuts and screenshot`() {
        val kvm = open(Panel.SHORTCUTS)
        tag("Ctrl Alt Del").performClick()
        icon("Menu").performClick()
        tag("Video").performScrollTo().performClick()
        tag("Screenshot").performClick()
        assertEquals(listOf("ControlLeft+AltLeft+Delete", "screenshot"), kvm.calls)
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
        rule.onAllNodes(hasText("Switch")).let { it[it.fetchSemanticsNodes().lastIndex].performClick() }
        assertEquals("/api/switch/set_active?port=1", requests.single())
    }

    @Test fun `video settings reach the streamer`() {
        val kvm = open(Panel.VIDEO)
        tag("Direct H.264").performScrollTo().performClick()
        assertEquals(VideoMode.DIRECT, kvm.settings.value.videoMode)
        tag("90°").performScrollTo().performClick()
        assertEquals(90, kvm.settings.value.orientation)
    }

    @Test fun `menu shows state and hides what the device lacks`() {
        open(Panel.MENU) { state.value = state.value.copy(gpio = null, atx = null, info = state.value.info.copy(extras = null)) }
        tag("debian-13.2.0-amd64-netinst.iso, not plugged in").assertExists()
        for (gone in listOf("Power", "Terminal", "Switch")) tag(gone).assertDoesNotExist()
    }

    @Test fun `unknown certificate - nothing is trusted until the button is pressed`() {
        var trusted: String? = null
        open(hooks = Hooks(trust = { trusted = it })) { link.value = Link.NeedsTrust(UntrustedCertificateException("AA:BB", "CN=x", changed = true)) }
        tag("This PiKVM's certificate has changed").assertExists()
        assertEquals(null, trusted)
        tag("Trust the new one").performClick()
        assertEquals("AA:BB", trusted)
    }

    @Test fun `two-factor code`() {
        val kvm = open { link.value = Link.NeedsLogin(twoFactor = true) }
        tag("Sign in").assertIsNotEnabled()
        rule.onNodeWithText("Code").performTextInput("123 456")
        tag("Sign in").performClick()
        assertEquals(listOf("signIn 123456"), kvm.calls)
    }

    @Test fun `text marking maps to picture pixels`() {
        val kvm = open(Panel.TEXT)
        tag("Select an area").performScrollTo().performClick()
        rule.waitForIdle()
        val p = view.value.viewport
        fun at(x: Float, y: Float) = p.toView(x, y).let { Offset(it.first, it.second) }
        icon("Drag over the text to copy").performMouseInput { moveTo(at(.25f, .25f)); press(); moveTo(at(.5f, .5f)); moveTo(at(.75f, .75f)); release() }
        tag("Copy text").performClick()
        val (l, t, r, b) = kvm.calls.single().removePrefix("ocr ").split(",").map(String::toInt)
        assertTrue("$l $t $r $b", abs(l - 320) < 4 && abs(t - 180) < 4 && abs(r - 960) < 4 && abs(b - 540) < 4)
        assertTrue("marking must not move the mouse there", kvm.sent.isEmpty())
    }

    @Test fun `a part of the picture is copied, also without text recognition`() {
        val go = kotlinx.coroutines.flow.MutableSharedFlow<AppAction>(extraBufferCapacity = 4)
        val kvm = open(hooks = Hooks(actions = go)) { state.value = state.value.copy(ocr = null) }
        go.tryEmit(AppAction.SELECT)
        rule.waitForIdle()
        val p = view.value.viewport
        fun at(x: Float, y: Float) = p.toView(x, y).let { Offset(it.first, it.second) }
        icon("Drag over the text to copy").performMouseInput { moveTo(at(.25f, .25f)); press(); moveTo(at(.5f, .5f)); moveTo(at(.75f, .75f)); release() }
        rule.onNodeWithText("Copy text").assertDoesNotExist()
        tag("Copy picture").performClick()
        val edges = kvm.calls.single().removePrefix("copy ").split(" ").map(String::toFloat)
        listOf(.25f, .25f, .75f, .75f).zip(edges).forEach { (want, got) -> assertEquals(want, got, .02f) }
    }

    @Test fun `the clipboard is typed with a shortcut`() {
        val go = kotlinx.coroutines.flow.MutableSharedFlow<AppAction>(extraBufferCapacity = 4)
        val kvm = open(hooks = Hooks(actions = go))
        Clip.set("from the clipboard")
        org.junit.Assume.assumeTrue(Clip.text() == "from the clipboard")
        go.tryEmit(AppAction.PASTE)
        rule.waitForIdle()
        assertTrue("asks first", kvm.calls.isEmpty())
        tag("Type").performKeyInput { pressKey(Key.Enter) }
        assertEquals(listOf("paste from the clipboard"), kvm.calls)
        kvm.configure { it.copy(askPaste = false) }
        go.tryEmit(AppAction.PASTE)
        rule.waitForIdle()
        assertEquals(2, kvm.calls.size)
    }

    @Test fun `ordinary files become a USB stick, but only when switched on`() {
        val kvm = open(Panel.DRIVE)
        rule.onNodeWithText("Files as a USB stick").assertDoesNotExist()
        kvm.configure { it.copy(packFiles = true) }
        rule.waitForIdle()
        tag("Files as a USB stick").performScrollTo().performClick()
        rule.waitUntil(5000) { rule.onAllNodesWithText("Upload").fetchSemanticsNodes().isNotEmpty() }
        tag("Upload").performClick()
        assertEquals(listOf("stick with 1 files"), kvm.calls)
    }

    private fun FakeKvm.oldStick(plugged: Boolean, rw: Boolean = false) {
        val m = state.value.msd!!
        val old = m.storage.images.values.first().copy(name = dev.pocketkvm.session.Sticks.NAME, removable = true)
        state.value = state.value.copy(msd = m.copy(drive = m.drive.copy(image = old, connected = plugged, cdrom = false, rw = rw), storage = m.storage.copy(images = m.storage.images + (old.name to old))))
        configure { it.copy(packFiles = true) }
    }
    private fun dropFiles() {
        tag("Files as a USB stick").performScrollTo().performClick()
        rule.waitUntil(5000) { rule.onAllNodesWithText("Replace").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun `an earlier USB stick is replaced after a yes`() {
        val kvm = open(Panel.DRIVE) { oldStick(plugged = false) }
        dropFiles()
        rule.onNodeWithText("eject it", substring = true).assertDoesNotExist()
        tag("Cancel").performClick()
        assertEquals(0, kvm.calls.size)
        dropFiles()
        tag("Replace").performClick()
        assertEquals("stick with 1 files", kvm.calls.single())
    }

    @Test fun `replacing a plugged in USB stick comes with a warning`() {
        val kvm = open(Panel.DRIVE) { oldStick(plugged = true, rw = true) }
        dropFiles()
        rule.onNodeWithText("saved on the old one is lost", substring = true).assertExists()
        rule.onNodeWithText("eject it", substring = true).assertExists()
        tag("Replace").performClick()
        assertEquals("stick with 1 files", kvm.calls.single())
    }

    @Test fun `a grabbed mouse clicks through the keyboard on the picture`() {
        val kvm = open(keyboard = true, grabbed = true) { relative(this); configure { it.copy(keyboardPlace = KeyboardPlace.SEE_THROUGH) } }
        rule.onRoot().performMouseInput { moveTo(Offset(width * .4f, height * .85f)); press(); release() }
        assertEquals(listOf(HidEvent.Button(MouseButton.LEFT, true), HidEvent.Button(MouseButton.LEFT, false)), kvm.sent)
    }

    @Test fun `adding a device`() {
        var saved: Pair<Device, String?>? = null
        rule.setContent { PocketTheme { EditDeviceScreen(null, { d, p -> saved = d to p }, {}, {}) } }
        tag("Save").assertIsNotEnabled()
        rule.onNodeWithText("Address").performTextInput("pikvm.lan")
        rule.onNodeWithText("Password").performTextInput("secret")
        rule.onNodeWithText("Password").performKeyInput { pressKey(Key.Enter) }
        assertEquals("https://pikvm.lan/" to "secret", saved!!.first.address to saved!!.second)
    }
}
