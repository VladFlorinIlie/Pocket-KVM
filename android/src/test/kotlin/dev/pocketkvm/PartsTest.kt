package dev.pocketkvm

import android.view.KeyEvent
import dev.pocketkvm.data.Device
import dev.pocketkvm.media.Crop
import dev.pocketkvm.session.AppLock
import dev.pocketkvm.ui.keyName
import dev.pocketkvm.ui.panels.TerminalModel
import dev.pocketkvm.ui.size
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class PartsTest {
    @Test fun `webcam crop keeps the shape and stays inside`() {
        assertEquals(Crop(0, 0, 1280, 720), Crop.of(1280, 720, 1280, 720))
        // Held upright: a wide slice from the middle of a tall frame
        val tall = Crop.of(720, 1280, 1280, 720)
        assertEquals(720, tall.width)
        assertEquals(404, tall.height)
        assertEquals(438, tall.y)
        assertEquals(Crop(160, 0, 960, 720), Crop.of(1280, 720, 640, 480))
        for ((w, h) in listOf(1920 to 1080, 1080 to 1920, 641 to 479)) for ((dw, dh) in listOf(1280 to 720, 640 to 480, 1920 to 1080)) {
            val c = Crop.of(w, h, dw, dh)
            assert(c.x + c.width <= w && c.y + c.height <= h && c.x % 2 == 0 && c.y % 2 == 0) { "$w×$h → $dw×$dh: $c" }
        }
    }

    @Test fun `key names prefer the physical position`() {
        // A German keyboard's Z key: scan code of US Y
        assertEquals("KeyY", keyName(KeyEvent(0, 0, 0, KeyEvent.KEYCODE_Z, 0, 0, 1, 21)))
        assertEquals("KeyZ", keyName(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_Z)))
        assertEquals("Backspace", keyName(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL)))
        assertEquals("F12", keyName(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_F12)))
    }

    @Test fun `a prompt below the first 24 lines shows once the terminal is as tall as the screen`() {
        val t = TerminalModel({}, {})
        repeat(28) { t.feed("welcome $it\r\n".toByteArray()) }
        t.feed("$ ".toByteArray())
        t.resize(60, 39)
        t.feed("\r\u001b[K$ \r\n$ echo hi".toByteArray())
        val lines = t.emulator.screen.transcriptText.trimEnd().lines()
        assertEquals("welcome 0", lines.first())
        assertEquals("$ echo hi", lines.last())
        assertEquals(29, t.emulator.cursorRow)
    }

    @Test fun `terminal keys follow the running program`() {
        val t = TerminalModel({}, {})
        assertArrayEquals("\u001b[A".toByteArray(), t.key("ArrowUp", ctrl = false, alt = false))
        t.feed("\u001b[?1h".toByteArray()) // vi asks for application cursor keys
        assertArrayEquals("\u001bOA".toByteArray(), t.key("ArrowUp", ctrl = false, alt = false))
        assertArrayEquals(byteArrayOf(3), t.text("c", ctrl = true, alt = false))
        assertArrayEquals("\u001bb".toByteArray(), t.text("b", ctrl = false, alt = true))
        assertArrayEquals("ls\r".toByteArray(), t.text("ls\n", ctrl = false, alt = false))
    }

    @Test fun `terminal answers queries from the host`() {
        val sent = StringBuilder()
        TerminalModel({ sent.append(it.decodeToString()) }, {}).feed("\u001b[6n".toByteArray())
        assertEquals("\u001b[1;1R", sent.toString())
    }

    @Test fun `app lock timing`() {
        var on = true
        var grace = 0L
        var t = 0L
        fun lock() = AppLock({ on }, { grace }, { t })
        assertEquals("locked after a fresh start", true, lock().locked.value)
        val l = lock().apply { unlocked() }
        l.shown()
        assertEquals("first showing isn't a return", false, l.locked.value)
        l.hidden()
        assertEquals("right away, before the recents picture is taken", true, l.locked.value)
        l.shown(); l.unlocked()
        grace = 60_000
        l.hidden(); t += 59_000; l.shown()
        assertEquals(false, l.locked.value)
        l.hidden(); t += 60_000; l.shown()
        assertEquals(true, l.locked.value)
        on = false
        assertEquals(false, lock().locked.value)
    }

    @Test fun `sizes and titles`() {
        assertEquals("790 MB", size(828375040))
        assertEquals("7.1 GB", size(7654604800))
        assertEquals("512 B", size(512))
        assertEquals("100.84.12.7", Device(address = "https://100.84.12.7/").title)
    }
}
