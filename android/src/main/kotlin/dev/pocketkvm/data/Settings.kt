package dev.pocketkvm.data

import android.content.Context
import androidx.core.content.edit
import dev.pocketkvm.core.InputOptions
import dev.pocketkvm.core.KvmJson
import dev.pocketkvm.core.TouchMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

enum class VideoMode(val title: String, val detail: String) {
    WEBRTC("WebRTC", "Fastest. Carries sound, microphone and camera."),
    DIRECT("Direct H.264", "Video only, over the same connection as the controls. Works where WebRTC is blocked."),
    MJPEG("MJPEG", "Oldest and heaviest. For PiKVMs without H.264."),
}

enum class LandscapeKeyboard { BELOW, SEE_THROUGH, FLOATING }

@Serializable
data class Settings(
    // Touch and mouse
    val touchMode: TouchMode = TouchMode.TRACKPAD,
    val sensitivity: Float = 1f,
    val scrollSpeed: Int = 5,
    val tapToClick: Boolean = true,
    val reverseScrollY: Boolean = false,
    val reverseScrollX: Boolean = false,
    val mouseIntervalMs: Int = 10,
    val squash: Boolean = true,
    val showPointer: Boolean = true,
    val haptics: Boolean = true,
    val volumeKeysClick: Boolean = false,
    // Keyboard
    val typeWithHostKeymap: Boolean = false,
    val badLink: Boolean = false,
    val swapCtrlCaps: Boolean = false,
    val syncCaps: Boolean = false,
    val magicKey: String = "ControlRight",
    /** Null: whatever suits the size of the device. */
    val landscapeKeyboard: LandscapeKeyboard? = null,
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
    val cameraFront: Boolean = true,
    // App
    val lock: Boolean = false,
    /** Seconds in the background before the lock closes again. */
    val lockAfter: Int = 0,
    val keepInBackground: Boolean = false,
    val pictureInPicture: Boolean = true,
    val keepScreenOn: Boolean = true,
    val drivesByDate: Boolean = false,
    /** Of buttons and text, in percent of what the phone is set to. */
    val interfaceSize: Int = 100,
) {
    fun inputOptions(muted: Boolean) = InputOptions(
        muted = muted, badLink = badLink, swapCtrlCaps = swapCtrlCaps, syncCaps = syncCaps, magicKey = magicKey,
        mouseIntervalMs = mouseIntervalMs.toLong(), sensitivity = sensitivity, squash = squash,
        reverseScrollY = reverseScrollY, reverseScrollX = reverseScrollX,
    )
}

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _flow = MutableStateFlow(
        prefs.getString("json", null)?.let { runCatching { KvmJson.decodeFromString<Settings>(it) }.getOrNull() } ?: Settings(),
    )
    val flow: StateFlow<Settings> = _flow

    fun update(change: (Settings) -> Settings) {
        _flow.value = change(_flow.value)
        prefs.edit { putString("json", KvmJson.encodeToString(Settings.serializer(), _flow.value)) }
    }
}
