package dev.pocketkvm.data

import dev.pocketkvm.core.InputOptions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import java.nio.file.Path

enum class VideoMode(val title: String, val detail: String) {
    WEBRTC("WebRTC", "Fastest. Carries sound, microphone and camera."),
    DIRECT("Direct H.264", "Video only, over the same connection as the controls. Works where WebRTC is blocked."),
    MJPEG("MJPEG", "Oldest and heaviest. For PiKVMs without H.264."),
}

/** Where the on-screen keyboard goes. */
enum class KeyboardPlace { BELOW, SEE_THROUGH, FLOATING }

/** What the local pointer looks like over the picture. */
enum class PointerLook { ARROW, DOT, HIDDEN }

/** When the Windows key, Alt Tab and the like go to the remote computer instead of this one. */
enum class SystemKeys { FULL_SCREEN, ALWAYS, NEVER }

enum class OnClose { TRAY, QUIT }

/** Works in every program, so the choices are combinations few programs use. */
enum class MuteHotkey(val title: String) { CTRL_ALT_SHIFT_M("Ctrl Alt Shift M"), CTRL_ALT_M("Ctrl Alt M"), PAUSE("Pause"), OFF("Off") }

@Serializable
data class Settings(
    // Mouse
    val pointer: PointerLook = PointerLook.ARROW,
    val sensitivity: Float = 1f,
    val scrollSpeed: Int = 1,
    val reverseScrollY: Boolean = false,
    val reverseScrollX: Boolean = false,
    val mouseIntervalMs: Int = 10,
    val squash: Boolean = true,
    // Keyboard
    val systemKeys: SystemKeys = SystemKeys.FULL_SCREEN,
    val appShortcuts: Boolean = true,
    val badLink: Boolean = false,
    val swapCtrlCaps: Boolean = false,
    val syncCaps: Boolean = false,
    val magicKey: String = "",
    val keyboardPlace: KeyboardPlace = KeyboardPlace.BELOW,
    val keyboardOpacity: Int = 40,
    /** Of the floating keyboard: width, and place within the space left over, all from 0 to 1. */
    val keyboardSize: Float = 0.62f,
    val keyboardX: Float = 0.5f,
    val keyboardY: Float = 1f,
    // Text
    val keymap: String? = null,
    val pasteDelayMs: Int = 20,
    val hidePaste: Boolean = false,
    val ocrLang: String? = null,
    // Confirmations
    val askPaste: Boolean = true,
    val askPower: Boolean = true,
    val askSysRq: Boolean = true,
    val askSwitchWithDrive: Boolean = true,
    // Video and sound
    val videoMode: VideoMode = VideoMode.WEBRTC,
    val orientation: Int = 0,
    val sound: Boolean = true,
    val volume: Int = 100,
    val mic: Boolean = false,
    val micRaw: Boolean = false,
    val camera: Boolean = false,
    /** Empty means whatever Windows uses. */
    val speakerId: String = "",
    val micId: String = "",
    val cameraId: String = "",
    // App
    val onClose: OnClose = OnClose.TRAY,
    val muteHotkey: MuteHotkey = MuteHotkey.CTRL_ALT_SHIFT_M,
    val keepScreenOn: Boolean = true,
    /** Device to open when the app starts. */
    val connectAtStart: String? = null,
    val drivesByDate: Boolean = false,
    /** The hint about the tray has been shown. */
    val trayExplained: Boolean = false,
    /** Of buttons and text, in percent of what the system asks for. */
    val interfaceSize: Int = 100,
    /** Ordinary files can be sent as the contents of a virtual USB stick. */
    val packFiles: Boolean = false,
    /** A folder that this computer and the other one use in turns. */
    val exchange: Boolean = false,
    /** Size of its stick. */
    val exchangeMb: Int = 128,
    /** A folder on PiKVM that both computers see at the same time. */
    val shared: Boolean = false,
) {
    fun inputOptions(muted: Boolean) = InputOptions(
        muted = muted, badLink = badLink, swapCtrlCaps = swapCtrlCaps, syncCaps = syncCaps, magicKey = magicKey,
        mouseIntervalMs = mouseIntervalMs.toLong(), sensitivity = sensitivity, squash = squash,
        reverseScrollY = reverseScrollY, reverseScrollX = reverseScrollX,
    )
}

class SettingsStore(folder: Path = AppFolder.path) {
    private val file = JsonFile(folder.resolve("settings.json"), Settings.serializer())
    private val _flow = MutableStateFlow(file.read() ?: Settings())
    val flow: StateFlow<Settings> = _flow

    @Synchronized fun update(change: (Settings) -> Settings) {
        val next = change(_flow.value)
        if (next == _flow.value) return
        _flow.value = next
        file.write(next)
    }
}

/** Where the windows were, in the units Compose uses (dp). */
@Serializable
data class WindowPlace(
    val x: Float? = null, val y: Float? = null, val width: Float = 1320f, val height: Float = 820f, val maximized: Boolean = false,
    val miniX: Float? = null, val miniY: Float? = null, val miniWidth: Float = 420f,
)

class WindowStore(folder: Path = AppFolder.path) {
    private val file = JsonFile(folder.resolve("window.json"), WindowPlace.serializer())
    var place: WindowPlace = file.read() ?: WindowPlace()
        private set

    fun update(change: (WindowPlace) -> WindowPlace) {
        val next = change(place)
        if (next == place) return
        place = next
        file.write(next)
    }
}
