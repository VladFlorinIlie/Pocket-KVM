package dev.pocketkvm.ui.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Album
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pocketkvm.core.KvmClient
import dev.pocketkvm.core.SharedFolder
import dev.pocketkvm.core.UsbControl
import dev.pocketkvm.core.UsbFunction
import dev.pocketkvm.core.UsbPort
import dev.pocketkvm.core.UsbPort.Companion.slots
import dev.pocketkvm.session.Kvm
import dev.pocketkvm.ui.Act
import dev.pocketkvm.ui.Buttons
import dev.pocketkvm.ui.Ink
import dev.pocketkvm.ui.Note
import dev.pocketkvm.ui.Panel
import dev.pocketkvm.ui.SwitchRow
import java.io.IOException
import kotlinx.coroutines.delay

/** What a menu knows of the port so far. [asked] is false until PiKVM has answered once. */
internal data class KnownPort(val asked: Boolean = false, val port: UsbPort? = null, val problem: String? = null)

/** Asks again whenever something changes, and now and then because it can change elsewhere too. */
@Composable
internal fun rememberPort(kvm: Kvm): KnownPort {
    val state by kvm.state.collectAsStateWithLifecycle()
    val busy by kvm.usbBusy.collectAsStateWithLifecycle()
    var known by remember { mutableStateOf(KnownPort()) }
    LaunchedEffect(kvm, state.gpio?.state?.outputs, busy) {
        while (true) {
            known = try { KnownPort(true, kvm.usb.port()) } catch (e: IOException) { known.copy(problem = e.message) }
            delay(if (known.port == null) 3000 else 10_000)
        }
    }
    return known
}

/** One box for each slot, those in use filled. */
@Composable
private fun SlotBar(port: UsbPort) = Row(
    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).clearAndSetSemantics {}, horizontalArrangement = Arrangement.spacedBy(4.dp),
) { repeat(maxOf(port.slots, port.used)) { i -> Box(Modifier.weight(1f).height(8.dp).clip(MaterialTheme.shapes.extraSmall).background(if (i >= port.slots) Ink.bad else if (i < port.used) Ink.accent else Ink.line)) } }

/** Says that [f] doesn't fit on the port now, and leads to where that can be changed. */
@Composable
internal fun NoRoom(port: UsbPort, f: UsbFunction, open: (Panel) -> Unit) {
    Note((port.refusal(f) ?: return) + ".", color = Ink.warn)
    UsbPortButton(open)
}

@Composable
internal fun UsbPortButton(open: (Panel) -> Unit) = Buttons { Act("Open USB port", Modifier.weight(1f)) { open(Panel.USB) } }

/** What PiKVM shows to the computer and the slots each of it takes. What has a menu of its own is turned on and off only there. */
@Composable
fun UsbPanel(kvm: Kvm, open: (Panel) -> Unit) {
    val busy by kvm.usbBusy.collectAsStateWithLifecycle()
    val known = rememberPort(kvm)
    known.problem?.let { Note("PiKVM doesn't answer: $it", color = Ink.warn) }
    val port = known.port ?: return Note(if (known.asked) UsbControl.NO_ADD_ON.replaceFirstChar(Char::uppercase) + "." else "Asking PiKVM …", color = if (known.asked) Ink.warn else Ink.soft)

    Text("${port.used} of ${port.slots} slots in use", Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp), style = MaterialTheme.typography.titleMedium)
    SlotBar(port)
    Note("PiKVM's USB cable has room for only so many. What is on here, the computer sees as plugged in.")

    // The shared folder is for the desktop app. While it is on, it counts here too and can be turned off
    val (own, here) = port.functions.filter { it.name != SharedFolder.SWITCH || it.plugged }.partition { it.name in MENUS }
    here.filter { it.essential }.forEach { f ->
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(f.title, style = MaterialTheme.typography.bodyLarge)
                Text(slots(f.slots), style = MaterialTheme.typography.bodySmall, color = Ink.soft)
            }
            Text("Always on", style = MaterialTheme.typography.bodySmall, color = Ink.soft)
        }
    }
    here.filter { !it.essential }.forEach { f ->
        val can = kvm.usb.canSwitch(f)
        val missing = port.missing(f)
        SwitchRow(
            f.title, f.plugged, enabled = can && !busy && missing == 0,
            detail = slots(f.slots) + when {
                !can -> ". No switch for it yet, run the add-on's install.sh again"
                missing > 0 -> ", ${if (missing == 1) "1 is" else "$missing are"} missing"
                f.name == SharedFolder.SWITCH -> ", from Pocket KVM on a computer"
                f.description == "Relative Mouse" -> ", for games and BIOS screens"
                f.description == "Absolute Mouse" -> ", for desktops"
                else -> ""
            },
        ) { on -> kvm.turnUsb(f.name, on) }
    }
    own.forEach { f ->
        val (icon, panel) = MENUS.getValue(f.name)
        Item(icon, f.title, "${slots(f.slots)}, ${if (f.plugged) "on" else "off"}. Has its own menu", if (f.plugged) Ink.on else Ink.soft) { open(panel) }
    }
    Note(if (busy) "PiKVM reconnects its USB. Keyboard and mouse are away for a few seconds." else "Every change reconnects PiKVM's USB, so keyboard, mouse and everything else here are away for a few seconds.")
    Note("When PiKVM restarts, everything is as in its configuration again.")
}

/** What is turned on and off in its own menu. */
private val MENUS = mapOf(KvmClient.DRIVE_SWITCH to (Icons.Filled.Album to Panel.DRIVE))
