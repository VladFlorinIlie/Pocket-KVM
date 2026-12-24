package dev.pocketkvm.session

import dev.pocketkvm.core.FatImage
import dev.pocketkvm.core.HidInput
import dev.pocketkvm.core.KvmClient
import dev.pocketkvm.core.KvmState
import dev.pocketkvm.core.Link
import dev.pocketkvm.core.Macro
import dev.pocketkvm.core.SharedItem
import dev.pocketkvm.core.UsbFunction
import dev.pocketkvm.core.UsbPort
import dev.pocketkvm.core.Viewport
import dev.pocketkvm.data.Device
import dev.pocketkvm.data.SavedMacro
import dev.pocketkvm.data.Settings
import dev.pocketkvm.media.HardwareState
import dev.pocketkvm.media.MediaState
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What the menus ask about PiKVM's USB port. */
interface UsbLook {
    /** Null when PiKVM doesn't have the add-on for it. */
    suspend fun port(): UsbPort?
    fun canSwitch(f: UsbFunction): Boolean
}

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
    /** The microphone stays connected but sends silence. */
    val micMuted: StateFlow<Boolean>
    /** Microphones, speakers and cameras of this computer. */
    val hardware: StateFlow<HardwareState>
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
    fun setMicMuted(on: Boolean)

    /** Runs a request in the background and reports a failure as "[what]: reason". */
    fun request(what: String, block: suspend KvmClient.() -> Unit)
    fun notice(text: String)

    fun signIn(code: String?)
    fun trust(fingerprint: String)
    fun retryVideo()

    fun shortcut(codes: List<String>)
    fun paste(text: String)
    fun atx(button: String)
    fun gpioSwitch(channel: String, on: Boolean)
    fun gpioPulse(channel: String)
    fun recognize(left: Int, top: Int, right: Int, bottom: Int, onText: (String) -> Unit)

    /** Copies a part of the picture as it is on the screen. The edges are shares of its width and height. */
    fun copyPicture(left: Float, top: Float, right: Float, bottom: Float)

    /** Saves the picture among this computer's pictures and copies it. */
    fun screenshot()

    fun upload(file: File, partition: String)
    /** Uploads the stick and chooses it as the drive. It replaces the one that is there. */
    fun uploadFiles(stick: FatImage, partition: String)
    fun uploadUrl(url: String, partition: String)

    /** Files that this computer and the other one change in turns, see [Exchange]. */
    val exchange: StateFlow<ExchangeState>
    suspend fun exchangeContents(): FolderContents
    fun openExchange()
    fun addToExchange(files: List<File>)
    /** With [replace] the files here go there even if the other computer's haven't been taken back, which are lost then. Otherwise it gets those again. */
    fun give(replace: Boolean = false)
    fun takeBack()
    fun keepInMemory(on: Boolean)
    fun deleteExchange()

    /** What is on PiKVM's USB port, see [dev.pocketkvm.core.UsbControl]. */
    val usb: UsbLook
    /** While something is being turned on or off there. */
    val usbBusy: StateFlow<Boolean>
    fun turnUsb(name: String, on: Boolean)

    /** The folder that both computers use at the same time, see [Shared]. */
    val shared: SharedLook
    /** The part of it that is open here. */
    val sharedPath: MutableStateFlow<List<String>>
    fun addToShared(files: List<File>)
    fun takeFromShared(item: SharedItem, to: File)
    fun deleteFromShared(item: SharedItem)

    fun download(image: String, to: File)
    fun cancelTransfer()

    fun record()
    fun stopMacro()
    fun play()
    fun setLoop(on: Boolean)
    fun loadMacro(m: SavedMacro)
    fun saveMacro(name: String)
    fun deleteMacro(name: String)
    fun importMacro(file: File)
    fun exportMacro(file: File)
    fun clearMacro()
}

/** Zoom and pointer position, kept outside the screen so other windows can show the same. */
data class ViewState(val viewport: Viewport = Viewport(), val pointerX: Float = 0.5f, val pointerY: Float = 0.5f)
