package dev.pocketkvm.system

import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.Shell32Util
import com.sun.jna.platform.win32.ShlObj
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinBase
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinReg
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.WString
import dev.pocketkvm.data.MuteHotkey
import dev.pocketkvm.data.onWindows
import java.awt.MouseInfo
import java.awt.Point
import java.awt.Rectangle
import java.awt.Robot
import java.awt.Window
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

/** Things only the operating system can do. On anything but Windows most of them quietly do nothing. */
object Desktop {
    /** Groups the app's windows and notifications under its own name and icon. */
    fun identify() { if (onWindows) runCatching { Shell32More.it.SetCurrentProcessExplicitAppUserModelID(WString("dev.pocketkvm.pc")) } }

    fun darkTitleBar(w: Window) {
        if (!onWindows) return
        runCatching {
            val on = Memory(4).apply { setInt(0, 1) }
            val hwnd = WinDef.HWND(Native.getWindowPointer(w))
            // The number changed between Windows 10 versions
            if (Dwm.it?.DwmSetWindowAttribute(hwnd, 20, on, 4)?.toInt() != 0) Dwm.it?.DwmSetWindowAttribute(hwnd, 19, on, 4)
            // Windows 11 can also match the bar to the app's own background (0x00BBGGRR)
            Dwm.it?.DwmSetWindowAttribute(hwnd, 35, Memory(4).apply { setInt(0, 0x211C18) }, 4)
        }
    }

    /** Keeps the screen on, or at least the computer awake. Counts for the thread it is called on, so always use the same one. */
    fun stayAwake(system: Boolean, screen: Boolean) {
        if (!onWindows) return
        val flags = WinBase.ES_CONTINUOUS or (if (system) WinBase.ES_SYSTEM_REQUIRED else 0) or (if (screen) WinBase.ES_DISPLAY_REQUIRED else 0)
        Kernel32.INSTANCE.SetThreadExecutionState(flags)
    }

    val capsLockOn: Boolean
        get() = if (onWindows) User32More.it.GetKeyState(0x14).toInt() and 1 != 0
        else runCatching { java.awt.Toolkit.getDefaultToolkit().getLockingKeyState(java.awt.event.KeyEvent.VK_CAPS_LOCK) }.getOrDefault(false)

    fun pictures(): Path =
        if (onWindows) Path.of(Shell32Util.getFolderPath(ShlObj.CSIDL_MYPICTURES)) else Path.of(System.getProperty("user.home"), "Pictures")

    // ---- Start with Windows -----------------------------------------------------------------------------

    private const val RUN = "Software\\Microsoft\\Windows\\CurrentVersion\\Run"
    private const val NAME = "Pocket KVM"

    /** The program file, when running as one and not from a build tool. */
    private val program: String? = System.getProperty("jpackage.app-path")
    val canStartWithWindows: Boolean get() = onWindows && program != null

    var startsWithWindows: Boolean
        get() = canStartWithWindows && Advapi32Util.registryValueExists(WinReg.HKEY_CURRENT_USER, RUN, NAME)
        set(on) {
            if (!canStartWithWindows) return
            if (on) Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, RUN, NAME, "\"$program\" --tray")
            else if (startsWithWindows) Advapi32Util.registryDeleteValue(WinReg.HKEY_CURRENT_USER, RUN, NAME)
        }

    // ---- Windows' privacy settings ------------------------------------------------------------------------

    /** True when Windows keeps desktop programs away from "microphone" or "webcam". The program itself isn't told. */
    fun blockedByWindows(what: String): Boolean {
        if (!onWindows) return false
        val base = "Software\\Microsoft\\Windows\\CurrentVersion\\CapabilityAccessManager\\ConsentStore\\$what"
        fun denied(root: WinReg.HKEY, key: String) =
            runCatching { Advapi32Util.registryValueExists(root, key, "Value") && Advapi32Util.registryGetStringValue(root, key, "Value") == "Deny" }.getOrDefault(false)
        return denied(WinReg.HKEY_LOCAL_MACHINE, base) || denied(WinReg.HKEY_CURRENT_USER, base) || denied(WinReg.HKEY_CURRENT_USER, "$base\\NonPackaged")
    }

    fun openPrivacySettings(what: String) { runCatching { Runtime.getRuntime().exec(arrayOf("explorer.exe", "ms-settings:privacy-$what")) } }

    fun openFolder(folder: Path) {
        if (onWindows) ProcessBuilder("explorer.exe", folder.toString()).start()
        else if (runCatching { ProcessBuilder("xdg-open", folder.toString()).start() }.isFailure) java.awt.Desktop.getDesktop().open(folder.toFile())
    }

    fun browse(url: String) {
        // Java knows only some of Linux's desktops
        if (onWindows || runCatching { ProcessBuilder("xdg-open", url).start() }.isFailure) runCatching { java.awt.Desktop.getDesktop().browse(java.net.URI(url)) }
    }

    // ---- Pointer --------------------------------------------------------------------------------------------

    /** Real pixels, across all screens. */
    fun pointer(): Point = if (onWindows) WinDef.POINT().let { User32.INSTANCE.GetCursorPos(it); Point(it.x, it.y) } else MouseInfo.getPointerInfo()?.location ?: Point()

    private val robot by lazy { Robot() }
    fun movePointer(x: Int, y: Int) { if (onWindows) User32.INSTANCE.SetCursorPos(x.toLong(), y.toLong()) else robot.mouseMove(x, y) }

    /** Real pixels; null when the window is gone. */
    fun bounds(w: Window): Rectangle? {
        if (!w.isShowing) return null
        if (!onWindows) return w.bounds
        val r = WinDef.RECT()
        return if (User32.INSTANCE.GetWindowRect(WinDef.HWND(Native.getWindowPointer(w)), r)) Rectangle(r.left, r.top, r.right - r.left, r.bottom - r.top) else null
    }

    fun confinePointer(area: Rectangle?) {
        if (onWindows) User32More.it.ClipCursor(area?.let { WinDef.RECT().apply { left = it.x; top = it.y; right = it.x + it.width; bottom = it.y + it.height } })
    }

    /** Lets the running copy of the app come to the front when a second one is started. */
    fun allowOthersToFront() { if (onWindows) runCatching { User32More.it.AllowSetForegroundWindow(-1) } }
}

/** A key combination that works whichever program is in front. */
class Hotkey(private val onPress: () -> Unit) {
    private var thread: Thread? = null
    @Volatile private var threadId = 0

    /** False when another program already has this combination. */
    @Synchronized fun set(key: MuteHotkey): Boolean {
        stop()
        if (!onWindows || key == MuteHotkey.OFF) return true
        val all = WinUser.MOD_CONTROL or WinUser.MOD_ALT
        val (mods, vk) = when (key) {
            MuteHotkey.CTRL_ALT_SHIFT_M -> all or WinUser.MOD_SHIFT to 'M'.code
            MuteHotkey.CTRL_ALT_M -> all to 'M'.code
            else -> 0 to 0x13
        }
        val ready = CountDownLatch(1)
        var ok = false
        thread = thread(name = "hotkey", isDaemon = true) {
            val u = User32.INSTANCE
            threadId = Kernel32.INSTANCE.GetCurrentThreadId()
            // A window nobody sees, which exists only to receive the message
            val window = u.CreateWindowEx(0, "STATIC", "Pocket KVM hotkey", 0, 0, 0, 0, 0, HWND_MESSAGE, null, null, null)
            ok = window != null && u.RegisterHotKey(window, 1, mods or WinUser.MOD_NOREPEAT, vk)
            val msg = WinUser.MSG()
            u.PeekMessage(msg, null, 0, 0, 0)
            ready.countDown()
            if (ok) {
                while (u.GetMessage(msg, null, 0, 0) > 0) if (msg.message == WinUser.WM_HOTKEY) onPress()
                u.UnregisterHotKey(window.pointer, 1)
            }
            window?.let(u::DestroyWindow)
        }
        ready.await()
        if (!ok) thread = null
        return ok
    }

    private companion object { val HWND_MESSAGE = WinDef.HWND(Pointer(-3)) }

    @Synchronized fun stop() {
        val t = thread ?: return
        thread = null
        User32.INSTANCE.PostThreadMessage(threadId, WinUser.WM_QUIT, null, null)
        t.join(1000)
    }
}
