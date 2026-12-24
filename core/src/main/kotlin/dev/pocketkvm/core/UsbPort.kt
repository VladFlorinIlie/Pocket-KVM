package dev.pocketkvm.core

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.IOException

/** Something that PiKVM can show on its USB port, and the slots it takes there. */
data class UsbFunction(val name: String, val description: String, val slots: Int, val plugged: Boolean, val secondMouse: Boolean = false) {
    private val isMouse get() = description == "Absolute Mouse" || description == "Relative Mouse"
    /** Without a keyboard and a mouse the app would be of no use, and there would be no way to notice what went wrong. */
    val essential: Boolean get() = description == "Keyboard" || (isMouse && !secondMouse)
    /** PiKVM's own name for it, unless the app has a menu for it. */
    val title: String get() = when {
        name == SharedFolder.SWITCH -> "Shared folder"
        name == KvmClient.DRIVE_SWITCH -> "Virtual drive"
        isMouse -> description.replace("Mouse", "mouse")
        else -> description.replace("+", " and ").ifBlank { name }
    }
    /** What the setting for the mouse calls this one, if it is a mouse. */
    internal val mouseOutputs: List<String> get() = when (description) { "Absolute Mouse" -> listOf("usb", "usb_win98"); "Relative Mouse" -> listOf("usb_rel"); else -> emptyList() }
}

/** PiKVM's USB port to the other computer. It has room for only so much at once. */
data class UsbPort(val functions: List<UsbFunction>, val slots: Int) {
    val used: Int get() = functions.filter { it.plugged }.sumOf { it.slots }
    val free: Int get() = slots - used
    val folder: UsbFunction? get() = this[SharedFolder.SWITCH]
    val drive: UsbFunction? get() = this[KvmClient.DRIVE_SWITCH]
    operator fun get(name: String): UsbFunction? = functions.firstOrNull { it.name == name }

    /** How many slots are missing to plug [f] in. */
    fun missing(f: UsbFunction): Int = if (f.plugged) 0 else maxOf(0, f.slots - free)

    /** Why [f] can't be plugged in now, or null. */
    fun refusal(f: UsbFunction): String? = if (missing(f) == 0) null
        else "${f.title} needs ${slots(f.slots)} on PiKVM's USB port, and ${if (free == 1) "1 is" else "${maxOf(0, free)} are"} free. Turn something else off under USB port first"

    companion object { fun slots(n: Int) = if (n == 1) "1 slot" else "$n slots" }
}

/**
 * Turns what is on PiKVM's USB port on and off. PiKVM's own switches don't count: with too much on it the whole port is off,
 * keyboard included. So this looks first, and if the kernel refuses all the same, it takes the new one out again.
 * The drive isn't its business, see [KvmClient.startDrive]. [port] needs the add-on in `pikvm/kvmd-mtp`, which also makes the switches.
 */
class UsbControl(private val client: KvmClient, private val state: () -> KvmState) {
    suspend fun port(): UsbPort? = client.folder.port()

    fun canSwitch(f: UsbFunction): Boolean = !f.essential && state().gpio?.state?.outputs?.get(f.name)?.run { online || busy } == true

    /** Returns once it is done. PiKVM reconnects USB for it, so everything on the port is away for some seconds. */
    suspend fun turn(name: String, on: Boolean) {
        val port = port() ?: throw IOException(NO_ADD_ON)
        val f = port[name] ?: throw IOException("this PiKVM doesn't have it")
        if (f.plugged == on) return
        if (f.essential) throw IOException("${f.title} has to stay on")
        if (on) port.refusal(f)?.let { throw IOException(it) }
        withContext(NonCancellable) { if (on) plugIn(f) else takeOut(f) }
    }

    private suspend fun takeOut(f: UsbFunction) {
        // Or there would be no mouse at all
        if (f.secondMouse && state().hid?.mouse?.outputs?.active in f.mouseOutputs) client.setHidParams(mouse = if ("usb_rel" in f.mouseOutputs) "usb" else "usb_rel")
        client.gpioSwitch(f.name, false, wait = true)
        if (port()?.get(f.name)?.plugged != false) throw IOException("PiKVM couldn't turn ${f.title} off")
    }

    private suspend fun plugIn(f: UsbFunction) {
        try {
            client.gpioSwitch(f.name, true, wait = true)
            if (port()?.get(f.name)?.plugged != true) throw IOException("PiKVM couldn't turn ${f.title} on")
        } catch (e: Exception) {
            // When the kernel refuses, the whole port is off. Taking this out again turns it on.
            runCatching { client.gpioSwitch(f.name, false, wait = true) }
            throw if (e is KvmException && e.status == 500) IOException("PiKVM couldn't turn ${f.title} on, and its log says why. Everything else is on again") else e
        }
    }

    companion object { const val NO_ADD_ON = "this PiKVM doesn't have the add-on for it, or an update of PiKVM has turned it off" }
}
