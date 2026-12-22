package dev.pocketkvm.ui.panels

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pocketkvm.session.Kvm
import dev.pocketkvm.ui.Act
import dev.pocketkvm.ui.Ask
import dev.pocketkvm.ui.Buttons
import dev.pocketkvm.ui.Dot
import dev.pocketkvm.ui.Field
import dev.pocketkvm.ui.Group
import dev.pocketkvm.ui.Ink
import dev.pocketkvm.ui.Note
import dev.pocketkvm.ui.Question
import dev.pocketkvm.ui.SwitchRow
import dev.pocketkvm.ui.Tone

private fun duration(ms: Long) = if (ms < 60_000) "%.1f s".format(ms / 1000.0) else "%d:%02d min".format(ms / 60_000, ms / 1000 % 60)

@Composable
fun MacroPanel(kvm: Kvm) {
    val m by kvm.macros.collectAsStateWithLifecycle()
    var name by remember { mutableStateOf("") }
    var ask by remember { mutableStateOf<Question?>(null) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(kvm::importMacro) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { it?.let(kvm::exportMacro) }
    val steps = m.current.steps.size
    val playing = m.playing

    Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Dot(if (m.recording) Ink.bad else if (playing != null) Ink.on else Ink.line)
        Text(
            when {
                m.recording -> "Recording: ${m.recorded} steps"
                playing != null -> "Playing step ${playing + 1} of $steps"
                steps > 0 -> "$steps steps, ${duration(m.current.durationMs)}"
                else -> "Nothing recorded"
            },
            style = MaterialTheme.typography.titleMedium,
        )
    }
    Note("Records keys, mouse, typed text, power and GPIO with their timing. You can leave this panel while recording.")
    Buttons {
        if (m.recording || playing != null) Act("Stop", Modifier.weight(1f), Icons.Filled.Stop, Tone.MAIN, onClick = kvm::stopMacro)
        else {
            Act("Record", Modifier.weight(1f), Icons.Filled.FiberManualRecord) {
                if (steps > 0) ask = Question("Record over the current macro?", "Save it first if you want to keep it.", "Record", action = kvm::record) else kvm.record()
            }
            Act("Play", Modifier.weight(1f), Icons.Filled.PlayArrow, Tone.MAIN, steps > 0, kvm::play)
        }
    }
    SwitchRow("Repeat until stopped", m.loop, !m.recording) { kvm.setLoop(it) }
    if (steps > 0 && !m.recording) Group("Keep this macro") {
        Column(Modifier.padding(horizontal = 16.dp)) { Field(name, { name = it }, "Name") }
        Buttons {
            Act("Save on this device", Modifier.weight(1f), enabled = name.isNotBlank()) { kvm.saveMacro(name.trim()); kvm.notice("Saved $name"); name = "" }
            Act("Export file", Modifier.weight(1f)) { save.launch("${name.ifBlank { "script" }}.json") }
        }
        Buttons { Act("Clear", Modifier.weight(1f)) { kvm.clearMacro() } }
    }
    Group("Saved macros") {
        if (m.saved.isEmpty()) Note("None yet.")
        m.saved.forEach { s ->
            Row(Modifier.fillMaxWidth().clickable(onClickLabel = "Load") { kvm.loadMacro(s) }.heightIn(min = 52.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(s.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                IconButton({ kvm.loadMacro(s); kvm.play() }, enabled = !m.recording) { Icon(Icons.Filled.PlayArrow, "Play ${s.name}") }
                IconButton({ ask = Question("Delete ${s.name}?", "It is removed from this device.", "Delete", danger = true) { kvm.deleteMacro(s.name) } }) { Icon(Icons.Filled.Delete, "Delete ${s.name}", tint = Ink.soft) }
            }
        }
        Buttons { Act("Open a script file", Modifier.weight(1f)) { open.launch(arrayOf("application/json", "text/*", "application/octet-stream")) } }
        Note("Files work in both directions with PiKVM's web interface.")
    }
    Ask(ask) { ask = null }
}
