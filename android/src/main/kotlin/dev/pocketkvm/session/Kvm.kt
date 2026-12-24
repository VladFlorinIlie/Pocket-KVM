package dev.pocketkvm.session

import android.net.Uri
import dev.pocketkvm.core.HidInput
import dev.pocketkvm.core.KvmClient
import dev.pocketkvm.core.KvmState
import dev.pocketkvm.core.UsbFunction
import dev.pocketkvm.core.UsbPort
import dev.pocketkvm.core.Link
import dev.pocketkvm.core.Macro
import dev.pocketkvm.core.Viewport
import dev.pocketkvm.data.Device
import dev.pocketkvm.data.SavedMacro
import dev.pocketkvm.data.Settings
import dev.pocketkvm.media.MediaState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** A file on its way to or from PiKVM. [total] is 0 while unknown. */
data class Transfer(val title: String, val name: String, val done: Long = 0, val total: Long = 0)

data class LastCall(val mic: Boolean, val camera: Boolean)

data class MacroUi(
    val recording: Boolean = false,
    /** Index of the step being played, or null. */
    val playing: Int? = null,
    val loop: Boolean = false,
    val current: Macro = Macro(emptyList()),
    val recorded: Int = 0,
    val saved: List<SavedMacro> = emptyList(),
)

/** Everything the screens need from a connection. The app uses [ActiveSession]; UI tests use a fake. */
interface Kvm {
    val device: Device
    val client: KvmClient
    val link: StateFlow<Link>
    val state: StateFlow<KvmState>
    val settings: StateFlow<Settings>
    val media: StateFlow<MediaState>
    val muted: StateFlow<Boolean>
    val transfer: StateFlow<Transfer?>
    val macros: StateFlow<MacroUi>
    /** Microphone and camera from last time, waiting for a yes before they go live again. */
    val lastCall: StateFlow<LastCall?>
    fun dismissLastCall()

    /** Short notices, mostly things that went wrong. */
    val messages: Flow<String>
    val input: HidInput

    fun configure(change: (Settings) -> Settings)
    fun setMuted(on: Boolean)

    /** Runs a request in the background and reports a failure as "[what]: reason". */
    fun request(what: String, block: suspend KvmClient.() -> Unit)
    fun notice(text: String)

    fun signIn(code: String?)
    fun trust(fingerprint: String)
    fun retryVideo()

    /** Types text on the host; characters outside the US layout go through PiKVM's keymaps. */
    fun typeText(text: String)
    fun shortcut(codes: List<String>)
    fun paste(text: String)
    fun atx(button: String)
    fun gpioSwitch(channel: String, on: Boolean)
    fun gpioPulse(channel: String)

    /** What is on PiKVM's USB port, see [dev.pocketkvm.core.UsbControl]. */
    val usb: UsbLook
    /** While something is being turned on or off there. */
    val usbBusy: StateFlow<Boolean>
    fun turnUsb(name: String, on: Boolean)

    fun recognize(left: Int, top: Int, right: Int, bottom: Int, onText: (String) -> Unit)

    fun upload(uri: Uri, partition: String)
    fun uploadUrl(url: String, partition: String)
    fun download(image: String, to: Uri)
    fun cancelTransfer()

    fun record()
    fun stopMacro()
    fun play()
    fun setLoop(on: Boolean)
    fun loadMacro(m: SavedMacro)
    fun saveMacro(name: String)
    fun deleteMacro(name: String)
    fun importMacro(uri: Uri)
    fun exportMacro(uri: Uri)
    fun clearMacro()
}

/** What the menu asks about PiKVM's USB port. */
interface UsbLook {
    /** Null when PiKVM doesn't have the add-on for it. */
    suspend fun port(): UsbPort?
    fun canSwitch(f: UsbFunction): Boolean
}

/** Zoom and pointer position, kept outside the screen so rotating the phone doesn't lose them. */
data class ViewState(val viewport: Viewport = Viewport(), val pointerX: Float = 0.5f, val pointerY: Float = 0.5f)
