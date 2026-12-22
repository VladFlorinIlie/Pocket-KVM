package dev.pocketkvm.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Monitor
import androidx.compose.material.icons.filled.Settings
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
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.pocketkvm.core.parseDeviceUrl
import dev.pocketkvm.data.Here
import dev.pocketkvm.data.Device

@Composable
fun DevicesScreen(devices: List<Device>, open: (Device) -> Unit, edit: (Device?) -> Unit, settings: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Ink.ground), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 960.dp).fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 20.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Pocket KVM", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                IconButton(settings) { Icon(Icons.Filled.Settings, "App settings", tint = Ink.soft) }
                if (devices.isNotEmpty()) Act("Add", icon = Icons.Filled.Add) { edit(null) }
            }
            if (devices.isEmpty()) {
                Column(Modifier.fillMaxWidth().padding(20.dp).widthIn(max = 460.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Spacer(Modifier.height(32.dp))
                    Text("Control a computer through your PiKVM, from its BIOS to its desktop.", style = MaterialTheme.typography.titleLarge)
                    Text("Add the address you use for PiKVM in a browser. The app talks only to that address.", style = MaterialTheme.typography.bodyLarge, color = Ink.soft)
                    Act("Add your PiKVM", Modifier, Icons.Filled.Add, Tone.MAIN) { edit(null) }
                }
            } else {
                LazyVerticalGrid(GridCells.Adaptive(300.dp), contentPadding = PaddingValues(16.dp, 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(devices, { it.id }) { d ->
                        Row(
                            Modifier.clip(MaterialTheme.shapes.large).background(Ink.panel).clickable(onClickLabel = "Connect") { open(d) }.heightIn(min = 76.dp).padding(start = 18.dp, end = 6.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            Icon(Icons.Filled.Monitor, null, Modifier.size(26.dp), tint = Ink.accent)
                            Column(Modifier.weight(1f)) {
                                Text(d.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${d.user} at ${d.address.substringAfter("://").trimEnd('/')}", style = MaterialTheme.typography.bodySmall, color = Ink.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            IconButton({ edit(d) }) { Icon(Icons.Filled.Edit, "Edit ${d.title}", tint = Ink.soft) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun EditDeviceScreen(device: Device?, save: (Device, String?) -> Unit, remove: (Device) -> Unit, back: () -> Unit) {
    val start = remember { device ?: Device() }
    var name by remember { mutableStateOf(start.name) }
    var address by remember { mutableStateOf(start.address) }
    var user by remember { mutableStateOf(start.user) }
    // Null means "leave as it is"; a stored password is never shown
    var password by remember { mutableStateOf<String?>(if (device == null) "" else null) }
    var twoFactor by remember { mutableStateOf(start.twoFactor) }
    var ask by remember { mutableStateOf<Question?>(null) }
    val url = parseDeviceUrl(address)
    val complete = url != null && user.isNotBlank()
    fun done() { if (complete) save(start.copy(name = name.trim(), address = url.toString(), user = user, twoFactor = twoFactor), password) }
    OnEscape(back)

    Box(Modifier.fillMaxSize().background(Ink.ground), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxSize()) {
            Row(Modifier.fillMaxWidth().height(60.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                Text(if (device == null) "Add a PiKVM" else "Edit ${start.title}", style = MaterialTheme.typography.titleLarge)
            }
            Scrolling(Modifier.weight(1f).fillMaxWidth()) {
                val side = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                Field(
                    address, { address = it }, "Address", side, placeholder = "pikvm.local or 192.168.1.20", options = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                    error = address.isNotBlank() && url == null,
                    supporting = when {
                        address.isNotBlank() && url == null -> "This doesn't look like an address"
                        url != null && !url.isHttps -> "Without https, your password and everything on screen can be read on the way. Only do this inside a VPN."
                        else -> "The same one you open in a browser"
                    },
                    onEnter = ::done, focused = device == null,
                )
                Field(name, { name = it }, "Name (optional)", side, onEnter = ::done, placeholder = "Workstation", options = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
                Field(user, { user = it.trim() }, "User name", side, onEnter = ::done, options = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii))
                Field(
                    password.orEmpty(), { password = it }, if (device?.password != null && password == null) "Password (unchanged)" else "Password", side, transform = PasswordVisualTransformation(), options = KeyboardOptions(keyboardType = KeyboardType.Password),
                    supporting = if (Here.windows) "Encrypted by Windows, for your account on this computer" else "Encrypted, with a key only your account can read", onEnter = ::done,
                )
                SwitchRow("Two-factor code", twoFactor, detail = "Asks for the code from your authenticator app when signing in") { twoFactor = it }
                if (device?.pin != null) Note("The app accepts only the certificate you confirmed for this address. Changing the address asks again.")
                Buttons(Modifier.padding(top = 8.dp)) {
                    Act("Cancel", Modifier.weight(1f), onClick = back)
                    Act("Save", Modifier.weight(1f), tone = Tone.MAIN, enabled = complete, onClick = ::done)
                }
                if (device != null) Buttons { Act("Remove from this app", Modifier.weight(1f), tone = Tone.DANGER) { ask = Question("Remove ${start.title}?", "Its login is deleted from this computer. PiKVM itself is not changed.", "Remove", danger = true) { remove(start) } } }
            }
        }
    }
    Ask(ask) { ask = null }
}
