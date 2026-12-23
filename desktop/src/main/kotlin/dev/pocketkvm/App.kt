package dev.pocketkvm

import dev.pocketkvm.core.Link
import dev.pocketkvm.data.DeviceStore
import dev.pocketkvm.data.ExchangeStore
import dev.pocketkvm.data.MacroStore
import dev.pocketkvm.data.MuteHotkey
import dev.pocketkvm.data.SettingsStore
import dev.pocketkvm.data.SystemKeys
import dev.pocketkvm.data.WindowStore
import dev.pocketkvm.data.onWindows
import dev.pocketkvm.media.Hardware
import dev.pocketkvm.session.ActiveSession
import dev.pocketkvm.system.AppAction
import dev.pocketkvm.system.Desktop
import dev.pocketkvm.system.HeldPointer
import dev.pocketkvm.system.Hotkey
import dev.pocketkvm.system.KeyGate
import dev.pocketkvm.system.KeyTarget
import dev.pocketkvm.system.RawMouse
import dev.pocketkvm.system.KeyboardHook
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.awt.EventQueue
import java.awt.Point
import java.awt.Rectangle

/**
 * Where a grabbed pointer waits: where the user clicked, but far enough from the edges that a fast movement isn't cut short there.
 * Not simply the middle, because the floating keyboard could be there and would get the clicks.
 */
internal fun roomToMove(click: Point, area: Rectangle): Point {
    fun keepOff(v: Int, from: Int, size: Int): Int { val room = minOf(300, size / 3); return v.coerceIn(from + room, from + size - room) }
    return Point(keepOff(click.x, area.x, area.width), keepOff(click.y, area.y, area.height))
}

object AppVersion { val name: String = AppVersion::class.java.getResource("/version.txt")?.readText()?.trim() ?: "development" }

/** What outlives any window: the stores, the connection, and the keyboard. */
class PocketApp {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val devices = DeviceStore()
    val settings = SettingsStore()
    val windows = WindowStore()
    private val macros = MacroStore()
    private val exchanges = ExchangeStore()
    private val hardware = Hardware(scope)

    private val _session = MutableStateFlow<ActiveSession?>(null)
    val session: StateFlow<ActiveSession?> = _session

    fun openSession(id: String) {
        val d = devices[id] ?: return
        val last = _session.value
        closeSession()
        _session.value = ActiveSession(d, devices, settings, macros, hardware, exchanges, after = last?.videoJob)
    }

    fun closeSession() {
        releaseMouse()
        _session.value?.close()
        _session.value = null
    }

    /** After the address, the login or the accepted certificate changed. */
    fun reopenSession() { _session.value?.let { openSession(it.device.id) } }

    // ---- Microphone from anywhere -----------------------------------------------------------------------------

    /** Counts up whenever the hotkey changed something, so the windows can show it. */
    val muteShown = MutableStateFlow(0)
    val hotkeyTaken = MutableStateFlow(false)
    private val hotkey = Hotkey(::toggleMute)

    fun toggleMute() {
        val s = _session.value ?: return
        if (!s.settings.value.mic || s.link.value != Link.Online) return
        s.setMicMuted(!s.micMuted.value)
        muteShown.value++
    }

    // ---- Keyboard -----------------------------------------------------------------------------------------------

    /** App shortcuts that belong to the screen of the connection. */
    val screenActions = MutableSharedFlow<AppAction>(extraBufferCapacity = 4)

    /** What the other app shortcuts do; set by the windows. */
    var onAction: (AppAction) -> Unit = {}
    private var capsOn = false

    private val gate = KeyGate(object : KeyTarget {
        override fun remote(code: String, down: Boolean) {
            if (code == "CapsLock" && down) capsOn = !capsOn
            _session.value?.input?.hardwareKey(code, down, capsOn)
        }
        override fun releaseAll() { _session.value?.input?.releaseAll() }
        override fun action(a: AppAction) {
            // Windows drops a keyboard hook that takes too long, and muting has to wait for the audio
            when (a) {
                AppAction.MUTE_MIC -> EventQueue.invokeLater(::toggleMute)
                AppAction.PASTE, AppAction.SELECT -> screenActions.tryEmit(a)
                else -> onAction(a)
            }
        }
        override fun pressLocally(code: String) { if (onWindows) KeyboardHook.press(code) }
    })
    private val hook = if (onWindows) KeyboardHook(gate::key) else null
    private var hooked = false

    /** Takes the keyboard for the remote computer, or gives it back. */
    fun captureKeys(on: Boolean, isFullScreen: Boolean) {
        val s = settings.flow.value
        gate.rules = KeyGate.Rules(
            systemKeysRemote = s.systemKeys == SystemKeys.ALWAYS || (s.systemKeys == SystemKeys.FULL_SCREEN && isFullScreen),
            appShortcuts = s.appShortcuts,
            shareCaps = s.syncCaps,
            muteKey = when (s.muteHotkey) {
                MuteHotkey.CTRL_ALT_SHIFT_M -> KeyGate.Mute("KeyM", setOf(KeyGate.CTRL, KeyGate.ALT, KeyGate.SHIFT))
                MuteHotkey.CTRL_ALT_M -> KeyGate.Mute("KeyM", setOf(KeyGate.CTRL, KeyGate.ALT))
                MuteHotkey.PAUSE -> KeyGate.Mute("Pause", emptySet())
                MuteHotkey.OFF -> null
            },
        )
        if (on == capturing) return
        capturing = on
        if (on) {
            capsOn = Desktop.capsLockOn
            hooked = hook?.start() == true
        } else {
            hook?.stop()
            hooked = false
            gate.reset()
        }
    }

    private var capturing = false

    /** Keys as the window gets them, for when there is no hook. Returns true when they were used. */
    fun windowKey(code: String?, down: Boolean): Boolean {
        if (!capturing) return false
        if (!hooked && code != null) gate.key(code, down)
        return true
    }

    // ---- Mouse in relative mode ----------------------------------------------------------------------------------

    private val _grabbed = MutableStateFlow(false)
    /** The pointer is hidden and held in place, and only its movement goes to the remote computer. */
    val grabbed: StateFlow<Boolean> = _grabbed
    private var grabJob: Job? = null
    private val rawMouse = RawMouse { dx, dy -> _session.value?.input?.moveBy(dx.toFloat(), dy.toFloat()) }

    /** [picture] is its place on the screen, seen from the pointer. */
    fun grabMouse(picture: Rectangle) {
        if (_grabbed.value) return
        val click = Desktop.pointer()
        val area = Rectangle(picture.x + click.x, picture.y + click.y, picture.width, picture.height)
        val at = roomToMove(click, area)
        if (rawMouse.start()) {
            Desktop.movePointer(at.x, at.y)
            // The pointer has nothing to do but stay where it is. Windows forgets that now and then.
            grabJob = scope.launch(Dispatchers.IO) { while (true) { Desktop.confinePointer(Rectangle(at.x, at.y, 1, 1)); delay(250) } }
        } else {
            val pointer = HeldPointer(Desktop::pointer, Desktop::movePointer)
            if (!pointer.hold(at)) {
                _session.value?.notice(if (onWindows) "Windows doesn't let the app hold the mouse" else "This desktop doesn't let the app hold the mouse. Relative mode needs an X11 session.")
                return
            }
            Desktop.confinePointer(area)
            grabJob = scope.launch(Dispatchers.IO) {
                while (true) {
                    delay(6)
                    val d = pointer.moved()
                    if (d.x != 0 || d.y != 0) _session.value?.input?.moveBy(d.x.toFloat(), d.y.toFloat())
                }
            }
        }
        _grabbed.value = true
        _session.value?.notice(if (settings.flow.value.appShortcuts) "Ctrl Alt Shift Z releases the mouse" else "Switch to another window to release the mouse")
    }

    fun releaseMouse() {
        if (!_grabbed.value) return
        val holding = grabJob
        holding?.cancel()
        rawMouse.stop()
        Desktop.confinePointer(null)
        holding?.invokeOnCompletion { if (!_grabbed.value) Desktop.confinePointer(null) }
        _grabbed.value = false
    }

    init {
        // The hotkey is taken from other programs only while there is something to mute
        scope.launch {
            combine(settings.flow, _session) { s, open -> if (open != null && s.mic) s.muteHotkey else MuteHotkey.OFF }
                .distinctUntilChanged().collect { hotkeyTaken.value = !hotkey.set(it) }
        }
    }

    fun quit() {
        captureKeys(false, false)
        val last = _session.value
        closeSession()
        hotkey.stop()
        last?.awaitClosed()
        Thread.sleep(100) // For what is still on its way out
    }
}
