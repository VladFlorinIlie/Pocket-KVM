package dev.pocketkvm.ui

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.defaultScrollbarStyle
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.awt.FileDialog
import java.awt.Frame
import java.io.File

/** Asks for a file. The app uses Windows' own windows for it. */
interface FilePicker {
    fun open(title: String, then: (File) -> Unit)
    fun openSeveral(title: String, then: (List<File>) -> Unit)
    fun save(title: String, name: String, then: (File) -> Unit)
}

class SystemFilePicker(private val owner: () -> Frame?) : FilePicker {
    override fun open(title: String, then: (File) -> Unit) = ask(FileDialog(owner(), title, FileDialog.LOAD), then)
    override fun openSeveral(title: String, then: (List<File>) -> Unit) {
        val d = FileDialog(owner(), title, FileDialog.LOAD).apply { isMultipleMode = true }
        d.isVisible = true
        if (d.files.isNotEmpty()) then(d.files.toList())
    }
    override fun save(title: String, name: String, then: (File) -> Unit) = ask(FileDialog(owner(), title, FileDialog.SAVE).apply { file = name }, then)

    private fun ask(d: FileDialog, then: (File) -> Unit) {
        d.isVisible = true // Returns when it has been closed
        val name = d.file ?: return
        then(File(d.directory, name))
    }
}

val LocalFiles = staticCompositionLocalOf<FilePicker> { error("No file picker") }

/** What Esc does right now; the newest one counts. */
object EscapeKey {
    private val actions = ArrayList<() -> Unit>()
    fun press(): Boolean = actions.lastOrNull()?.also { it() } != null
    internal fun add(a: () -> Unit) { actions += a }
    internal fun remove(a: () -> Unit) { actions.removeAll { it === a } }
}

@Composable
fun OnEscape(action: () -> Unit) {
    val now by rememberUpdatedState(action)
    DisposableEffect(Unit) {
        val a = { now() }
        EscapeKey.add(a)
        onDispose { EscapeKey.remove(a) }
    }
}

/** A column that scrolls, with a bar to show it. */
@Composable
fun Scrolling(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) = Box(modifier) {
    val state = rememberScrollState()
    Column(Modifier.fillMaxSize().verticalScroll(state).padding(bottom = 20.dp), content = content)
    Bar(rememberScrollbarAdapter(state), Modifier.align(Alignment.CenterEnd))
}

@Composable
internal fun Bar(adapter: androidx.compose.foundation.v2.ScrollbarAdapter, modifier: Modifier) =
    VerticalScrollbar(adapter, modifier.fillMaxHeight().padding(2.dp), style = defaultScrollbarStyle().copy(unhoverColor = Ink.line, hoverColor = Ink.soft))
