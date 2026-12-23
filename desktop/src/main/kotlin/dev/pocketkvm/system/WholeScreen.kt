package dev.pocketkvm.system

import com.sun.jna.Native
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinUser
import java.awt.Window

/**
 * Full screen on Windows the way browsers do it: the window loses its frame and covers the screen it is on.
 * Java's own way takes the screen over exclusively. Leaving that can fail, and other windows then get the wrong scale.
 */
class WholeScreen(private val window: Window) {
    private class Before(val style: Int, val extended: Int, val place: WinUser.WINDOWPLACEMENT, val bounds: WinDef.RECT)
    private var before: Before? = null

    fun enter() {
        if (before != null) return
        val u = User32.INSTANCE
        val hwnd = handle() ?: return
        val place = WinUser.WINDOWPLACEMENT()
        val bounds = WinDef.RECT()
        val screen = WinUser.MONITORINFO()
        if (!u.GetWindowPlacement(hwnd, place).booleanValue() || !u.GetWindowRect(hwnd, bounds)) return
        if (!u.GetMonitorInfo(u.MonitorFromWindow(hwnd, WinUser.MONITOR_DEFAULTTONEAREST), screen).booleanValue()) return
        val old = Before(u.GetWindowLong(hwnd, WinUser.GWL_STYLE), u.GetWindowLong(hwnd, WinUser.GWL_EXSTYLE), place, bounds)
        before = old
        u.SetWindowLong(hwnd, WinUser.GWL_STYLE, old.style and FRAME.inv())
        u.SetWindowLong(hwnd, WinUser.GWL_EXSTYLE, old.extended and EDGES.inv())
        screen.rcMonitor.run { u.SetWindowPos(hwnd, null, left, top, right - left, bottom - top, KEEP_ORDER or WinUser.SWP_FRAMECHANGED) }
    }

    fun leave() {
        val old = before ?: return
        before = null
        val u = User32.INSTANCE
        val hwnd = handle() ?: return
        // Only the frame goes back: the window may have been hidden or shown in the meantime
        u.SetWindowLong(hwnd, WinUser.GWL_STYLE, u.GetWindowLong(hwnd, WinUser.GWL_STYLE) or (old.style and FRAME))
        u.SetWindowLong(hwnd, WinUser.GWL_EXSTYLE, u.GetWindowLong(hwnd, WinUser.GWL_EXSTYLE) or (old.extended and EDGES))
        u.SetWindowPos(hwnd, null, 0, 0, 0, 0, KEEP_ORDER or WinUser.SWP_NOMOVE or WinUser.SWP_NOSIZE or WinUser.SWP_FRAMECHANGED)
        u.SetWindowPlacement(hwnd, old.place)
        // To Windows a maximized window has been maximized all along, so it would leave it as big as the screen
        if (old.place.showCmd == WinUser.SW_SHOWMAXIMIZED) old.bounds.run { u.SetWindowPos(hwnd, null, left, top, right - left, bottom - top, KEEP_ORDER) }
        u.RedrawWindow(hwnd, null, null, WinDef.DWORD((WinUser.RDW_FRAME or WinUser.RDW_INVALIDATE).toLong()))
    }

    private fun handle() = if (window.isDisplayable) WinDef.HWND(Native.getWindowPointer(window)) else null

    private companion object {
        /** Title bar, menu, sizing border, minimize and maximize buttons. */
        const val FRAME = WinUser.WS_CAPTION or WinUser.WS_SYSMENU or WinUser.WS_THICKFRAME or WinUser.WS_MINIMIZEBOX or WinUser.WS_MAXIMIZEBOX
        const val EDGES = 0x1 or 0x100 or 0x200 or 0x20000
        const val KEEP_ORDER = WinUser.SWP_NOZORDER or WinUser.SWP_NOOWNERZORDER
    }
}
