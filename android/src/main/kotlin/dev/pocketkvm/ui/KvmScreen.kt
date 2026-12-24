package dev.pocketkvm.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardCommandKey
import androidx.compose.material.icons.filled.KeyboardHide
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Mouse
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pocketkvm.core.Keys
import dev.pocketkvm.core.KeyboardLeds
import dev.pocketkvm.core.Link
import dev.pocketkvm.core.TouchMode
import dev.pocketkvm.core.KvmState
import dev.pocketkvm.data.LandscapeKeyboard
import dev.pocketkvm.data.VideoMode
import dev.pocketkvm.media.AudioRoute
import dev.pocketkvm.media.MediaState
import dev.pocketkvm.session.Kvm
import dev.pocketkvm.session.ViewState
import dev.pocketkvm.ui.panels.CallControls
import dev.pocketkvm.ui.panels.LogScreen
import dev.pocketkvm.ui.panels.PanelBody
import dev.pocketkvm.ui.panels.TerminalScreen
import dev.pocketkvm.ui.panels.rememberCallControls
import kotlinx.coroutines.flow.MutableStateFlow

enum class Panel(val title: String) {
    MENU("Menu"), SHORTCUTS("Shortcuts"), TEXT("Text"), SOUND("Sound, microphone, camera"), POWER("Power"), DRIVE("Virtual drive"), USB("USB port"),
    SWITCH("Switch"), GPIO("GPIO"), MACROS("Macros"), VIDEO("Video"), INPUT("Keyboard and mouse"), APP("App settings"), ABOUT("About this PiKVM"),
    LOG("Log"), TERMINAL("Terminal");

    val fullScreen: Boolean get() = this == LOG || this == TERMINAL
}

enum class Typing { NONE, PHONE, PC }

/** What the screen needs from the activity around it. */
class Hooks(
    val leave: () -> Unit = {},
    val editDevice: () -> Unit = {},
    val trust: (String) -> Unit = {},
    val screenshot: () -> Unit = {},
    val grabMouse: () -> Unit = {},
    val lock: LockAccess = LockAccess.None,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun KvmScreen(
    kvm: Kvm, view: MutableStateFlow<ViewState>, hooks: Hooks, route: AudioRoute? = null,
    selfView: @Composable (Modifier) -> Unit = {}, startPanel: Panel? = null, startTyping: Typing = Typing.NONE,
    video: @Composable (Modifier) -> Unit,
) {
    val state by kvm.state.collectAsStateWithLifecycle()
    val settings by kvm.settings.collectAsStateWithLifecycle()
    val media by kvm.media.collectAsStateWithLifecycle()
    val link by kvm.link.collectAsStateWithLifecycle()
    val lastCall by kvm.lastCall.collectAsStateWithLifecycle()
    val controls = rememberCallControls(kvm)
    var panel by rememberSaveable { mutableStateOf(startPanel) }
    var fromMenu by rememberSaveable { mutableStateOf(false) }
    var typing by rememberSaveable { mutableStateOf(startTyping) }
    var ocr by remember { mutableStateOf(false) }
    var keyboardTaps by remember { mutableIntStateOf(0) }
    var ask by remember { mutableStateOf<Question?>(null) }
    val snack = remember { SnackbarHostState() }

    LaunchedEffect(kvm) { kvm.messages.collect { snack.currentSnackbarData?.dismiss(); snack.showSnackbar(it) } }

    fun open(p: Panel?) {
        fromMenu = panel == Panel.MENU && p != null && p != Panel.MENU
        panel = p
    }
    fun closePanel() = if (fromMenu) { fromMenu = false; panel = Panel.MENU } else panel = null
    fun leave() { ask = Question("Disconnect from ${kvm.device.title}?", "The computer keeps running.", "Disconnect", action = hooks.leave) }

    BackHandler {
        when {
            ocr -> ocr = false
            typing != Typing.NONE -> typing = Typing.NONE
            panel != null -> closePanel()
            else -> leave()
        }
    }

    val p = panel
    if (p == Panel.LOG) return LogScreen(kvm, ::closePanel)
    if (p == Panel.TERMINAL) {
        val path = state.terminalPath
        if (path != null) return TerminalScreen(kvm, path, ::closePanel)
    }

    val body: @Composable (Modifier) -> Unit = { m ->
        if (p != null) PanelFrame(p, fromMenu, ::closePanel, m) {
            PanelBody(p, kvm, controls, route, selfView, hooks, ::open, startOcr = { ocr = true; panel = null; typing = Typing.NONE }, leave = ::leave)
        }
    }
    val leds = state.hid?.keyboard?.leds ?: KeyboardLeds()
    val imeUp = WindowInsets.isImeVisible
    val style = settings.keyboardInLandscape()

    BoxWithConstraints(Modifier.fillMaxSize().background(Ink.ground)) {
        val wide = maxWidth > maxHeight
        val roomy = maxWidth >= 840.dp && maxHeight >= 560.dp
        // With big buttons on a small screen the picture still needs a place
        val panelWidth = minOf(if (roomy) 400.dp else 340.dp, maxWidth * .55f)
        val screen: @Composable (Modifier, TouchMode) -> Unit = { m, mode ->
            Box(m) {
                ScreenArea(kvm, view, video, mode, hooks.grabMouse, Modifier.fillMaxSize().systemGestureExclusion(), interactive = !ocr)
                if (ocr) OcrLayer(kvm, view, { ocr = false }, Modifier.fillMaxSize())
                MagicHint(kvm, Modifier.align(Alignment.TopCenter))
            }
        }
        val typeText: (String) -> Unit = kvm::typeText
        val phoneKeys: @Composable () -> Unit = {
            // Normally the phone's keyboard fills this space, but it may be a floating one too
            Box(Modifier.background(Ink.panel).then(if (imeUp) Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)) else Modifier)) {
                TypingRow(kvm, settings.haptics, { typing = Typing.PC }, { typing = Typing.NONE })
            }
            ImeCapture(typeText, { kvm.input.tap(it) }, keyboardTaps, Modifier.size(1.dp))
        }

        if (wide) {
            Row(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + if (roomy) WindowInsetsSides.Top else WindowInsetsSides.Start)).imePadding()) {
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    if (roomy) StatusBar(kvm, media, link, state, Modifier.padding(start = 16.dp, end = 8.dp))
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        screen(Modifier.fillMaxSize(), settings.touchMode)
                        if (typing == Typing.PC && style != LandscapeKeyboard.BELOW) OverlayKeyboard(
                            kvm.input, leds, settings, style == LandscapeKeyboard.FLOATING, kvm::configure,
                            { typing = Typing.PHONE }, { typing = Typing.NONE }, Modifier.fillMaxSize(),
                        )
                    }
                    when (typing) {
                        Typing.PHONE -> phoneKeys()
                        Typing.PC -> if (style == LandscapeKeyboard.BELOW) {
                            if (roomy) PcHeader({ typing = Typing.PHONE }, { typing = Typing.NONE })
                            PcKeyboard(kvm.input, leds, settings.haptics, wide = true, Modifier.fillMaxWidth().height(if (roomy) 300.dp else this@BoxWithConstraints.maxHeight * 0.55f))
                        }
                        Typing.NONE -> {}
                    }
                }
                AnimatedVisibility(p != null) { body(Modifier.width(panelWidth).fillMaxHeight()) }
                Rail(kvm, controls, media, panel, typing, state, labels = roomy, open = { open(if (panel == it) null else it) }, type = { typing = if (typing == Typing.NONE) (if (roomy || style != LandscapeKeyboard.BELOW) Typing.PC else Typing.PHONE) else Typing.NONE }, leave = ::leave)
            }
        } else {
            val tablet = maxWidth >= 600.dp
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)).imePadding()) {
                TopBar(kvm, controls, media, link, state, ::leave)
                val aspect = view.collectAsStateWithLifecycle().value.viewport.let { if (it.videoH > 0) it.videoW / it.videoH else 16f / 9 }
                val tall = (this@BoxWithConstraints.maxWidth / aspect).coerceAtMost(this@BoxWithConstraints.maxHeight * 0.5f)
                screen(Modifier.fillMaxWidth().height(tall), if (state.hid?.mouse?.absolute != false) TouchMode.DIRECT else TouchMode.TRACKPAD)
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when {
                        p != null && tablet -> Row {
                            body(Modifier.width(400.dp).fillMaxHeight())
                            MousePad(kvm, view, Modifier.weight(1f).fillMaxHeight())
                        }
                        p != null -> body(Modifier.fillMaxSize())
                        typing == Typing.PC -> Column {
                            PcHeader({ typing = Typing.PHONE }, { typing = Typing.NONE })
                            PcKeyboard(kvm.input, leds, settings.haptics, wide = false, Modifier.fillMaxSize())
                        }
                        else -> MousePad(kvm, view, Modifier.fillMaxSize())
                    }
                }
                if (typing == Typing.PHONE && p == null) phoneKeys()
                if (!imeUp) BottomBar(panel, typing, { panel = null; fromMenu = false; typing = Typing.NONE }, { panel = null; fromMenu = false; typing = Typing.PHONE; keyboardTaps++ }) { typing = Typing.NONE; open(it) }
            }
        }

        if (lastCall != null && link == Link.Online) LastCallCard(kvm, controls, Modifier.align(Alignment.TopCenter))
        SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).imePadding().padding(bottom = if (wide) 8.dp else 72.dp).widthIn(max = 480.dp))
        when (val l = link) {
            is Link.NeedsLogin -> LoginCard(kvm, l, hooks)
            is Link.NeedsTrust -> TrustCard(kvm, l, hooks)
            else -> {}
        }
    }
    Ask(ask) { ask = null }
}

private fun statusText(m: MediaState, link: Link, short: Boolean): String = when {
    link is Link.Retrying -> "Reconnecting"
    link != Link.Online -> "Connecting"
    !m.live -> "Connected"
    else -> buildList {
        add("${m.width}×${m.height}")
        add("${m.fps} fps")
        if (m.kbps > 0 && !short) add(if (m.kbps >= 1000) "%.1f Mbps".format(m.kbps / 1000f) else "${m.kbps} kbps")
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
private fun Status(kvm: Kvm, m: MediaState, link: Link, s: KvmState, modifier: Modifier, short: Boolean = false) = Column(modifier) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Dot(statusColor(m, link, s))
        Text(kvm.device.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    Text(statusText(m, link, short), style = MaterialTheme.typography.labelMedium, color = Ink.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun StatusBar(kvm: Kvm, m: MediaState, link: Link, s: KvmState, modifier: Modifier) =
    Row(modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) { Status(kvm, m, link, s, Modifier.weight(1f)) }

@Composable
private fun TopBar(kvm: Kvm, c: CallControls, m: MediaState, link: Link, s: KvmState, leave: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(56.dp).padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(leave) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Disconnect") }
        Status(kvm, m, link, s, Modifier.weight(1f), short = true)
        CallButtons(kvm, c, m, labels = false)
    }
}

/** Sound, microphone and camera: one tap away at all times. */
@Composable
private fun CallButtons(kvm: Kvm, c: CallControls, m: MediaState, labels: Boolean) {
    val s by kvm.settings.collectAsStateWithLifecycle()
    if (m.mode != VideoMode.WEBRTC) return
    val f = m.features
    if (f?.audio != false) Toggle(if (s.sound) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff, "Sound", s.sound, labels) { on -> kvm.configure { it.copy(sound = on) } }
    if (f?.mic != false) Toggle(if (s.mic) Icons.Filled.Mic else Icons.Filled.MicOff, "Microphone", s.mic, labels, live = m.micLive, onChange = c::mic)
    if (f?.camera?.enabled != false) Toggle(if (s.camera) Icons.Filled.Videocam else Icons.Filled.VideocamOff, "Camera", s.camera, labels, live = m.cameraLive, onChange = c::camera)
}

@Composable
private fun Toggle(icon: ImageVector, name: String, on: Boolean, label: Boolean, live: Boolean = false, onChange: (Boolean) -> Unit) {
    Column(
        Modifier.widthIn(min = 48.dp).heightIn(min = 48.dp).clip(MaterialTheme.shapes.medium).toggleable(on, role = Role.Switch, onValueChange = onChange)
            .semantics { contentDescription = name },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Box(Modifier.size(width = 40.dp, height = 32.dp).clip(MaterialTheme.shapes.small).background(if (on) Ink.accentSoft else androidx.compose.ui.graphics.Color.Transparent), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(20.dp), tint = if (on) Ink.accent else Ink.soft)
            if (live) Dot(Ink.on, Modifier.align(Alignment.TopEnd).padding(1.dp))
        }
        if (label) Text(name, style = MaterialTheme.typography.labelSmall, color = Ink.soft)
    }
}

@Composable
private fun NavItem(icon: ImageVector, name: String, on: Boolean, label: Boolean, modifier: Modifier = Modifier, description: String = name, onClick: () -> Unit) {
    Column(
        modifier.widthIn(min = 48.dp).heightIn(min = 48.dp).clip(MaterialTheme.shapes.medium).selectable(on, role = Role.Tab, onClick = onClick)
            .semantics { contentDescription = description },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Box(Modifier.size(width = 48.dp, height = 30.dp).clip(MaterialTheme.shapes.small).background(if (on) Ink.accentSoft else androidx.compose.ui.graphics.Color.Transparent), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(21.dp), tint = if (on) Ink.accent else Ink.text)
        }
        if (label) Text(name, style = MaterialTheme.typography.labelSmall, color = if (on) Ink.accent else Ink.soft, maxLines = 1)
    }
}

@Composable
private fun BottomBar(panel: Panel?, typing: Typing, mouse: () -> Unit, keys: () -> Unit, open: (Panel) -> Unit) {
    val other = panel != null && panel !in setOf(Panel.SHORTCUTS, Panel.TEXT)
    Row(Modifier.fillMaxWidth().background(Ink.panel).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)).height(64.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        val m = Modifier.weight(1f)
        NavItem(Icons.Filled.Mouse, "Mouse", panel == null && typing == Typing.NONE, true, m, onClick = mouse)
        NavItem(Icons.Filled.Keyboard, "Keyboard", panel == null && typing != Typing.NONE, true, m, onClick = keys)
        NavItem(Icons.Filled.KeyboardCommandKey, "Shortcuts", panel == Panel.SHORTCUTS, true, m) { open(Panel.SHORTCUTS) }
        NavItem(Icons.Filled.TextFields, "Text", panel == Panel.TEXT, true, m) { open(Panel.TEXT) }
        NavItem(Icons.Filled.Menu, "Menu", other, true, m) { open(Panel.MENU) }
    }
}

@Composable
private fun Rail(
    kvm: Kvm, c: CallControls, m: MediaState, panel: Panel?, typing: Typing, state: KvmState, labels: Boolean, open: (Panel) -> Unit, type: () -> Unit, leave: () -> Unit,
) {
    val s by kvm.settings.collectAsStateWithLifecycle()
    Column(
        Modifier.width(if (labels) 84.dp else 56.dp).fillMaxHeight().background(Ink.panel).verticalScroll(rememberScrollState()).padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(if (labels) 8.dp else 0.dp),
    ) {
        val item = Modifier.fillMaxWidth()
        val other = panel != null && panel !in setOf(Panel.SHORTCUTS, Panel.TEXT)
        NavItem(Icons.Filled.Menu, "Menu", other, labels, item) { open(if (other) panel else Panel.MENU) }
        NavItem(if (typing == Typing.NONE) Icons.Filled.Keyboard else Icons.Filled.KeyboardHide, "Keyboard", typing != Typing.NONE, labels, item, onClick = type)
        NavItem(Icons.Filled.KeyboardCommandKey, "Shortcuts", panel == Panel.SHORTCUTS, labels, item) { open(Panel.SHORTCUTS) }
        NavItem(Icons.Filled.TextFields, "Text", panel == Panel.TEXT, labels, item) { open(Panel.TEXT) }
        if (state.hid?.mouse?.absolute != false) {
            val pad = s.touchMode == TouchMode.TRACKPAD
            NavItem(if (pad) Icons.Filled.Mouse else Icons.Filled.TouchApp, if (pad) "Touchpad" else "Direct", false, labels, item, if (pad) "Touchpad mode, tap for direct touch" else "Direct touch, tap for touchpad mode") {
                kvm.configure { it.copy(touchMode = if (pad) TouchMode.DIRECT else TouchMode.TRACKPAD) }
                kvm.notice(if (pad) "Tapping now clicks right where you touch" else "The whole screen is now a touchpad")
            }
        }
        CallButtons(kvm, c, m, labels)
        if (labels) {
            Spacer(Modifier.height(8.dp))
            NavItem(Icons.Filled.Close, "Leave", false, true, item, "Disconnect", leave)
        }
    }
}

@Composable
private fun TypingRow(kvm: Kvm, haptics: Boolean, pc: () -> Unit, close: () -> Unit) = Row(Modifier.fillMaxWidth().background(Ink.panel), verticalAlignment = Alignment.CenterVertically) {
    KeyStrip(kvm.input, haptics, Modifier.weight(1f))
    IconButton(pc) { Icon(Icons.Filled.Keyboard, "Full PC keyboard", tint = Ink.soft) }
    IconButton(close) { Icon(Icons.Filled.Close, "Close keyboard", tint = Ink.soft) }
}

@Composable
private fun PcHeader(phone: () -> Unit, close: () -> Unit) = Row(Modifier.fillMaxWidth().background(Ink.panel).height(44.dp).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
    Text("Tap Ctrl, Alt or Win for one key, hold to lock", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = Ink.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
    IconButton(phone) { Icon(Icons.Filled.TextFields, "Phone keyboard", tint = Ink.soft) }
    IconButton(close) { Icon(Icons.Filled.Close, "Close keyboard", tint = Ink.soft) }
}

@Composable
private fun PanelFrame(p: Panel, fromMenu: Boolean, close: () -> Unit, modifier: Modifier, content: @Composable () -> Unit) {
    Column(modifier.background(Ink.panel)) {
        Row(Modifier.fillMaxWidth().height(52.dp).padding(start = if (fromMenu) 4.dp else 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (fromMenu) IconButton(close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to menu") }
            Text(p.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            if (!fromMenu) IconButton(close) { Icon(Icons.Filled.Close, "Close") }
        }
        // A fresh scroll position per panel
        androidx.compose.runtime.key(p) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) { content() }
        }
    }
}

@Composable
private fun MagicHint(kvm: Kvm, modifier: Modifier) {
    val keys by kvm.input.magic.collectAsStateWithLifecycle()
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
private fun LastCallCard(kvm: Kvm, c: CallControls, modifier: Modifier) {
    val l = kvm.lastCall.collectAsStateWithLifecycle().value ?: return
    val what = listOfNotNull("microphone".takeIf { l.mic }, "camera".takeIf { l.camera }).joinToString(" and ")
    Card(modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
        Text("Turn on your $what again?", style = MaterialTheme.typography.titleMedium)
        Text("You used ${if (l.mic && l.camera) "them" else "it"} last time.", style = MaterialTheme.typography.bodyMedium, color = Ink.soft)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Act("Not now", Modifier.weight(1f)) { kvm.dismissLastCall() }
            Act("Turn on", Modifier.weight(1f), tone = Tone.MAIN) {
                if (l.mic && l.camera) c.both() else if (l.mic) c.mic(true) else c.camera(true)
                kvm.dismissLastCall()
            }
        }
    }
}

@Composable
private fun Blocking(content: @Composable () -> Unit) = Box(
    Modifier.fillMaxSize().background(Ink.ground).clickable(enabled = false) {}.windowInsetsPadding(WindowInsets.safeDrawing).imePadding(), contentAlignment = Alignment.Center,
) { Column(Modifier.verticalScroll(rememberScrollState())) { content() } }

@Composable
private fun LoginCard(kvm: Kvm, l: Link.NeedsLogin, hooks: Hooks) = Blocking {
    var code by remember { mutableStateOf("") }
    Card {
        Text("Sign in to ${kvm.device.title}", style = MaterialTheme.typography.titleLarge)
        l.message?.let { Text(it, color = Ink.bad, style = MaterialTheme.typography.bodyMedium) }
        if (l.twoFactor) {
            Text("Enter the 6-digit code from your authenticator app.", style = MaterialTheme.typography.bodyMedium, color = Ink.soft)
            Field(code, { v -> code = v.filter(Char::isDigit).take(8) }, "Code", options = KeyboardOptions(keyboardType = KeyboardType.NumberPassword))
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
            else "PiKVM makes its own certificate, so Android can't vouch for it. Compare this fingerprint once and the app will accept only this certificate from now on.",
            style = MaterialTheme.typography.bodyMedium, color = Ink.soft,
        )
        Text(
            e.fingerprint.split(":").chunked(8).joinToString("\n") { it.joinToString(" ") }, Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(Ink.ground).padding(14.dp),
            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace),
        )
        Text("To see it on PiKVM, run this in its terminal:\nopenssl x509 -in /etc/kvmd/nginx/ssl/server.crt -noout -fingerprint -sha256", style = MaterialTheme.typography.bodySmall, color = Ink.soft)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Act("Leave", Modifier.weight(1f), tone = if (e.changed) Tone.MAIN else Tone.PLAIN, onClick = hooks.leave)
            Act(if (e.changed) "Trust the new one" else "Trust it", Modifier.weight(1f), tone = if (e.changed) Tone.DANGER else Tone.MAIN) { hooks.trust(e.fingerprint) }
        }
    }
}
