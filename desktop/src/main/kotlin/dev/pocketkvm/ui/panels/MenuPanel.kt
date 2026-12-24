package dev.pocketkvm.ui.panels

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Cable
import androidx.compose.material.icons.filled.FolderCopy
import androidx.compose.material.icons.filled.FolderShared
import androidx.compose.material.icons.filled.Headset
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardCommandKey
import androidx.compose.material.icons.filled.Monitor
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.ToggleOn
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.pocketkvm.core.folderSwitch
import dev.pocketkvm.data.VideoMode
import dev.pocketkvm.session.Kvm
import dev.pocketkvm.session.Turn
import dev.pocketkvm.session.ViewState
import dev.pocketkvm.system.Desktop
import dev.pocketkvm.ui.Act
import dev.pocketkvm.ui.AppSettings
import dev.pocketkvm.ui.Buttons
import dev.pocketkvm.ui.Hooks
import dev.pocketkvm.ui.Ink
import dev.pocketkvm.ui.Note
import dev.pocketkvm.ui.Panel
import kotlinx.coroutines.flow.MutableStateFlow

@Composable
fun PanelBody(
    p: Panel, kvm: Kvm, view: MutableStateFlow<ViewState>, selfView: @Composable (Modifier) -> Unit, hooks: Hooks,
    open: (Panel) -> Unit, startOcr: () -> Unit, leave: () -> Unit,
) = when (p) {
    Panel.MENU -> MenuPanel(kvm, open, leave)
    Panel.SHORTCUTS -> ShortcutsPanel(kvm)
    Panel.TEXT -> TextPanel(kvm, startOcr)
    Panel.SOUND -> SoundPanel(kvm, open, selfView)
    Panel.POWER -> PowerPanel(kvm)
    Panel.DRIVE -> DrivePanel(kvm, open)
    Panel.EXCHANGE -> ExchangePanel(kvm, open)
    Panel.SHARED -> SharedPanel(kvm, open)
    Panel.USB -> UsbPanel(kvm, open)
    Panel.SWITCH -> SwitchPanel(kvm)
    Panel.GPIO -> GpioPanel(kvm)
    Panel.MACROS -> MacroPanel(kvm)
    Panel.VIDEO -> VideoPanel(kvm, view, hooks.fitWindow)
    Panel.INPUT -> InputPanel(kvm, open)
    Panel.APP -> kvm.settings.collectAsState().value.let { AppSettings(it, hooks.app, kvm::configure) }
    Panel.ABOUT -> AboutPanel(kvm)
    Panel.LOG, Panel.TERMINAL -> Note("Not available right now.")
}

/** Every section with its current state, so most questions are answered without opening anything. */
@Composable
private fun MenuPanel(kvm: Kvm, open: (Panel) -> Unit, leave: () -> Unit) {
    val s by kvm.state.collectAsState()
    val m by kvm.media.collectAsState()
    val set by kvm.settings.collectAsState()
    val macros by kvm.macros.collectAsState()
    val transfer by kvm.transfer.collectAsState()
    val muted by kvm.muted.collectAsState()

    transfer?.let { TransferCard(it, kvm::cancelTransfer) }
    if (s.donateAlert) {
        Note("The PiKVM project asks for support. It is made by open-source enthusiasts and paid for by devices sold and donations.")
        Buttons {
            Act("Support PiKVM", Modifier.weight(1f)) { Desktop.browse("https://pikvm.org/support") }
            Act("Don't show again", Modifier.weight(1f)) { kvm.request("Alert") { acknowledgeAlert("donate") } }
        }
    }
    Item(Icons.Filled.Headset, "Sound, microphone, camera", listOfNotNull("sound".takeIf { set.sound && m.features?.audio != false }, "microphone".takeIf { m.micLive }, "camera".takeIf { m.cameraLive }).joinToString(", ").ifEmpty { "off" }.let { if (m.mode != VideoMode.WEBRTC) "Need the WebRTC video mode" else if (it == "off") "All off" else "On: $it" }) { open(Panel.SOUND) }
    if (s.hasSwitch) {
        val sw = s.switch!!
        val i = sw.summary.activePort
        Item(Icons.Filled.Cable, "Switch", sw.model.ports.getOrNull(i)?.title(i)?.let { "Showing $it" } ?: "No port chosen") { open(Panel.SWITCH) }
    }
    if (s.hasAtx || "__wol__" in s.gpio?.model?.scheme?.outputs.orEmpty()) {
        val a = s.atx
        Item(Icons.Filled.PowerSettingsNew, "Power", if (!s.hasAtx) "Wake-on-LAN" else if (a!!.leds.power) "The computer is on" else "The computer is off", if (s.hasAtx && a!!.leds.power) Ink.on else Ink.soft) { open(Panel.POWER) }
    }
    if (s.msd?.enabled == true) {
        val d = s.msd!!.drive
        val up = s.msd!!.storage.uploading
        Item(Icons.Filled.Album, "Virtual drive", when {
            !s.msd!!.online -> "Offline"
            up != null && up.size > 0 -> "Uploading, ${up.written * 100 / up.size}%"
            d.connected -> "Plugged in: ${d.image?.name}"
            d.image != null -> "${d.image!!.name}, not plugged in"
            else -> "Empty"
        }, if (d.connected) Ink.on else Ink.soft) { open(Panel.DRIVE) }
        if (set.exchange) {
            val x by kvm.exchange.collectAsState()
            Item(Icons.Filled.FolderShared, "File exchange", x.summary(), when (x.turn) { Turn.THERE -> Ink.on; Turn.WAITING -> Ink.warn; Turn.HERE -> Ink.soft }) { open(Panel.EXCHANGE) }
        }
    }
    if (set.shared) {
        val on = s.folderSwitch?.state == true
        Item(Icons.Filled.FolderCopy, "Shared folder", if (on) "The remote computer sees it" else "The remote computer doesn't see it", if (on) Ink.on else Ink.soft) { open(Panel.SHARED) }
    }
    // The add-on makes both
    if (s.folderSwitch != null) Item(Icons.Filled.Usb, "USB port", "What the remote computer sees, and the room for it") { open(Panel.USB) }
    Item(Icons.Filled.TextFields, "Text", if (s.ocr?.enabled == true) "Type text, copy text from the picture" else "Type text") { open(Panel.TEXT) }
    Item(Icons.Filled.KeyboardCommandKey, "Shortcuts", "Ctrl Alt Del, Alt Tab, SysRq") { open(Panel.SHORTCUTS) }
    Item(Icons.Filled.PlayCircle, "Macros", when {
        macros.recording -> "Recording"
        macros.playing != null -> "Playing"
        macros.saved.isNotEmpty() -> "${macros.saved.size} saved"
        else -> "Record and replay input"
    }, if (macros.recording) Ink.bad else if (macros.playing != null) Ink.on else Ink.soft) { open(Panel.MACROS) }
    val gpio = s.gpio?.model?.view
    if (gpio != null && gpio.table.isNotEmpty()) {
        Item(Icons.Filled.ToggleOn, gpio.header.title.filter { it.type == "label" }.joinToString(" ") { plain(it.text) }.ifBlank { "GPIO" }, "Switches and buttons wired to PiKVM") { open(Panel.GPIO) }
    }
    Item(Icons.Filled.Monitor, "Video", if (m.problem != null && !m.live) "Not working: ${m.problem}" else m.mode.title, if (m.problem != null && !m.live) Ink.warn else Ink.soft) { open(Panel.VIDEO) }
    Item(Icons.Filled.Keyboard, "Keyboard and mouse", when {
        muted -> "Not sending input"
        s.hid?.online == false -> "Not connected to the computer"
        s.hid?.mouse?.absolute == false -> "Relative mouse"
        else -> "Scrolling, shortcuts, Caps Lock"
    }, if (muted || s.hid?.online == false) Ink.warn else Ink.soft) { open(Panel.INPUT) }
    if (s.terminalPath != null) Item(Icons.Filled.Terminal, "Terminal", "Command line on PiKVM itself") { open(Panel.TERMINAL) }
    Item(Icons.AutoMirrored.Filled.Article, "Log", "What PiKVM's services report") { open(Panel.LOG) }
    Item(Icons.Filled.Settings, "App settings", "Size, tray, virtual drive, start") { open(Panel.APP) }
    val h = s.info.health
    val sick = h?.throttling?.let { it.raised("undervoltage") || it.raised("freq_capped") } == true || s.info.fan?.failed == true
    Item(Icons.Filled.Info, "About this PiKVM", if (sick) "Needs attention" else listOfNotNull(h?.temp?.get("cpu")?.let { "%.0f °C".format(it) }, h?.cpu?.percent?.let { "CPU %.0f%%".format(it) }).joinToString(", ").ifEmpty { "Health and versions" }, if (sick) Ink.warn else Ink.soft) { open(Panel.ABOUT) }
    Item(Icons.AutoMirrored.Filled.Logout, "Disconnect", null, onClick = leave)
}

@Composable
internal fun Item(icon: ImageVector, title: String, detail: String?, color: Color = Ink.soft, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 46.dp).padding(horizontal = 16.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = Ink.accent)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
