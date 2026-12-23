package dev.pocketkvm.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.pocketkvm.system.Clip
import kotlin.math.roundToInt

/** Whether keys are meant for the app itself right now, and not for the remote computer. */
object TextFocus {
    /** A text field or the terminal has the keyboard. */
    var active by mutableStateOf(false)
    /** Open questions and menus. */
    var popups by mutableIntStateOf(0)
    val keysStayHere: Boolean get() = active || popups > 0
}

/** While this is shown, the keyboard belongs to the app. */
@Composable
fun KeysStayHere() = DisposableEffect(Unit) { TextFocus.popups++; onDispose { TextFocus.popups-- } }

@Composable
fun Dot(color: Color, modifier: Modifier = Modifier, label: String? = null) {
    val c by animateColorAsState(color, label = "dot")
    Box(modifier.size(8.dp).clip(CircleShape).background(c).then(if (label != null) Modifier.semantics { contentDescription = label } else Modifier))
}

@Composable
fun Group(title: String? = null, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth()) {
        if (title != null) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = Ink.soft, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 4.dp))
        }
        content()
    }
}

@Composable
fun Divide() = HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = Ink.line)

@Composable
fun Note(text: String, modifier: Modifier = Modifier, color: Color = Ink.soft) =
    Text(text, style = MaterialTheme.typography.bodySmall, color = color, modifier = modifier.padding(horizontal = 16.dp, vertical = 6.dp))

@Composable
fun SwitchRow(title: String, on: Boolean, enabled: Boolean = true, detail: String? = null, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(value = on, enabled = enabled, role = Role.Switch, onValueChange = onChange).heightIn(min = 40.dp).padding(horizontal = 16.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = if (enabled) Ink.text else Ink.soft)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = Ink.soft)
        }
        Switch(on, null, Modifier.scale(.8f), enabled = enabled)
    }
}

/** Reports the value when the mouse button is let go, because each change restarts the stream or hits the server. */
@Composable
fun SliderRow(
    title: String, value: Int, range: IntRange, step: Int = 1, enabled: Boolean = true, format: (Int) -> String = { "$it" }, onChange: (Int) -> Unit,
) {
    var drag by remember { mutableStateOf<Float?>(null) }
    val shown = drag?.roundToInt() ?: value
    fun snap(v: Float) = (((v - range.first) / step).roundToInt() * step + range.first).coerceIn(range)
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = if (enabled) Ink.text else Ink.soft)
            Text(format(shown), style = MaterialTheme.typography.bodyMedium, color = Ink.soft)
        }
        Slider(
            value = (drag ?: value.toFloat()).coerceIn(range.first.toFloat(), range.last.toFloat().coerceAtLeast(range.first + 1f)),
            onValueChange = { drag = snap(it).toFloat() },
            onValueChangeFinished = { drag?.let { onChange(it.roundToInt()) }; drag = null },
            valueRange = range.first.toFloat()..range.last.toFloat().coerceAtLeast(range.first + 1f),
            enabled = enabled,
            modifier = Modifier.semantics { contentDescription = title; stateDescription = format(shown) },
        )
    }
}

@Composable
fun <T> ChoiceRow(title: String?, options: List<Pair<T, String>>, selected: T?, enabled: Boolean = true, onSelect: (T) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        if (title != null) Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(bottom = 6.dp))
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            options.forEachIndexed { i, (v, label) ->
                SegmentedButton(
                    selected = v == selected, onClick = { onSelect(v) }, enabled = enabled, icon = {},
                    shape = SegmentedButtonDefaults.itemShape(i, options.size, MaterialTheme.shapes.medium),
                    colors = SegmentedButtonDefaults.colors(
                        activeContainerColor = Ink.accentSoft, activeContentColor = Ink.accent,
                        inactiveContainerColor = Color.Transparent, inactiveContentColor = Ink.soft,
                    ),
                ) { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge) }
            }
        }
    }
}

@Composable
fun <T> PickRow(title: String, options: List<Pair<T, String>>, selected: T?, enabled: Boolean = true, below: Boolean = false, onSelect: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clickable(enabled, onClickLabel = "Change") { open = true }.heightIn(min = 40.dp).padding(horizontal = 16.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Long values, such as the names of devices, get a line of their own
        if (below) Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(options.firstOrNull { it.first == selected }?.second ?: "None", style = MaterialTheme.typography.bodySmall, color = Ink.soft, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        else Text(title, Modifier.weight(1.4f), style = MaterialTheme.typography.bodyLarge)
        if (!below) Text(
            options.firstOrNull { it.first == selected }?.second ?: "None", Modifier.weight(1f).padding(start = 12.dp), textAlign = androidx.compose.ui.text.style.TextAlign.End,
            style = MaterialTheme.typography.bodyMedium, color = Ink.soft, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Box {
            Icon(Icons.Filled.ArrowDropDown, null, tint = Ink.soft)
            if (open) KeysStayHere()
            DropdownMenu(open, { open = false }) {
                options.forEach { (v, label) ->
                    DropdownMenuItem(
                        text = { Text(label, color = if (v == selected) Ink.accent else Ink.text) },
                        onClick = { open = false; onSelect(v) },
                    )
                }
            }
        }
    }
}

@Composable
fun Buttons(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) =
    Row(modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), content = content)

enum class Tone { MAIN, PLAIN, DANGER }

@Composable
fun Act(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null, tone: Tone = Tone.PLAIN, enabled: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick, modifier.heightIn(min = 34.dp), enabled = enabled, shape = MaterialTheme.shapes.medium,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
        colors = when (tone) {
            Tone.MAIN -> ButtonDefaults.buttonColors(disabledContainerColor = Ink.raised)
            Tone.PLAIN -> ButtonDefaults.buttonColors(Ink.raised, Ink.text, disabledContainerColor = Ink.panel)
            Tone.DANGER -> ButtonDefaults.buttonColors(MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer, disabledContainerColor = Ink.panel)
        },
    ) {
        if (icon != null) Icon(icon, null, Modifier.padding(end = if (text.isEmpty()) 0.dp else 8.dp).size(16.dp))
        Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
    }
}

/** With [enter], the Enter key says yes. Not for what is hard to undo. [other] is a second way to say yes. */
data class Question(
    val title: String, val text: String, val confirm: String, val danger: Boolean = false, val enter: Boolean = false,
    val other: Pair<String, () -> Unit>? = null, val action: () -> Unit,
)

@Composable
fun Ask(q: Question?, close: () -> Unit) {
    if (q == null) return
    KeysStayHere()
    val yes = remember(q) { FocusRequester() }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(q.title) },
        text = { Text(q.text, style = MaterialTheme.typography.bodyMedium) },
        confirmButton = {
            if (q.enter) LaunchedEffect(q) { yes.requestFocus() }
            TextButton({ close(); q.action() }, Modifier.focusRequester(yes), colors = ButtonDefaults.textButtonColors(contentColor = if (q.danger) Ink.bad else Ink.accent)) { Text(q.confirm) }
        },
        dismissButton = {
            TextButton(close) { Text("Cancel") }
            q.other?.let { (name, run) -> TextButton({ close(); run() }) { Text(name) } }
        },
        containerColor = Ink.raised,
    )
}

@Composable
fun Field(
    value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier, single: Boolean = true, placeholder: String? = null,
    transform: VisualTransformation = VisualTransformation.None, options: KeyboardOptions = KeyboardOptions.Default, style: TextStyle? = null,
    supporting: String? = null, error: Boolean = false, onEnter: (() -> Unit)? = null, focused: Boolean = false, trailing: (@Composable () -> Unit)? = null,
) {
    DisposableEffect(Unit) { onDispose { TextFocus.active = false } }
    val focus = remember { FocusRequester() }
    if (focused) LaunchedEffect(Unit) { focus.requestFocus() }
    OutlinedTextField(
        value, onChange,
        modifier.fillMaxWidth().focusRequester(focus).onFocusChanged { TextFocus.active = it.isFocused }.onPreviewKeyEvent {
            val enter = onEnter != null && (it.key == Key.Enter || it.key == Key.NumPadEnter)
            if (enter && it.type == KeyEventType.KeyDown) onEnter()
            enter
        },
        label = { Text(label) }, singleLine = single, visualTransformation = transform, keyboardOptions = options,
        textStyle = style ?: MaterialTheme.typography.bodyLarge, placeholder = placeholder?.let { { Text(it) } },
        supportingText = supporting?.let { { Text(it) } }, isError = error, trailingIcon = trailing, minLines = if (single) 1 else 3,
        shape = MaterialTheme.shapes.medium,
    )
}

/** Level meter for sound and microphone. */
@Composable
fun Level(value: Float, modifier: Modifier = Modifier, label: String) {
    // Loudness is perceived roughly on a square-root scale
    val part = kotlin.math.sqrt(value.coerceIn(0f, 1f))
    Box(modifier.heightIn(min = 4.dp).clip(CircleShape).background(Ink.raised).semantics { contentDescription = label }) {
        Box(Modifier.fillMaxWidth(part).heightIn(min = 4.dp).clip(CircleShape).background(if (part > 0.93f) Ink.warn else Ink.on))
    }
}

fun size(bytes: Long): String {
    val units = listOf("B", "KB", "MB", "GB", "TB")
    var v = bytes.toDouble()
    var i = 0
    while (v >= 1024 && i < units.lastIndex) { v /= 1024; i++ }
    return if (i == 0) "$bytes B" else "%.${if (v < 10) 1 else 0}f %s".format(v, units[i])
}

fun copyText(text: String) = Clip.set(text)
