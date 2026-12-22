package dev.pocketkvm.system

import com.sun.jna.Pointer
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.ptr.IntByReference
import java.lang.ref.Reference
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

/**
 * Sees keys before Windows acts on them, which is the only way to pass on the Windows key or Alt Tab.
 * It is in place only while the app's window has the keyboard, and lets everything through unless
 * that window really is in front.
 */
class KeyboardHook(private val onKey: (code: String, down: Boolean) -> Boolean) {
    private var thread: Thread? = null
    @Volatile private var threadId = 0

    @Synchronized fun start(): Boolean {
        if (thread != null) return true
        val ready = CountDownLatch(1)
        var ok = false
        thread = thread(name = "keyboard-hook", isDaemon = true, priority = Thread.MAX_PRIORITY) {
            val u = User32.INSTANCE
            val own = Kernel32.INSTANCE.GetCurrentProcessId()
            val pid = IntByReference()
            val proc = WinUser.LowLevelKeyboardProc { n, message, info ->
                val taken = n >= 0 && Pointer.nativeValue(info.dwExtraInfo?.toPointer()) != MARK && run {
                    u.GetWindowThreadProcessId(u.GetForegroundWindow(), pid)
                    pid.value == own && handle(info, message.toInt())
                }
                if (taken) WinDef.LRESULT(1) else u.CallNextHookEx(null, n, message, WinDef.LPARAM(Pointer.nativeValue(info.pointer)))
            }
            val hook = u.SetWindowsHookEx(WinUser.WH_KEYBOARD_LL, proc, Kernel32.INSTANCE.GetModuleHandle(null), 0)
            threadId = Kernel32.INSTANCE.GetCurrentThreadId()
            ok = hook != null
            val msg = WinUser.MSG()
            u.PeekMessage(msg, null, 0, 0, 0) // Gives the thread a message queue, so stop() has something to post to
            ready.countDown()
            if (hook == null) return@thread
            try {
                while (u.GetMessage(msg, null, 0, 0) > 0) u.DispatchMessage(msg)
            } finally {
                u.UnhookWindowsHookEx(hook)
                // Nothing here uses it any more, so Java could clear it away while Windows still calls it
                Reference.reachabilityFence(proc)
            }
        }
        ready.await()
        if (!ok) thread = null
        return ok
    }

    @Synchronized fun stop() {
        val t = thread ?: return
        thread = null
        User32.INSTANCE.PostThreadMessage(threadId, WinUser.WM_QUIT, null, null)
        if (t !== Thread.currentThread()) t.join(1000)
    }

    private fun handle(k: WinUser.KBDLLHOOKSTRUCT, message: Int): Boolean {
        val code = name(k.vkCode, k.scanCode, k.flags and LLKHF_EXTENDED != 0) ?: return k.scanCode == FAKE_CTRL
        return onKey(code, message == WinUser.WM_KEYDOWN || message == WinUser.WM_SYSKEYDOWN)
    }

    companion object {
        private const val LLKHF_EXTENDED = 1
        /** Windows adds a left Ctrl to every AltGr on layouts that have one. It isn't a real key. */
        internal const val FAKE_CTRL = 0x21D
        /** Tells keys pressed by [press] from those of the person typing. */
        private const val MARK = 0x504B564DL
        private const val KEYEVENTF_EXTENDEDKEY = 1

        internal fun name(vk: Int, scan: Int, extended: Boolean): String? = when {
            scan == FAKE_CTRL || vk in 0xAD..0xB7 || vk in 0xA6..0xAC -> null // Volume, media and browser keys stay here
            vk == 0x13 || vk == 0x03 -> "Pause"
            vk == 0x90 -> "NumLock"
            vk == 0x2C -> "PrintScreen"
            else -> ScanCodes.name(scan and 0xFF, extended)
        }

        /** Presses a modifier here, on behalf of keys that were taken away. */
        fun press(code: String) {
            val (vk, scan, flags) = when (code) {
                "ControlLeft" -> Triple(0xA2, 0x1D, 0)
                "ControlRight" -> Triple(0xA3, 0x1D, KEYEVENTF_EXTENDEDKEY)
                "ShiftLeft" -> Triple(0xA0, 0x2A, 0)
                "ShiftRight" -> Triple(0xA1, 0x36, 0)
                "AltLeft" -> Triple(0xA4, 0x38, 0)
                "AltRight" -> Triple(0xA5, 0x38, KEYEVENTF_EXTENDEDKEY)
                "MetaLeft" -> Triple(0x5B, 0x5B, KEYEVENTF_EXTENDEDKEY)
                "MetaRight" -> Triple(0x5C, 0x5C, KEYEVENTF_EXTENDEDKEY)
                else -> return
            }
            User32More.it.keybd_event(vk.toByte(), scan.toByte(), flags, Pointer(MARK))
        }
    }
}
