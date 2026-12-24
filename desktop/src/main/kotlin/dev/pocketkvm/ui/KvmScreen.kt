package dev.pocketkvm.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardCommandKey
import androidx.compose.material.icons.filled.KeyboardHide
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material.icons.filled.VoiceOverOff
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.DragData
import androidx.compose.ui.draganddrop.dragData
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.pocketkvm.core.KeyboardLeds
import dev.pocketkvm.data.Here
import dev.pocketkvm.core.Keys
import dev.pocketkvm.core.KvmState
import dev.pocketkvm.core.Link
import dev.pocketkvm.data.KeyboardPlace
import dev.pocketkvm.data.VideoMode
import dev.pocketkvm.media.MediaState
import dev.pocketkvm.session.Kvm
import dev.pocketkvm.session.ViewState
import dev.pocketkvm.ui.panels.LogScreen
import dev.pocketkvm.ui.panels.PanelBody
import dev.pocketkvm.ui.panels.TerminalScreen
import java.io.File
import java.net.URI
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.withContext
import dev.pocketkvm.core.FatImage
import dev.pocketkvm.session.Exchange
import dev.pocketkvm.session.Sticks
import dev.pocketkvm.session.Turn
import dev.pocketkvm.system.AppAction
import dev.pocketkvm.system.Clip

enum class Panel(val title: String) {
    MENU("Menu"), SHORTCUTS("Shortcuts"), TEXT("Text"), SOUND("Sound, microphone, camera"), POWER("Power"), DRIVE("Virtual drive"), EXCHANGE("File exchange"), SHARED("Shared folder"), USB("USB port"),
    SWITCH("Switch"), GPIO("GPIO"), MACROS("Macros"), VIDEO("Video"), INPUT("Keyboard and mouse"), APP("App settings"), ABOUT("About this PiKVM"),
    LOG("Log"), TERMINAL("Terminal");

    val fullScreen: Boolean get() = this == LOG || this == TERMINAL
}

/** What the screen needs from the window around it. */
class Hooks(
    val leave: () -> Unit = {},
    val editDevice: () -> Unit = {},
    val trust: (String) -> Unit = {},
    /** Gets the picture's place on the screen, measured from the pointer. */
    val grabMouse: (java.awt.Rectangle) -> Unit = {},
    /** App shortcuts meant for this screen. */
    val actions: Flow<AppAction> = emptyFlow(),
    val fullScreen: () -> Unit = {},
    val mini: () -> Unit = {},
    /** Makes the window just big enough to show the picture at its own size. */
    val fitWindow: () -> Unit = {},
    val app: AppHooks = AppHooks(),
)

/** Turns the microphone on or off, and says so when Windows is in the way. */
fun Kvm.microphone(on: Boolean) {
    if (on && hardware.value.micBlocked) notice("Windows doesn't let apps use the microphone. See Sound, microphone, camera.")
    configure { it.copy(mic = on) }
}

fun Kvm.webcam(on: Boolean) {
    if (on && hardware.value.cameraBlocked) notice("Windows doesn't let apps use the camera. See Sound, microphone, camera.")
    configure { it.copy(camera = on) }
}

@Composable
fun KvmScreen(
    kvm: Kvm, view: MutableStateFlow<ViewState>, hooks: Hooks, isFullScreen: Boolean = false, grabbed: Boolean = false,
    selfView: @Composable (Modifier) -> Unit = {}, startPanel: Panel? = null, startKeyboard: Boolean = false,
    video: @Composable (Modifier) -> Unit,
) {
    val state by kvm.state.collectAsState()
    val settings by kvm.settings.collectAsState()
    val media by kvm.media.collectAsState()
    val link by kvm.link.collectAsState()
    val lastCall by kvm.lastCall.collectAsState()
    var panel by remember { mutableStateOf(startPanel) }
    var fromMenu by remember { mutableStateOf(false) }
    var keyboard by remember { mutableStateOf(startKeyboard) }
    var ocr by remember { mutableStateOf(false) }
    var ask by remember { mutableStateOf<Question?>(null) }
    var dropped by remember { mutableStateOf<List<File>>(emptyList()) }
    val snack = remember { SnackbarHostState() }

    LaunchedEffect(kvm) { kvm.messages.collect { snack.currentSnackbarData?.dismiss(); snack.showSnackbar(it) } }

    fun open(p: Panel?) {
        fromMenu = panel == Panel.MENU && p != null && p != Panel.MENU
        panel = p
    }
    fun closePanel() = if (fromMenu) { fromMenu = false; panel = Panel.MENU } else panel = null
    LaunchedEffect(kvm) {
        hooks.actions.collect { a ->
            when (a) {
                AppAction.PASTE -> {
                    val text = Clip.text()
                    when {
                        text.isNullOrEmpty() -> kvm.notice("The clipboard has no text")
                        kvm.settings.value.askPaste -> ask = typeQuestion(text) { kvm.paste(text) }
                        else -> kvm.paste(text)
                    }
                }
                AppAction.SELECT -> { ocr = !ocr; panel = null }
                else -> {}
            }
        }
    }
    LaunchedEffect(dropped) {
        val files = dropped.ifEmpty { return@LaunchedEffect }
        val one = files.singleOrNull()?.takeIf { it.isFile }
        when {
            panel == Panel.EXCHANGE -> {
                val same = Exchange.taken(java.nio.file.Path.of(kvm.exchange.value.folder), files)
                if (same.isEmpty() || kvm.exchange.value.turn != Turn.HERE) kvm.addToExchange(files)
                else ask = Question("Replace ${same.singleOrNull() ?: "${same.size} items"}?", "Your exchange folder has ${if (same.size == 1) "it" else "them"} already.", "Replace") { kvm.addToExchange(files) }
            }
            panel == Panel.SHARED -> {
                val there = try { kvm.shared.view(kvm.sharedPath.value)?.items.orEmpty().map { it.name.lowercase() }.toSet() } catch (_: java.io.IOException) { emptySet() }
                val same = files.map { dev.pocketkvm.core.SharedFolder.safeName(it.name) }.filter { it.lowercase() in there }
                if (same.isEmpty()) kvm.addToShared(files)
                else ask = Question("Replace ${same.singleOrNull() ?: "${same.size} items"}?", "The shared folder has ${if (same.size == 1) "it" else "them"} already. In a folder, only the files with the same names are replaced.", "Replace") { kvm.addToShared(files) }
            }
            kvm.state.value.msd?.online == false -> { kvm.notice("The virtual drive is stopped"); open(Panel.DRIVE) }
            // A stick made earlier may be replaced while it is plugged in
            kvm.state.value.msd?.drive?.connected == true && !(kvm.settings.value.packFiles && !(one != null && looksLikeImage(one.name)) && Sticks.old(kvm.state.value.msd)?.plugged == true) -> { kvm.notice("Unplug the virtual drive first, then drop it again"); open(Panel.DRIVE) }
            one != null && looksLikeImage(one.name) -> ask = Question("Upload ${one.name}?", "${size(one.length())} go to PiKVM's virtual drive storage.", "Upload", enter = true) { kvm.upload(one, ""); open(Panel.DRIVE) }
            kvm.settings.value.packFiles -> askToPack(kvm, files, "", { open(Panel.DRIVE) }) { ask = it }
            one != null -> ask = Question(
                "Upload ${one.name} anyway?", "It doesn't look like a disk image, and the other computer can only read those. App settings has a switch that puts ordinary files on a virtual USB stick.", "Upload", enter = true,
            ) { kvm.upload(one, ""); open(Panel.DRIVE) }
            else -> kvm.notice("Drop one disk image, or turn on \"Files as a USB stick\" in App settings")
        }
        dropped = emptyList()
    }
    fun leave() { ask = Question("Disconnect from ${kvm.device.title}?", "The computer keeps running.", "Disconnect", enter = true, action = hooks.leave) }

    val p = panel
    if (p == Panel.LOG) return LogScreen(kvm, ::closePanel)
    if (p == Panel.TERMINAL) {
        val path = state.terminalPath
        if (path != null) return TerminalScreen(kvm, path, ::closePanel)
    }

    val leds = state.hid?.keyboard?.leds ?: KeyboardLeds()
    val place = settings.keyboardPlace
    val canUpload = (state.msd?.enabled == true || panel == Panel.SHARED) && link == Link.Online

    BoxWithConstraints(Modifier.fillMaxSize().background(Ink.ground).dropFile(canUpload) { dropped = it }) {
        val tall = maxHeight >= 640.dp
        // With big buttons in a small window the picture still needs a place
        val panelWidth = minOf(360.dp, maxWidth * .55f)
        Row(Modifier.fillMaxSize()) {
            Column(Modifier.weight(1f).fillMaxHeight()) {
                if (!isFullScreen) StatusBar(kvm, media, link, state)
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    ScreenArea(kvm, view, video, grabbed, hooks.grabMouse, Modifier.fillMaxSize(), interactive = !ocr)
                    if (ocr) OcrLayer(kvm, view, { ocr = false }, Modifier.fillMaxSize())
                    MagicHint(kvm, Modifier.align(Alignment.TopCenter))
                    if (keyboard && place != KeyboardPlace.BELOW) OverlayKeyboard(
                        kvm.input, leds, settings, place == KeyboardPlace.FLOATING, kvm::configure, { keyboard = false }, Modifier.fillMaxSize(),
                    )
                    // The hidden pointer of a grabbed mouse may be on top of the keyboard, but its clicks belong to the computer
                    if (grabbed) Box(Modifier.fillMaxSize().grabbedMouse(kvm, view))
                }
                if (keyboard && place == KeyboardPlace.BELOW) {
                    KeyboardBar(kvm, { keyboard = false })
                    PcKeyboard(kvm.input, leds, Modifier.fillMaxWidth().height(if (tall) 250.dp else 200.dp))
                }
            }
            if (p != null) PanelFrame(p, fromMenu, ::closePanel, Modifier.width(panelWidth).fillMaxHeight()) {
                PanelBody(p, kvm, view, selfView, hooks, ::open, startOcr = { ocr = true; panel = null; keyboard = false }, leave = ::leave)
            }
            if (!isFullScreen) Rail(kvm, media, panel, keyboard, labels = tall, open = { open(if (panel == it) null else it) }, keys = { keyboard = !keyboard }, hooks = hooks, leave = ::leave)
        }
        if (isFullScreen) TopBar(kvm, media, link, state, panel, keyboard, { open(if (panel == it) null else it) }, { keyboard = !keyboard }, hooks, Modifier.align(Alignment.TopCenter))

        if (lastCall != null && link == Link.Online) LastCallCard(kvm, Modifier.align(Alignment.TopCenter))
        SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp).widthIn(max = 520.dp))
        when (val l = link) {
            is Link.NeedsLogin -> LoginCard(kvm, l, hooks)
            is Link.NeedsTrust -> TrustCard(kvm, l, hooks)
            else -> {}
        }
    }
    Ask(ask) { ask = null }
}

/** Works out the USB stick, which can take a moment for many files, and asks about it. */
internal suspend fun askToPack(kvm: Kvm, files: List<File>, partition: String, done: () -> Unit, ask: (Question) -> Unit) {
    val stick = withContext(Dispatchers.IO) { runCatching { FatImage(files) } }.getOrElse { return kvm.notice(it.message ?: "These files can't be copied") }
    val what = files.singleOrNull()?.name ?: "${files.size} items"
    val old = Sticks.old(kvm.state.value.msd)
    val go = { kvm.uploadFiles(stick, partition); done() }
    val title = "Put $what on a virtual USB stick?"
    val count = if (stick.fileCount == 1) "1 file" else "${stick.fileCount} files"
    val text = "$count, ${size(stick.contentBytes)}. Copies go to PiKVM as an image of ${size(stick.size)}."
    if (old == null) return ask(Question(title, "$text The other computer sees them once you plug it in.", "Upload", enter = true, action = go))
    val written = old.plugged && kvm.state.value.msd?.drive?.run { rw && !cdrom } == true
    val about = listOfNotNull(
        text,
        "This replaces the stick from before. The new one has only what you dropped now.",
        "The old one is plugged in, so eject it on the other computer first. The new one is plugged in when the upload is done.".takeIf { old.plugged },
        "What the other computer saved on the old one is lost.".takeIf { written },
    ).joinToString("\n\n")
    ask(Question(title, about, "Replace", action = go))
}

private val imageEndings = setOf("iso", "img", "bin", "raw", "ima", "dd", "dsk", "efi")
internal fun looksLikeImage(name: String) = name.substringAfterLast('.', "").lowercase() in imageEndings

internal fun typeQuestion(text: String, run: () -> Unit) = Question("Type ${text.length} characters?", "They go to whichever window is active on the computer.", "Type", enter = true, action = run)

/** Takes files dropped anywhere on the window. */
@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
private fun Modifier.dropFile(enabled: Boolean, onFiles: (List<File>) -> Unit): Modifier {
    val then by rememberUpdatedState(onFiles)
    val target = remember {
        object : DragAndDropTarget {
            override fun onDrop(event: DragAndDropEvent): Boolean {
                val files = (event.dragData() as? DragData.FilesList)?.readFiles().orEmpty().map { File(URI(it)) }
                if (files.isEmpty()) return false
                then(files)
                return true
            }
        }
    }
    return if (enabled) dragAndDropTarget({ it.dragData() is DragData.FilesList }, target) else this
}

private fun statusText(m: MediaState, link: Link): String = when {
    link is Link.Retrying -> "Reconnecting"
    link != Link.Online -> "Connecting"
    !m.live -> "Connected"
    else -> buildList {
        add("${m.width}×${m.height}")
        add("${m.fps} fps")
        if (m.kbps > 0) add(if (m.kbps >= 1000) "%.1f Mbps".format(m.kbps / 1000f) else "${m.kbps} kbps")
        m.rttMs?.let { add("$it ms") }
    }.joinToString("  ")
}

private fun statusColor(m: MediaState, link: Link, s: KvmState) = when {
    link != Link.Online -> Ink.warn
    s.info.health?.throttling?.let { it.raised("undervoltage") || it.raised("freq_capped") } == true || s.info.fan?.failed == true -> Ink.warn
    m.live -> Ink.on
    else -> Ink.line
}

@Composable
private fun Status(kvm: Kvm, m: MediaState, link: Link, s: KvmState, modifier: Modifier = Modifier) =
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Dot(statusColor(m, link, s))
        Text(kvm.device.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(statusText(m, link), Modifier.padding(start = 6.dp), style = MaterialTheme.typography.labelMedium, color = Ink.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }

@Composable
private fun StatusBar(kvm: Kvm, m: MediaState, link: Link, s: KvmState) =
    Row(Modifier.fillMaxWidth().height(34.dp).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Status(kvm, m, link, s)
        Spacer(Modifier.weight(1f))
        Progress(kvm)
        val muted by kvm.muted.collectAsState()
        if (muted) Text("Not sending input", style = MaterialTheme.typography.labelMedium, color = Ink.warn)
    }

/** An upload or download in progress, visible whatever panel is open. */
@Composable
private fun Progress(kvm: Kvm) {
    val t = kvm.transfer.collectAsState().value ?: return
    Text(t.title + if (t.total > 0) " ${t.done * 100 / t.total}%" else "", style = MaterialTheme.typography.labelMedium, color = Ink.accent)
}

/** In full screen the controls wait behind the top edge and come down when the pointer goes there. */
@Composable
private fun TopBar(
    kvm: Kvm, m: MediaState, link: Link, s: KvmState, panel: Panel?, keyboard: Boolean, open: (Panel) -> Unit, keys: () -> Unit, hooks: Hooks, modifier: Modifier,
) {
    var over by remember { mutableStateOf(false) }
    var shown by remember { mutableStateOf(true) }
    LaunchedEffect(over, link) {
        if (over) shown = true else { delay(if (link == Link.Online) 1500 else 100_000); shown = false }
    }
    Box(modifier.onPointerOver { over = it }.semantics { contentDescription = "Full screen controls" }) {
        if (!shown) Box(Modifier.size(width = 560.dp, height = 3.dp))
        else Row(
            Modifier.padding(horizontal = 8.dp).clip(RoundedCornerShape(bottomStart = 14.dp, bottomEnd = 14.dp)).background(Ink.panel).padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Status(kvm, m, link, s, Modifier.padding(end = 12.dp))
            Progress(kvm)
            MediaButtons(kvm, m, labels = false)
            NavItem(Icons.Filled.Keyboard, "Keyboard", keyboard, false, onClick = keys)
            NavItem(Icons.Filled.KeyboardCommandKey, "Shortcuts", panel == Panel.SHORTCUTS, false) { open(Panel.SHORTCUTS) }
            NavItem(Icons.Filled.Menu, "Menu", panel != null && panel != Panel.SHORTCUTS, false) { open(Panel.MENU) }
            NavItem(Icons.Filled.PictureInPictureAlt, "Small window", false, false, onClick = hooks.mini)
            NavItem(Icons.Filled.FullscreenExit, "Leave full screen", false, false, onClick = hooks.fullScreen)
        }
    }
}

private fun Modifier.onPointerOver(change: (Boolean) -> Unit) = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) when (awaitPointerEvent(PointerEventPass.Initial).type) {
            PointerEventType.Enter, PointerEventType.Move -> change(true)
            PointerEventType.Exit -> change(false)
        }
    }
}

@Composable
private fun Rail(
    kvm: Kvm, m: MediaState, panel: Panel?, keyboard: Boolean, labels: Boolean, open: (Panel) -> Unit, keys: () -> Unit, hooks: Hooks, leave: () -> Unit,
) = Column(
    Modifier.width(if (labels) 78.dp else 50.dp).fillMaxHeight().background(Ink.panel).verticalScroll(rememberScrollState()).padding(vertical = 4.dp),
    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp),
) {
    val item = Modifier.fillMaxWidth()
    val other = panel != null && panel !in setOf(Panel.SHORTCUTS, Panel.TEXT)
    NavItem(Icons.Filled.Menu, "Menu", other, labels, item) { open(if (other) panel else Panel.MENU) }
    NavItem(Icons.Filled.KeyboardCommandKey, "Shortcuts", panel == Panel.SHORTCUTS, labels, item) { open(Panel.SHORTCUTS) }
    NavItem(Icons.Filled.TextFields, "Text", panel == Panel.TEXT, labels, item) { open(Panel.TEXT) }
    NavItem(if (keyboard) Icons.Filled.KeyboardHide else Icons.Filled.Keyboard, "Keyboard", keyboard, labels, item, onClick = keys)
    RailGap()
    if (m.mode == VideoMode.WEBRTC) { MediaButtons(kvm, m, labels, item); RailGap() }
    NavItem(Icons.Filled.Fullscreen, "Full screen", false, labels, item, onClick = hooks.fullScreen)
    NavItem(Icons.Filled.PictureInPictureAlt, "Small", false, labels, item, "Small window", hooks.mini)
    NavItem(Icons.Filled.Close, "Leave", false, labels, item, "Disconnect", leave)
}

@Composable
private fun RailGap() = HorizontalDivider(Modifier.padding(horizontal = 12.dp, vertical = 5.dp), color = Ink.line)

@Composable
private fun KeyboardBar(kvm: Kvm, close: () -> Unit) = Row(Modifier.fillMaxWidth().background(Ink.panel).height(32.dp).padding(start = 14.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
    Text("Click Ctrl, Alt or Win for one key, hold to lock", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = Ink.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
    IconButton({ kvm.configure { it.copy(keyboardPlace = KeyboardPlace.FLOATING) } }) { Icon(Icons.Filled.PictureInPictureAlt, "Floating keyboard", Modifier.size(18.dp), tint = Ink.soft) }
    IconButton(close) { Icon(Icons.Filled.Close, "Close keyboard", Modifier.size(18.dp), tint = Ink.soft) }
}

@Composable
private fun PanelFrame(p: Panel, fromMenu: Boolean, close: () -> Unit, modifier: Modifier, content: @Composable () -> Unit) {
    Column(modifier.background(Ink.panel)) {
        Row(Modifier.fillMaxWidth().height(42.dp).padding(start = if (fromMenu) 4.dp else 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (fromMenu) IconButton(close, Modifier.size(34.dp)) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to menu", Modifier.size(20.dp)) }
            Text(p.title, Modifier.weight(1f).padding(start = if (fromMenu) 4.dp else 0.dp), style = MaterialTheme.typography.titleMedium)
            if (!fromMenu) IconButton(close, Modifier.size(34.dp)) { Icon(Icons.Filled.Close, "Close", Modifier.size(20.dp)) }
        }
        // A fresh scroll position per panel
        androidx.compose.runtime.key(p) { Scrolling(Modifier.fillMaxSize()) { content() } }
    }
}

/** The picture alone, for the small window that stays on top. Controls appear under the pointer. */
@Composable
fun MiniScreen(kvm: Kvm, view: MutableStateFlow<ViewState>, back: () -> Unit, close: () -> Unit, drag: @Composable (@Composable () -> Unit) -> Unit, video: @Composable (Modifier) -> Unit) {
    val settings by kvm.settings.collectAsState()
    val media by kvm.media.collectAsState()
    val muted by kvm.micMuted.collectAsState()
    var over by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().background(Color.Black).border(1.dp, Ink.line).onPointerOver { over = it }) {
        ScreenArea(kvm, view, video, modifier = Modifier.fillMaxSize(), interactive = false)
        drag { Box(Modifier.fillMaxSize().semantics { contentDescription = "Move the small window" }) }
        if (over) Row(
            Modifier.align(Alignment.TopEnd).padding(6.dp).clip(MaterialTheme.shapes.medium).background(Color(0xDD181C21)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (settings.mic && media.mode == VideoMode.WEBRTC) NavItem(if (muted) Icons.Filled.MicOff else Icons.Filled.Mic, if (muted) "Unmute" else "Mute", muted, false) { kvm.setMicMuted(!muted) }
            NavItem(Icons.Filled.OpenInFull, "Back to the big window", false, false, onClick = back)
            NavItem(Icons.Filled.Close, "Close the small window", false, false, onClick = close)
        }
        else if (settings.mic && muted) Icon(Icons.Filled.MicOff, "Muted", Modifier.align(Alignment.TopEnd).padding(8.dp).size(18.dp), tint = Ink.warn)
    }
}

/** Sound, microphone and camera: one click away at all times. */
@Composable
private fun MediaButtons(kvm: Kvm, m: MediaState, labels: Boolean, modifier: Modifier = Modifier) {
    val s by kvm.settings.collectAsState()
    val muted by kvm.micMuted.collectAsState()
    if (m.mode != VideoMode.WEBRTC) return
    val f = m.features
    if (f?.audio != false) Toggle(if (s.sound) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff, "Sound", s.sound, labels, modifier) { on -> kvm.configure { it.copy(sound = on) } }
    if (f?.mic != false) Toggle(if (s.mic && !muted) Icons.Filled.Mic else Icons.Filled.MicOff, "Microphone", s.mic, labels, modifier, live = m.micLive && !muted) { kvm.microphone(it) }
    if (s.mic && f?.mic != false) Toggle(Icons.Filled.VoiceOverOff, if (muted) "Muted" else "Mute", muted, labels, modifier, tint = Ink.warn) { kvm.setMicMuted(it) }
    if (f?.camera?.enabled != false) Toggle(if (s.camera) Icons.Filled.Videocam else Icons.Filled.VideocamOff, "Camera", s.camera, labels, modifier, live = m.cameraLive) { kvm.webcam(it) }
}

@Composable
private fun Toggle(icon: ImageVector, name: String, on: Boolean, label: Boolean, modifier: Modifier = Modifier, live: Boolean = false, tint: Color = Ink.accent, onChange: (Boolean) -> Unit) {
    Column(
        modifier.widthIn(min = 44.dp).heightIn(min = if (label) 50.dp else 40.dp).clip(MaterialTheme.shapes.medium).toggleable(on, role = Role.Switch, onValueChange = onChange)
            .semantics { contentDescription = name },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Box(Modifier.size(width = 40.dp, height = 28.dp).clip(MaterialTheme.shapes.small).background(if (on) Ink.accentSoft else Color.Transparent), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(20.dp), tint = if (on) tint else Ink.soft)
            if (live) Dot(Ink.on, Modifier.align(Alignment.TopEnd).padding(1.dp))
        }
        if (label) Text(name, style = MaterialTheme.typography.labelSmall, color = Ink.soft)
    }
}

@Composable
private fun NavItem(icon: ImageVector, name: String, on: Boolean, label: Boolean, modifier: Modifier = Modifier, description: String = name, onClick: () -> Unit) {
    Column(
        modifier.widthIn(min = 44.dp).heightIn(min = if (label) 50.dp else 40.dp).clip(MaterialTheme.shapes.medium).selectable(on, role = Role.Tab, onClick = onClick)
            .semantics { contentDescription = description },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Box(Modifier.size(width = 44.dp, height = 28.dp).clip(MaterialTheme.shapes.small).background(if (on) Ink.accentSoft else Color.Transparent), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(21.dp), tint = if (on) Ink.accent else Ink.text)
        }
        if (label) Text(name, style = MaterialTheme.typography.labelSmall, color = if (on) Ink.accent else Ink.soft, maxLines = 1)
    }
}

@Composable
private fun MagicHint(kvm: Kvm, modifier: Modifier) {
    val keys by kvm.input.magic.collectAsState()
    val k = keys ?: return
    Text(
        if (k.isEmpty()) "Shortcut: press the keys one by one" else "Shortcut: " + k.joinToString(" + ") { Keys.label(it) },
        modifier.padding(12.dp).clip(MaterialTheme.shapes.medium).background(Ink.accent).padding(horizontal = 14.dp, vertical = 8.dp),
        color = Ink.onAccent, style = MaterialTheme.typography.titleSmall,
    )
}

@Composable
private fun Card(modifier: Modifier = Modifier, content: @Composable () -> Unit) =
    Column(modifier.padding(16.dp).widthIn(max = 440.dp).fillMaxWidth().clip(MaterialTheme.shapes.extraLarge).background(Ink.panel).border(1.dp, Ink.line, MaterialTheme.shapes.extraLarge).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }

@Composable
private fun LastCallCard(kvm: Kvm, modifier: Modifier) {
    val l = kvm.lastCall.collectAsState().value ?: return
    val what = listOfNotNull("microphone".takeIf { l.mic }, "camera".takeIf { l.camera }).joinToString(" and ")
    Card(modifier) {
        Text("Turn on your $what again?", style = MaterialTheme.typography.titleMedium)
        Text("You used ${if (l.mic && l.camera) "them" else "it"} last time.", style = MaterialTheme.typography.bodyMedium, color = Ink.soft)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Act("Not now", Modifier.weight(1f)) { kvm.dismissLastCall() }
            Act("Turn on", Modifier.weight(1f), tone = Tone.MAIN) {
                if (l.mic) kvm.microphone(true)
                if (l.camera) kvm.webcam(true)
                kvm.dismissLastCall()
            }
        }
    }
}

@Composable
private fun Blocking(content: @Composable () -> Unit) = Box(
    Modifier.fillMaxSize().background(Ink.ground).clickable(enabled = false) {}, contentAlignment = Alignment.Center,
) { Column(Modifier.verticalScroll(rememberScrollState())) { content() } }

@Composable
private fun LoginCard(kvm: Kvm, l: Link.NeedsLogin, hooks: Hooks) = Blocking {
    var code by remember { mutableStateOf("") }
    Card {
        Text("Sign in to ${kvm.device.title}", style = MaterialTheme.typography.titleLarge)
        l.message?.let { Text(it, color = Ink.bad, style = MaterialTheme.typography.bodyMedium) }
        if (l.twoFactor) {
            Text("Enter the 6-digit code from your authenticator app.", style = MaterialTheme.typography.bodyMedium, color = Ink.soft)
            Field(code, { v -> code = v.filter(Char::isDigit).take(8) }, "Code", onEnter = { if (code.length >= 6) kvm.signIn(code) }, focused = true)
            Act("Sign in", Modifier.fillMaxWidth(), tone = Tone.MAIN, enabled = code.length >= 6) { kvm.signIn(code) }
        } else if (l.message == null) Text("Add a user name and password for this PiKVM.", style = MaterialTheme.typography.bodyMedium, color = Ink.soft)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Act("Leave", Modifier.weight(1f), onClick = hooks.leave)
            Act("Edit login", Modifier.weight(1f), tone = if (l.twoFactor) Tone.PLAIN else Tone.MAIN, onClick = hooks.editDevice)
        }
    }
}

@Composable
private fun TrustCard(kvm: Kvm, l: Link.NeedsTrust, hooks: Hooks) = Blocking {
    val e = l.problem
    Card {
        Text(if (e.changed) "This PiKVM's certificate has changed" else "Is this your PiKVM?", style = MaterialTheme.typography.titleLarge, color = if (e.changed) Ink.bad else Ink.text)
        Text(
            if (e.changed) "That happens after reinstalling PiKVM OS. It also happens when someone intercepts the connection. If you didn't change anything, don't continue."
            else "PiKVM makes its own certificate, so ${Here.name} can't vouch for it. Compare this fingerprint once and the app will accept only this certificate from now on.",
            style = MaterialTheme.typography.bodyMedium, color = Ink.soft,
        )
        Text(
            e.fingerprint.split(":").chunked(8).joinToString("\n") { it.joinToString(" ") }, Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(Ink.ground).padding(14.dp),
            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
        )
        Text("To see it on PiKVM, run this in its terminal:\nopenssl x509 -in /etc/kvmd/nginx/ssl/server.crt -noout -fingerprint -sha256", style = MaterialTheme.typography.bodySmall, color = Ink.soft)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Act("Leave", Modifier.weight(1f), tone = if (e.changed) Tone.MAIN else Tone.PLAIN, onClick = hooks.leave)
            Act(if (e.changed) "Trust the new one" else "Trust it", Modifier.weight(1f), tone = if (e.changed) Tone.DANGER else Tone.MAIN) { hooks.trust(e.fingerprint) }
        }
    }
}
