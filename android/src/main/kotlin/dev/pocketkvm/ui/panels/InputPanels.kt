package dev.pocketkvm.ui.panels

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pocketkvm.core.Keys
import dev.pocketkvm.core.KvmClient
import dev.pocketkvm.core.isUnplugged
import dev.pocketkvm.data.LandscapeKeyboard
import dev.pocketkvm.session.Kvm
import dev.pocketkvm.ui.Act
import dev.pocketkvm.ui.Ask
import dev.pocketkvm.ui.Buttons
import dev.pocketkvm.ui.ChoiceRow
import dev.pocketkvm.ui.Divide
import dev.pocketkvm.ui.Field
import dev.pocketkvm.ui.Group
import dev.pocketkvm.ui.Ink
import dev.pocketkvm.ui.Note
import dev.pocketkvm.ui.PickRow
import dev.pocketkvm.ui.Question
import dev.pocketkvm.ui.SliderRow
import dev.pocketkvm.ui.SwitchRow
import dev.pocketkvm.ui.keyboardInLandscape
import dev.pocketkvm.ui.Tone
import dev.pocketkvm.ui.Panel

private fun combo(vararg codes: String) = codes.toList()

private val everyday = listOf(
    combo("ControlLeft", "AltLeft", "Delete"), combo("AltLeft", "Tab"), combo("AltLeft", "F4"), combo("MetaLeft"),
    combo("MetaLeft", "KeyL"), combo("ControlLeft", "KeyW"), combo("AltLeft", "Enter"), combo("CapsLock"), combo("PrintScreen"), combo("Power"),
)
private val layouts = listOf(
    combo("MetaLeft", "Space"), combo("AltLeft", "ShiftLeft"), combo("ControlLeft", "ShiftLeft"), combo("ShiftLeft", "ShiftRight"),
)
private val consoles = (1..7).map { combo("ControlLeft", "AltLeft", "F$it") }

/** Linux "Magic SysRq": key to what it does. */
private val sysrq = listOf(
    "R" to "Take the keyboard back from the display server", "E" to "Ask all processes to end (SIGTERM)", "I" to "Kill all processes (SIGKILL)",
    "S" to "Write unsaved data to disk", "U" to "Remount disks read-only", "B" to "Reboot at once",
    "F" to "Kill the process using the most memory", "M" to "Print memory information", "D" to "Print held locks", "T" to "Print all tasks",
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ShortcutsPanel(kvm: Kvm) {
    val settings by kvm.settings.collectAsStateWithLifecycle()
    var ask by remember { mutableStateOf<Question?>(null) }

    @Composable
    fun Combos(list: List<List<String>>) = FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
    ) { list.forEach { c -> Act(c.joinToString(" ") { if (it == "ShiftRight") "Shift" else Keys.label(it) }) { kvm.shortcut(c) } } }

    Group { Combos(everyday) }
    Group("Switch the keyboard layout") { Combos(layouts) }
    Group("Linux consoles") { Combos(consoles) }
    Group("Linux SysRq") {
        Note("Works even when the system hangs, if the kernel allows it. R, E, I, S, U, B in that order is the gentlest forced reboot.")
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            sysrq.forEach { (key, what) ->
                val run = { kvm.shortcut(combo("AltLeft", "PrintScreen", "Key$key")) }
                SysRqRow(key, what) {
                    if (settings.askSysRq) ask = Question("SysRq + $key", "$what?", "Send", danger = key in "EIBF", action = run) else run()
                }
            }
        }
        SwitchRow("Ask before SysRq", settings.askSysRq) { on -> kvm.configure { it.copy(askSysRq = on) } }
    }
    Ask(ask) { ask = null }
}

@Composable
private fun SysRqRow(key: String, what: String, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(Ink.raised).clickable(role = Role.Button, onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 14.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Text(key, Modifier.width(30.dp), style = MaterialTheme.typography.titleMedium, color = Ink.accent)
    Text(what, style = MaterialTheme.typography.bodyMedium)
}

@Composable
fun TextPanel(kvm: Kvm, startOcr: () -> Unit) {
    val settings by kvm.settings.collectAsStateWithLifecycle()
    val state by kvm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var text by remember { mutableStateOf("") }
    var ask by remember { mutableStateOf<Question?>(null) }

    Group("Type text on the computer") {
        Column(Modifier.padding(horizontal = 16.dp)) {
            Field(
                text, { text = it }, "Text to type", single = settings.hidePaste,
                transform = if (settings.hidePaste) PasswordVisualTransformation() else VisualTransformation.None,
                options = KeyboardOptions(autoCorrectEnabled = false, keyboardType = if (settings.hidePaste) KeyboardType.Password else KeyboardType.Text),
                trailing = {
                    IconButton({ kvm.configure { it.copy(hidePaste = !it.hidePaste) } }) {
                        Icon(if (settings.hidePaste) Icons.Filled.Visibility else Icons.Filled.VisibilityOff, if (settings.hidePaste) "Show text" else "Hide text")
                    }
                },
            )
        }
        Buttons {
            Act("From clipboard", Modifier.weight(1f), Icons.Filled.ContentPaste) {
                val clip = context.getSystemService(android.content.ClipboardManager::class.java).primaryClip
                val t = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
                if (t.isNullOrEmpty()) kvm.notice("The clipboard is empty") else text = t
            }
            Act("Type it", Modifier.weight(1f), tone = Tone.MAIN, enabled = text.isNotEmpty() && state.keymaps != null) {
                val run = { kvm.paste(text); text = "" }
                if (settings.askPaste) ask = Question("Type ${text.length} characters?", "They go to whichever window is active on the computer.", "Type", action = run) else run()
            }
        }
        val maps = state.keymaps
        if (maps != null) {
            PickRow("Computer's keyboard layout", maps.available.map { it to it }, settings.keymap?.takeIf { it in maps.available } ?: maps.default) { m ->
                kvm.configure { it.copy(keymap = m) }
            }
        }
        SliderRow("Pause between keys", settings.pasteDelayMs, 0..200, 20, format = { "$it ms" }) { v -> kvm.configure { it.copy(pasteDelayMs = v) } }
        SwitchRow("Ask before typing", settings.askPaste) { on -> kvm.configure { it.copy(askPaste = on) } }
    }
    val ocr = state.ocr
    if (ocr?.enabled == true) {
        Divide()
        Group("Copy text from the picture") {
            Note("PiKVM reads the text itself; the picture doesn't leave it.")
            Buttons { Act("Select an area", Modifier.weight(1f), Icons.Filled.DocumentScanner, onClick = startOcr) }
            PickRow("Language", ocr.langs.available.map { it to it }, settings.ocrLang?.takeIf { it in ocr.langs.available } ?: ocr.langs.default.firstOrNull()) { l ->
                kvm.configure { it.copy(ocrLang = l) }
            }
        }
    }
    Ask(ask) { ask = null }
}

@Composable
fun InputPanel(kvm: Kvm, open: (Panel) -> Unit) {
    val s by kvm.settings.collectAsStateWithLifecycle()
    val state by kvm.state.collectAsStateWithLifecycle()
    val muted by kvm.muted.collectAsStateWithLifecycle()
    val hid = state.hid
    val ready = hid != null && hid.online && !hid.busy
    var ask by remember { mutableStateOf<Question?>(null) }

    Group {
        SwitchRow("Don't send any input", muted, detail = "Look without touching") { kvm.setMuted(it) }
        if (hid?.jiggler?.enabled == true) {
            SwitchRow("Keep the computer awake", hid.jiggler.active, detail = "PiKVM moves the mouse a little every ${hid.jiggler.interval} seconds") { on ->
                kvm.request("Mouse jiggler") { setHidParams(jiggler = on) }
            }
        }
    }
    Group("Touch") {
        ChoiceRow(null, listOf(dev.pocketkvm.core.TouchMode.TRACKPAD to "Touchpad", dev.pocketkvm.core.TouchMode.DIRECT to "Tap where you touch"), s.touchMode) { m -> kvm.configure { it.copy(touchMode = m) } }
        Note("When the touchpad is on screen, tapping the picture always clicks where you touch.")
        SwitchRow("Tap to click", s.tapToClick, detail = "On the touchpad. When off, only the buttons under it click") { on -> kvm.configure { it.copy(tapToClick = on) } }
        SliderRow("Pointer speed", (s.sensitivity * 10).toInt(), 1..30, format = { "${it / 10f}×" }) { v -> kvm.configure { it.copy(sensitivity = v / 10f) } }
        SliderRow("Scroll speed", s.scrollSpeed, 1..25) { v -> kvm.configure { it.copy(scrollSpeed = v) } }
        SwitchRow("Reverse scrolling", s.reverseScrollY) { on -> kvm.configure { it.copy(reverseScrollY = on) } }
        SwitchRow("Reverse sideways scrolling", s.reverseScrollX) { on -> kvm.configure { it.copy(reverseScrollX = on) } }
        SwitchRow("Show pointer marker", s.showPointer, detail = "Moves instantly, ahead of the video") { on -> kvm.configure { it.copy(showPointer = on) } }
        SwitchRow("Vibrate on touch", s.haptics) { on -> kvm.configure { it.copy(haptics = on) } }
        SwitchRow("Volume keys click", s.volumeKeysClick, detail = "Down is the left button, up is the right") { on -> kvm.configure { it.copy(volumeKeysClick = on) } }
    }
    Group("Typing") {
        SwitchRow("Type through PiKVM's layout", s.typeWithHostKeymap, detail = "Turn on if letters come out wrong because the computer isn't set to a US layout. Uses the layout chosen under Text.") { on ->
            kvm.configure { it.copy(typeWithHostKeymap = on) }
        }
        SwitchRow("Bad connection mode", s.badLink, detail = "PiKVM releases each key at once, so none gets stuck") { on -> kvm.configure { it.copy(badLink = on) } }
    }
    Group("Keyboard in landscape") {
        val style = s.keyboardInLandscape()
        ChoiceRow(null, listOf(LandscapeKeyboard.SEE_THROUGH to "See-through", LandscapeKeyboard.FLOATING to "Floating", LandscapeKeyboard.BELOW to "Below"), style) { v -> kvm.configure { it.copy(landscapeKeyboard = v) } }
        Note(
            when (style) {
                LandscapeKeyboard.SEE_THROUGH -> "Lies over the bottom of the picture, which keeps its size."
                LandscapeKeyboard.FLOATING -> "Move it by its bar, resize it by the arrows in its corner."
                LandscapeKeyboard.BELOW -> "The picture shrinks to make room."
            },
        )
        if (style != LandscapeKeyboard.BELOW) SliderRow("Key darkness", s.keyboardOpacity, 10..100, 10, format = { "$it%" }) { v -> kvm.configure { it.copy(keyboardOpacity = v) } }
    }
    Group("Hardware keyboard") {
        val magic = listOf("ControlRight", "AltRight", "ShiftRight", "MetaRight", "ControlLeft", "AltLeft", "ShiftLeft", "MetaLeft", "ContextMenu")
        PickRow("Shortcut key", magic.map { it to Keys.label(it) } + ("" to "Off"), s.magicKey) { k -> kvm.configure { it.copy(magicKey = k) } }
        Note("Press it, then the keys of a shortcut one after another. For combinations Android keeps to itself, such as Alt Tab.")
        SwitchRow("Swap left Ctrl and Caps Lock", s.swapCtrlCaps) { on -> kvm.configure { it.copy(swapCtrlCaps = on) } }
        SwitchRow("Match Caps Lock to this device", s.syncCaps) { on -> kvm.configure { it.copy(syncCaps = on) } }
    }
    Group("What PiKVM pretends to be") {
        val kb = hid?.keyboard?.outputs
        val names = mapOf("usb" to "USB", "ps2" to "PS/2", "disabled" to "Off", "usb_win98" to "Win98", "usb_rel" to "Relative")
        if (!kb?.available.isNullOrEmpty()) {
            ChoiceRow("Keyboard", kb!!.available.map { it to (names[it] ?: it) }, kb.active, ready) { v -> kvm.request("Keyboard mode") { setHidParams(keyboard = v) } }
        }
        val ms = hid?.mouse?.outputs
        if (state.isUnplugged(KvmClient.SECOND_MOUSE)) {
            Note("Only the ${if (ms?.active == "usb_rel") "relative" else "absolute"} mouse is turned on.")
            UsbPortButton(open)
        } else if (!ms?.available.isNullOrEmpty()) {
            ChoiceRow("Mouse", ms!!.available.map { it to if (it == "usb") "Absolute" else names[it] ?: it }, ms.active, ready) { v -> kvm.request("Mouse mode") { setHidParams(mouse = v) } }
            Note("Absolute suits desktops. Relative is for BIOS screens and games that ignore an absolute mouse.")
        }
        if (hid?.connected != null) {
            SwitchRow("Keyboard and mouse plugged in", hid.connected == true, ready) { on -> kvm.request("Keyboard and mouse") { setHidConnected(on) } }
        }
        GpioSwitchRow(kvm, KvmClient.USB_CABLE, "USB cable plugged in", "Turning this off unplugs PiKVM's USB from the computer.")
        Buttons {
            Act("Reset keyboard and mouse", Modifier.weight(1f), enabled = hid != null) {
                ask = Question("Reset keyboard and mouse?", "PiKVM reconnects them to the computer. This takes a moment.", "Reset") { kvm.request("Reset") { resetHid() } }
            }
        }
    }
    Group("Mouse details") {
        SliderRow("Send movement every", s.mouseIntervalMs, 10..100, 10, format = { "$it ms" }) { v -> kvm.configure { it.copy(mouseIntervalMs = v) } }
        SwitchRow("Combine small movements", s.squash, detail = "Relative mouse only") { on -> kvm.configure { it.copy(squash = on) } }
    }
    Ask(ask) { ask = null }
}

/** A built-in GPIO switch PiKVM exposes under a reserved name; absent on boards without it. */
@Composable
fun GpioSwitchRow(kvm: Kvm, channel: String, title: String, warnOff: String? = null) {
    val state by kvm.state.collectAsStateWithLifecycle()
    if (channel !in state.gpio?.model?.scheme?.outputs.orEmpty()) return
    val ch = state.gpio?.state?.outputs?.get(channel) ?: return
    var ask by remember { mutableStateOf<Question?>(null) }
    SwitchRow(title, ch.state, ch.online && !ch.busy) { on ->
        if (!on && warnOff != null) ask = Question("Are you sure?", warnOff, "Unplug", danger = true) { kvm.gpioSwitch(channel, false) }
        else kvm.gpioSwitch(channel, on)
    }
    Ask(ask) { ask = null }
}

@Composable
internal fun Mono(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, style = MaterialTheme.typography.bodySmall.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace))
