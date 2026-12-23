package dev.pocketkvm.ui

import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isBackPressed
import androidx.compose.ui.input.pointer.isForwardPressed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.pocketkvm.core.Link
import dev.pocketkvm.core.MouseButton
import dev.pocketkvm.core.Touch
import dev.pocketkvm.core.TouchActions
import dev.pocketkvm.core.TouchEngine
import dev.pocketkvm.core.TouchMode
import dev.pocketkvm.session.Kvm
import dev.pocketkvm.session.ViewState
import kotlin.math.abs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** Carries gestures to the host's mouse and to the zoomed view. */
class PointerDriver(
    private val kvm: Kvm, private val view: MutableStateFlow<ViewState>, private val density: Float, private val host: View,
) : TouchActions {
    private val absolute get() = kvm.state.value.hid?.mouse?.absolute != false

    override fun moveBy(dx: Float, dy: Float) {
        if (!absolute) return kvm.input.moveBy(dx / density * 1.6f, dy / density * 1.6f)
        val s = view.value
        val gain = kvm.settings.value.sensitivity * 1.4f
        point(s.pointerX + dx * gain / s.viewport.width.coerceAtLeast(1f), s.pointerY + dy * gain / s.viewport.height.coerceAtLeast(1f), follow = true)
    }

    override fun moveTo(x: Float, y: Float) {
        val (fx, fy) = view.value.viewport.toVideo(x, y)
        point(fx, fy, follow = false)
    }

    private fun point(fx: Float, fy: Float, follow: Boolean) {
        val x = fx.coerceIn(0f, 1f)
        val y = fy.coerceIn(0f, 1f)
        view.update { ViewState(if (follow) it.viewport.follow(x, y) else it.viewport, x, y) }
        kvm.input.moveTo(x, y)
    }

    override fun button(button: MouseButton, down: Boolean) {
        if (down) buzz(HapticFeedbackConstants.VIRTUAL_KEY)
        kvm.input.button(button, down)
    }
    override fun scroll(x: Int, y: Int) = kvm.input.scroll(x, y)
    override fun pan(dx: Float, dy: Float) = view.update { it.copy(viewport = it.viewport.panBy(dx, dy)) }
    override fun zoom(factor: Float, cx: Float, cy: Float) = view.update { it.copy(viewport = it.viewport.zoomBy(factor, cx, cy)) }
    override fun feedback() = buzz(HapticFeedbackConstants.LONG_PRESS)
    private fun buzz(kind: Int) { if (kvm.settings.value.haptics) host.performHapticFeedback(kind) }
}

/** Feeds fingers to a [TouchEngine] and a physical mouse straight to the driver. */
private fun Modifier.hostPointer(engine: TouchEngine, driver: PointerDriver, kvm: Kvm, grabMouse: () -> Unit): Modifier = pointerInput(engine) {
    var mouseDown = emptySet<MouseButton>()
    var waited = false
    awaitPointerEventScope {
        try {
            while (true) {
                val due = engine.deadline
                var event = if (due == null) awaitPointerEvent(PointerEventPass.Main) else {
                    val left = due - android.os.SystemClock.uptimeMillis()
                    if (left <= 0) null else withTimeoutOrNull(left) { awaitPointerEvent(PointerEventPass.Main) }
                }
                if (event == null) {
                    // If the app itself was held up, the finger may have lifted in time and the news is still queued
                    val late = android.os.SystemClock.uptimeMillis() - due!!
                    if (late > 24 && !waited) {
                        waited = true
                        event = withTimeoutOrNull(80) { awaitPointerEvent(PointerEventPass.Main) }
                    }
                    if (event == null) {
                        waited = false
                        engine.onTimeout(due)
                        continue
                    }
                }
                waited = false
                val first = event.changes.first()
                if (first.type == PointerType.Mouse) {
                    val abs = kvm.state.value.hid?.mouse?.absolute != false
                    if (abs) driver.moveTo(first.position.x, first.position.y)
                    if (event.type == PointerEventType.Scroll) {
                        val d = first.scrollDelta
                        kvm.input.scroll(-d.x.toNotch(), -d.y.toNotch())
                    }
                    val b = event.buttons
                    val now = buildSet {
                        if (b.isPrimaryPressed) add(MouseButton.LEFT)
                        if (b.isSecondaryPressed) add(MouseButton.RIGHT)
                        if (b.isTertiaryPressed) add(MouseButton.MIDDLE)
                        if (b.isBackPressed) add(MouseButton.BACK)
                        if (b.isForwardPressed) add(MouseButton.FORWARD)
                    }
                    if (!abs && now.isNotEmpty() && mouseDown.isEmpty()) grabMouse()
                    else {
                        (mouseDown - now).forEach { kvm.input.button(it, false) }
                        (now - mouseDown).forEach { kvm.input.button(it, true) }
                    }
                    mouseDown = now
                } else {
                    engine.onTouches(event.changes.filter { it.pressed }.map { Touch(it.id.value, it.position.x, it.position.y) }, first.uptimeMillis)
                }
                event.changes.forEach { it.consume() }
            }
        } finally {
            engine.cancel()
            mouseDown.forEach { kvm.input.button(it, false) }
        }
    }
}

private fun Float.toNotch(): Int = if (this == 0f) 0 else kotlin.math.round(this).toInt().let { if (it == 0) kotlin.math.sign(this).toInt() else it }

@Composable
fun ScreenArea(
    kvm: Kvm, view: MutableStateFlow<ViewState>, video: @Composable (Modifier) -> Unit, mode: TouchMode, grabMouse: () -> Unit,
    modifier: Modifier = Modifier, interactive: Boolean = true,
) {
    val media by kvm.media.collectAsStateWithLifecycle()
    val state by kvm.state.collectAsStateWithLifecycle()
    val settings by kvm.settings.collectAsStateWithLifecycle()
    val link by kvm.link.collectAsStateWithLifecycle()
    val v by view.collectAsStateWithLifecycle()
    val density = LocalDensity.current
    val host = LocalView.current
    val fingers = fingerDensity(kvm)
    val driver = remember(kvm, host) { PointerDriver(kvm, view, fingers, host) }
    val engine = remember(driver) { TouchEngine(fingers, driver) }
    val absolute = state.hid?.mouse?.absolute != false
    engine.mode = if (absolute) mode else TouchMode.TRACKPAD
    engine.zoomed = v.viewport.zoomed
    engine.scrollSpeed = settings.scrollSpeed
    engine.tapToClick = settings.tapToClick

    val source = state.streamer?.streamer?.source?.resolution
    LaunchedEffect(media.width, media.height, source) {
        val w = media.width.takeIf { it > 0 } ?: source?.width ?: 0
        val h = media.height.takeIf { it > 0 } ?: source?.height ?: 0
        view.update { it.copy(viewport = it.viewport.withVideo(w.toFloat(), h.toFloat())) }
    }
    DisposableEffect(engine) { onDispose { engine.cancel() } }

    Box(
        modifier.background(Color.Black).clipToBounds()
            .onSizeChanged { s -> view.update { it.copy(viewport = it.viewport.withView(s.width.toFloat(), s.height.toFloat())) } }
            .semantics { contentDescription = "Remote screen" }
            .then(if (interactive) Modifier.hostPointer(engine, driver, kvm, grabMouse) else Modifier),
    ) {
        val p = v.viewport
        if (p.width > 0) {
            // Laid out at fitting size and scaled as a layer, so zooming never resizes the video surface
            val w = with(density) { (p.width / p.scale).toDp() }
            val h = with(density) { (p.height / p.scale).toDp() }
            Box(Modifier.requiredSize(w, h).graphicsLayer {
                transformOrigin = TransformOrigin(0f, 0f)
                // requiredSize centres; undo that, then place
                translationX = p.x - (p.viewW - p.width / p.scale) / 2
                translationY = p.y - (p.viewH - p.height / p.scale) / 2
                scaleX = p.scale
                scaleY = p.scale
            }.align(Alignment.Center)) { video(Modifier.fillMaxSize()) }
        }
        if (absolute && settings.showPointer && interactive && media.live) {
            Canvas(Modifier.fillMaxSize()) {
                val (x, y) = p.toView(v.pointerX, v.pointerY)
                drawCircle(Color.Black.copy(alpha = .55f), 6.dp.toPx(), Offset(x, y), style = Stroke(4.dp.toPx()))
                drawCircle(Ink.accent, 6.dp.toPx(), Offset(x, y), style = Stroke(1.8.dp.toPx()))
            }
        }
        Overlay(link, media.live, media.problem, state.streamer?.streamer?.source?.online, kvm::retryVideo, Modifier.align(Alignment.Center))
        if (p.zoomed && interactive) {
            Box(
                Modifier.align(Alignment.TopStart).padding(8.dp).clip(MaterialTheme.shapes.small).background(Color(0xCC181C21))
                    .pointerInput(Unit) { awaitEachGesture { awaitFirstDown().consume(); if (waitForUpOrCancellation() != null) view.update { it.copy(viewport = it.viewport.reset()) } } }
                    .semantics { role = Role.Button; onClick("Show the whole screen") { view.update { it.copy(viewport = it.viewport.reset()) }; true } }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) { Text("%.1f×  Fit".format(p.scale), style = MaterialTheme.typography.labelMedium) }
        }
    }
}

@Composable
private fun Overlay(link: Link, live: Boolean, problem: String?, sourceOnline: Boolean?, retry: () -> Unit, modifier: Modifier) {
    val (title, detail) = when {
        link is Link.Connecting -> "Connecting" to null
        link is Link.Retrying -> "Reconnecting" to link.reason
        link != Link.Online -> return
        sourceOnline == false -> "No signal from the computer" to "It may be asleep or off. Moving the mouse or pressing a key can wake it."
        live -> return
        problem != null -> "No picture yet, trying again" to problem
        else -> "Starting video" to null
    }
    Column(
        modifier.padding(16.dp).clip(MaterialTheme.shapes.large).background(Color(0xE6181C21)).padding(horizontal = 20.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (sourceOnline != false || link != Link.Online) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
        Text(title, style = MaterialTheme.typography.titleSmall)
        if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = Ink.soft, textAlign = TextAlign.Center)
    }
}

/** The screen's own density. Fingers and their movements stay the same size, however big the buttons are set. */
@Composable
private fun fingerDensity(kvm: Kvm): Float = LocalDensity.current.density * 100 / kvm.settings.collectAsStateWithLifecycle().value.interfaceSize

/** The touchpad and mouse buttons shown under the picture when the phone is upright. */
@Composable
fun MousePad(kvm: Kvm, view: MutableStateFlow<ViewState>, modifier: Modifier = Modifier) {
    val settings by kvm.settings.collectAsStateWithLifecycle()
    val host = LocalView.current
    val fingers = fingerDensity(kvm)
    val driver = remember(kvm, host) { PointerDriver(kvm, view, fingers, host) }
    val pad = remember(driver) {
        TouchEngine(fingers, object : TouchActions by driver {
            // Pinching happens on the pad, so aim the zoom at the pointer
            override fun zoom(factor: Float, cx: Float, cy: Float) {
                val s = view.value
                val (x, y) = s.viewport.toView(s.pointerX, s.pointerY)
                driver.zoom(factor, x, y)
            }
        })
    }
    pad.scrollSpeed = settings.scrollSpeed
    pad.tapToClick = settings.tapToClick
    BoxWithConstraints(modifier) {
        // While typing on a small phone, a sliver of touchpad would only be in the way
        val padFits = maxHeight >= 150.dp
        Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom)) {
            if (padFits) Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    Modifier.weight(1f).fillMaxHeight().clip(MaterialTheme.shapes.large).background(Ink.panel)
                        .semantics { contentDescription = "Touchpad" }.hostPointer(pad, driver, kvm) {},
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (settings.tapToClick) "Tap to click  ·  two fingers to scroll or right-click\nTap, then drag to move things  ·  pinch to zoom"
                        else "Drag to move the pointer\nTwo fingers to scroll  ·  pinch to zoom",
                        style = MaterialTheme.typography.bodySmall, color = Ink.soft.copy(alpha = .75f), textAlign = TextAlign.Center, modifier = Modifier.padding(16.dp),
                    )
                }
                ScrollStrip(kvm, settings.scrollSpeed, Modifier.width(44.dp).fillMaxHeight())
            }
            MouseButtons(kvm, Modifier.fillMaxWidth().height(56.dp))
        }
    }
}

@Composable
private fun ScrollStrip(kvm: Kvm, speed: Int, modifier: Modifier) {
    val density = fingerDensity(kvm)
    val notch by androidx.compose.runtime.rememberUpdatedState(100f * density / speed.coerceAtLeast(1))
    Box(
        modifier.clip(MaterialTheme.shapes.large).background(Ink.panel).semantics { contentDescription = "Scroll" }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val start = awaitFirstDown().also { it.consume() }.position.y
                    var y = start
                    var moved = false
                    while (true) {
                        val c = awaitPointerEvent().changes.first()
                        if (!c.pressed) {
                            // The arrows can also be tapped
                            if (!moved) kvm.input.scroll(0, if (start < size.height / 2) 1 else -1)
                            break
                        }
                        if (abs(c.position.y - start) > viewConfiguration.touchSlop) moved = true
                        val n = ((c.position.y - y) / notch).toInt()
                        if (n != 0) { moved = true; kvm.input.scroll(0, n); y += n * notch }
                        c.consume()
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(12.dp, 56.dp)) {
            val s = Stroke(1.8.dp.toPx())
            fun chevron(top: Float, up: Boolean) {
                val d = size.width / 2
                val a = if (up) top + d else top
                val b = if (up) top else top + d
                drawLine(Ink.soft, Offset(0f, a), Offset(d, b), s.width)
                drawLine(Ink.soft, Offset(d, b), Offset(size.width, a), s.width)
            }
            chevron(0f, true)
            chevron(size.height - size.width / 2, false)
        }
    }
}

@Composable
fun MouseButtons(kvm: Kvm, modifier: Modifier = Modifier) {
    val host = LocalView.current
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(Triple(MouseButton.LEFT, "Left", 2f), Triple(MouseButton.MIDDLE, "Middle", 1.1f), Triple(MouseButton.RIGHT, "Right", 2f)).forEach { (b, label, w) ->
            var down by remember { mutableStateOf(false) }
            Box(
                Modifier.weight(w).fillMaxHeight().clip(MaterialTheme.shapes.medium).background(if (down) Ink.accentSoft else Ink.raised)
                    .semantics { role = Role.Button; contentDescription = "$label mouse button"; onClick { kvm.input.click(b); true } }
                    .pointerInput(b) {
                        awaitEachGesture {
                            awaitFirstDown().consume()
                            down = true
                            if (kvm.settings.value.haptics) host.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            kvm.input.button(b, true)
                            // Stays pressed even if the finger slides off, so the other thumb can drag
                            try {
                                do { val e = awaitPointerEvent(); e.changes.forEach { it.consume() } } while (e.changes.any { it.pressed })
                            } finally {
                                kvm.input.button(b, false)
                                down = false
                            }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) { Text(label, style = MaterialTheme.typography.labelMedium, color = Ink.soft) }
        }
    }
}

/** Drag over the picture to mark text for recognition. */
@Composable
fun OcrLayer(kvm: Kvm, view: MutableStateFlow<ViewState>, done: () -> Unit, modifier: Modifier = Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val v by view.collectAsStateWithLifecycle()
    var box by remember { mutableStateOf<Rect?>(null) }
    Box(
        modifier.semantics { contentDescription = "Drag over the text to copy" }.pointerInput(Unit) {
            awaitEachGesture {
                val start = awaitFirstDown().also { it.consume() }.position
                while (true) {
                    val c = awaitPointerEvent().changes.first()
                    c.consume()
                    if (!c.pressed) break
                    box = Rect(minOf(start.x, c.position.x), minOf(start.y, c.position.y), maxOf(start.x, c.position.x), maxOf(start.y, c.position.y))
                }
            }
        },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val r = box
            val shade = Color(0x8C000000)
            if (r == null) drawRect(shade) else {
                drawRect(shade, Offset.Zero, Size(size.width, r.top))
                drawRect(shade, Offset(0f, r.bottom), Size(size.width, size.height - r.bottom))
                drawRect(shade, Offset(0f, r.top), Size(r.left, r.height))
                drawRect(shade, Offset(r.right, r.top), Size(size.width - r.right, r.height))
                drawRect(Ink.accent, r.topLeft, r.size, style = Stroke(2.dp.toPx()))
            }
        }
        Row(
            Modifier.align(Alignment.BottomCenter).padding(12.dp).clip(MaterialTheme.shapes.large).background(Ink.panel).padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            if (box == null) Text("Drag over the text you want", Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.bodySmall)
            Act("Cancel") { done() }
            if (box != null) Act("Copy text", tone = Tone.MAIN) {
                val r = box!!
                val media = kvm.media.value
                val (l, t) = v.viewport.toVideo(r.left, r.top)
                val (rr, bb) = v.viewport.toVideo(r.right, r.bottom)
                val w = v.viewport.videoW
                val h = v.viewport.videoH
                if (media.width == 0 && w <= 16f) kvm.notice("There is no picture to read from")
                else kvm.recognize((l * w).toInt(), (t * h).toInt(), (rr * w).toInt(), (bb * h).toInt()) { text ->
                    if (text.isBlank()) kvm.notice("No text found there") else { copyText(context, text); kvm.notice("Copied: ${text.lines().first().take(60)}") }
                }
                done()
            }
        }
    }
}
