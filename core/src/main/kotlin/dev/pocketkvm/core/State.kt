package dev.pocketkvm.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement

/** Lenient on purpose: kvmd adds fields between releases and leaves out those a device lacks. */
val KvmJson: Json = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    isLenient = true
    encodeDefaults = true
}

// ---- What each subsystem reports. Every field has a default because updates are partial. ---------

@Serializable data class Outputs(val available: List<String> = emptyList(), val active: String = "")
@Serializable data class KeyboardLeds(val caps: Boolean = false, val scroll: Boolean = false, val num: Boolean = false)
@Serializable data class KeyboardState(
    val online: Boolean = false, val leds: KeyboardLeds = KeyboardLeds(), val outputs: Outputs = Outputs(),
)
@Serializable data class MouseState(
    val online: Boolean = false, val absolute: Boolean = true, val outputs: Outputs = Outputs(),
)
@Serializable data class Jiggler(val enabled: Boolean = false, val active: Boolean = false, val interval: Int = 0)
@Serializable data class HidState(
    val online: Boolean = false, val busy: Boolean = false,
    /** Null when this board can't unplug its emulated keyboard and mouse. */
    val connected: Boolean? = null,
    val jiggler: Jiggler = Jiggler(),
    val keyboard: KeyboardState = KeyboardState(), val mouse: MouseState = MouseState(),
)

@Serializable data class AtxLeds(val power: Boolean = false, val hdd: Boolean = false)
@Serializable data class AtxState(val enabled: Boolean = false, val busy: Boolean = false, val leds: AtxLeds = AtxLeds())

@Serializable data class MsdImage(
    val name: String = "", val size: Long = 0, val complete: Boolean = true,
    @SerialName("in_storage") val inStorage: Boolean = true,
    val removable: Boolean = true, val writable: Boolean = false, val cdromable: Boolean = true,
    val proto: String = "storage", val url: String? = null, @SerialName("mod_ts") val modTs: Double = 0.0,
)
@Serializable data class MsdDrive(
    val image: MsdImage? = null, val connected: Boolean = false, val cdrom: Boolean = false, val rw: Boolean = false,
)
@Serializable data class MsdPart(val size: Long = 0, val free: Long = 0, val writable: Boolean = true)
@Serializable data class MsdTransfer(
    val name: String = "", val size: Long = 0, val written: Long = 0, val readed: Long = 0,
)
@Serializable data class MsdStorage(
    val images: Map<String, MsdImage> = emptyMap(), val parts: Map<String, MsdPart> = emptyMap(),
    val uploading: MsdTransfer? = null, val downloading: MsdTransfer? = null,
)
@Serializable data class MsdState(
    val enabled: Boolean = false, val online: Boolean = false, val busy: Boolean = false,
    val drive: MsdDrive = MsdDrive(), val storage: MsdStorage = MsdStorage(),
) {
    /**
     * kvmd names the images in its storage only by their place in the list. And the chosen one can go on being called
     * incomplete after its upload is done, while the list already knows better.
     */
    fun tidied(): MsdState {
        val images = storage.images.mapValues { (name, i) -> i.copy(name = name) }
        val image = drive.image?.let { i -> images[i.name]?.takeIf { i.inStorage }?.let { i.copy(complete = it.complete) } ?: i }
        return copy(storage = storage.copy(images = images), drive = drive.copy(image = image))
    }
}

@Serializable data class Range(val min: Int = 0, val max: Int = 0)
@Serializable data class StreamFeatures(val quality: Boolean = false, val resolution: Boolean = false, val h264: Boolean = false)
@Serializable data class StreamLimits(
    @SerialName("desired_fps") val fps: Range = Range(0, 60),
    @SerialName("h264_bitrate") val bitrate: Range = Range(25, 20000),
    @SerialName("h264_gop") val gop: Range = Range(0, 60),
    @SerialName("available_resolutions") val resolutions: List<String> = emptyList(),
)
/** PiKVM's video encoder doesn't go over 30 frames a second for big pictures, whatever limit is set, unless it is boosted. */
fun encoderHoldsBack(limit: Int?, width: Int, height: Int, fps: Int) = (limit ?: 0).let { it == 0 || it > 30 } && width * height > 1280 * 720 && fps in 20..31

@Serializable data class StreamParams(
    @SerialName("desired_fps") val fps: Int? = null, val quality: Int? = null, val resolution: String? = null,
    @SerialName("h264_bitrate") val bitrate: Int? = null, @SerialName("h264_gop") val gop: Int? = null,
)
@Serializable data class Resolution(val width: Int = 0, val height: Int = 0)
@Serializable data class StreamSource(val online: Boolean = false, val resolution: Resolution = Resolution())
@Serializable data class StreamH264(val gop: Int = 0, val bitrate: Int = 0)
@Serializable data class StreamerInfo(val source: StreamSource = StreamSource(), val h264: StreamH264? = null)
@Serializable data class StreamerState(
    val features: StreamFeatures = StreamFeatures(), val limits: StreamLimits = StreamLimits(),
    val params: StreamParams = StreamParams(), val applied: StreamParams? = null, val streamer: StreamerInfo? = null,
)

@Serializable data class OcrLangs(val default: List<String> = emptyList(), val available: List<String> = emptyList())
@Serializable data class OcrState(val enabled: Boolean = false, val langs: OcrLangs = OcrLangs())
@Serializable data class Keymaps(val default: String = "en-us", val available: List<String> = emptyList())
@Serializable data class KeymapsState(val keymaps: Keymaps = Keymaps())

@Serializable data class GpioPulse(val delay: Double = 0.0)
@Serializable data class GpioOutScheme(val switch: Boolean = true, val pulse: GpioPulse = GpioPulse())
@Serializable data class GpioScheme(val outputs: Map<String, GpioOutScheme> = emptyMap())
@Serializable data class GpioItem(
    val type: String = "", val text: String = "", val channel: String = "", val color: String = "green",
    val confirm: Boolean = false, val hide: Boolean = false,
)
@Serializable data class GpioHeader(val title: List<GpioItem> = emptyList())
@Serializable data class GpioView(val header: GpioHeader = GpioHeader(), val table: List<List<GpioItem>?> = emptyList())
@Serializable data class GpioModel(val scheme: GpioScheme = GpioScheme(), val view: GpioView = GpioView())
@Serializable data class GpioChannel(val online: Boolean = false, val state: Boolean = false, val busy: Boolean = false)
@Serializable data class GpioIo(val inputs: Map<String, GpioChannel> = emptyMap(), val outputs: Map<String, GpioChannel> = emptyMap())
@Serializable data class GpioState(val model: GpioModel = GpioModel(), val state: GpioIo = GpioIo())
/** The switch in PiKVM's USB cable to the computer, which V3 and V4 have. Null when it isn't there or is off. */
val KvmState.usbCable: String? get() = KvmClient.USB_CABLE.takeIf { gpio?.state?.outputs?.get(it)?.run { online && state } == true }

/** What shows the virtual drive to the computer or hides it, if PiKVM was set up with that. */
val KvmState.driveSwitch: GpioChannel? get() = gpio?.state?.outputs?.get(KvmClient.DRIVE_SWITCH)?.takeIf { it.online || it.busy }

/** Whether someone turned this part of PiKVM's USB port off, so that nothing sent to it arrives. Only known where it has a switch. */
fun KvmState.isUnplugged(function: String): Boolean = gpio?.state?.outputs?.get(function)?.run { online && !busy && !state } == true

/** What plugs the shared folder in and out, on a PiKVM that has it. */
val KvmState.folderSwitch: GpioChannel? get() = gpio?.state?.outputs?.get(SharedFolder.SWITCH)?.takeIf { it.online || it.busy }

@Serializable data class SwitchFirmware(val version: Int = 0, val devbuild: Boolean = false)
@Serializable data class SwitchUnit(val firmware: SwitchFirmware = SwitchFirmware())
@Serializable data class ClickDelays(val power: Double = 0.5, @SerialName("power_long") val powerLong: Double = 5.5, val reset: Double = 0.5)
@Serializable data class SwitchPortAtx(@SerialName("click_delays") val clickDelays: ClickDelays = ClickDelays())
@Serializable data class SwitchPortVideo(val dummy: Boolean = false)
@Serializable data class SwitchPort(
    val unit: Int = 0, val channel: Int = 0, val name: String = "", val id: String = "",
    val atx: SwitchPortAtx = SwitchPortAtx(), val video: SwitchPortVideo = SwitchPortVideo(),
)
@Serializable data class DelayLimit(val default: Double = 0.5, val min: Double = 0.0, val max: Double = 10.0)
@Serializable data class DelayLimits(
    val power: DelayLimit = DelayLimit(), @SerialName("power_long") val powerLong: DelayLimit = DelayLimit(5.5),
    val reset: DelayLimit = DelayLimit(),
)
@Serializable data class SwitchAtxLimits(@SerialName("click_delays") val clickDelays: DelayLimits = DelayLimits())
@Serializable data class SwitchLimits(val atx: SwitchAtxLimits = SwitchAtxLimits())
@Serializable data class SwitchModel(
    val firmware: SwitchFirmware = SwitchFirmware(), val units: List<SwitchUnit> = emptyList(),
    val ports: List<SwitchPort> = emptyList(), val limits: SwitchLimits = SwitchLimits(),
)
@Serializable data class SwitchSummary(
    @SerialName("active_port") val activePort: Int = -1, @SerialName("active_id") val activeId: String = "",
    val synced: Boolean = true,
)
@Serializable data class EdidInfo(
    @SerialName("mfc_id") val mfcId: String = "", @SerialName("product_id") val productId: Long = 0, val serial: Long = 0,
    @SerialName("monitor_name") val monitorName: String? = null,
    @SerialName("monitor_serial") val monitorSerial: String? = null, val audio: Boolean = false,
)
@Serializable data class Edid(val name: String = "", val data: String = "", val parsed: EdidInfo? = null)
@Serializable data class Edids(val all: Map<String, Edid> = emptyMap(), val used: List<String> = emptyList())
@Serializable data class SwitchColor(
    val red: Int = 0, val green: Int = 0, val blue: Int = 0, val brightness: Int = 0,
    @SerialName("blink_ms") val blinkMs: Int = 0,
) {
    /** `RRGGBB:brightness:blink`, all hex, as `/api/switch/set_colors` wants it. */
    fun wire(): String = "%02X%02X%02X:%02X:%04X".format(red, green, blue, brightness, blinkMs)
}
@Serializable data class Links(val links: List<Boolean> = emptyList())
@Serializable data class Beacons(
    val uplinks: List<Boolean> = emptyList(), val downlinks: List<Boolean> = emptyList(), val ports: List<Boolean> = emptyList(),
)
@Serializable data class SwitchAtxLeds(val power: List<Boolean> = emptyList(), val hdd: List<Boolean> = emptyList())
@Serializable data class SwitchAtx(val busy: List<Boolean> = emptyList(), val leds: SwitchAtxLeds = SwitchAtxLeds())
@Serializable data class SwitchState(
    val model: SwitchModel = SwitchModel(), val summary: SwitchSummary = SwitchSummary(), val edids: Edids = Edids(),
    val colors: Map<String, SwitchColor> = emptyMap(), val video: Links = Links(), val usb: Links = Links(),
    val beacons: Beacons = Beacons(), val atx: SwitchAtx = SwitchAtx(),
)

@Serializable data class NodeInfo(val host: String = "")
@Serializable data class Percent(val percent: Double? = null)
@Serializable data class NowPast(val now: Boolean = false, val past: Boolean = false)
@Serializable data class Throttling(
    @SerialName("parsed_flags") val flags: Map<String, NowPast> = emptyMap(),
    @SerialName("ignore_past") val ignorePast: Boolean = false,
) {
    fun raised(flag: String): Boolean = flags[flag]?.let { it.now || (it.past && !ignorePast) } ?: false
}
@Serializable data class Health(
    val cpu: Percent = Percent(), val mem: Percent = Percent(), val temp: Map<String, Double?> = emptyMap(),
    val throttling: Throttling? = null,
)
@Serializable data class FanInner(
    val speed: Double = 0.0, val pwm: Double = 0.0, val ok: Boolean = true,
    @SerialName("last_fail_ts") val lastFailTs: Double = -1.0,
)
@Serializable data class Hall(val available: Boolean = false, val rpm: Int = 0)
@Serializable data class FanDetails(val fan: FanInner = FanInner(), val hall: Hall = Hall())
@Serializable data class Fan(val monitored: Boolean = false, val state: FanDetails? = null) {
    val failed: Boolean get() = monitored && (state == null || !state.fan.ok || state.fan.lastFailTs >= 0)
}
@Serializable data class VersionInfo(val version: String = "")
@Serializable data class StreamerVersion(
    val app: String = "", val version: String = "", val features: Map<String, Boolean> = emptyMap(),
)
@Serializable data class Platform(
    val type: String = "", val base: String = "", val serial: String = "", val model: String = "",
    val video: String = "", val board: String = "",
)
@Serializable data class SystemInfo(
    val kvmd: VersionInfo = VersionInfo(), val streamer: StreamerVersion = StreamerVersion(),
    val platform: Platform = Platform(), val kernel: Map<String, String> = emptyMap(),
)
@Serializable data class Extra(
    val name: String = "", val description: String = "", val path: String = "",
    val enabled: Boolean = false, val started: Boolean = false, val port: Int = 0,
) {
    val available: Boolean get() = enabled || started
}
@Serializable data class InfoState(
    val node: NodeInfo? = null, val system: SystemInfo? = null, val health: Health? = null, val fan: Fan? = null,
    val extras: Map<String, Extra>? = null, val meta: JsonElement? = null,
)

/** Everything the device has told us. Null means not reported, so the matching controls stay hidden. */
data class KvmState(
    val hid: HidState? = null, val atx: AtxState? = null, val msd: MsdState? = null, val streamer: StreamerState? = null,
    val ocr: OcrState? = null, val keymaps: Keymaps? = null, val gpio: GpioState? = null, val switch: SwitchState? = null,
    val info: InfoState = InfoState(), val donateAlert: Boolean = false, val clients: Int = 0,
) {
    val hasSwitch: Boolean get() = switch?.model?.ports?.isNotEmpty() == true
    val hasAtx: Boolean get() = atx?.enabled == true && !hasSwitch
    val terminalPath: String? get() = info.extras?.get("webterm")?.takeIf { it.available }?.path
}

/** Folds kvmd's partial updates into a [KvmState]. */
class StateReducer {
    private val raw = HashMap<String, JsonObject>()

    fun reset() = raw.clear()

    fun reduce(state: KvmState, type: String, event: JsonObject): KvmState {
        val patch = when (type) {
            // An offline drive sends nulls; the last known details are more useful than nothing
            "msd" -> JsonObject(event.filterNot { (k, v) -> (k == "drive" || k == "storage") && v is JsonNull })
            else -> event
        }
        // A new model invalidates everything that was laid out by the old one
        val base = if ("model" in patch) JsonObject(emptyMap()) else raw[type] ?: JsonObject(emptyMap())
        val merged = merge(base, patch, MERGE_DEPTH[type] ?: 1)
        raw[type] = merged
        return try {
            when (type) {
                "hid" -> state.copy(hid = decode(merged))
                "atx" -> state.copy(atx = decode(merged))
                "msd" -> state.copy(msd = decode<MsdState>(merged).tidied())
                "streamer" -> state.copy(streamer = decode(merged))
                "ocr" -> state.copy(ocr = decode(merged))
                "hid_keymaps" -> state.copy(keymaps = decode<KeymapsState>(merged).keymaps)
                "gpio" -> state.copy(gpio = decode(merged))
                "switch" -> state.copy(switch = decode(merged))
                "info" -> state.copy(info = decode(merged))
                "clients" -> state.copy(clients = decode<ClientsState>(merged).count)
                "alerts" -> state.copy(donateAlert = decode<AlertsState>(merged).active["donate"] == true)
                else -> state
            }
        } catch (e: IllegalArgumentException) {
            // One subsystem in a shape we don't know must not take the whole session down
            state
        }
    }

    @Serializable private data class ClientsState(val count: Int = 0)
    @Serializable private data class AlertsState(val active: Map<String, Boolean> = emptyMap())

    private inline fun <reified T> decode(o: JsonObject): T = KvmJson.decodeFromJsonElement(o)

    companion object {
        /** How deep partial updates go. Below this depth a value replaces the old one, so deletions show up. */
        private val MERGE_DEPTH = mapOf("hid" to 2, "msd" to 2, "gpio" to 3)

        fun merge(base: JsonObject, patch: JsonObject, depth: Int): JsonObject {
            val out = LinkedHashMap(base)
            for ((k, v) in patch) {
                val old = out[k]
                out[k] = if (depth > 1 && old is JsonObject && v is JsonObject) merge(old, v, depth - 1) else v
            }
            return JsonObject(out)
        }
    }
}
