package dev.pocketkvm.media

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build

/**
 * While the microphone is on, Android treats the session like a call and would use the earpiece.
 * This picks a headset when there is one and the loudspeaker otherwise.
 */
class AudioRoute(context: Context) {
    private val am = context.getSystemService(AudioManager::class.java)
    private var active = false

    data class Output(val id: Int, val name: String)

    fun outputs(): List<Output> =
        if (Build.VERSION.SDK_INT < 31) emptyList()
        else am.availableCommunicationDevices.map { Output(it.id, label(it)) }

    fun current(): Int? = if (Build.VERSION.SDK_INT < 31) null else am.communicationDevice?.id

    fun select(id: Int) {
        if (Build.VERSION.SDK_INT >= 31) am.availableCommunicationDevices.firstOrNull { it.id == id }?.let(am::setCommunicationDevice)
    }

    fun startCall() {
        if (active) return
        active = true
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        if (Build.VERSION.SDK_INT >= 31) {
            val all = am.availableCommunicationDevices
            (PREFERENCE.firstNotNullOfOrNull { t -> all.firstOrNull { it.type == t } })?.let(am::setCommunicationDevice)
        } else {
            @Suppress("DEPRECATION")
            am.isSpeakerphoneOn = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).none { it.type in HEADSETS }
        }
    }

    fun endCall() {
        if (!active) return
        active = false
        if (Build.VERSION.SDK_INT >= 31) am.clearCommunicationDevice()
        else @Suppress("DEPRECATION") { am.isSpeakerphoneOn = false }
        am.mode = AudioManager.MODE_NORMAL
    }

    private fun label(d: AudioDeviceInfo) = when (d.type) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Speaker"
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "Earpiece"
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "Wired headset"
        else -> d.productName?.toString()?.ifBlank { null } ?: "Headset"
    }

    private companion object {
        val HEADSETS = setOf(
            AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        )
        val PREFERENCE = listOf(
            AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
        )
    }
}
