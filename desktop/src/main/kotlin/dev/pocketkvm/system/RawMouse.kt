package dev.pocketkvm.system

import com.sun.jna.Memory
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.ptr.IntByReference
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

/**
 * The mouse's own movement, before Windows adds its acceleration and wherever the pointer is.
 * It is what the other computer would get with the mouse plugged in there.
 */
class RawMouse(private val onMove: (dx: Int, dy: Int) -> Unit) {
    private var thread: Thread? = null
    @Volatile private var threadId = 0

    /** False when Windows refuses; then only the pointer's position is left to go by. */
    @Synchronized fun start(): Boolean {
        if (!onWindows64) return false
        if (thread != null) return true
        val ready = CountDownLatch(1)
        var ok = false
        lastX = Int.MIN_VALUE
        thread = thread(name = "raw-mouse", isDaemon = true, priority = Thread.MAX_PRIORITY) {
            val u = User32.INSTANCE
            threadId = Kernel32.INSTANCE.GetCurrentThreadId()
            val window = u.CreateWindowEx(0, "STATIC", "Pocket KVM mouse", 0, 0, 0, 0, 0, WinDef.HWND(Pointer(-3)), null, null, null)
            ok = window != null && register(INPUT_SINK, window)
            val msg = WinUser.MSG()
            u.PeekMessage(msg, null, 0, 0, 0)
            ready.countDown()
            if (ok) {
                val data = Memory(256)
                val size = IntByReference()
                while (u.GetMessage(msg, null, 0, 0) > 0) {
                    if (msg.message == WM_INPUT) {
                        size.value = data.size().toInt()
                        if (User32More.it.GetRawInputData(Pointer(msg.lParam.toLong()), RID_INPUT, data, size, HEADER) > 0) moved(data)
                    }
                    u.DispatchMessage(msg) // Lets Windows clear the data away
                }
                register(REMOVE, null)
            }
            window?.let(u::DestroyWindow)
        }
        ready.await()
        if (!ok) thread = null
        return ok
    }

    @Synchronized fun stop() {
        val t = thread ?: return
        thread = null
        User32.INSTANCE.PostThreadMessage(threadId, WinUser.WM_QUIT, null, null)
        t.join(1000)
    }

    private val front = IntByReference()
    private val own by lazy { Kernel32.INSTANCE.GetCurrentProcessId() }
    @Volatile private var lastX = Int.MIN_VALUE
    private var lastY = 0

    private fun moved(d: Memory) {
        if (d.getInt(0) != 0) return // Not a mouse
        // This also reports what happens in other windows, and one can come to the front before ours hears of it
        User32.INSTANCE.GetWindowThreadProcessId(User32.INSTANCE.GetForegroundWindow(), front)
        if (front.value != own) return
        val x = d.getInt(HEADER + 12L)
        val y = d.getInt(HEADER + 16L)
        val flags = d.getShort(HEADER.toLong()).toInt()
        if (flags and ABSOLUTE == 0) {
            if (x != 0 || y != 0) onMove(x, y)
            return
        }
        // Remote desktops and virtual machines say where the mouse is, not how far it went, in 65536ths of the screen or of all screens
        val all = flags and ALL_SCREENS != 0
        val sx = (x.toLong() * User32.INSTANCE.GetSystemMetrics(if (all) WinUser.SM_CXVIRTUALSCREEN else WinUser.SM_CXSCREEN) / 65536).toInt()
        val sy = (y.toLong() * User32.INSTANCE.GetSystemMetrics(if (all) WinUser.SM_CYVIRTUALSCREEN else WinUser.SM_CYSCREEN) / 65536).toInt()
        if (lastX != Int.MIN_VALUE && (sx != lastX || sy != lastY)) onMove(sx - lastX, sy - lastY)
        lastX = sx
        lastY = sy
    }

    private fun register(flags: Int, window: WinDef.HWND?): Boolean {
        val d = Memory(16)
        d.clear()
        d.setShort(0, 1) // Generic desktop
        d.setShort(2, 2) // Mouse
        d.setInt(4, flags)
        d.setPointer(8, window?.pointer)
        return User32More.it.RegisterRawInputDevices(d, 1, 16)
    }

    private companion object {
        val onWindows64 = onWindowsWithPointers(8)
        const val WM_INPUT = 0x00FF
        const val RID_INPUT = 0x10000003
        const val INPUT_SINK = 0x100
        const val REMOVE = 1
        const val HEADER = 24
        const val ABSOLUTE = 1
        const val ALL_SCREENS = 2
        fun onWindowsWithPointers(size: Int) = dev.pocketkvm.data.onWindows && com.sun.jna.Native.POINTER_SIZE == size
    }
}
