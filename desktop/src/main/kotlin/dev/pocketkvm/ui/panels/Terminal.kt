package dev.pocketkvm.ui.panels

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.awtEventOrNull
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.skiaCanvas
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.jediterm.core.util.TermSize
import com.jediterm.terminal.CursorShape
import com.jediterm.terminal.RequestOrigin
import com.jediterm.terminal.StyledTextConsumer
import com.jediterm.terminal.TerminalColor
import com.jediterm.terminal.TerminalDataStream
import com.jediterm.terminal.TerminalDisplay
import com.jediterm.terminal.TerminalOutputStream
import com.jediterm.terminal.TextStyle
import com.jediterm.terminal.emulator.ColorPalette
import com.jediterm.terminal.emulator.ColorPaletteImpl
import com.jediterm.terminal.emulator.JediEmulator
import com.jediterm.terminal.emulator.mouse.MouseMode
import com.jediterm.terminal.model.CharBuffer
import com.jediterm.terminal.model.JediTerminal
import com.jediterm.terminal.model.StyleState
import com.jediterm.terminal.model.TerminalTextBuffer
import com.jediterm.terminal.util.CharUtils
import dev.pocketkvm.core.TerminalSocket
import dev.pocketkvm.session.Kvm
import dev.pocketkvm.system.Clip
import dev.pocketkvm.ui.Act
import dev.pocketkvm.ui.Ink
import dev.pocketkvm.ui.TextFocus
import dev.pocketkvm.ui.copyText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Font
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontStyle
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.TextBlob
import org.jetbrains.skia.Typeface
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.nio.ByteBuffer
import java.nio.CharBuffer as Chars
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread
import kotlin.math.ceil

/** Screen model of a terminal, fed by [TerminalSocket]. The emulator itself is JetBrains' JediTerm. */
class TerminalModel(private val send: (ByteArray) -> Unit) : AutoCloseable {
    private val styles = StyleState()
    val buffer = TerminalTextBuffer(80, 24, styles, 3000, null)
    private var bracketedPaste = false
    @Volatile var cursorX = 0; private set
    @Volatile var cursorY = 0; private set
    @Volatile var cursorVisible = true; private set
    /** False while a program such as an editor has the whole screen. */
    @Volatile var hasHistory = true; private set

    private val _version = mutableIntStateOf(0)
    /** Changes whenever there is something new to draw. */
    val version: Int get() = _version.intValue

    private val display = object : TerminalDisplay {
        override fun getRowCount() = buffer.height
        override fun getColumnCount() = buffer.width
        override fun setCursor(x: Int, y: Int) { cursorX = x; cursorY = y }
        override fun setCursorShape(shape: CursorShape?) {}
        override fun beep() {}
        override fun requestResize(size: TermSize, origin: RequestOrigin, x: Int, y: Int, h: JediTerminal.ResizeHandler) =
            buffer.resize(size, origin, x, y, h, null) // The library leaves this to the display
        override fun scrollArea(top: Int, size: Int, dy: Int) {}
        override fun setCursorVisible(visible: Boolean) { cursorVisible = visible }
        override fun setScrollingEnabled(enabled: Boolean) { hasHistory = enabled }
        override fun setBlinkingCursor(enabled: Boolean) {}
        override fun getWindowTitle() = ""
        override fun setWindowTitle(name: String?) {}
        override fun terminalMouseModeSet(mode: MouseMode?) {}
        override fun ambiguousCharsAreDoubleWidth() = false
        override fun setBracketedPasteMode(enabled: Boolean) { bracketedPaste = enabled }
    }
    private val terminal = JediTerminal(display, buffer, styles).apply {
        setTerminalOutput(object : TerminalOutputStream {
            @Deprecated("") override fun sendBytes(b: ByteArray) = send(b)
            @Deprecated("") override fun sendString(s: String) = send(s.toByteArray())
        })
    }

    /** Text from the host, or a new size. Both go to the emulator in the order they came, on its own thread. */
    private class Input(val text: CharArray = CharArray(0), val size: TermSize? = null)
    private val arrived = LinkedBlockingQueue<Input>()
    private val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPLACE).onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPLACE)
    private var rest = ByteArray(0)
    @Volatile private var closed = false

    /** The emulator pulls characters, and waits here when there are none. */
    private val stream = object : TerminalDataStream {
        private var now = CharArray(0)
        private var at = 0
        private var drawn = 0L
        private val back = ArrayDeque<Char>()

        override fun getChar(): Char {
            back.removeFirstOrNull()?.let { return it }
            while (at >= now.size) {
                // Output that never pauses has to be seen too, but not every line of it
                if (arrived.isEmpty() || System.nanoTime() - drawn > 33_000_000) { drawn = System.nanoTime(); _version.intValue++ }
                val next = arrived.take()
                if (closed) throw TerminalDataStream.EOF()
                next.size?.let { terminal.resize(it, RequestOrigin.User) }
                now = next.text
                at = 0
            }
            return now[at++]
        }
        override fun pushChar(c: Char) { back.addFirst(c) }
        override fun readNonControlCharacters(max: Int): String {
            val text = StringBuilder()
            // The emulator puts the first character back before asking for all of them
            while (text.length < max && (back.firstOrNull() ?: '\u0000') >= ' ') text.append(back.removeFirst())
            if (back.isNotEmpty()) return text.toString()
            while (text.length < max && at < now.size && now[at] >= ' ') text.append(now[at++])
            return text.toString()
        }
        override fun pushBackBuffer(b: CharArray, length: Int) { for (i in length - 1 downTo 0) back.addFirst(b[i]) }
        override fun isEmpty() = back.isEmpty() && at >= now.size && arrived.isEmpty()
    }
    private val worker = thread(name = "terminal", isDaemon = true) {
        val e = JediEmulator(stream, terminal)
        while (!closed && e.hasNext()) runCatching { e.next() }
    }

    /** One caller at a time. A character can be cut in two between messages. */
    fun feed(data: ByteArray) {
        val all = ByteBuffer.wrap(rest + data)
        val out = Chars.allocate(all.remaining())
        decoder.decode(all, out, false)
        rest = ByteArray(all.remaining()).also(all::get)
        out.flip()
        if (out.hasRemaining()) arrived.put(Input(CharArray(out.remaining()).also { out.get(it) }))
    }

    fun resize(cols: Int, rows: Int) = arrived.put(Input(size = TermSize(cols.coerceAtLeast(5), rows.coerceAtLeast(2))))

    /** Bytes for a key without a character, as the running program expects them (arrow keys differ in vi, say). */
    fun key(awtCode: Int, ctrl: Boolean, alt: Boolean, shift: Boolean): ByteArray? = when (awtCode) {
        KeyEvent.VK_BACK_SPACE -> if (alt) byteArrayOf(27, 127) else byteArrayOf(if (ctrl) 8 else 127)
        KeyEvent.VK_TAB -> if (shift) "\u001b[Z".toByteArray() else byteArrayOf(9)
        KeyEvent.VK_ESCAPE -> byteArrayOf(27)
        KeyEvent.VK_ENTER -> byteArrayOf(13)
        else -> {
            @Suppress("DEPRECATION")
            val mods = (if (ctrl) InputEvent.CTRL_MASK else 0) or (if (alt) InputEvent.ALT_MASK else 0) or (if (shift) InputEvent.SHIFT_MASK else 0)
            if (awtCode in NAMED) terminal.getCodeForKey(awtCode, mods) else null
        }
    }

    fun paste(text: String) {
        val t = text.replace("\r\n", "\r").replace('\n', '\r')
        send((if (bracketedPaste) "\u001b[200~" + t.replace("\u001b", "") + "\u001b[201~" else t).toByteArray())
    }

    /** Text between two places, each a column and a row, where rows above the screen are negative. */
    fun text(from: Pair<Int, Int>, to: Pair<Int, Int>): String {
        val (a, b) = if (compareValuesBy(from, to, { it.second }, { it.first }) <= 0) from to to else to to from
        buffer.lock()
        try {
            return (a.second..b.second).filter { it >= -buffer.historyLinesCount && it < buffer.height }.joinToString("") { row ->
                val line = buffer.getLine(row)
                val t = line.text.replace('\u0000', ' ')
                val part = t.substring((if (row == a.second) a.first else 0).coerceIn(0, t.length), (if (row == b.second) b.first + 1 else t.length).coerceIn(0, t.length).coerceAtLeast((if (row == a.second) a.first else 0).coerceIn(0, t.length)))
                part.filter { it != CharUtils.DWC }.let { if (line.isWrapped && row != b.second) it else it.trimEnd() } + if (row == b.second || line.isWrapped) "" else "\n"
            }
        } finally {
            buffer.unlock()
        }
    }

    override fun close() {
        closed = true
        arrived.put(Input())
        worker.interrupt()
    }

    private companion object {
        val NAMED = setOf(
            KeyEvent.VK_UP, KeyEvent.VK_DOWN, KeyEvent.VK_LEFT, KeyEvent.VK_RIGHT, KeyEvent.VK_HOME, KeyEvent.VK_END, KeyEvent.VK_PAGE_UP, KeyEvent.VK_PAGE_DOWN,
            KeyEvent.VK_INSERT, KeyEvent.VK_DELETE,
        ) + (KeyEvent.VK_F1..KeyEvent.VK_F12)
    }
}

@Composable
fun TerminalScreen(kvm: Kvm, path: String, back: () -> Unit) {
    val socket = remember(path) { TerminalSocket(kvm.client, path) }
    val model = remember(path) { TerminalModel(socket::input) }
    DisposableEffect(model) { onDispose { model.close() } }
    var status by remember { mutableStateOf<String?>("Connecting") }
    var grid by remember { mutableStateOf(80 to 24) }

    LaunchedEffect(path) {
        while (true) {
            try {
                socket.run(grid.first, grid.second, { status = null; model.feed(it) }, {})
                status = "The terminal ended. Restarting"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = e.message ?: "Connection lost"
            }
            delay(1500)
        }
    }
    LaunchedEffect(grid) { withContext(Dispatchers.IO) { model.resize(grid.first, grid.second); socket.resize(grid.first, grid.second) } }

    FullScreen("Terminal on PiKVM", back, {
        Text("Drag to select, right-click to copy or paste", style = MaterialTheme.typography.bodySmall, color = Ink.soft)
        Act("Paste", Modifier.padding(end = 8.dp)) { Clip.text()?.let(model::paste) }
    }) {
        if (status != null) Text(status!!, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = Ink.warn)
        TerminalView(model, socket::input, Modifier.weight(1f).fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) { c, r -> grid = c to r }
    }
}

private class Glyphs(size: Float) : AutoCloseable {
    private val names = listOf("Cascadia Mono", "Consolas", "DejaVu Sans Mono", "Liberation Mono", "Courier New")
    private fun find(style: FontStyle): Typeface =
        names.firstNotNullOfOrNull { n -> FontMgr.default.matchFamilyStyle(n, style)?.takeIf { it.familyName == n } }
            ?: FontMgr.default.matchFamilyStyle("monospace", style) ?: FontMgr.default.legacyMakeTypeface("", style)!!
    val normal = Font(find(FontStyle.NORMAL), size)
    val bold = Font(find(FontStyle.BOLD), size)
    val width = normal.measureTextWidth("M")
    val height = ceil(normal.metrics.run { descent - ascent + leading })
    val ascent = -normal.metrics.ascent
    private val others = HashMap<Int, Font?>()

    override fun close() { (others.values + normal + bold).forEach { it?.close() } }

    /** The terminal's own font where it has the character, otherwise one that does. */
    fun fontFor(cp: Int, isBold: Boolean): Font {
        val own = if (isBold) bold else normal
        if (cp < 0x7F || own.getUTF32Glyph(cp).toInt() != 0) return own
        return others.getOrPut(cp) { FontMgr.default.matchFamilyStyleCharacter(null, FontStyle.NORMAL, null, cp)?.let { Font(it, own.size) } } ?: own
    }
}

private val palette: ColorPalette = ColorPaletteImpl.XTERM_PALETTE
private fun com.jediterm.core.Color.argb() = 0xFF000000.toInt() or (red shl 16) or (green shl 8) or blue
private const val GROUND = 0xFF101316.toInt()
private const val TEXT = 0xFFE6EBF0.toInt()

/** Emoji and other rare characters are typed in two halves, and only both together mean something. */
internal class Halves {
    private var first: Char? = null
    /** Null as long as something is missing. */
    fun join(c: Char): String? {
        val before = first
        first = c.takeIf { it.isHighSurrogate() }
        return if (c.isHighSurrogate()) null else if (c.isLowSurrogate()) before?.let { "$it$c" } else "$c"
    }
}

@Composable
fun TerminalView(model: TerminalModel, send: (ByteArray) -> Unit, modifier: Modifier = Modifier, onGrid: (Int, Int) -> Unit) {
    val density = LocalDensity.current
    val glyphs = remember(density) { Glyphs(with(density) { 14.dp.toPx() }) }
    var scroll by remember { mutableIntStateOf(0) } // Lines scrolled back, 0 or negative
    var selection by remember { mutableStateOf<Pair<Pair<Int, Int>, Pair<Int, Int>>?>(null) }
    val halves = remember { Halves() }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    DisposableEffect(glyphs) { onDispose(glyphs::close) }
    DisposableEffect(Unit) { onDispose { TextFocus.active = false } }

    fun typed(b: ByteArray) { scroll = 0; selection = null; send(b) }
    fun copy() { selection?.let { copyText(model.text(it.first, it.second)) }; selection = null }

    Box(
        modifier.semantics { contentDescription = "Terminal" }
            .onSizeChanged { onGrid((it.width / glyphs.width).toInt().coerceAtLeast(10), (it.height / glyphs.height).toInt().coerceAtLeast(4)) }
            .focusRequester(focus).onFocusChanged { TextFocus.active = it.isFocused }
            .onPreviewKeyEvent { ev ->
                val e = ev.awtEventOrNull ?: return@onPreviewKeyEvent false
                val altGr = e.isAltGraphDown || (e.isControlDown && e.isAltDown)
                when (e.id) {
                    KeyEvent.KEY_PRESSED -> when {
                        e.isControlDown && e.isShiftDown && e.keyCode == KeyEvent.VK_C -> { copy(); true }
                        (e.isControlDown && e.isShiftDown && e.keyCode == KeyEvent.VK_V) || (e.isShiftDown && e.keyCode == KeyEvent.VK_INSERT) -> { Clip.text()?.let(model::paste); true }
                        e.isShiftDown && e.keyCode == KeyEvent.VK_PAGE_UP -> { scroll = (scroll - model.buffer.height / 2).coerceAtLeast(-model.buffer.historyLinesCount); true }
                        e.isShiftDown && e.keyCode == KeyEvent.VK_PAGE_DOWN -> { scroll = (scroll + model.buffer.height / 2).coerceAtMost(0); true }
                        else -> model.key(e.keyCode, e.isControlDown, e.isAltDown, e.isShiftDown)?.let { typed(it); true } ?: false
                    }
                    KeyEvent.KEY_TYPED -> {
                        // Keys with a code of their own were sent when they went down
                        val c = e.keyChar
                        if (c == KeyEvent.CHAR_UNDEFINED || c in "\b\t\n\r\u001b\u007f") return@onPreviewKeyEvent true
                        val whole = halves.join(c) ?: return@onPreviewKeyEvent true
                        typed(((if (e.isAltDown && !altGr) "\u001b" else "") + whole).toByteArray())
                        true
                    }
                    else -> false
                }
            }
            .focusable()
            .pointerInput(model, glyphs) {
                fun place(x: Float, y: Float) = (x / glyphs.width).toInt().coerceIn(0, model.buffer.width - 1) to ((y / glyphs.height).toInt().coerceIn(0, model.buffer.height - 1) + scroll)
                awaitEachGesture {
                    val d = awaitFirstDown(requireUnconsumed = false)
                    focus.requestFocus()
                    if (currentEvent.buttons.isSecondaryPressed) {
                        if (selection != null) copy() else Clip.text()?.let(model::paste)
                        return@awaitEachGesture
                    }
                    selection = null
                    val start = place(d.position.x, d.position.y)
                    while (true) {
                        val e = awaitPointerEvent()
                        if (!e.buttons.isPrimaryPressed) break
                        val here = place(e.changes.first().position.x, e.changes.first().position.y)
                        if (here != start || selection != null) selection = start to here
                    }
                }
            }
            .pointerInput(model) {
                awaitPointerEventScope {
                    while (true) {
                        val e = awaitPointerEvent()
                        if (e.type != PointerEventType.Scroll) continue
                        val lines = (e.changes.first().scrollDelta.y * 3).toInt()
                        // Programs that use the whole screen, such as less, scroll themselves
                        if (model.hasHistory) scroll = (scroll + lines).coerceIn(-model.buffer.historyLinesCount, 0)
                        else repeat(kotlin.math.abs(lines)) { model.key(if (lines < 0) KeyEvent.VK_UP else KeyEvent.VK_DOWN, false, false, false)?.let(send) }
                    }
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            model.version // Draw again when there is something new
            drawIntoCanvas { c -> draw(c.skiaCanvas, model, glyphs, scroll, selection) }
        }
    }
}

private fun draw(c: org.jetbrains.skia.Canvas, m: TerminalModel, g: Glyphs, scroll: Int, selection: Pair<Pair<Int, Int>, Pair<Int, Int>>?) = Paint().use { paint ->
    val b = m.buffer
    b.lock()
    try {
        b.processHistoryAndScreenLines(scroll.coerceIn(-b.historyLinesCount, 0), b.height, object : StyledTextConsumer {
            override fun consume(x: Int, y: Int, style: TextStyle, chars: CharBuffer, startRow: Int) {
                val top = (y - startRow) * g.height
                var fg = style.foreground?.let { palette.getForeground(it).argb() } ?: TEXT
                var bg = style.background?.let { palette.getBackground(it).argb() } ?: GROUND
                if (style.hasOption(TextStyle.Option.BOLD) && (style.foreground?.takeIf(TerminalColor::isIndexed)?.colorIndex ?: 8) < 8) {
                    fg = palette.getForeground(TerminalColor.index(style.foreground!!.colorIndex + 8)).argb()
                }
                if (style.hasOption(TextStyle.Option.INVERSE)) { val s = fg; fg = bg; bg = s }
                if (style.hasOption(TextStyle.Option.DIM)) fg = (fg and 0xFFFFFF) or (0x99 shl 24)
                if (bg != GROUND) c.drawRect(Rect.makeXYWH(x * g.width, top, chars.length * g.width, g.height), paint.apply { color = bg })
                if (style.hasOption(TextStyle.Option.HIDDEN)) return
                paint.color = fg
                val bold = style.hasOption(TextStyle.Option.BOLD)
                val own = if (bold) g.bold else g.normal
                val glyphs = ShortArray(chars.length)
                val places = FloatArray(chars.length)
                var n = 0
                var i = 0
                while (i < chars.length) {
                    val ch = chars[i]
                    val pair = ch.isHighSurrogate() && i + 1 < chars.length
                    val cp = if (pair) Character.toCodePoint(ch, chars[i + 1]) else ch.code
                    if (ch != ' ' && ch != '\u0000' && ch != CharUtils.DWC) {
                        val font = g.fontFor(cp, bold)
                        if (font === own) { glyphs[n] = own.getUTF32Glyph(cp); places[n++] = (x + i) * g.width }
                        else c.drawString(String(Character.toChars(cp)), (x + i) * g.width, top + g.ascent, font, paint)
                    }
                    i += if (pair) 2 else 1
                }
                // Together, because a full screen has thousands of them
                if (n > 0) TextBlob.makeFromPosH(glyphs.copyOf(n), places.copyOf(n), top + g.ascent, own)?.use { c.drawTextBlob(it, 0f, 0f, paint) }
                if (style.hasOption(TextStyle.Option.UNDERLINED)) c.drawRect(Rect.makeXYWH(x * g.width, top + g.ascent + 2, chars.length * g.width, 1f), paint)
            }
            override fun consumeNul(x: Int, y: Int, nul: Int, style: TextStyle, chars: CharBuffer, startRow: Int) = consume(x, y, style, chars, startRow)
            override fun consumeQueue(x: Int, y: Int, nul: Int, startRow: Int) {}
        })
    } finally {
        b.unlock()
    }
    if (selection != null) {
        val (a, z) = if (compareValuesBy(selection.first, selection.second, { it.second }, { it.first }) <= 0) selection else selection.second to selection.first
        paint.color = 0x558EC1F0
        for (row in a.second..z.second) {
            val from = if (row == a.second) a.first else 0
            val to = if (row == z.second) z.first + 1 else b.width
            c.drawRect(Rect.makeXYWH(from * g.width, (row - scroll) * g.height, (to - from) * g.width, g.height), paint)
        }
    }
    if (m.cursorVisible && scroll == 0) {
        paint.color = 0xAA8EC1F0.toInt()
        // The library counts the cursor's row from one
        c.drawRect(Rect.makeXYWH(m.cursorX * g.width, (m.cursorY - 1) * g.height, g.width, g.height), paint)
    }
}
