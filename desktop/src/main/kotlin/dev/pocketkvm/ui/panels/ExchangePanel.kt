package dev.pocketkvm.ui.panels

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderOpen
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
import androidx.compose.ui.unit.dp
import dev.pocketkvm.ui.size as fileSize
import dev.pocketkvm.session.ExchangeState
import dev.pocketkvm.session.FolderContents
import dev.pocketkvm.session.Kvm
import dev.pocketkvm.session.Turn
import dev.pocketkvm.ui.Act
import dev.pocketkvm.ui.Ask
import dev.pocketkvm.ui.Buttons
import dev.pocketkvm.ui.ChoiceRow
import dev.pocketkvm.ui.Dot
import dev.pocketkvm.ui.Group
import dev.pocketkvm.ui.Ink
import dev.pocketkvm.ui.Note
import dev.pocketkvm.ui.Panel
import dev.pocketkvm.ui.Question
import dev.pocketkvm.ui.Tone
import kotlinx.coroutines.delay

/** What the menu says about it. */
internal fun ExchangeState.summary(): String = when {
    obstacle != null -> "Not possible right now"
    turn == Turn.THERE -> "The remote computer has the files"
    turn == Turn.WAITING -> "Files to take back"
    else -> "The files are here"
}

/** Whose turn it is, and the one button that passes it on. */
@Composable
fun ExchangePanel(kvm: Kvm, open: (Panel) -> Unit) {
    val x by kvm.exchange.collectAsState()
    val s by kvm.settings.collectAsState()
    val state by kvm.state.collectAsState()
    val transfer by kvm.transfer.collectAsState()
    var contents by remember { mutableStateOf(FolderContents()) }
    var ask by remember { mutableStateOf<Question?>(null) }
    LaunchedEffect(kvm) { while (true) { contents = kvm.exchangeContents(); delay(1500) } }
    val free = x.obstacle == null && transfer == null && state.msd?.busy == false

    Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Dot(when (x.turn) { Turn.THERE -> Ink.on; Turn.WAITING -> Ink.warn; Turn.HERE -> Ink.line })
        Text(
            when (x.turn) {
                Turn.THERE -> "The remote computer has the files"
                Turn.WAITING -> "The remote computer's files aren't back yet"
                Turn.HERE -> "The files are here"
            },
            style = MaterialTheme.typography.titleMedium,
        )
    }
    x.obstacle?.let {
        Note(it, color = Ink.warn)
        Buttons { Act("Open Virtual drive", Modifier.weight(1f)) { open(Panel.DRIVE) } }
    }
    if (x.lost && transfer == null) Note("The stick is gone from PiKVM's memory, and with it whatever the remote computer changed since you gave it. That happens when PiKVM restarts. The files in your folder are still here.", color = Ink.warn)
    transfer?.let { TransferCard(it, kvm::cancelTransfer) }
    when (x.turn) {
        Turn.HERE -> {
            Buttons { Act("Give to the remote computer", Modifier.weight(1f), tone = Tone.MAIN, enabled = free) { kvm.give() } }
            Note("It gets a USB stick with the files in your folder, and may change them until you take them back.")
        }
        Turn.THERE -> {
            Buttons { Act("Take back", Modifier.weight(1f), tone = Tone.MAIN, enabled = free) { kvm.takeBack() } }
            Note("Eject the stick on the remote computer first, or its last changes may be missing.")
            Buttons {
                Act("Send my files again", Modifier.weight(1f), enabled = free) {
                    ask = Question("Send your files again?", "The remote computer gets your folder as it is now. Whatever it changed on the stick is lost. Eject the stick there first.", "Send again", danger = true) { kvm.give(replace = true) }
                }
            }
            Note("For when you changed something here and need nothing from there. With Take back, your folder gets the remote computer's files, and yours move to \"(before)\".")
        }
        Turn.WAITING -> {
            Buttons {
                Act("Take back", Modifier.weight(1f), tone = Tone.MAIN, enabled = free) { kvm.takeBack() }
                Act("Give again", Modifier.weight(1f), enabled = free) { kvm.give() }
            }
            Buttons {
                Act("Replace with the files here", Modifier.weight(1f), tone = Tone.DANGER, enabled = free) {
                    ask = Question("Replace the remote computer's files?", "Whatever it changed on the stick is lost. It gets the files in your folder instead.", "Replace", danger = true) { kvm.give(replace = true) }
                }
            }
            Note("The stick was unplugged with files on it that you haven't taken back.")
        }
    }
    x.inMemory?.let { memory ->
        ChoiceRow("Keep the stick in", listOf(true to "Memory", false to "SD card"), memory, free && x.turn == Turn.HERE) { kvm.keepInMemory(it) }
        Note(if (memory) "Memory doesn't wear the card, but the stick is gone when PiKVM restarts." else "The stick stays there when PiKVM restarts.")
    }
    Group("Your folder") {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
            Text(x.folder, style = MaterialTheme.typography.bodyMedium)
            Text(
                if (contents.files == 0) "Empty" else "${if (contents.files == 1) "1 file" else "${contents.files} files"}, ${fileSize(contents.bytes)} of ${fileSize(s.exchangeMb.toLong() shl 20)}",
                style = MaterialTheme.typography.bodySmall, color = if (contents.bytes > s.exchangeMb.toLong() shl 20) Ink.warn else Ink.soft,
            )
        }
        Buttons { Act("Open the folder", Modifier.weight(1f), Icons.Filled.FolderOpen) { kvm.openExchange() } }
        Note("Or drop files on this window while this menu is open. When files come back, the ones from before move to a second folder next to it, \"(before)\", until the next time.")
    }
    if (x.image != null && x.turn != Turn.THERE) Group("On PiKVM") {
        Buttons {
            Act("Delete the stick", Modifier.weight(1f), tone = Tone.DANGER, enabled = free) {
                ask = Question(
                    "Delete the stick from PiKVM?", if (x.turn == Turn.WAITING) "It has files that you haven't taken back. They are lost then." else "The files in your folder stay.", "Delete", danger = true,
                ) { kvm.deleteExchange() }
            }
        }
    }
    Ask(ask) { ask = null }
}
