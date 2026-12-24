package dev.pocketkvm.ui.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.pocketkvm.core.GpioItem
import kotlinx.coroutines.launch
import dev.pocketkvm.core.MsdImage
import dev.pocketkvm.core.driveSwitch
import dev.pocketkvm.core.folderSwitch
import dev.pocketkvm.core.usbCable
import dev.pocketkvm.session.Exchange
import dev.pocketkvm.session.Kvm
import dev.pocketkvm.session.Sticks
import dev.pocketkvm.session.Transfer
import dev.pocketkvm.ui.Act
import dev.pocketkvm.ui.Ask
import dev.pocketkvm.ui.Buttons
import dev.pocketkvm.ui.ChoiceRow
import dev.pocketkvm.ui.Divide
import dev.pocketkvm.ui.Dot
import dev.pocketkvm.ui.Field
import dev.pocketkvm.ui.Group
import dev.pocketkvm.ui.Ink
import dev.pocketkvm.ui.LocalFiles
import dev.pocketkvm.ui.Note
import dev.pocketkvm.ui.Panel
import dev.pocketkvm.ui.PickRow
import dev.pocketkvm.ui.Question
import dev.pocketkvm.ui.SwitchRow
import dev.pocketkvm.ui.Tone
import dev.pocketkvm.ui.askToPack
import dev.pocketkvm.ui.size as fileSize
import java.text.DateFormat
import java.util.Date

/** The three buttons of a PC case. */
@Composable
fun PowerButtons(enabled: Boolean, ask: Boolean, where: String, click: (String) -> Unit) {
    var q by remember { mutableStateOf<Question?>(null) }
    fun press(button: String, title: String, text: String, confirm: String) {
        if (ask) q = Question(title, text, confirm, danger = button != "power") { click(button) } else click(button)
    }
    Buttons {
        Act("Power", Modifier.weight(1f), Icons.Filled.PowerSettingsNew, enabled = enabled) {
            press("power", "Press the power button$where?", "Turns the computer on, or asks it to shut down or sleep.", "Press")
        }
        Act("Reset", Modifier.weight(1f), Icons.Filled.RestartAlt, enabled = enabled) {
            press("reset", "Press the reset button$where?", "The computer restarts at once. Unsaved work is lost.", "Reset")
        }
    }
    Buttons {
        Act("Hold power to force off", Modifier.weight(1f), tone = Tone.DANGER, enabled = enabled) {
            press("power_long", "Force the computer off$where?", "Same as holding the power button. Unsaved work is lost.", "Force off")
        }
    }
    Ask(q) { q = null }
}

@Composable
fun PowerPanel(kvm: Kvm) {
    val state by kvm.state.collectAsState()
    val s by kvm.settings.collectAsState()
    val atx = state.atx
    if (atx != null && state.hasAtx) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Dot(if (atx.busy) Ink.warn else if (atx.leds.power) Ink.on else Ink.line)
            Text(if (atx.busy) "Pressing" else if (atx.leds.power) "The computer is on" else "The computer is off", style = MaterialTheme.typography.titleMedium)
            Dot(if (atx.leds.hdd) Ink.bad else Ink.line, Modifier.padding(start = 12.dp))
            Text("Disk", style = MaterialTheme.typography.bodySmall, color = Ink.soft)
        }
        PowerButtons(!atx.busy, s.askPower, "", kvm::atx)
        SwitchRow("Ask before pressing", s.askPower) { on -> kvm.configure { it.copy(askPower = on) } }
    } else if (!state.hasSwitch) {
        Note("PiKVM has no power wiring to this computer (ATX is off).")
    }
    if ("__wol__" in state.gpio?.model?.scheme?.outputs.orEmpty()) {
        Group("Wake over the network") {
            Buttons { Act("Send Wake-on-LAN", Modifier.weight(1f)) { kvm.gpioPulse("__wol__") } }
        }
    }
}

@Composable
fun TransferCard(t: Transfer, cancel: () -> Unit) {
    Column(Modifier.padding(16.dp, 8.dp).fillMaxWidth().clip(MaterialTheme.shapes.medium).background(Ink.raised).padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("${t.title}: ${t.name}", style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
        if (t.total > 0) LinearProgressIndicator({ (t.done.toFloat() / t.total).coerceIn(0f, 1f) }, Modifier.fillMaxWidth()) else LinearProgressIndicator(Modifier.fillMaxWidth())
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (t.total > 0) "${fileSize(t.done)} of ${fileSize(t.total)}" else fileSize(t.done), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = Ink.soft)
            Act("Cancel", onClick = cancel)
        }
    }
}

@Composable
fun DrivePanel(kvm: Kvm, open: (Panel) -> Unit) {
    val state by kvm.state.collectAsState()
    val s by kvm.settings.collectAsState()
    val transfer by kvm.transfer.collectAsState()
    val msd = state.msd ?: return
    val d = msd.drive
    val image = d.image
    val ready = msd.online && !msd.busy && !d.connected
    var filter by remember { mutableStateOf("") }
    var ask by remember { mutableStateOf<Question?>(null) }
    var adding by remember { mutableStateOf<String?>(null) }
    var partition by remember { mutableStateOf("") }
    val files = LocalFiles.current

    val switch = state.driveSwitch
    if (!msd.online) {
        Note(if (switch == null) "The virtual drive is offline. If it is turned off in PiKVM's configuration, the guide shows how to start it from here." else "The virtual drive is stopped. The remote computer doesn't see it.", color = Ink.warn)
        if (switch != null) {
            // Only the add-on for the USB port can tell whether there is room
            val port = if (state.folderSwitch != null) rememberPort(kvm).port else null
            val drive = port?.drive
            if (drive != null) NoRoom(port, drive, open)
            Buttons { Act("Start the drive", Modifier.weight(1f), tone = Tone.MAIN, enabled = !switch.busy && (drive == null || port.missing(drive) == 0)) { kvm.request("Start the drive") { startDrive() } } }
            Note("PiKVM's USB is reconnected for that, so keyboard and mouse are away for a few seconds.")
        }
        return
    }
    Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Dot(if (d.connected) Ink.on else Ink.line)
        Column(Modifier.weight(1f)) {
            Text(image?.name ?: "No image chosen", style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(
                    if (d.connected) "Plugged into the remote computer" else "Not plugged in",
                    image?.let { if (it.proto == "storage") null else "${it.proto.uppercase()} stream" }, image?.let { fileSize(it.size) },
                ).joinToString("  ·  "),
                style = MaterialTheme.typography.bodySmall, color = Ink.soft,
            )
        }
    }
    Buttons(Modifier.padding(top = 4.dp)) {
        if (d.connected) Act("Unplug", Modifier.weight(1f), enabled = msd.online && !msd.busy) { kvm.request("Unplug") { setDriveConnected(false) } }
        else Act("Plug into the remote computer", Modifier.weight(1f), tone = Tone.MAIN, enabled = ready && image != null) { kvm.request("Plug in") { plugDriveIn(d.cdrom, state.usbCable) } }
    }
    if (switch != null) {
        Buttons { Act("Stop the drive", Modifier.weight(1f), enabled = !msd.busy && !switch.busy && transfer == null) { kvm.request("Stop the drive") { stopDrive(d.connected) } } }
        Note("Stopping hides the drive from the remote computer. Keyboard and mouse are away for a few seconds.")
    }
    transfer?.let { TransferCard(it, kvm::cancelTransfer) }
    val up = msd.storage.uploading
    if (up != null && transfer == null) Note("Someone else is uploading ${up.name}: ${fileSize(up.written)} of ${fileSize(up.size)}", color = Ink.warn)
    if (msd.storage.downloading != null && transfer == null) Note("Someone is downloading ${msd.storage.downloading!!.name}")
    val isExchange = Exchange.isStick(image)
    if (isExchange) Note(if (s.exchange) "This is the stick of the file exchange. Its own menu brings the files back." else "This is the stick of the file exchange, which is turned off in App settings.")
    if (image != null && !image.complete && up == null) Note("This image is incomplete. The upload may have been interrupted.", color = Ink.bad)

    ChoiceRow("Show it as", listOf(true to "CD/DVD", false to "USB stick"), d.cdrom, ready && image?.cdromable != false) { v -> kvm.request("Drive type") { setCdrom(v) } }
    if (image != null && !image.cdromable) Note("Too big for a DVD, so only a USB stick will work.")
    if (!d.connected && image != null) Note(
        if (state.usbCable != null) "When this changes, plugging in also reconnects PiKVM's USB for two seconds. The remote computer notices the change only then."
        else "The remote computer may notice a change here only after PiKVM's USB cable was out for a moment.",
    )
    SwitchRow("Let the remote computer write to it", d.rw, ready && !d.cdrom && image?.writable != false, detail = if (d.rw) "Changes are saved into the image" else null) { v -> kvm.request("Writable") { setWritable(v) } }

    Group("Images on PiKVM") {
        val names = msd.storage.images.values.filter { filter.isBlank() || it.name.contains(filter.trim(), true) }
            .let { l -> if (s.drivesByDate) l.sortedByDescending { it.modTs } else l.sortedBy { it.name.lowercase() } }
        if (msd.storage.images.size > 6) Column(Modifier.padding(horizontal = 16.dp)) { Field(filter, { filter = it }, "Find an image") }
        if (msd.storage.images.size > 1) ChoiceRow(null, listOf(false to "By name", true to "Newest first"), s.drivesByDate) { v -> kvm.configure { it.copy(drivesByDate = v) } }
        ImageRow(null, image == null, ready) { kvm.request("Eject") { selectImage("") } }
        names.forEach { i -> ImageRow(i, image?.inStorage == true && image.name == i.name, ready) { kvm.request("Choose image") { selectImage(i.name) } } }
        if (names.isEmpty() && filter.isNotBlank()) Note("Nothing matches \"$filter\".")
        if (image?.inStorage == true) Buttons {
            Act("Download", Modifier.weight(1f), Icons.Filled.Download, enabled = ready && transfer == null) { files.save("Save the image", image.name.substringAfterLast('/')) { kvm.download(image.name, it) } }
            Act("Delete", Modifier.weight(1f), Icons.Filled.Delete, Tone.DANGER, ready && image.removable) {
                ask = Question("Delete ${image.name}?", "It is removed from PiKVM's storage for good." + if (isExchange) " Files on it that you haven't taken back are lost." else "", "Delete", danger = true) { kvm.request("Delete") { removeImage(image.name) } }
            }
        }
    }
    Group("Add an image") {
        val writable = msd.storage.parts.filter { (name, p) -> name.isEmpty() || p.writable }.keys.sorted()
        if (writable.size > 1) PickRow("Store on", writable.map { it to it.ifEmpty { "Internal storage" } }, partition) { partition = it }
        Buttons { Act("Upload from this computer", Modifier.weight(1f), Icons.Filled.Upload, enabled = ready && transfer == null) { files.open("Choose an image") { kvm.upload(it, partition) } } }
        if (s.packFiles) Buttons {
            val scope = rememberCoroutineScope()
            Act("Files as a USB stick", Modifier.weight(1f), Icons.Filled.Usb, enabled = msd.online && !msd.busy && transfer == null && (!d.connected || Sticks.old(msd)?.plugged == true)) {
                files.openSeveral("Choose the files") { l -> scope.launch { askToPack(kvm, l, partition, {}) { ask = it } } }
            }
        }
        Note(if (s.packFiles) "Or drop an image, files or folders anywhere on this window." else "Or drop the file anywhere on this window.")
        Buttons {
            Act("From a link", Modifier.weight(1f), Icons.Filled.Cloud, enabled = ready && transfer == null) { adding = if (adding == "url") null else "url" }
            Act("Network image", Modifier.weight(1f), Icons.Filled.Storage, enabled = ready) { adding = if (adding == "remote") null else "remote" }
        }
        if (adding == "url") LinkForm { url -> kvm.uploadUrl(url, partition); adding = null }
        if (adding == "remote") RemoteForm { url, user, pass, verify -> kvm.request("Network image") { bindRemote(url, user, pass, verify) }; adding = null }
        msd.storage.parts.toSortedMap().forEach { (name, p) ->
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text((name.ifEmpty { "Internal storage" }) + if (p.writable) "" else " (read-only)", style = MaterialTheme.typography.bodyMedium)
                LinearProgressIndicator({ if (p.size > 0) (1f - p.free.toFloat() / p.size) else 0f }, Modifier.fillMaxWidth().padding(vertical = 6.dp), drawStopIndicator = {})
                Text("${fileSize(p.free)} free of ${fileSize(p.size)}", style = MaterialTheme.typography.bodySmall, color = Ink.soft)
            }
        }
    }
    Divide()
    Buttons {
        Act("Reset the virtual drive", Modifier.weight(1f), enabled = msd.enabled && !msd.busy) {
            ask = Question("Reset the virtual drive?", "It is unplugged and its settings start over. Images stay.", "Reset") { kvm.request("Reset drive") { resetDrive() } }
        }
    }
    Ask(ask) { ask = null }
}

@Composable
private fun ImageRow(i: MsdImage?, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick).heightIn(min = 40.dp).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(selected, null, enabled = enabled)
        Column(Modifier.weight(1f)) {
            Text(i?.name ?: "None", style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (i != null) Text(
                listOfNotNull(
                    fileSize(i.size), if (i.modTs > 0) DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date((i.modTs * 1000).toLong())) else null,
                    if (!i.writable) "read-only" else null, if (!i.complete) "incomplete" else null,
                ).joinToString("  ·  "),
                style = MaterialTheme.typography.bodySmall, color = if (i.complete) Ink.soft else Ink.bad,
            )
        }
        if (i != null) Icon(if (i.name.endsWith(".iso", true)) Icons.Filled.Album else Icons.Filled.Storage, null, Modifier.size(20.dp), tint = Ink.soft)
    }
}

@Composable
private fun LinkForm(go: (String) -> Unit) = Column(Modifier.padding(horizontal = 16.dp)) {
    var url by remember { mutableStateOf("") }
    Field(url, { url = it.trim() }, "Link to an image", placeholder = "https://example.org/linux.iso", options = KeyboardOptions(keyboardType = KeyboardType.Uri), supporting = "PiKVM downloads it by itself, not through this computer.")
    Act("Download to PiKVM", Modifier.fillMaxWidth(), tone = Tone.MAIN, enabled = url.contains("://")) { go(url) }
}

@Composable
private fun RemoteForm(go: (String, String, String, Boolean) -> Unit) = Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    var url by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var verify by remember { mutableStateOf(true) }
    Field(url, { url = it.trim() }, "Address of the image", placeholder = "smb://nas/iso/linux.iso", options = KeyboardOptions(keyboardType = KeyboardType.Uri), supporting = "http, https, smb, nfs, sftp or nbd. It is read over the network as the computer needs it.")
    Field(user, { user = it }, "User name (optional)")
    Field(pass, { pass = it }, "Password (optional)", transform = PasswordVisualTransformation(), options = KeyboardOptions(keyboardType = KeyboardType.Password))
    SwitchRow("Check the server's certificate", verify) { verify = it }
    Act("Use this image", Modifier.fillMaxWidth(), tone = Tone.MAIN, enabled = url.contains("://")) { go(url, user, pass, verify) }
}

/** Labels may contain HTML meant for the web UI. */
internal fun plain(text: String): String = text.replace(Regex("<[^>]*>"), "").replace("&nbsp;", " ").replace("&amp;", "&").trim()

private fun ledColor(name: String) = when (name) { "red" -> Ink.bad; "yellow" -> Ink.warn; else -> Ink.on }

@Composable
fun GpioPanel(kvm: Kvm) {
    val state by kvm.state.collectAsState()
    val g = state.gpio ?: return
    var ask by remember { mutableStateOf<Question?>(null) }
    fun guarded(i: GpioItem, title: String, run: () -> Unit) {
        if (i.confirm) ask = Question("$title?", "Are you sure you want to do this?", "Yes", action = run) else run()
    }
    g.model.view.table.forEach { row ->
        if (row == null) { Divide(); return@forEach }
        val labels = row.filter { it.type == "label" }.joinToString(" ") { plain(it.text) }
        val lone = row.size == 1 && row[0].type == "label"
        if (lone) {
            Text(labels, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.titleSmall, color = Ink.soft)
            return@forEach
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(labels, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            row.forEach { i ->
                when (i.type) {
                    "input" -> Dot(if (g.state.inputs[i.channel]?.state == true) ledColor(i.color) else Ink.line, Modifier.size(12.dp), "${i.channel} indicator")
                    "output" -> {
                        val ch = g.state.outputs[i.channel]
                        val scheme = g.model.scheme.outputs[i.channel] ?: return@forEach
                        val on = ch?.online == true && !ch.busy
                        if (scheme.switch) {
                            androidx.compose.material3.Switch(ch?.state == true, { v -> guarded(i, labels.ifEmpty { i.channel }) { kvm.gpioSwitch(i.channel, v) } }, enabled = on)
                        }
                        if (scheme.pulse.delay > 0) Act(plain(i.text).ifEmpty { "Press" }, enabled = on) { guarded(i, plain(i.text)) { kvm.gpioPulse(i.channel) } }
                    }
                }
            }
        }
    }
    Ask(ask) { ask = null }
}
