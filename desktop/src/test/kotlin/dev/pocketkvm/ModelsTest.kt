package dev.pocketkvm

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import dev.pocketkvm.core.Link
import dev.pocketkvm.core.usbCable
import dev.pocketkvm.data.Device
import dev.pocketkvm.data.DeviceStore
import dev.pocketkvm.data.MacroStore
import dev.pocketkvm.data.SettingsStore
import dev.pocketkvm.data.VideoMode
import dev.pocketkvm.media.Hardware
import dev.pocketkvm.session.ViewState
import dev.pocketkvm.session.ActiveSession
import dev.pocketkvm.ui.FilePicker
import dev.pocketkvm.ui.Hooks
import dev.pocketkvm.ui.KvmScreen
import dev.pocketkvm.ui.LocalFiles
import dev.pocketkvm.ui.Panel
import dev.pocketkvm.ui.PocketTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList

/** The app with PiKVMs that have less, or other things, than a V4. testing/run-models.sh starts one after another. */
@OptIn(ExperimentalTestApi::class)
class ModelsTest {
    // The older one runs what comes in from the network on other threads than the app does
    @get:Rule val rule = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()
    private val address = System.getenv("KVMD_TEST_URL")
    private val name = System.getenv("KVMD_TEST_MODEL").orEmpty()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var s: ActiveSession
    private val notices = CopyOnWriteArrayList<String>()

    @Before fun connect() {
        assumeTrue("KVMD_TEST_MODEL is not set", address != null && name.isNotEmpty())
        val folder = tmp.root.toPath()
        val devices = DeviceStore(folder)
        val d = Device(name = "Rig", address = address!!)
        devices.save(d, "admin")
        s = ActiveSession(devices[d.id]!!, devices, SettingsStore(folder), MacroStore(folder), Hardware(scope), dev.pocketkvm.data.ExchangeStore(folder, folder.resolve("exchange")))
        s.configure { it.copy(shared = true, exchange = true, sound = false) }
        s.screen.watch(true)
        scope.launch { s.messages.collect { notices += it } }
        runBlocking {
            withTimeout(10_000) { s.link.first { it == Link.Online } }
            withTimeout(10_000) { s.state.first { it.hid != null && it.msd != null && it.atx != null && it.streamer != null && it.gpio != null && it.info.system != null } }
        }
    }

    @After fun disconnect() {
        if (::s.isInitialized) s.close()
        scope.cancel()
    }

    private val nobody = object : FilePicker {
        override fun open(title: String, then: (File) -> Unit) = Unit
        override fun openSeveral(title: String, then: (List<File>) -> Unit) = Unit
        override fun save(title: String, name: String, then: (File) -> Unit) = Unit
    }
    private fun shows(text: String) = rule.onNodeWithText(text, substring = true).assertExists("$name: $text")
    private fun hides(text: String) = rule.onNodeWithText(text, substring = true).assertDoesNotExist()

    @Test fun `picture, input and every menu`() {
        val (model, video) = name.split("-")
        val h264 = video == "hdmi"
        val drive = model !in listOf("v0", "v1")
        val addOn = drive && System.getenv("KVMD_TEST_ADDON") != "no"

        val m = runBlocking { runCatching { withTimeout(20_000) { s.media.first { it.live && it.width > 0 } } }.getOrElse { throw AssertionError("$name: ${s.media.value}, $notices") } }
        assertEquals(if (h264) VideoMode.WEBRTC else VideoMode.MJPEG, m.mode)
        assertEquals(1280 to 720, m.width to m.height)

        URI("$address/api/test/events").toURL().openConnection().let { (it as java.net.HttpURLConnection).requestMethod = "DELETE"; it.responseCode }
        s.input.key("KeyA", true); s.input.key("KeyA", false); s.input.moveTo(.5f, .5f)
        Thread.sleep(700)
        val events = URI("$address/api/test/events").toURL().readText()
        assertTrue("$name: $events", "KeyA" in events && "move" in events)

        val state = s.state.value
        assertEquals(drive, state.msd!!.enabled)
        assertEquals("the switch in the USB cable came with the V3", model.startsWith("v3") || model.startsWith("v4"), state.usbCable != null)

        val panel = mutableStateOf(Panel.MENU)
        rule.setContent {
            CompositionLocalProvider(LocalFiles provides nobody) {
                Box(Modifier.requiredSize(1000.dp, 2400.dp)) { PocketTheme(100) { key(panel.value) { KvmScreen(s, MutableStateFlow(ViewState()), Hooks(), false, false, startPanel = panel.value) { Box(it) } } } }
            }
        }
        for (p in Panel.entries) {
            panel.value = p
            rule.waitForIdle()
            when (p) {
                Panel.MENU -> { shows("About this PiKVM"); if (drive) shows("File exchange") else { hides("Virtual drive"); hides("File exchange") }; if (addOn) shows("USB port") else hides("USB port") }
                Panel.SHARED -> if (!addOn) { rule.waitUntil(5000) { rule.onAllNodesWithText("doesn't have the add-on", substring = true).fetchSemanticsNodes().isNotEmpty() } }
                Panel.SOUND -> if (h264) shows("Send my microphone") else { shows("no H.264"); hides("Switch to WebRTC") }
                Panel.VIDEO -> if (h264) shows("Bitrate") else { hides("Bitrate"); hides("Direct H.264"); shows("Resolution") }
                Panel.INPUT -> if (drive && !model.startsWith("v4")) hides("Absolute suits desktops") else shows("Absolute suits desktops")
                Panel.POWER -> shows("The computer is on")
                Panel.ABOUT -> shows(name)
                else -> {}
            }
        }
        assertTrue("$name: $notices", notices.isEmpty())
    }
}
