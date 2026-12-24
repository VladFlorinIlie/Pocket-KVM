package dev.pocketkvm.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.pocketkvm.data.Device
import dev.pocketkvm.data.MuteHotkey
import dev.pocketkvm.data.OnClose
import dev.pocketkvm.data.Settings
import dev.pocketkvm.data.Here

/** What the settings page can ask of the system and of the app. */
class AppHooks(
    val devices: () -> List<Device> = { emptyList() },
    val canStartWithWindows: Boolean = false,
    val startsWithWindows: () -> Boolean = { false },
    val startWithWindows: (Boolean) -> Unit = {},
    /** Set when another program already uses the hotkey. */
    val hotkeyTaken: () -> Boolean = { false },
)

@Composable
fun AppSettings(s: Settings, hooks: AppHooks, configure: ((Settings) -> Settings) -> Unit) {
    Group("Window") {
        PickRow("Size of buttons and text", listOf(80, 90, 100, 110, 125, 150, 175, 200).map { it to "$it%" }, s.interfaceSize) { v -> configure { it.copy(interfaceSize = v) } }
        ChoiceRow("Closing the window while connected", listOf(OnClose.TRAY to "Stays in the tray", OnClose.QUIT to "Quits"), s.onClose) { v -> configure { it.copy(onClose = v) } }
        Note("In the tray, sound, microphone and camera keep working. The menu on its icon mutes, shows and disconnects.")
        SwitchRow("Keep the screen on while connected", s.keepScreenOn) { on -> configure { it.copy(keepScreenOn = on) } }
    }
    Group("Virtual drive") {
        SwitchRow("Files as a USB stick", s.packFiles, detail = "Drop ordinary files or folders on the window, and copies of them go to PiKVM as a USB stick") { on -> configure { it.copy(packFiles = on) } }
        SwitchRow("File exchange", s.exchange, detail = "A folder that this computer and the remote one change in turns. It gets a menu of its own") { on -> configure { it.copy(exchange = on) } }
        if (s.exchange) {
            PickRow("Size of its stick", listOf(64, 128, 256, 512, 1024, 2048, 4096).map { it to if (it < 1024) "$it MB" else "${it / 1024} GB" }, s.exchangeMb) { v -> configure { it.copy(exchangeMb = v) } }
            Note("After a change here, all of it goes to PiKVM again, so a small one is faster.")
        }
        SwitchRow("Shared folder (beta)", s.shared, detail = "Both computers use it at the same time. PiKVM needs an add-on for it, see the guide") { on -> configure { it.copy(shared = on) } }
    }
    if (Here.windows) Group("Microphone") {
        PickRow("Mute from any program with", MuteHotkey.entries.map { it to it.title }, s.muteHotkey) { v -> configure { it.copy(muteHotkey = v) } }
        if (hooks.hotkeyTaken()) Note("Another program already uses this combination. Pick a different one.", color = Ink.warn)
    }
    Group("Start") {
        if (hooks.canStartWithWindows) {
            var on by remember { mutableStateOf(hooks.startsWithWindows()) }
            SwitchRow("Start with Windows", on, detail = "In the tray, without a window") { hooks.startWithWindows(it); on = hooks.startsWithWindows() }
        }
        PickRow("Connect at start to", listOf<Pair<String?, String>>(null to "Nothing") + hooks.devices().map { it.id to it.title }, s.connectAtStart) { v -> configure { it.copy(connectAtStart = v) } }
        Note("Microphone and camera stay off until you turn them on.")
    }
}

@Composable
fun AppSettingsScreen(s: Settings, hooks: AppHooks, configure: ((Settings) -> Settings) -> Unit, back: () -> Unit) {
    OnEscape(back)
    Box(Modifier.fillMaxSize().background(Ink.ground), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxSize()) {
            Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                Text("App settings", Modifier.padding(start = 8.dp), style = MaterialTheme.typography.titleLarge)
            }
            Scrolling(Modifier.weight(1f).fillMaxWidth()) { AppSettings(s, hooks, configure) }
        }
    }
}
