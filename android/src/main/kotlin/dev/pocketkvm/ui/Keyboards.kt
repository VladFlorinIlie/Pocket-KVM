package dev.pocketkvm.ui

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.pocketkvm.core.HidInput
import dev.pocketkvm.core.KeyboardLeds
import dev.pocketkvm.core.Keys
import dev.pocketkvm.core.Latch
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt

/** Set for keys that lie over the picture: how dark they are, from 0 to 1. */
val LocalKeyOpacity = compositionLocalOf<Float?> { null }

/** A label that is too big for its key gets smaller instead of being cut off. */
private fun Modifier.shrinkToFit() = layout { label, room ->
    val p = label.measure(Constraints())
    val scale = minOf(1f, (room.maxWidth - 2.dp.toPx()) / p.width.coerceAtLeast(1), room.maxHeight / p.height.coerceAtLeast(1).toFloat()).coerceAtLeast(.1f)
    val w = (p.width * scale).roundToInt()
    val h = (p.height * scale).roundToInt()
    layout(w, h) { p.placeWithLayer((w - p.width) / 2, (h - p.height) / 2) { scaleX = scale; scaleY = scale } }
}

/** One key. Goes down and up with the finger; modifiers stick instead: tap for one key, hold to lock. */
@Composable
fun KeyCap(
    code: String, label: String, input: HidInput, haptics: Boolean, modifier: Modifier = Modifier, shifted: String? = null,
    lamp: Boolean? = null, small: Boolean = false, scrolls: Boolean = false,
) {
    val latches by input.latches.collectAsStateWithLifecycle()
    val latch = latches[code]
    var pressed by remember { mutableStateOf(false) }
    val view = LocalView.current
    val buzz by rememberUpdatedState(haptics)
    val sticky = code in Keys.modifiers
    fun tick(kind: Int = HapticFeedbackConstants.KEYBOARD_TAP) { if (buzz) view.performHapticFeedback(kind) }

    val opacity = LocalKeyOpacity.current
    val overlay = opacity != null
    val back = when {
        latch != null -> Ink.accent
        pressed -> Ink.pressed
        opacity != null -> Color.Black.copy(alpha = opacity)
        else -> Ink.raised
    }
    // Any colour can be behind a see-through key: a light edge shows it on dark, a dark halo keeps the letter readable on light
    val halo = LocalTextStyle.current.copy(shadow = if (overlay && latch == null) Shadow(Color.Black, blurRadius = 7f) else null)
    Box(
        modifier
            .clip(MaterialTheme.shapes.extraSmall).background(back)
            .then(if (overlay) Modifier.border(1.dp, Color.White.copy(alpha = .28f), MaterialTheme.shapes.extraSmall) else Modifier)
            .semantics {
                role = Role.Button
                contentDescription = Keys.label(code)
                if (latch != null) stateDescription = if (latch == Latch.LOCKED) "Locked" else "Held for one key"
                onClick { if (sticky) input.latch(code) else input.tap(code); true }
            }
            .pointerInput(code) {
                awaitEachGesture {
                    awaitFirstDown().consume()
                    pressed = true
                    tick()
                    // Not cancelled by a scroll and not held: a tap. A key in a scrolling row must wait to find out.
                    var held = false
                    val up = if (!sticky && !scrolls) null else try {
                        withTimeout(if (sticky) 400 else 300) { waitForUpOrCancellation() }
                    } catch (_: PointerEventTimeoutCancellationException) {
                        held = true
                        null
                    }
                    when {
                        sticky -> if (up != null || held) {
                            input.latch(code, lock = held)
                            if (held) {
                                tick(HapticFeedbackConstants.LONG_PRESS)
                                waitForUpOrCancellation()
                            }
                        }
                        up != null -> input.tap(code)
                        held || !scrolls -> {
                            input.key(code, true)
                            try { waitForUpOrCancellation() } finally { input.key(code, false) }
                        }
                    }
                    pressed = false
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val ink = if (latch != null) Ink.onAccent else Ink.text
        // Keys over the picture are lower, so both characters go side by side
        val sideBySide = overlay && shifted != null
        if (sideBySide) Row(Modifier.shrinkToFit(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, color = ink, fontSize = 16.sp, maxLines = 1, softWrap = false, style = halo)
            Text(shifted, color = ink.copy(alpha = .75f), fontSize = 11.sp, maxLines = 1, softWrap = false, style = halo)
        } else Column(Modifier.shrinkToFit(), horizontalAlignment = Alignment.CenterHorizontally) {
            if (shifted != null) Text(shifted, fontSize = 11.sp, lineHeight = 12.sp, color = if (latch != null) ink else Ink.soft, style = halo)
            Text(
                label, color = ink, textAlign = TextAlign.Center, maxLines = 1, softWrap = false,
                fontSize = if (small || label.length > 2) 12.sp else 16.sp, lineHeight = if (small || label.length > 2) 15.sp else 19.sp, style = halo,
            )
        }
        if (latch == Latch.LOCKED) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp).size(width = 14.dp, height = 2.dp).background(Ink.onAccent))
        if (lamp != null) Box(Modifier.align(Alignment.TopEnd).padding(5.dp).size(5.dp).clip(CircleShape).background(if (lamp) Ink.on else Ink.line))
    }
}

private val stripKeys = listOf(
    "Escape", "Tab", "ControlLeft", "AltLeft", "ShiftLeft", "MetaLeft", "ArrowLeft", "ArrowDown", "ArrowUp", "ArrowRight",
    "Delete", "Home", "End", "PageUp", "PageDown", "Insert",
) + (1..12).map { "F$it" } + listOf("PrintScreen", "ContextMenu", "AltRight")

/** The keys phone keyboards don't have, in one scrolling row above them. */
@Composable
fun KeyStrip(input: HidInput, haptics: Boolean, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().background(Ink.panel).horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        stripKeys.forEach { KeyCap(it, Keys.label(it), input, haptics, Modifier.widthIn(min = 46.dp).height(42.dp), small = true, scrolls = true) }
    }
}

private data class K(val code: String, val label: String, val w: Float = 1f, val shifted: String? = null)

private fun letters(s: String) = s.map { K("Key$it", "$it") }

private val functionRow = listOf(K("Escape", "Esc", 1.3f)) + (1..12).map { K("F$it", "F$it") }
private val main: List<List<K>> = listOf(
    listOf(K("Backquote", "`", shifted = "~")) + "1234567890".mapIndexed { i, c -> K("Digit$c", "$c", shifted = "${"!@#$%^&*()"[i]}") } +
        listOf(K("Minus", "-", shifted = "_"), K("Equal", "=", shifted = "+"), K("Backspace", "⌫", 1.8f)),
    listOf(K("Tab", "Tab", 1.4f)) + letters("QWERTYUIOP") + listOf(K("BracketLeft", "[", shifted = "{"), K("BracketRight", "]", shifted = "}"), K("Backslash", "\\", 1.4f, "|")),
    listOf(K("CapsLock", "Caps", 1.7f)) + letters("ASDFGHJKL") + listOf(K("Semicolon", ";", shifted = ":"), K("Quote", "'", shifted = "\""), K("Enter", "Enter", 2.1f)),
    listOf(K("ShiftLeft", "Shift", 2.2f)) + letters("ZXCVBNM") + listOf(K("Comma", ",", shifted = "<"), K("Period", ".", shifted = ">"), K("Slash", "/", shifted = "?"), K("ShiftRight", "Shift", 2.6f)),
    listOf(
        K("ControlLeft", "Ctrl", 1.5f), K("MetaLeft", "Win", 1.3f), K("AltLeft", "Alt", 1.3f), K("Space", "", 5.8f),
        K("AltRight", "AltGr", 1.4f), K("MetaRight", "Win", 1.2f), K("ContextMenu", "Menu", 1.3f), K("ControlRight", "Ctrl", 1f),
    ),
)
private val navigation: List<List<K?>> = listOf(
    listOf(K("PrintScreen", "PrtSc"), K("ScrollLock", "ScrLk"), K("Pause", "Pause")),
    listOf(K("Insert", "Ins"), K("Home", "Home"), K("PageUp", "PgUp")),
    listOf(K("Delete", "Del"), K("End", "End"), K("PageDown", "PgDn")),
    listOf(null, null, null),
    listOf(null, K("ArrowUp", "↑"), null),
    listOf(K("ArrowLeft", "←"), K("ArrowDown", "↓"), K("ArrowRight", "→")),
)
private val numpad: List<List<K>> = listOf(
    listOf(K("Power", "Power", 2f), K("IntlBackslash", "<>", 2f)),
    listOf(K("NumLock", "Num"), K("NumpadDivide", "/"), K("NumpadMultiply", "*"), K("NumpadSubtract", "-")),
    listOf(K("Numpad7", "7"), K("Numpad8", "8"), K("Numpad9", "9"), K("NumpadAdd", "+")),
    listOf(K("Numpad4", "4"), K("Numpad5", "5"), K("Numpad6", "6"), K("NumpadEnter", "Ent")),
    listOf(K("Numpad1", "1"), K("Numpad2", "2"), K("Numpad3", "3"), K("IntlYen", "¥")),
    listOf(K("Numpad0", "0", 2f), K("NumpadDecimal", "."), K("IntlRo", "ろ")),
)
private val japanese = listOf(K("KanaMode", "Kana"), K("NonConvert", "NoConv"), K("Convert", "Conv"))

@Composable
private fun Rows(rows: List<List<K?>>, input: HidInput, leds: KeyboardLeds, haptics: Boolean, rowHeight: Dp?, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        rows.forEach { row ->
            Row((if (rowHeight != null) Modifier.height(rowHeight) else Modifier.weight(1f)).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                row.forEach { k ->
                    if (k == null) Spacer(Modifier.weight(1f))
                    else KeyCap(
                        k.code, k.label, input, haptics, Modifier.weight(k.w).fillMaxHeight(), k.shifted,
                        lamp = when (k.code) { "CapsLock" -> leds.caps; "NumLock" -> leds.num; "ScrollLock" -> leds.scroll; else -> null },
                        small = k.label.length > 1 && k.w <= 1.5f,
                    )
                }
            }
        }
    }
}

/** Everything but the number pad, for laying over the picture. */
@Composable
fun CompactKeys(input: HidInput, leds: KeyboardLeds, haptics: Boolean, modifier: Modifier = Modifier) = Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    Rows(listOf(functionRow) + main, input, leds, haptics, null, Modifier.weight(15f).fillMaxHeight())
    Rows(navigation, input, leds, haptics, null, Modifier.weight(3.4f).fillMaxHeight())
}

private val smallBottom = listOf(
    K("ControlLeft", "Ctrl", 1.4f), K("MetaLeft", "Win", 1.2f), K("AltLeft", "Alt", 1.2f), K("Space", "", 4.6f), K("AltRight", "AltGr", 1.4f),
    K("ArrowLeft", "←"), K("ArrowDown", "↓"), K("ArrowUp", "↑"), K("ArrowRight", "→"),
)
private val smallMain = listOf(listOf(K("Escape", "Esc", 1.2f)) + main[0].dropLast(1) + K("Backspace", "⌫", 1.4f)) + main.subList(1, 4) + listOf(smallBottom)
private val smallMore = listOf(
    (1..6).map { K("F$it", "F$it") } + K("PrintScreen", "PrtSc") + K("ScrollLock", "ScrLk"),
    (7..12).map { K("F$it", "F$it") } + K("Pause", "Pause") + K("NumLock", "Num"),
    listOf(K("Insert", "Ins"), K("Home", "Home"), K("PageUp", "PgUp"), K("ContextMenu", "Menu"), K("MetaRight", "Right Win"), K("Power", "Power")),
    listOf(K("Delete", "Del"), K("End", "End"), K("PageDown", "PgDn"), K("ShiftRight", "Right Shift"), K("ControlRight", "Right Ctrl"), K("IntlBackslash", "<>")),
    smallBottom,
)

/** Fewer keys at a time, so they stay big enough in a small frame. */
@Composable
fun SmallKeys(input: HidInput, leds: KeyboardLeds, haptics: Boolean, more: Boolean, modifier: Modifier = Modifier) =
    Rows(if (more) smallMore else smallMain, input, leds, haptics, null, modifier)

/** The whole PC keyboard. Wide screens show it at once; narrow ones switch between its two halves. */
@Composable
fun PcKeyboard(input: HidInput, leds: KeyboardLeds, haptics: Boolean, wide: Boolean, modifier: Modifier = Modifier) {
    val full = listOf(functionRow) + main
    if (wide) {
        Row(modifier.background(Ink.panel).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Rows(full, input, leds, haptics, null, Modifier.weight(15f).fillMaxHeight())
            Rows(navigation, input, leds, haptics, null, Modifier.weight(3.6f).fillMaxHeight())
            Rows(numpad, input, leds, haptics, null, Modifier.weight(4.6f).fillMaxHeight())
        }
        return
    }
    var second by remember { mutableStateOf(false) }
    Column(modifier.background(Ink.panel)) {
        ChoiceRow(null, listOf(false to "Main keys", true to "Navigation and numbers"), second) { second = it }
        if (!second) {
            Rows(full, input, leds, haptics, null, Modifier.fillMaxSize().padding(4.dp))
        } else {
            Column(Modifier.fillMaxSize().padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Rows(navigation, input, leds, haptics, null, Modifier.weight(3f).fillMaxHeight())
                    Rows(numpad, input, leds, haptics, null, Modifier.weight(4f).fillMaxHeight())
                }
                Rows(listOf(japanese), input, leds, haptics, 40.dp, Modifier.fillMaxWidth())
            }
        }
    }
}
