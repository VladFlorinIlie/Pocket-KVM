package dev.pocketkvm.system

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinNT
import com.sun.jna.win32.StdCallLibrary
import com.sun.jna.win32.W32APIOptions

/** The few Windows functions JNA's own library doesn't have. */
internal interface User32More : StdCallLibrary {
    fun keybd_event(vk: Byte, scan: Byte, flags: Int, extra: Pointer?)
    fun ClipCursor(rect: WinDef.RECT?): Boolean
    fun AllowSetForegroundWindow(pid: Int): Boolean
    fun GetKeyState(vk: Int): Short
    fun RegisterRawInputDevices(devices: Pointer, count: Int, size: Int): Boolean
    fun GetRawInputData(input: Pointer, what: Int, data: Pointer, size: com.sun.jna.ptr.IntByReference, header: Int): Int

    companion object { val it: User32More by lazy { Native.load("user32", User32More::class.java, W32APIOptions.DEFAULT_OPTIONS) } }
}

internal interface Dwm : StdCallLibrary {
    fun DwmSetWindowAttribute(hwnd: WinDef.HWND, attribute: Int, value: Pointer, size: Int): WinNT.HRESULT

    companion object { val it: Dwm? by lazy { runCatching { Native.load("dwmapi", Dwm::class.java) }.getOrNull() } }
}

internal interface Shell32More : StdCallLibrary {
    fun SetCurrentProcessExplicitAppUserModelID(id: com.sun.jna.WString): WinNT.HRESULT

    companion object { val it: Shell32More by lazy { Native.load("shell32", Shell32More::class.java) } }
}
