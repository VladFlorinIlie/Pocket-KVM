package dev.pocketkvm.ui.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pocketkvm.core.ClickDelays
import dev.pocketkvm.core.SwitchColor
import dev.pocketkvm.core.SwitchPort
import dev.pocketkvm.core.SwitchState
import dev.pocketkvm.session.Kvm
import dev.pocketkvm.ui.Act
import dev.pocketkvm.ui.Ask
import dev.pocketkvm.ui.Buttons
import dev.pocketkvm.ui.Dot
import dev.pocketkvm.ui.Field
import dev.pocketkvm.ui.Group
import dev.pocketkvm.ui.Ink
import dev.pocketkvm.ui.Note
import dev.pocketkvm.ui.PickRow
import dev.pocketkvm.ui.Question
import dev.pocketkvm.ui.SliderRow
import dev.pocketkvm.ui.SwitchRow
import dev.pocketkvm.ui.Tone
import dev.pocketkvm.ui.copyText

fun SwitchPort.title(index: Int): String = name.ifBlank { "Host ${index + 1}" }

@Composable
fun SwitchPanel(kvm: Kvm) {
    val state by kvm.state.collectAsStateWithLifecycle()
    val s by kvm.settings.collectAsStateWithLifecycle()
    val sw = state.switch ?: return
    var open by remember { mutableStateOf<Int?>(null) }
    var ask by remember { mutableStateOf<Question?>(null) }

    val fw = sw.model.units.firstOrNull()?.firmware
    if (fw != null && (fw.devbuild || fw.version < sw.model.firmware.version)) Note("A firmware update is available for the Switch. See docs.pikvm.org/switch.", color = Ink.warn)

    fun activate(i: Int) {
        val go = { kvm.request("Switch") { switchPort(i) } }
        if (state.msd?.drive?.connected == true && s.askSwitchWithDrive) {
            ask = Question("Switch while the drive is plugged in?", "The current computer loses the virtual drive. That breaks an installation or a live system running from it.", "Switch", danger = true, action = go)
        } else go()
    }

    sw.model.ports.forEachIndexed { i, p ->
        if (i == 0 || sw.model.ports[i - 1].unit != p.unit) {
            if (sw.model.units.size > 1) Text("Unit ${p.unit + 1}", Modifier.padding(16.dp, 12.dp, 16.dp, 0.dp), style = MaterialTheme.typography.titleSmall, color = Ink.soft)
            val upOn = sw.beacons.uplinks.getOrElse(p.unit) { false }
            val downOn = sw.beacons.downlinks.getOrElse(p.unit) { false }
            if (sw.model.units.size > 1) Buttons {
                Act(if (upOn) "Uplink light off" else "Uplink light", Modifier.weight(1f)) { kvm.request("Light") { switchBeacon(!upOn, uplink = p.unit) } }
                Act(if (downOn) "Downlink light off" else "Downlink light", Modifier.weight(1f)) { kvm.request("Light") { switchBeacon(!downOn, downlink = p.unit) } }
            }
        }
        val active = sw.summary.activePort == i
        Row(
            Modifier.fillMaxWidth().clickable(onClickLabel = "Switch to ${p.title(i)}") { activate(i) }.heightIn(min = 60.dp).padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            RadioButton(active, null)
            Column(Modifier.weight(1f)) {
                Text(p.title(i), style = MaterialTheme.typography.bodyLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Lamp("Video", sw.video.links.getOrElse(i) { false })
                    Lamp("USB", sw.usb.links.getOrElse(i) { false })
                    Lamp("Power", sw.atx.leds.power.getOrElse(i) { false }, busy = sw.atx.busy.getOrElse(i) { false })
                }
            }
            IconButton({ open = if (open == i) null else i }) { Icon(if (open == i) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, "Options for ${p.title(i)}") }
        }
        if (open == i) Column(Modifier.padding(horizontal = 8.dp).clip(MaterialTheme.shapes.large).background(Ink.ground).padding(vertical = 8.dp)) {
            PowerButtons(!sw.atx.busy.getOrElse(i) { false }, s.askPower, " of ${p.title(i)}") { b -> kvm.request("Power") { switchAtxClick(i, b) } }
            val beacon = sw.beacons.ports.getOrElse(i) { false }
            SwitchRow("Blink this port's light", beacon) { on -> kvm.request("Light") { switchBeacon(on, port = i) } }
            PortSettings(kvm, sw, i, p)
        }
    }
    Group("Safety") {
        SwitchRow("Ask before switching with a drive plugged in", s.askSwitchWithDrive) { on -> kvm.configure { it.copy(askSwitchWithDrive = on) } }
        SwitchRow("Ask before pressing power buttons", s.askPower) { on -> kvm.configure { it.copy(askPower = on) } }
    }
    EdidGroup(kvm, sw)
    ColorGroup(kvm, sw)
    Ask(ask) { ask = null }
}

@Composable
private fun Lamp(name: String, on: Boolean, busy: Boolean = false) = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
    Dot(if (busy) Ink.warn else if (on) Ink.on else Ink.line)
    Text(name, style = MaterialTheme.typography.labelMedium, color = Ink.soft)
}

@Composable
private fun PortSettings(kvm: Kvm, sw: SwitchState, i: Int, p: SwitchPort) {
    val used = sw.edids.used.getOrElse(i) { "default" }
    var name by remember(p) { mutableStateOf(p.name) }
    var edid by remember(p, used) { mutableStateOf(used) }
    var dummy by remember(p) { mutableStateOf(p.video.dummy) }
    var delays by remember(p) { mutableStateOf(p.atx.clickDelays) }
    val lim = sw.model.limits.atx.clickDelays
    val fw = sw.model.units.getOrNull(p.unit)?.firmware
    val canDummy = fw != null && (fw.devbuild || fw.version >= 8)
    Column(Modifier.padding(horizontal = 16.dp)) { Field(name, { name = it }, "Name", placeholder = "Host ${i + 1}") }
    PickRow("Monitor identity (EDID)", sw.edids.all.map { it.key to it.value.name }, edid) { edid = it }
    if (canDummy) SwitchRow("Pretend a display is attached", dummy, detail = "Also while another port is active") { dummy = it }
    @Composable
    fun delay(title: String, v: Double, min: Double, max: Double, set: (Double) -> ClickDelays) =
        SliderRow(title, (v * 2).toInt(), (min * 2).toInt()..(max * 2).toInt(), format = { "%.1f s".format(it / 2.0) }) { delays = set(it / 2.0) }
    delay("Power press", delays.power, lim.power.min, lim.power.max) { delays.copy(power = it) }
    delay("Force-off press", delays.powerLong, lim.powerLong.min, lim.powerLong.max) { delays.copy(powerLong = it) }
    delay("Reset press", delays.reset, lim.reset.min, lim.reset.max) { delays.copy(reset = it) }
    Buttons {
        Act("Default times", Modifier.weight(1f)) { delays = ClickDelays(lim.power.default, lim.powerLong.default, lim.reset.default) }
        Act("Save port", Modifier.weight(1f), tone = Tone.MAIN) { kvm.request("Port settings") { switchPortParams(i, name.trim(), edid, dummy.takeIf { canDummy }, delays) } }
    }
}

@Composable
private fun EdidGroup(kvm: Kvm, sw: SwitchState) {
    val context = LocalContext.current
    var id by remember { mutableStateOf("default") }
    var adding by remember { mutableStateOf(false) }
    var ask by remember { mutableStateOf<Question?>(null) }
    val e = sw.edids.all[id] ?: sw.edids.all["default"] ?: return
    Group("Monitor identities (EDID)") {
        PickRow("Show", sw.edids.all.map { it.key to it.value.name }, id) { id = it }
        val p = e.parsed
        if (p != null) Note(
            listOfNotNull(
                "Maker ${p.mfcId}", "product 0x%X".format(p.productId), "serial 0x%X".format(p.serial), p.monitorName?.let { "name $it" },
                p.monitorSerial?.let { "serial text $it" }, if (p.audio) "with audio" else "no audio",
            ).joinToString(", "),
        )
        Buttons {
            Act("Copy data", Modifier.weight(1f)) { copyText(context, e.data.chunked(32).joinToString("\n")); kvm.notice("EDID copied") }
            Act("Delete", Modifier.weight(1f), tone = Tone.DANGER, enabled = id != "default") {
                ask = Question("Delete ${e.name}?", "Ports that use it go back to the default.", "Delete", danger = true) { kvm.request("EDID") { removeEdid(id) }; id = "default" }
            }
        }
        if (!adding) Buttons { Act("Add an EDID", Modifier.weight(1f)) { adding = true } } else {
            var name by remember { mutableStateOf("") }
            var hex by remember { mutableStateOf("") }
            val clean = hex.filterNot(Char::isWhitespace)
            val valid = clean.length in setOf(256, 512) && clean.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }
            Column(Modifier.padding(horizontal = 16.dp)) {
                Field(name, { name = it }, "Name")
                Field(hex, { hex = it }, "Data as hex", single = false, error = hex.isNotEmpty() && !valid, supporting = "${clean.length} of 512 digits")
            }
            Buttons {
                Act("Cancel", Modifier.weight(1f)) { adding = false }
                Act("Add", Modifier.weight(1f), tone = Tone.MAIN, enabled = valid && name.isNotBlank()) { kvm.request("EDID") { createEdid(name.trim(), clean) }; adding = false }
            }
        }
    }
    Ask(ask) { ask = null }
}

private val roles = listOf("inactive" to "Other ports", "active" to "Active port", "flashing" to "Updating", "beacon" to "Locator light", "bootloader" to "Bootloader")
private val swatches = listOf(0xFF0000, 0xFF8000, 0xFFFF00, 0x00FF00, 0x00FFFF, 0x0060FF, 0x8000FF, 0xFF00A0, 0xFFFFFF)

@Composable
private fun ColorGroup(kvm: Kvm, sw: SwitchState) = Group("Light colours") {
    roles.forEach { (role, title) ->
        val c = sw.colors[role] ?: return@forEach
        var open by remember { mutableStateOf(false) }
        Row(Modifier.fillMaxWidth().clickable { open = !open }.heightIn(min = 48.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Box(Modifier.size(24.dp).clip(MaterialTheme.shapes.extraSmall).background(Color(c.red, c.green, c.blue)))
        }
        if (open) {
            fun set(next: SwitchColor?) = kvm.request("Colour") { switchColor(role, next) }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                swatches.forEach { rgb ->
                    Box(Modifier.size(32.dp).clip(MaterialTheme.shapes.small).background(Color(0xFF000000 or rgb.toLong())).clickable(onClickLabel = "Use this colour") {
                        set(c.copy(red = rgb shr 16, green = (rgb shr 8) and 0xFF, blue = rgb and 0xFF))
                    })
                }
            }
            SliderRow("Red", c.red, 0..255) { set(c.copy(red = it)) }
            SliderRow("Green", c.green, 0..255) { set(c.copy(green = it)) }
            SliderRow("Blue", c.blue, 0..255) { set(c.copy(blue = it)) }
            SliderRow("Brightness", c.brightness, 0..255) { set(c.copy(brightness = it)) }
            Buttons { Act("Back to default", Modifier.weight(1f)) { set(null) } }
        }
    }
}
