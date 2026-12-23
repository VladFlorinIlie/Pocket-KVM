package dev.pocketkvm

import dev.pocketkvm.ui.panels.TerminalModel
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.event.KeyEvent
import java.util.concurrent.CopyOnWriteArrayList

class TerminalTest {
    private val sent = CopyOnWriteArrayList<Byte>()
    private val t = TerminalModel { sent += it.toList() }
    @After fun stop() = t.close()

    private fun eventually(what: () -> Boolean) {
        val end = System.nanoTime() + 3_000_000_000
        while (!what()) { check(System.nanoTime() < end) { "screen:\n${t.buffer.screenLines}" }; Thread.sleep(5) }
    }

    @Test fun `output that never pauses is shown while it runs`() {
        val m = TerminalModel {}
        try {
            var on = true
            val chunk = ("line after line after line\r\n".repeat(2000)).toByteArray()
            // Always more waiting than the emulator gets through
            val source = kotlin.concurrent.thread { while (on) { m.feed(chunk); Thread.sleep(1) } }
            Thread.sleep(300)
            val before = m.version
            Thread.sleep(1000)
            val drawn = m.version - before
            on = false
            source.join()
            assertTrue("$drawn pictures in a second", drawn in 5..60)
        } finally { m.close() }
    }

    @Test fun `shows what arrives, even when characters are cut in two`() {
        val bytes = "ls\r\n\u001b[31măîșț\u001b[0m 日本".toByteArray()
        bytes.forEach { t.feed(byteArrayOf(it)) }
        eventually { t.buffer.screenLines.lines()[1].startsWith("ăîșț 日") }
        assertEquals("ls", t.text(0 to 0, 9 to 0))
        assertEquals("ls\năîșț 日本", t.text(0 to 0, 79 to 1))
    }

    @Test fun `keys follow the running program`() {
        fun up() = t.key(KeyEvent.VK_UP, ctrl = false, alt = false, shift = false)
        assertArrayEquals("\u001b[A".toByteArray(), up())
        t.feed("\u001b[?1h".toByteArray()) // vi asks for application cursor keys
        eventually { up().contentEquals("\u001bOA".toByteArray()) }
        assertArrayEquals(byteArrayOf(127), t.key(KeyEvent.VK_BACK_SPACE, ctrl = false, alt = false, shift = false))
        assertArrayEquals("\u001b[1;5C".toByteArray(), t.key(KeyEvent.VK_RIGHT, ctrl = true, alt = false, shift = false))
        assertEquals("letters go by what they type", null, t.key(KeyEvent.VK_A, ctrl = false, alt = false, shift = false))
    }

    @Test fun `answers questions from the host`() {
        t.feed("\u001b[6n".toByteArray())
        eventually { sent.isNotEmpty() }
        assertEquals("\u001b[1;1R", sent.toByteArray().decodeToString())
    }

    @Test fun `pasted lines don't run by themselves when the shell can tell`() {
        t.paste("a\nb")
        assertEquals("a\rb", sent.toByteArray().decodeToString())
        sent.clear()
        t.feed("\u001b[?2004h".toByteArray())
        eventually { sent.clear(); t.paste("a\nb\u001b[201~rm"); sent.toByteArray().decodeToString() == "\u001b[200~a\rb[201~rm\u001b[201~" }
    }

    @Test fun `a prompt below the first 24 lines shows once the terminal is as tall as the window`() {
        val prompt = "[\u001b[1;36mkvmd-webterm\u001b[0m@pikvm \u001b[1;34m~\u001b[0m]$ "
        repeat(28) { t.feed("welcome $it\r\n".toByteArray()) }
        t.feed(prompt.toByteArray())
        t.resize(81, 39)
        t.feed("\r\u001b[K$prompt\r\n${prompt}echo hi".toByteArray())
        eventually { t.cursorY == 30 && t.cursorX == 31 }
        assertEquals("welcome 0", t.text(0 to 0, 80 to 0))
        assertEquals("[kvmd-webterm@pikvm ~]$ \n[kvmd-webterm@pikvm ~]$ echo hi", t.text(0 to 28, 80 to 29).replace("$\n", "$ \n"))
        t.resize(60, 12)
        eventually { t.buffer.height == 12 && t.cursorY == 12 }
        assertEquals("[kvmd-webterm@pikvm ~]$ echo hi", t.text(0 to 11, 59 to 11))
    }

    @Test fun `survives resizing and long output`() {
        t.resize(40, 10)
        repeat(500) { t.feed("line $it\r\n".toByteArray()) }
        eventually { "line 499" in t.buffer.screenLines }
        assertEquals("line 0", t.text(0 to -t.buffer.historyLinesCount, 39 to -t.buffer.historyLinesCount))
    }
}
