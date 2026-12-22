package dev.pocketkvm.ui.panels

import android.content.Intent
import android.graphics.Paint
import android.graphics.Typeface
import android.view.KeyEvent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.termux.terminal.KeyHandler
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalOutput
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.terminal.TextStyle
import dev.pocketkvm.core.TerminalSocket
import dev.pocketkvm.session.Kvm
import dev.pocketkvm.ui.Act
import dev.pocketkvm.ui.ImeCapture
import dev.pocketkvm.ui.Ink
import dev.pocketkvm.ui.copyText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun FullScreen(title: String, back: () -> Unit, actions: @Composable RowScope.() -> Unit = {}, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().background(Ink.ground).safeDrawingPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            actions()
        }
        content()
    }
}

@Composable
fun LogScreen(kvm: Kvm, back: () -> Unit, initial: List<String> = emptyList()) {
    val context = LocalContext.current
    val lines = remember { mutableStateListOf<String>().apply { addAll(initial) } }
    val list = rememberLazyListState()
    LaunchedEffect(Unit) {
        while (true) {
            try {
                lines.clear()
                lines.addAll(initial)
                kvm.client.log().collect { lines.add(it); if (lines.size > 5000) lines.removeRange(0, 500) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lines.add("(${e.message})")
            }
            delay(3000)
        }
    }
    // Follows new lines unless the reader has scrolled up
    val atEnd by remember { derivedStateOf { !list.canScrollForward } }
    LaunchedEffect(lines.size) { if (atEnd && lines.isNotEmpty()) list.scrollToItem(lines.lastIndex) }
    FullScreen("Log", back, {
        IconButton({
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, lines.takeLast(1500).joinToString("\n"))
            context.startActivity(Intent.createChooser(send, "Share log"))
        }) { Icon(Icons.Filled.Share, "Share log") }
    }) {
        LazyColumn(Modifier.fillMaxSize(), list, PaddingValues(12.dp, 4.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            items(lines) { l ->
                Text(
                    l, fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 16.sp,
                    color = when { "ERROR" in l || "CRITICAL" in l -> Ink.bad; "WARN" in l -> Ink.warn; else -> Ink.text },
                )
            }
        }
    }
}

/** Screen model of a terminal, fed by [TerminalSocket]. */
class TerminalModel(private val send: (ByteArray) -> Unit, private val onCopy: (String) -> Unit) {
    private val output = object : TerminalOutput() {
        override fun write(data: ByteArray, offset: Int, count: Int) = send(data.copyOfRange(offset, offset + count))
        override fun titleChanged(old: String?, new: String?) {}
        override fun onCopyTextToClipboard(text: String?) { text?.let(onCopy) }
        override fun onPasteTextFromClipboard() {}
        override fun onBell() {}
        override fun onColorsChanged() {}
    }
    private val quiet = object : TerminalSessionClient {
        override fun onTextChanged(s: TerminalSession?) {}
        override fun onTitleChanged(s: TerminalSession?) {}
        override fun onSessionFinished(s: TerminalSession?) {}
        override fun onCopyTextToClipboard(s: TerminalSession?, t: String?) {}
        override fun onPasteTextFromClipboard(s: TerminalSession?) {}
        override fun onBell(s: TerminalSession?) {}
        override fun onColorsChanged(s: TerminalSession?) {}
        override fun onTerminalCursorStateChange(state: Boolean) {}
        override fun getTerminalCursorStyle(): Int = TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK
        override fun logError(t: String?, m: String?) {}
        override fun logWarn(t: String?, m: String?) {}
        override fun logInfo(t: String?, m: String?) {}
        override fun logDebug(t: String?, m: String?) {}
        override fun logVerbose(t: String?, m: String?) {}
        override fun logStackTraceWithMessage(t: String?, m: String?, e: Exception?) {}
        override fun logStackTrace(t: String?, e: Exception?) {}
    }
    val emulator = TerminalEmulator(output, 80, 24, 2000, quiet)
    var version by mutableIntStateOf(0)
        private set

    /** Main thread only, like everything else that touches the emulator. */
    fun feed(data: ByteArray) {
        emulator.append(data, data.size)
        version++
    }

    fun resize(cols: Int, rows: Int) {
        emulator.resize(cols, rows)
        version++
    }

    /** Bytes for a named key, honouring what the running program asked for (arrow keys differ in vi, say). */
    fun key(name: String, ctrl: Boolean, alt: Boolean): ByteArray? {
        val code = when (name) {
            "Escape" -> return byteArrayOf(27)
            "Tab" -> KeyEvent.KEYCODE_TAB
            "Enter" -> KeyEvent.KEYCODE_ENTER
            "Backspace" -> KeyEvent.KEYCODE_DEL
            "Delete" -> KeyEvent.KEYCODE_FORWARD_DEL
            "ArrowUp" -> KeyEvent.KEYCODE_DPAD_UP
            "ArrowDown" -> KeyEvent.KEYCODE_DPAD_DOWN
            "ArrowLeft" -> KeyEvent.KEYCODE_DPAD_LEFT
            "ArrowRight" -> KeyEvent.KEYCODE_DPAD_RIGHT
            "Home" -> KeyEvent.KEYCODE_MOVE_HOME
            "End" -> KeyEvent.KEYCODE_MOVE_END
            "PageUp" -> KeyEvent.KEYCODE_PAGE_UP
            "PageDown" -> KeyEvent.KEYCODE_PAGE_DOWN
            else -> return null
        }
        val mods = (if (ctrl) KeyHandler.KEYMOD_CTRL else 0) or (if (alt) KeyHandler.KEYMOD_ALT else 0)
        return KeyHandler.getCode(code, mods, emulator.isCursorKeysApplicationMode, emulator.isKeypadApplicationMode)?.toByteArray()
    }

    fun text(t: String, ctrl: Boolean, alt: Boolean): ByteArray {
        val body = if (ctrl) t.map { c ->
            when (c.lowercaseChar()) {
                in 'a'..'z' -> (c.lowercaseChar() - 'a' + 1).toChar()
                ' ', '2' -> 0.toChar()
                '[', '3' -> 27.toChar()
                '\\', '4' -> 28.toChar()
                ']', '5' -> 29.toChar()
                '/', '_', '7' -> 31.toChar()
                else -> c
            }
        }.joinToString("") else t.replace('\n', '\r')
        return ((if (alt) "\u001b" else "") + body).toByteArray()
    }
}

private val terminalKeys = listOf("Escape" to "Esc", "Tab" to "Tab", "ArrowLeft" to "←", "ArrowDown" to "↓", "ArrowUp" to "↑", "ArrowRight" to "→", "Home" to "Home", "End" to "End", "PageUp" to "PgUp", "PageDown" to "PgDn", "Delete" to "Del")

@Composable
fun TerminalScreen(kvm: Kvm, path: String, back: () -> Unit) {
    val context = LocalContext.current
    val socket = remember(path) { TerminalSocket(kvm.client, path) }
    val model = remember(path) { TerminalModel(socket::input) { copyText(context, it) } }
    var ctrl by remember { mutableStateOf(false) }
    var alt by remember { mutableStateOf(false) }
    var typing by remember { mutableIntStateOf(1) }
    var status by remember { mutableStateOf<String?>("Connecting") }
    var grid by remember { mutableStateOf(80 to 24) }

    LaunchedEffect(path) {
        while (true) {
            try {
                socket.run(grid.first, grid.second, { data -> launch(Dispatchers.Main) { status = null; model.feed(data) } }, {})
                status = "The terminal ended. Restarting"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = e.message ?: "Connection lost"
            }
            delay(1500)
        }
    }
    LaunchedEffect(grid) { model.resize(grid.first, grid.second); withContext(Dispatchers.IO) { socket.resize(grid.first, grid.second) } }

    fun sendText(t: String) { socket.input(model.text(t, ctrl, alt)); ctrl = false; alt = false }
    fun sendKey(k: String) { model.key(k, ctrl, alt)?.let(socket::input); ctrl = false; alt = false }

    FullScreen("Terminal on PiKVM", back, {
        Act("Paste") {
            val clip = context.getSystemService(android.content.ClipboardManager::class.java).primaryClip
            clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()?.let { model.emulator.paste(it) }
        }
    }) {
        if (status != null) Text(status!!, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = Ink.warn)
        TerminalView(model, Modifier.weight(1f).fillMaxWidth().padding(horizontal = 4.dp), { c, r -> grid = c to r }) { typing++ }
        Row(Modifier.fillMaxWidth().background(Ink.panel).horizontalScroll(rememberScrollState()).padding(6.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Act("Ctrl", tone = if (ctrl) dev.pocketkvm.ui.Tone.MAIN else dev.pocketkvm.ui.Tone.PLAIN) { ctrl = !ctrl }
            Act("Alt", tone = if (alt) dev.pocketkvm.ui.Tone.MAIN else dev.pocketkvm.ui.Tone.PLAIN) { alt = !alt }
            terminalKeys.forEach { (k, l) -> Act(l) { sendKey(k) } }
        }
        androidx.compose.runtime.key(typing) { ImeCapture(::sendText, ::sendKey, 0, Modifier.size(1.dp)) }
    }
}

@Composable
fun TerminalView(model: TerminalModel, modifier: Modifier = Modifier, onGrid: (Int, Int) -> Unit, onTap: () -> Unit) {
    val density = LocalDensity.current
    val paint = remember(density) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE; textSize = with(density) { 12.sp.toPx() } }
    }
    val cellW = remember(paint) { paint.measureText("M") }
    val cellH = remember(paint) { kotlin.math.ceil(paint.fontSpacing) }
    val ascent = remember(paint) { -paint.ascent() }
    var scroll by remember { mutableIntStateOf(0) } // Lines scrolled back, 0 or negative
    Box(
        modifier.onSizeChanged { onGrid((it.width / cellW).toInt().coerceAtLeast(4), (it.height / cellH).toInt().coerceAtLeast(4)) }
            .pointerInput(Unit) { detectTapGestures { scroll = 0; onTap() } }
            .pointerInput(Unit) {
                awaitEachGesture {
                    var y = awaitFirstDown(requireUnconsumed = false).position.y
                    while (true) {
                        val c = awaitPointerEvent().changes.first()
                        if (!c.pressed) break
                        val n = ((c.position.y - y) / cellH).toInt()
                        if (n != 0) {
                            y += n * cellH
                            scroll = (scroll - n).coerceIn(-model.emulator.screen.activeTranscriptRows, 0)
                            c.consume()
                        }
                    }
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            model.version // Redraw on new output
            val e = model.emulator
            val colors = e.mColors.mCurrentColors
            drawIntoCanvas { canvas ->
                val c = canvas.nativeCanvas
                val screen = e.screen
                for (row in 0 until e.mRows) {
                    val line = screen.allocateFullLineIfNecessary(screen.externalToInternalRow((row + scroll).coerceAtLeast(-screen.activeTranscriptRows)))
                    var col = 0
                    while (col < e.mColumns) {
                        val at = line.findStartOfColumn(col)
                        val ch = line.mText[at]
                        val wide = ch.isHighSurrogate() && at + 1 < line.mText.size
                        val cp = if (wide) Character.toCodePoint(ch, line.mText[at + 1]) else ch.code
                        val width = com.termux.terminal.WcWidth.width(cp).coerceAtLeast(1)
                        val style = line.getStyle(col)
                        val effect = TextStyle.decodeEffect(style)
                        var fg = TextStyle.decodeForeColor(style)
                        var bg = TextStyle.decodeBackColor(style)
                        val bold = effect and TextStyle.CHARACTER_ATTRIBUTE_BOLD != 0
                        if (fg and 0xFF000000.toInt() != 0xFF000000.toInt()) fg = colors[if (bold && fg in 0..7) fg + 8 else fg]
                        if (bg and 0xFF000000.toInt() != 0xFF000000.toInt()) bg = if (bg == TextStyle.COLOR_INDEX_BACKGROUND) 0 else colors[bg]
                        val cursor = scroll == 0 && e.shouldCursorBeVisible() && row == e.cursorRow && col == e.cursorCol
                        if ((effect and TextStyle.CHARACTER_ATTRIBUTE_INVERSE != 0) != cursor) {
                            val swap = fg
                            fg = if (bg == 0) 0xFF101316.toInt() else bg
                            bg = swap
                        }
                        val x = col * cellW
                        val y = row * cellH
                        if (bg != 0) {
                            paint.color = bg
                            c.drawRect(x, y, x + width * cellW, y + cellH, paint)
                        }
                        if (cp != 32 && cp != 0 && effect and TextStyle.CHARACTER_ATTRIBUTE_INVISIBLE == 0) {
                            paint.color = fg
                            paint.isFakeBoldText = bold
                            paint.isUnderlineText = effect and TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE != 0
                            c.drawText(line.mText, at, if (wide) 2 else 1, x, y + ascent, paint)
                        }
                        col += width
                    }
                }
            }
        }
    }
}
