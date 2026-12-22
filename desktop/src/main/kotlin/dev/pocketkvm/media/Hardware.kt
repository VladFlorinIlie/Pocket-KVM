package dev.pocketkvm.media

import dev.onvoid.webrtc.media.Device
import dev.onvoid.webrtc.media.DeviceChangeListener
import dev.onvoid.webrtc.media.MediaDevices
import dev.pocketkvm.system.Desktop
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

data class Plugged(val id: String, val name: String)

data class HardwareState(
    val microphones: List<Plugged> = emptyList(),
    val speakers: List<Plugged> = emptyList(),
    val cameras: List<Plugged> = emptyList(),
    /** Which ones Windows uses unless told otherwise. */
    val defaultMicrophone: String? = null,
    val defaultSpeaker: String? = null,
    val micBlocked: Boolean = false,
    val cameraBlocked: Boolean = false,
)

/** What is plugged into this computer, kept up to date. */
class Hardware(scope: CoroutineScope) {
    private val _state = MutableStateFlow(HardwareState())
    val state: StateFlow<HardwareState> = _state

    private val changed = Channel<Unit>(Channel.CONFLATED)
    private val listener = object : DeviceChangeListener {
        override fun deviceConnected(d: Device?) { changed.trySend(Unit) }
        override fun deviceDisconnected(d: Device?) { changed.trySend(Unit) }
    }

    init {
        scope.launch(Dispatchers.IO) {
            runCatching { MediaDevices.addDeviceChangeListener(listener) }
            try {
                while (true) {
                    _state.value = read()
                    // Nothing tells us when only the default changes, so look now and then
                    withTimeoutOrNull(4000) { changed.receive() }?.let { delay(300) }
                }
            } finally {
                runCatching { MediaDevices.removeDeviceChangeListener(listener) }
            }
        }
    }

    private fun read(): HardwareState {
        fun list(get: () -> List<Device>) = runCatching { get().map { Plugged(it.descriptor, it.name) }.distinctBy { it.id } }.getOrDefault(emptyList())
        return HardwareState(
            microphones = list { MediaDevices.getAudioCaptureDevices() },
            speakers = list { MediaDevices.getAudioRenderDevices() },
            cameras = list { MediaDevices.getVideoCaptureDevices() },
            defaultMicrophone = runCatching { MediaDevices.getDefaultAudioCaptureDevice()?.descriptor }.getOrNull(),
            defaultSpeaker = runCatching { MediaDevices.getDefaultAudioRenderDevice()?.descriptor }.getOrNull(),
            micBlocked = Desktop.blockedByWindows("microphone"),
            cameraBlocked = Desktop.blockedByWindows("webcam"),
        )
    }
}
