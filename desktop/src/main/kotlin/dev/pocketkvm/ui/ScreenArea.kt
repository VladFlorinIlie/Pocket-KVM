package dev.pocketkvm.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.isBackPressed
import androidx.compose.ui.input.pointer.isForwardPressed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.pocketkvm.core.Link
import dev.pocketkvm.core.MouseButton
import dev.pocketkvm.data.PointerLook
import dev.pocketkvm.session.Kvm
import dev.pocketkvm.session.ViewState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.awt.Cursor
import java.awt.GraphicsEnvironment
import java.awt.Point
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.Toolkit
import java.awt.image.BufferedImage
import kotlin.math.roundToInt

/** Collects parts of wheel notches, which touchpads and fine wheels send, into whole ones. */
internal class Notches {
    private var x = 0f
    private var y = 0f

    /** Calls [send] with what is due, if anything. */
    fun add(dx: Float, dy: Float, speed: Int, send: (Int, Int) -> Unit) {
        // Turning back mustn't first use up what is left from the other direction
        if (dx * x < 0) x = 0f
        if (dy * y < 0) y = 0f
        x += dx * speed
        y += dy * speed
        val nx = x.toInt()
        val ny = y.toInt()
        if (nx == 0 && ny == 0) return
        x -= nx
        y -= ny
        send(nx, ny)
    }
}

object Pointers {
    private fun custom(name: String, paint: (java.awt.Graphics2D) -> Unit): PointerIcon {
        if (GraphicsEnvironment.isHeadless()) return PointerIcon.Default
        return runCatching {
            val i = BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB)
            i.createGraphics().apply { setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON); paint(this); dispose() }
            PointerIcon(Toolkit.getDefaultToolkit().createCustomCursor(i, Point(15, 15), name))
        }.getOrDefault(PointerIcon.Default)
    }

    val none by lazy { custom("none") {} }
    val dot by lazy {
        custom("dot") { g ->
            g.color = java.awt.Color(0, 0, 0, 170)
            g.fillOval(10, 10, 11, 11)
            g.color = java.awt.Color(0x8E, 0xC1, 0xF0)
            g.fillOval(12, 12, 7, 7)
        }
    }
    val arrow = PointerIcon(Cursor(Cursor.DEFAULT_CURSOR))
}

/** Buttons and wheel of a grabbed mouse, wherever on the window its hidden pointer is. */
internal fun Modifier.grabbedMouse(kvm: Kvm, view: MutableStateFlow<ViewState>): Modifier = pointerHoverIcon(Pointers.none).hostMouse(kvm, view, { true }, {}, {})

/** Passes the mouse on. In relative mode only buttons and wheel, and only while the pointer is [grabbed]; whoever grabbed it sends the movement. */
private fun Modifier.hostMouse(kvm: Kvm, view: MutableStateFlow<ViewState>, grabbed: () -> Boolean, grab: (Rectangle) -> Unit, touched: () -> Unit): Modifier = pointerInput(kvm) {
    val notches = Notches()
    var held = emptySet<MouseButton>() // On this computer
    var down = emptySet<MouseButton>() // On the other one
    awaitPointerEventScope {
        try {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Main)
                val first = event.changes.first()
                val absolute = kvm.state.value.hid?.mouse?.absolute != false
                if (first.isConsumed) continue
                if (event.type == PointerEventType.Press) touched()
                if (absolute && event.type != PointerEventType.Exit) {
                    val (x, y) = view.value.viewport.toVideo(first.position.x, first.position.y)
                    view.update { it.copy(pointerX = x, pointerY = y) }
                    kvm.input.moveTo(x, y)
                }
                if (event.type == PointerEventType.Scroll && (absolute || grabbed())) {
                    val d = first.scrollDelta
                    notches.add(-d.x, -d.y, kvm.settings.value.scrollSpeed) { x, y -> kvm.input.scroll(x, y) }
                }
                val b = event.buttons
                val now = buildSet {
                    if (b.isPrimaryPressed) add(MouseButton.LEFT)
                    if (b.isSecondaryPressed) add(MouseButton.RIGHT)
                    if (b.isTertiaryPressed) add(MouseButton.MIDDLE)
                    if (b.isBackPressed) add(MouseButton.BACK)
                    if (b.isForwardPressed) add(MouseButton.FORWARD)
                }
                // Only what goes down now counts. A button that is still held from before belongs to something else.
                val pressed = if (event.type == PointerEventType.Press) now - held else emptySet()
                held = now
                if (!absolute && !grabbed()) {
                    if (pressed.isNotEmpty()) grab(Rectangle(-first.position.x.toInt(), -first.position.y.toInt(), size.width, size.height))
                } else {
                    (down - now).forEach { kvm.input.button(it, false) }
                    pressed.forEach { kvm.input.button(it, true) }
                    down = (down intersect now) + pressed
                }
                event.changes.forEach { it.consume() }
            }
        } finally {
            down.forEach { kvm.input.button(it, false) }
        }
    }
}

@Composable
fun ScreenArea(
    kvm: Kvm, view: MutableStateFlow<ViewState>, video: @Composable (Modifier) -> Unit, grabbed: Boolean = false, grab: (Rectangle) -> Unit = {},
    modifier: Modifier = Modifier, interactive: Boolean = true,
) {
    val media by kvm.media.collectAsState()
    val state by kvm.state.collectAsState()
    val settings by kvm.settings.collectAsState()
    val link by kvm.link.collectAsState()
    val v by view.collectAsState()
    val density = LocalDensity.current
    val focus = LocalFocusManager.current
    val absolute = state.hid?.mouse?.absolute != false
    val isGrabbed by androidx.compose.runtime.rememberUpdatedState(grabbed)
    val onGrab by androidx.compose.runtime.rememberUpdatedState(grab)

    val source = state.streamer?.streamer?.source?.resolution
    LaunchedEffect(media.width, media.height, source) {
        val w = media.width.takeIf { it > 0 } ?: source?.width ?: 0
        val h = media.height.takeIf { it > 0 } ?: source?.height ?: 0
        view.update { it.copy(viewport = it.viewport.withVideo(w.toFloat(), h.toFloat())) }
    }
    if (v.viewport.zoomed && interactive && absolute) LaunchedEffect(Unit) {
        // Zoomed in, resting near an edge moves the picture along
        while (true) {
            delay(16)
            view.update { s -> s.viewport.follow(s.pointerX, s.pointerY, 0.04f).let { next -> if (next == s.viewport) s else s.copy(viewport = next) } }
        }
    }

    Box(
        modifier.background(Color.Black).clipToBounds()
            .onSizeChanged { s -> view.update { it.copy(viewport = it.viewport.withView(s.width.toFloat(), s.height.toFloat())) } }
            .semantics { contentDescription = "Remote screen" }
            .then(
                if (!interactive) Modifier else Modifier
                    .pointerHoverIcon(
                        when {
                            grabbed -> Pointers.none
                            !absolute || !media.live -> Pointers.arrow
                            settings.pointer == PointerLook.DOT -> Pointers.dot
                            settings.pointer == PointerLook.HIDDEN -> Pointers.none
                            else -> Pointers.arrow
                        },
                        overrideDescendants = false,
                    )
                    .hostMouse(kvm, view, { isGrabbed }, { onGrab(it) }) { focus.clearFocus() },
            ),
    ) {
        val p = v.viewport
        if (p.width > 0) {
            // On whole pixels, or a picture shown at its own size would still be blurred
            val w = p.width.roundToInt()
            val h = p.height.roundToInt()
            Box(Modifier.align(Alignment.Center).offset { IntOffset((p.x + (p.width - p.viewW) / 2).roundToInt(), (p.y + (p.height - p.viewH) / 2).roundToInt()) }.requiredSize(with(density) { w.toDp() }, with(density) { h.toDp() })) {
                video(Modifier.fillMaxSize())
            }
        }
        Overlay(link, media.live, media.problem, state.streamer?.streamer?.source?.online, Modifier.align(Alignment.Center))
        if (p.zoomed && interactive) {
            Text(
                "%.1f×  Fit".format(p.scale),
                Modifier.align(Alignment.TopStart).padding(8.dp).clip(MaterialTheme.shapes.small).background(Color(0xCC181C21))
                    .clickable(onClickLabel = "Show the whole screen") { view.update { it.copy(viewport = it.viewport.reset()) } }.padding(horizontal = 12.dp, vertical = 6.dp),
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

@Composable
private fun Overlay(link: Link, live: Boolean, problem: String?, sourceOnline: Boolean?, modifier: Modifier) {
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

/** Drag over the picture to mark text for recognition. */
@Composable
fun OcrLayer(kvm: Kvm, view: MutableStateFlow<ViewState>, done: () -> Unit, modifier: Modifier = Modifier) {
    val v by view.collectAsState()
    val canRead = kvm.state.collectAsState().value.ocr?.enabled == true
    var box by remember { mutableStateOf<Rect?>(null) }
    OnEscape(done)
    KeysStayHere()
    Box(
        modifier.semantics { contentDescription = "Drag over the text to copy" }.pointerHoverIcon(PointerIcon(Cursor(Cursor.CROSSHAIR_CURSOR))).pointerInput(Unit) {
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
                drawRect(Ink.accent, r.topLeft, r.size, style = Stroke(1.5.dp.toPx()))
            }
        }
        Row(
            Modifier.align(Alignment.BottomCenter).padding(12.dp).clip(MaterialTheme.shapes.large).background(Ink.panel).padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            if (box == null) Text(if (canRead) "Drag over the text you want" else "Drag over the part you want", Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.bodySmall)
            Act("Cancel") { done() }
            if (box != null) Act("Copy picture") {
                val r = box!!
                val (l, t) = v.viewport.toVideo(r.left, r.top)
                val (rr, bb) = v.viewport.toVideo(r.right, r.bottom)
                kvm.copyPicture(l, t, rr, bb)
                done()
            }
            if (box != null && canRead) Act("Copy text", tone = Tone.MAIN) {
                val r = box!!
                val media = kvm.media.value
                val (l, t) = v.viewport.toVideo(r.left, r.top)
                val (rr, bb) = v.viewport.toVideo(r.right, r.bottom)
                val w = v.viewport.videoW
                val h = v.viewport.videoH
                if (media.width == 0 && w <= 16f) kvm.notice("There is no picture to read from")
                else kvm.recognize((l * w).toInt(), (t * h).toInt(), (rr * w).toInt(), (bb * h).toInt()) { text ->
                    if (text.isBlank()) kvm.notice("No text found there") else { copyText(text); kvm.notice("Copied: ${text.lines().first().take(60)}") }
                }
                done()
            }
        }
    }
}
