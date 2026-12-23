package dev.pocketkvm

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.awtEventOrNull
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ApplicationScope
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.Notification
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.isTraySupported
import androidx.compose.ui.window.rememberTrayState
import androidx.compose.ui.window.rememberWindowState
import dev.pocketkvm.core.Link
import dev.pocketkvm.data.AppFolder
import dev.pocketkvm.data.OnClose
import dev.pocketkvm.data.WindowPlace
import dev.pocketkvm.data.onWindows
import dev.pocketkvm.session.ActiveSession
import dev.pocketkvm.system.AppAction
import dev.pocketkvm.system.Desktop
import dev.pocketkvm.system.ScanCodes
import dev.pocketkvm.system.SingleInstance
import dev.pocketkvm.system.WholeScreen
import dev.pocketkvm.ui.AppHooks
import dev.pocketkvm.ui.AppSettingsScreen
import dev.pocketkvm.ui.DevicesScreen
import dev.pocketkvm.ui.EditDeviceScreen
import dev.pocketkvm.ui.EscapeKey
import dev.pocketkvm.ui.Hooks
import dev.pocketkvm.ui.Ink
import dev.pocketkvm.ui.KvmScreen
import dev.pocketkvm.ui.LocalFiles
import dev.pocketkvm.ui.MiniScreen
import dev.pocketkvm.ui.PocketTheme
import dev.pocketkvm.ui.SystemFilePicker
import dev.pocketkvm.ui.TextFocus
import dev.pocketkvm.ui.webcam
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import org.jetbrains.skia.Image
import java.awt.GraphicsEnvironment
import java.awt.Rectangle
import java.awt.event.WindowEvent
import java.awt.event.WindowFocusListener
import kotlin.system.exitProcess
import kotlinx.coroutines.launch

/**
 * `--check-natives` loads all machine code and leaves, with 0 if that worked. The window alone doesn't show that a library is
 * missing, because most are first needed with the first picture.
 */
private fun checkNatives(): Nothing {
    val result = runCatching {
        dev.pocketkvm.media.H264Decoder { _, _, _ -> }.close()
        // Without sound devices, as on a build server
        val silent = dev.onvoid.webrtc.media.audio.AudioDeviceModule(dev.onvoid.webrtc.media.audio.AudioLayer.kDummyAudio)
        dev.onvoid.webrtc.PeerConnectionFactory(silent).dispose()
        silent.dispose()
        if (onWindows) com.sun.jna.platform.win32.Kernel32.INSTANCE.GetCurrentProcessId() else com.sun.jna.Native.POINTER_SIZE
        org.jetbrains.skia.impl.Library.staticLoad()
    }
    result.exceptionOrNull()?.printStackTrace()
    println(if (result.isSuccess) "Everything loads" else "Something is missing")
    Runtime.getRuntime().halt(if (result.isSuccess) 0 else 1)
    error("not reached")
}

fun main(args: Array<String>) {
    if ("--check-natives" in args) checkNatives()
    // Where the unpacked machine code goes, instead of a new copy among the temporary files each time
    System.getProperty("org.bytedeco.javacpp.cachedir") ?: System.setProperty("org.bytedeco.javacpp.cachedir", AppFolder.path.resolve("native").toString())
    val instance = SingleInstance(AppFolder.path)
    val toFront = MutableStateFlow(0)
    if (!instance.claim { toFront.value++ }) return
    Desktop.identify()
    val app = PocketApp()
    app.settings.flow.value.connectAtStart?.let(app::openSession)
    application(exitProcessOnExit = false) { Windows(app, startHidden = "--tray" in args && isTraySupported, toFront) }
    app.quit()
    instance.release()
    exitProcess(0)
}

private fun picture(name: String): ImageBitmap = Image.makeFromEncoded(PocketApp::class.java.getResource("/$name")!!.readBytes()).toComposeImageBitmap()
private val appIcon by lazy { BitmapPainter(picture("icon.png")) }

/** The app's icon with a dot that says what is going on: green connected, red microphone or camera live, amber trouble. */
private class TrayIcon(private val dot: Color?) : Painter() {
    override val intrinsicSize = Size(64f, 64f)
    override fun DrawScope.onDraw() {
        drawImage(base, dstSize = IntSize(size.width.toInt(), size.height.toInt()))
        if (dot == null) return
        val r = size.width * 0.21f
        val at = Offset(size.width - r, size.height - r)
        drawCircle(Ink.ground, r, at)
        drawCircle(dot, r * 0.78f, at)
    }
    private companion object { val base by lazy { picture("tray.png") } }
}

@Composable
private fun ApplicationScope.Windows(app: PocketApp, startHidden: Boolean, toFront: MutableStateFlow<Int>) {
    val session by app.session.collectAsState()
    val settings by app.settings.flow.collectAsState()
    var shown by remember { mutableStateOf(!startHidden) }
    var mini by remember { mutableStateOf(false) }
    val s = session
    val link = s?.link?.collectAsState()?.value
    val media = s?.media?.collectAsState()?.value
    val muted = s?.micMuted?.collectAsState()?.value == true
    val tray = rememberTrayState()

    LaunchedEffect(Unit) { toFront.drop(1).collect { mini = false; shown = true } }
    LaunchedEffect(s) { if (s == null) mini = false }
    LaunchedEffect(s, shown || mini) { s?.setVisible(shown || mini) }
    // Always from this one thread, because Windows ties the request to it
    LaunchedEffect(link == Link.Online, shown || mini, settings.keepScreenOn, media?.micLive, media?.cameraLive) {
        val online = link == Link.Online
        Desktop.stayAwake(system = online && (media?.micLive == true || media?.cameraLive == true), screen = online && (shown || mini) && settings.keepScreenOn)
    }
    if (!shown && !mini && isTraySupported) ConnectionNews(s, link) { tray.sendNotification(it) }

    if (isTraySupported) {
        val live = media?.micLive == true && !muted || media?.cameraLive == true
        val dot = when {
            s == null -> null
            link != Link.Online -> Ink.warn
            live -> Color(0xFFF0524A)
            else -> Ink.on
        }
        val icon = remember(dot) { TrayIcon(dot) }
        val what = listOfNotNull(if (media?.micLive == true) (if (muted) "microphone muted" else "microphone on") else null, "camera on".takeIf { media?.cameraLive == true })
        Tray(
            icon, tray, tooltip = "Pocket KVM" + (s?.let { ": ${it.device.title}" + if (link != Link.Online) ", connecting" else if (what.isEmpty()) "" else ", " + what.joinToString(", ") } ?: ""),
            onAction = { mini = false; shown = true },
        ) {
            Item("Show", onClick = { mini = false; shown = true })
            if (s != null) {
                Item("Small window", onClick = { shown = false; mini = true })
                Separator()
                CheckboxItem("Sound", settings.sound, onCheckedChange = { on -> app.settings.update { it.copy(sound = on) } })
                CheckboxItem("Microphone", settings.mic, onCheckedChange = { on -> app.settings.update { it.copy(mic = on) } })
                CheckboxItem("Mute microphone", muted, enabled = settings.mic, onCheckedChange = { s.setMicMuted(it) })
                CheckboxItem("Camera", settings.camera, onCheckedChange = { s.webcam(it) })
                Separator()
                Item("Disconnect from ${s.device.title}", onClick = app::closeSession)
            } else {
                val devices by app.devices.devices.collectAsState()
                if (devices.isNotEmpty()) Separator()
                devices.forEach { d -> Item("Connect to ${d.title}", onClick = { app.openSession(d.id); shown = true }) }
            }
            Separator()
            Item("Quit", onClick = ::exitApplication)
        }
    }

    MainWindow(
        app, s, shown, toFront,
        close = {
            val stay = isTraySupported && ((s != null && settings.onClose == OnClose.TRAY) || (s == null && Desktop.startsWithWindows))
            if (!stay) exitApplication() else {
                shown = false
                if (s != null && !settings.trayExplained) {
                    tray.sendNotification(Notification("Still connected to ${s.device.title}", "Pocket KVM stays here next to the clock. Its menu mutes, shows and disconnects."))
                    app.settings.update { it.copy(trayExplained = true) }
                }
            }
        },
        mini = { shown = false; mini = true },
    )
    if (mini && s != null) MiniWindow(app, s, back = { mini = false; shown = true }, close = { mini = false; if (!isTraySupported) shown = true })
    MuteNotice(app, s, muted)
}

/** Without a window there is only a notification to say that the connection broke, or came back. */
@Composable
private fun ConnectionNews(s: ActiveSession?, link: Link?, tell: (Notification) -> Unit) {
    if (s == null) return
    var told by remember(s) { mutableStateOf(false) }
    LaunchedEffect(link) {
        when (link) {
            Link.Online -> if (told) { told = false; tell(Notification("Connected again", "${s.device.title} is back.")) }
            is Link.NeedsLogin, is Link.NeedsTrust -> { told = true; tell(Notification("${s.device.title} needs you", "Open Pocket KVM to sign in or check its certificate.", Notification.Type.Warning)) }
            is Link.Retrying -> if (!told) {
                delay(6000) // Short hiccups aren't worth a message
                told = true
                tell(Notification("Connection lost", "${s.device.title} doesn't answer. Trying again.", Notification.Type.Warning))
            }
            else -> {}
        }
    }
}

@OptIn(FlowPreview::class)
@Composable
private fun MainWindow(app: PocketApp, s: ActiveSession?, shown: Boolean, toFront: MutableStateFlow<Int>, close: () -> Unit, mini: () -> Unit) {
    val place = remember { app.windows.place }
    val state = rememberWindowState(
        if (place.maximized) WindowPlacement.Maximized else WindowPlacement.Floating,
        position = if (place.x != null && place.y != null && onScreen(place)) WindowPosition(place.x.dp, place.y.dp) else WindowPosition(Alignment.Center),
        size = DpSize(place.width.dp, place.height.dp),
    )
    var before by remember { mutableStateOf(state.placement) }
    var placeBefore by remember { mutableStateOf(state.position) }
    var isFullScreen by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var wholeScreen by remember { mutableStateOf<WholeScreen?>(null) } // Only on Windows
    fun toggleFullScreen() {
        val whole = wholeScreen
        if (isFullScreen) {
            isFullScreen = false
            if (whole != null) whole.leave() else {
                state.placement = WindowPlacement.Floating
                scope.launch {
                    delay(250)
                    if (isFullScreen) return@launch
                    // Straight from full screen to maximized, nothing would happen
                    if (before == WindowPlacement.Maximized) state.placement = before
                    // Java thinks the window is still in the corner, and would show it there the next time
                    else state.position = placeBefore
                }
            }
        } else {
            before = state.placement
            placeBefore = state.position
            isFullScreen = true
            if (whole != null) whole.enter() else state.placement = WindowPlacement.Fullscreen
            if (app.settings.flow.value.appShortcuts) s?.notice("The controls are behind the top edge. Ctrl Alt Shift F leaves full screen.")
        }
    }
    LaunchedEffect(s) { if (s == null && isFullScreen) toggleFullScreen() }
    /** Hides the window as an ordinary one. Hidden in full screen, it would come back without the keyboard, or in the wrong size. */
    fun leaveFor(what: () -> Unit) {
        if (!isFullScreen) return what()
        toggleFullScreen()
        scope.launch { delay(if (onWindows) 50 else 600); what() } // A Linux desktop takes a moment
    }
    // On Linux the desktop has a say too
    if (!onWindows) LaunchedEffect(state) { snapshotFlow { state.placement }.collect { isFullScreen = it == WindowPlacement.Fullscreen } }
    Window(
        onCloseRequest = { leaveFor(close) }, state = state, visible = shown, title = if (s != null) "${s.device.title} - Pocket KVM" else "Pocket KVM", icon = appIcon,
        onPreviewKeyEvent = { e ->
            val awt = e.awtEventOrNull
            when {
                awt != null && app.windowKey(if (awt.id == java.awt.event.KeyEvent.KEY_TYPED) null else ScanCodes.name(awt), e.type == KeyEventType.KeyDown) -> true
                e.key == Key.Escape && e.type == KeyEventType.KeyDown && TextFocus.popups <= 1 -> EscapeKey.press()
                else -> false
            }
        },
    ) {
        LaunchedEffect(Unit) {
            window.minimumSize = java.awt.Dimension(720, 460)
            window.background = java.awt.Color(0x10, 0x13, 0x16) // Seen for a moment while the window opens or changes size
            Desktop.darkTitleBar(window)
            if (onWindows) wholeScreen = WholeScreen(window)
        }
        LaunchedEffect(shown) {
            if (!shown) return@LaunchedEffect
            front()
            // The small window goes away at the same moment, which can take the keyboard along, mostly on Linux
            repeat(3) {
                delay(250)
                val owner = java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner
                if (window.isVisible && (!window.isFocused || owner == null || owner === window)) front()
            }
        }
        LaunchedEffect(Unit) { toFront.drop(1).collect { front() } }
        LaunchedEffect(Unit) {
            snapshotFlow { Triple(state.placement, state.position, state.size) }.drop(1).debounce(600).collect { (p, _, size) ->
                if (isFullScreen || !window.isShowing) return@collect
                // Where the window really is: the state can still say the corner of the screen after full screen
                if (p == WindowPlacement.Floating) app.windows.update { it.copy(x = window.x.toFloat(), y = window.y.toFloat(), width = size.width.value, height = size.height.value, maximized = false) }
                else if (p == WindowPlacement.Maximized) app.windows.update { it.copy(maximized = true) }
            }
        }

        var focused by remember { mutableStateOf(window.isFocused) }
        // A hidden window isn't composed, so losing the keyboard and getting it back can look like nothing happened
        var focusCount by remember { mutableIntStateOf(0) }
        DisposableEffect(window) {
            val l = object : WindowFocusListener {
                override fun windowGainedFocus(e: WindowEvent) { focused = true; focusCount++ }
                override fun windowLostFocus(e: WindowEvent) { focused = false; app.captureKeys(false, false); app.releaseMouse() }
            }
            window.addWindowFocusListener(l)
            onDispose { window.removeWindowFocusListener(l) }
        }
        val online = s?.link?.collectAsState()?.value == Link.Online
        val relative = s?.state?.collectAsState()?.value?.hid?.mouse?.absolute == false
        val grabbed by app.grabbed.collectAsState()
        val settings by app.settings.flow.collectAsState()
        val capture = focused && shown && online && !TextFocus.keysStayHere
        LaunchedEffect(capture, isFullScreen, settings, focusCount) { app.captureKeys(capture, isFullScreen) }
        LaunchedEffect(relative, online, capture) { if (!relative || !online || !capture) app.releaseMouse() }
        // The spot it is held at would no longer be on the picture
        LaunchedEffect(Unit) { snapshotFlow { Triple(state.placement, state.position, state.size) }.drop(1).collect { app.releaseMouse() } }
        app.onAction = { a ->
            java.awt.EventQueue.invokeLater {
                when (a) {
                    AppAction.FULL_SCREEN -> toggleFullScreen()
                    AppAction.MINI -> leaveFor(mini)
                    AppAction.RELEASE_MOUSE -> app.releaseMouse()
                    else -> {}
                }
            }
        }

        val density = LocalDensity.current
        fun fitWindow() {
            val v = s?.view?.value?.viewport ?: return
            if (v.viewW <= 0 || isFullScreen) return
            val room = window.graphicsConfiguration.let { c ->
                val i = window.toolkit.getScreenInsets(c)
                DpSize((c.bounds.width - i.left - i.right).dp, (c.bounds.height - i.top - i.bottom).dp)
            }
            state.placement = WindowPlacement.Floating
            state.size = with(density) {
                DpSize(
                    (window.width.dp + (v.videoW - v.viewW).toDp()).coerceIn(720.dp, room.width),
                    (window.height.dp + (v.videoH - v.viewH).toDp()).coerceIn(460.dp, room.height),
                )
            }
        }

        val files = remember { SystemFilePicker { window } }
        CompositionLocalProvider(LocalFiles provides files) {
            PocketTheme(settings.interfaceSize) { Surface(Modifier.fillMaxSize()) { Pages(app, s, isFullScreen, grabbed, ::toggleFullScreen, { leaveFor(mini) }, ::fitWindow) { app.grabMouse(it) } } }
        }
    }
}

private fun FrameWindowScope.front() {
    if (window.extendedState and java.awt.Frame.ICONIFIED != 0) window.extendedState = window.extendedState and java.awt.Frame.ICONIFIED.inv()
    window.toFront()
    // The part that Compose draws on listens to keys. With the window itself focused they would go nowhere.
    (drawnOn(window) ?: window).requestFocus()
}

private fun drawnOn(c: java.awt.Container): java.awt.Component? = c.components.firstNotNullOfOrNull {
    if (it is java.awt.Canvas && it.isFocusable) it else if (it is java.awt.Container) drawnOn(it) else null
}

/** False when the screen the window was on is gone. */
private fun onScreen(p: WindowPlace): Boolean {
    val bar = Rectangle(p.x!!.toInt() + 40, p.y!!.toInt(), 120, 30)
    return GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.any { it.defaultConfiguration.bounds.intersects(bar) }
}

@Composable
private fun Pages(
    app: PocketApp, s: ActiveSession?, isFullScreen: Boolean, grabbed: Boolean, fullScreen: () -> Unit, mini: () -> Unit, fitWindow: () -> Unit, grab: (java.awt.Rectangle) -> Unit,
) {
    val devices by app.devices.devices.collectAsState()
    val settings by app.settings.flow.collectAsState()
    val taken by app.hotkeyTaken.collectAsState()
    var editing by remember { mutableStateOf<String?>(null) } // Device id, or "" for a new one
    var settingsOpen by remember { mutableStateOf(false) }
    val hooks = AppHooks(
        devices = { devices }, canStartWithWindows = Desktop.canStartWithWindows, startsWithWindows = { Desktop.startsWithWindows },
        startWithWindows = { Desktop.startsWithWindows = it }, hotkeyTaken = { taken },
    )
    when {
        settingsOpen && s == null -> AppSettingsScreen(settings, hooks, app.settings::update) { settingsOpen = false }
        editing != null -> key(editing) {
            EditDeviceScreen(
                app.devices[editing!!],
                save = { d, pw -> app.devices.save(d, pw); editing = null; if (s?.device?.id == d.id) app.reopenSession() },
                remove = { d -> if (s?.device?.id == d.id) app.closeSession(); app.devices.remove(d.id); editing = null },
                back = { editing = null },
            )
        }
        s == null -> DevicesScreen(devices, { app.openSession(it.id) }, { editing = it?.id ?: "" }, { settingsOpen = true })
        else -> key(s) {
            KvmScreen(
                s, s.view,
                Hooks(
                    leave = app::closeSession,
                    editDevice = { editing = s.device.id },
                    trust = { s.trust(it); app.reopenSession() },
                    actions = app.screenActions, grabMouse = grab, fullScreen = fullScreen, mini = mini, fitWindow = fitWindow, app = hooks,
                ),
                isFullScreen, grabbed, selfView = { s.webrtc.selfView.View(it) },
            ) { s.screen.View(it) }
        }
    }
}

@OptIn(FlowPreview::class)
@Composable
private fun MiniWindow(app: PocketApp, s: ActiveSession, back: () -> Unit, close: () -> Unit) {
    val media by s.media.collectAsState()
    val aspect = if (media.width > 0 && media.height > 0) media.width / media.height.toFloat() else 16f / 9
    val place = remember { app.windows.place }
    val state = rememberWindowState(
        position = if (place.miniX != null && place.miniY != null && onScreen(place.copy(x = place.miniX, y = place.miniY))) WindowPosition(place.miniX.dp, place.miniY.dp) else WindowPosition(Alignment.BottomEnd),
        size = DpSize(place.miniWidth.dp, (place.miniWidth / aspect).dp),
    )
    // The shape follows the picture, whichever edge is pulled
    LaunchedEffect(aspect) {
        snapshotFlow { state.size }.debounce(120).collect { z ->
            val h = z.width.value.coerceIn(200f, 1600f) / aspect
            if (kotlin.math.abs(h - z.height.value) > 1.5f) state.size = DpSize(z.width.value.coerceIn(200f, 1600f).dp, h.dp)
        }
    }
    Window(onCloseRequest = close, state = state, title = "${s.device.title} - Pocket KVM", icon = appIcon, undecorated = true, alwaysOnTop = true, resizable = true) {
        LaunchedEffect(Unit) {
            // Where the window really is: while it opens, the state can still say the corner of the screen
            snapshotFlow { state.position to state.size }.drop(1).debounce(600).collect {
                if (window.isShowing) app.windows.update { it.copy(miniX = window.x.toFloat(), miniY = window.y.toFloat(), miniWidth = window.width.toFloat()) }
            }
        }
        // Its own zoom, so the big window keeps the one it had
        val view = remember { MutableStateFlow(dev.pocketkvm.session.ViewState()) }
        PocketTheme(app.settings.flow.collectAsState().value.interfaceSize) { MiniScreen(s, view, back, close, drag = { WindowDraggableArea { it() } }) { s.screen.View(it) } }
    }
}

/** The hotkey works from other programs, so what it did has to be visible there. */
@Composable
private fun MuteNotice(app: PocketApp, s: ActiveSession?, muted: Boolean) {
    val count by app.muteShown.collectAsState()
    var on by remember { mutableStateOf(false) }
    LaunchedEffect(count) { if (count > 0) { on = true; delay(1400); on = false } }
    if (!on || s == null) return
    val scale = app.settings.flow.value.interfaceSize / 100f
    Window(
        onCloseRequest = {}, undecorated = true, alwaysOnTop = true, resizable = false, focusable = false, title = "Pocket KVM",
        state = rememberWindowState(position = WindowPosition(Alignment.BottomCenter), size = DpSize(230.dp * scale, 52.dp * scale)),
    ) {
        PocketTheme(app.settings.flow.value.interfaceSize) {
            Surface(Modifier.fillMaxSize(), color = Ink.panel) { Box(contentAlignment = Alignment.Center) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(if (muted) Icons.Filled.MicOff else Icons.Filled.Mic, null, Modifier.size(22.dp), tint = if (muted) Ink.warn else Ink.on)
                    Text(if (muted) "Microphone muted" else "Microphone on", style = MaterialTheme.typography.titleSmall)
                }
            } }
        }
    }
}
