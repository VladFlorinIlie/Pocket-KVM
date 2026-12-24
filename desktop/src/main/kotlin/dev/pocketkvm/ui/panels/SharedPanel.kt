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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.pocketkvm.core.SharedFolder
import dev.pocketkvm.core.SharedItem
import dev.pocketkvm.core.SharedList
import dev.pocketkvm.core.folderSwitch
import dev.pocketkvm.session.Kvm
import dev.pocketkvm.system.Desktop
import dev.pocketkvm.ui.Act
import dev.pocketkvm.ui.Ask
import dev.pocketkvm.ui.Buttons
import dev.pocketkvm.ui.Dot
import dev.pocketkvm.ui.Group
import dev.pocketkvm.ui.Ink
import dev.pocketkvm.ui.LocalFiles
import dev.pocketkvm.ui.Note
import dev.pocketkvm.ui.Panel
import dev.pocketkvm.ui.Question
import dev.pocketkvm.ui.Tone
import dev.pocketkvm.ui.size as fileSize
import kotlinx.coroutines.delay
import java.io.IOException
import java.text.DateFormat
import java.util.Date

private const val GUIDE = "https://github.com/VladFlorinIlie/Pocket-KVM/blob/main/docs/GUIDE-DESKTOP.md#shared-folder"

@Composable
fun SharedPanel(kvm: Kvm, open: (Panel) -> Unit) {
    val state by kvm.state.collectAsState()
    val transfer by kvm.transfer.collectAsState()
    val busy by kvm.usbBusy.collectAsState()
    val path by kvm.sharedPath.collectAsState()
    val known = rememberPort(kvm)
    var view by remember { mutableStateOf<SharedList?>(null) }
    var growing by remember { mutableStateOf(emptySet<String>()) }
    var problem by remember { mutableStateOf<String?>(null) }
    var ask by remember { mutableStateOf<Question?>(null) }
    val files = LocalFiles.current
    val switch = state.folderSwitch
    val on = switch?.state == true

    LaunchedEffect(kvm, path) {
        view = null
        growing = emptySet()
        while (true) {
            try {
                val next = kvm.shared.view(path)
                // Its folder may have been deleted over there
                if (next == null && path.isNotEmpty() && kvm.shared.view(emptyList()) != null) { kvm.sharedPath.value = path.dropLast(1); break }
                val before = view?.items.orEmpty().associateBy { it.name }
                growing = next?.items.orEmpty().filter { i -> !i.folder && before[i.name]?.let { it.size != i.size } == true }.map { it.name }.toSet()
                view = next
                problem = null
            } catch (e: IOException) {
                problem = e.message
            }
            delay(1500)
        }
    }

    val port = known.port
    (problem ?: known.problem)?.let { Note("PiKVM doesn't answer: $it", color = Ink.warn) }
    if (port == null) {
        Note(if (!known.asked) "Asking PiKVM …" else "This PiKVM has no shared folder, or its service isn't running. It needs a small add-on, which the guide shows how to put there.", color = if (known.asked) Ink.warn else Ink.soft)
        if (known.asked) Buttons { Act("Open the guide", Modifier.weight(1f)) { Desktop.browse(GUIDE) } }
        return
    }
    Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Dot(if (on) Ink.on else Ink.line)
        Text(if (on) "The remote computer sees the folder" else "The remote computer doesn't see the folder", style = MaterialTheme.typography.titleMedium)
    }
    when {
        switch == null -> Note("PiKVM has the folder, but not the switch for it. Run the add-on's install.sh again.", color = Ink.warn)
        on -> {
            Buttons { Act("Stop sharing", Modifier.weight(1f), enabled = !busy && !switch.busy) { kvm.turnUsb(SharedFolder.SWITCH, false) } }
            Note("It is there as the device \"Portable Storage\", like a phone. Files have to be copied out of it before they can be changed.")
        }
        else -> {
            val folder = port.folder ?: return
            NoRoom(port, folder, open)
            Buttons { Act("Show it to the remote computer", Modifier.weight(1f), tone = Tone.MAIN, enabled = !busy && !switch.busy && port.missing(folder) == 0) { kvm.turnUsb(SharedFolder.SWITCH, true) } }
        }
    }
    if (switch != null) Note(if (busy || switch.busy) "PiKVM reconnects its USB. Keyboard and mouse are away for a few seconds." else "Starting and stopping reconnects PiKVM's USB, so keyboard and mouse are away for a few seconds.")
    transfer?.let { TransferCard(it, kvm::cancelTransfer) }

    Group(if (path.isEmpty()) "In the folder" else path.joinToString(" / ")) {
        if (path.isNotEmpty()) Row(
            Modifier.fillMaxWidth().clickable { kvm.sharedPath.value = path.dropLast(1) }.heightIn(min = 40.dp).padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, null, Modifier.size(20.dp), tint = Ink.soft)
            Text("Back", style = MaterialTheme.typography.bodyLarge)
        }
        val v = view
        if (v == null) Note("Loading …") else {
            if (v.items.isEmpty()) Note("Empty")
            v.items.take(MOST).forEach { i ->
                ItemRow(
                    i, growing = i.name in growing, enabled = transfer == null,
                    enter = { kvm.sharedPath.value = path + i.name },
                    save = { files.save(if (i.folder) "Save the folder as" else "Save the file", SharedFolder.safeName(i.name)) { kvm.takeFromShared(i, it) } },
                    delete = { ask = Question("Delete ${i.name}?", if (i.folder) "The folder and everything in it are gone on both sides." else "It is gone on both sides.", "Delete", danger = true) { kvm.deleteFromShared(i) } },
                )
            }
            if (v.items.size > MOST) Note("And ${v.items.size - MOST} more.")
        }
        Buttons { Act("Add files", Modifier.weight(1f), Icons.Filled.Upload, enabled = transfer == null && v != null) { files.openSeveral("Choose the files") { kvm.addToShared(it) } } }
        Note("Or drop files and folders on this window while this menu is open.")
        if (v != null) Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            LinearProgressIndicator({ if (v.size > 0) (1f - v.free.toFloat() / v.size).coerceIn(0f, 1f) else 0f }, Modifier.fillMaxWidth().padding(vertical = 6.dp), drawStopIndicator = {})
            Text("${fileSize(v.free)} free of ${fileSize(v.size)}", style = MaterialTheme.typography.bodySmall, color = Ink.soft)
        }
        Note("The files are in PiKVM's memory, so they are gone when it restarts.")
    }
    Ask(ask) { ask = null }
}

/** Longer lists make the menu slow. */
private const val MOST = 300

@Composable
private fun ItemRow(i: SharedItem, growing: Boolean, enabled: Boolean, enter: () -> Unit, save: () -> Unit, delete: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().then(if (i.folder) Modifier.clickable(onClick = enter) else Modifier).heightIn(min = 40.dp).padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(if (i.folder) Icons.Filled.Folder else Icons.AutoMirrored.Filled.InsertDriveFile, null, Modifier.size(20.dp), tint = if (i.folder) Ink.accent else Ink.soft)
        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
            Text(i.name, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!i.folder) Text(
                if (growing) "${fileSize(i.size)}  ·  still being written" else listOfNotNull(fileSize(i.size), i.changed?.let { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date.from(it)) }).joinToString("  ·  "),
                style = MaterialTheme.typography.bodySmall, color = if (growing) Ink.warn else Ink.soft,
            )
        }
        IconButton(save, enabled = enabled && !growing) { Icon(Icons.Filled.Download, "Save ${i.name}", Modifier.size(20.dp)) }
        IconButton(delete, enabled = enabled) { Icon(Icons.Filled.Delete, "Delete ${i.name}", Modifier.size(20.dp)) }
    }
}
