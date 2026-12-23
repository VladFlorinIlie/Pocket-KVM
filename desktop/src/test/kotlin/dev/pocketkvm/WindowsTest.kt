package dev.pocketkvm

import com.sun.jna.Pointer
import dev.onvoid.webrtc.PeerConnectionFactory
import dev.onvoid.webrtc.media.MediaDevices
import dev.onvoid.webrtc.media.MediaType
import dev.onvoid.webrtc.media.audio.HeadlessAudioDeviceModule
import dev.pocketkvm.data.MuteHotkey
import dev.pocketkvm.data.WindowsSecrets
import dev.pocketkvm.data.onWindows
import dev.pocketkvm.media.H264Decoder
import dev.pocketkvm.system.Desktop
import dev.pocketkvm.system.Hotkey
import dev.pocketkvm.system.KeyboardHook
import dev.pocketkvm.system.User32More
import dev.pocketkvm.system.WholeScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.awt.Color
import java.awt.EventQueue
import java.awt.Frame
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch

/** The parts that only exist on Windows, against Windows itself. Skipped anywhere else. */
class WindowsTest {
    @Before fun only() = assumeTrue("Not Windows", onWindows)

    /** Presses a key the way another program would. */
    private fun press(vk: Int, scan: Int, down: Boolean, extended: Boolean = false) =
        User32More.it.keybd_event(vk.toByte(), scan.toByte(), (if (extended) 1 else 0) or (if (down) 0 else 2), Pointer.NULL)

    @Test fun `Windows encrypts passwords and gives them back`() {
        val sealed = WindowsSecrets.seal("pässword ă")
        assertFalse("ssword" in sealed)
        assertEquals("pässword ă", WindowsSecrets.open(sealed))
        assertEquals(null, WindowsSecrets.open("AAAA"))
    }

    @Test fun `the keyboard hook takes keys only while our window is in front`() {
        lateinit var frame: Frame
        EventQueue.invokeAndWait { frame = Frame("Hook test").apply { setBounds(50, 50, 300, 200); background = Color.BLACK; isVisible = true; toFront(); requestFocus() } }
        val got = CopyOnWriteArrayList<String>()
        val hook = KeyboardHook { code, down -> got += code + if (down) "+" else "-"; true }
        try {
            Thread.sleep(800)
            assumeTrue("Another window is in front", frame.isFocused)
            assertTrue(hook.start())
            press(0x5B, 0x5B, true, extended = true); press(0x5B, 0x5B, false, extended = true)
            press('A'.code, 0x1E, true); press('A'.code, 0x1E, false)
            KeyboardHook.press("ShiftLeft") // Ours, so the hook must let it pass
            press(0xA0, 0x2A, false)
            Thread.sleep(500)
            assertEquals(listOf("MetaLeft+", "MetaLeft-", "KeyA+", "KeyA-", "ShiftLeft-"), got.toList())
            hook.stop()
            press('B'.code, 0x30, true); press('B'.code, 0x30, false)
            Thread.sleep(300)
            assertEquals(5, got.size)
        } finally {
            hook.stop()
            EventQueue.invokeAndWait { frame.dispose() }
        }
    }

    @Test fun `full screen covers the screen, and gives the same window back every time`() {
        lateinit var f: Frame
        fun <T> onUi(what: () -> T): T { var r: Result<T>? = null; EventQueue.invokeAndWait { r = runCatching(what) }; return r!!.getOrThrow() }
        onUi { f = Frame("Full screen test").apply { setBounds(80, 70, 500, 300); isVisible = true } }
        try {
            Thread.sleep(600)
            val whole = WholeScreen(f)
            val normal = onUi { f.bounds }
            /** What Windows itself says, to tell its view from Java's when this fails. */
            fun windows(): String {
                val u = com.sun.jna.platform.win32.User32.INSTANCE
                val hwnd = com.sun.jna.platform.win32.WinDef.HWND(com.sun.jna.Native.getWindowPointer(f))
                val r = com.sun.jna.platform.win32.WinDef.RECT().also { u.GetWindowRect(hwnd, it) }
                val p = com.sun.jna.platform.win32.WinUser.WINDOWPLACEMENT().also { u.GetWindowPlacement(hwnd, it) }
                return "Windows says ${r.left},${r.top} ${r.right - r.left}x${r.bottom - r.top}, showCmd ${p.showCmd}, style ${u.GetWindowLong(hwnd, -16).toUInt().toString(16)}"
            }
            for (maximized in listOf(false, true)) {
                onUi { f.extendedState = if (maximized) Frame.MAXIMIZED_BOTH else Frame.NORMAL }
                Thread.sleep(600)
                val bounds = onUi { f.bounds }
                val insets = onUi { f.insets }
                val screen = f.graphicsConfiguration.bounds
                repeat(3) {
                    onUi { whole.enter(); whole.enter() }
                    Thread.sleep(400)
                    assertEquals("in full screen, maximized $maximized, round $it. ${windows()}", screen, onUi { f.bounds })
                    assertEquals(java.awt.Insets(0, 0, 0, 0), onUi { f.insets })
                    if (it == 1) { onUi { f.isVisible = false }; Thread.sleep(200); onUi { f.isVisible = true }; Thread.sleep(300) } // To the tray and back
                    onUi { whole.leave(); whole.leave() }
                    Thread.sleep(400)
                    assertEquals("back, maximized $maximized, round $it. ${windows()}", bounds, onUi { f.bounds })
                    assertEquals(insets, onUi { f.insets })
                    assertEquals(maximized, onUi { f.extendedState } == Frame.MAXIMIZED_BOTH)
                }
            }
            onUi { f.extendedState = Frame.NORMAL }
            Thread.sleep(600)
            assertEquals("not maximized any more", normal, onUi { f.bounds })
        } finally { onUi { f.dispose() } }
    }

    @Test fun `the hotkey works, and is given back`() {
        val pressed = CountDownLatch(1)
        val first = Hotkey { pressed.countDown() }
        val second = Hotkey {}
        try {
            assertTrue(first.set(MuteHotkey.CTRL_ALT_SHIFT_M))
            assertFalse("taken", second.set(MuteHotkey.CTRL_ALT_SHIFT_M))
            first.stop()
            assertTrue(second.set(MuteHotkey.CTRL_ALT_SHIFT_M))
            second.stop()
            assertTrue(first.set(MuteHotkey.CTRL_ALT_M))
        } finally {
            first.stop(); second.stop()
        }
    }

    @Test fun `folders, pointer and power`() {
        assertTrue(Desktop.pictures().toString().isNotBlank())
        Desktop.movePointer(120, 130)
        assertEquals(120 to 130, Desktop.pointer().let { it.x to it.y })
        Desktop.stayAwake(system = true, screen = true)
        Desktop.stayAwake(system = false, screen = false)
        Desktop.capsLockOn
        Desktop.blockedByWindows("microphone")
    }

    @Test fun `the media libraries load`() {
        H264Decoder { _, _, _ -> }.close()
        val adm = HeadlessAudioDeviceModule()
        val f = PeerConnectionFactory.builder().setAudioDeviceModule(adm).build()
        assertTrue(f.getRtpSenderCapabilities(MediaType.VIDEO).codecs.any { it.name == "H264" })
        f.dispose()
        adm.dispose()
        runCatching { MediaDevices.getAudioCaptureDevices() }
        assertNotNull(MediaDevices.getVideoCaptureDevices())
    }
}
