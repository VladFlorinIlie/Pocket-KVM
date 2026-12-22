package dev.pocketkvm.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Opacity
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.VerticalAlignBottom
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.clickable
import dev.pocketkvm.core.HidInput
import dev.pocketkvm.core.KeyboardLeds
import dev.pocketkvm.data.LandscapeKeyboard
import dev.pocketkvm.data.Settings
import kotlin.math.roundToInt

/** What the keyboard button opens in landscape. Tablets have room below the picture, phones don't. */
@Composable
fun Settings.keyboardInLandscape(): LandscapeKeyboard =
    landscapeKeyboard ?: if (LocalConfiguration.current.smallestScreenWidthDp >= 560) LandscapeKeyboard.BELOW else LandscapeKeyboard.SEE_THROUGH

private val steps = listOf(20, 40, 70, 100)

/**
 * A PC keyboard on top of the picture, so the picture keeps its size. Either across the bottom, or in a
 * frame that can be moved by its bar and resized by its corner.
 */
@Composable
fun OverlayKeyboard(
    input: HidInput, leds: KeyboardLeds, s: Settings, floating: Boolean, configure: ((Settings) -> Settings) -> Unit,
    phone: () -> Unit, close: () -> Unit, modifier: Modifier = Modifier,
) = BoxWithConstraints(modifier) {
    val areaW = constraints.maxWidth.toFloat()
    val areaH = constraints.maxHeight.toFloat()
    var size by remember { mutableFloatStateOf(s.keyboardSize) }
    var x by remember { mutableFloatStateOf(s.keyboardX) }
    var y by remember { mutableFloatStateOf(s.keyboardY) }
    var more by remember { mutableStateOf(false) }
    val width = if (floating) maxWidth * size else maxWidth
    val height = if (floating) minOf(width * 0.45f, maxHeight) else maxHeight * 0.66f
    val save by rememberUpdatedState { configure { it.copy(keyboardSize = size, keyboardX = x, keyboardY = y) } }
    // Position is kept as a share of the free space, so it fits any screen
    val freeW by rememberUpdatedState(areaW * (1 - width / maxWidth))
    val freeH by rememberUpdatedState(areaH * (1 - height / maxHeight))

    Column(
        (if (floating) Modifier.offset { IntOffset((freeW * x).roundToInt(), (freeH * y).roundToInt()) } else Modifier.align(Alignment.BottomCenter))
            .size(width, height)
            // Touches between two keys must not click on the computer
            .pointerInput(Unit) {}
            .padding(4.dp),
    ) {
        Row(Modifier.fillMaxWidth().height(36.dp), verticalAlignment = Alignment.CenterVertically) {
            if (floating) {
                Icon(
                    Icons.Filled.OpenInFull, "Resize keyboard",
                    Modifier.clip(MaterialTheme.shapes.small).background(Color.Black.copy(alpha = .45f)).size(44.dp, 32.dp).pointerInput(areaW) {
                        // The bar is at the top left, so pulling away from the keyboard makes it bigger
                        detectDragGestures(onDragEnd = { save() }) { c, d ->
                            c.consume()
                            size = (size - d.x / areaW).coerceIn(0.4f, 1f)
                        }
                    }.padding(7.dp),
                    tint = Ink.text,
                )
                Box(
                    Modifier.weight(1f).fillMaxHeight().semantics { contentDescription = "Move keyboard" }.pointerInput(Unit) {
                        detectDragGestures(onDragEnd = { save() }) { c, d ->
                            c.consume()
                            if (freeW > 0) x = (x + d.x / freeW).coerceIn(0f, 1f)
                            if (freeH > 0) y = (y + d.y / freeH).coerceIn(0f, 1f)
                        }
                    },
                    contentAlignment = Alignment.Center,
                ) { Box(Modifier.size(64.dp, 14.dp).clip(MaterialTheme.shapes.small).background(Color.Black.copy(alpha = .45f)).padding(horizontal = 10.dp, vertical = 5.dp).background(Ink.text)) }
                Tool(if (more) Icons.Filled.Keyboard else Icons.Filled.MoreHoriz, if (more) "Letters" else "F-keys and more") { more = !more }
            } else Spacer(Modifier.weight(1f))
            Tool(Icons.Filled.Opacity, "See-through: ${s.keyboardOpacity}%") {
                configure { it.copy(keyboardOpacity = steps.firstOrNull { n -> n > it.keyboardOpacity } ?: steps.first()) }
            }
            if (floating) Tool(Icons.Filled.VerticalAlignBottom, "Keyboard across the bottom") { configure { it.copy(landscapeKeyboard = LandscapeKeyboard.SEE_THROUGH) } }
            else Tool(Icons.Filled.PictureInPictureAlt, "Floating keyboard") { configure { it.copy(landscapeKeyboard = LandscapeKeyboard.FLOATING) } }
            Tool(Icons.Filled.TextFields, "Phone keyboard", phone)
            Tool(Icons.Filled.Close, "Close keyboard", close)
        }
        CompositionLocalProvider(LocalKeyOpacity provides s.keyboardOpacity / 100f) {
            val m = Modifier.fillMaxSize().padding(top = 4.dp)
            if (floating) SmallKeys(input, leds, s.haptics, more, m) else CompactKeys(input, leds, s.haptics, m)
        }
    }
}

@Composable
private fun Tool(icon: ImageVector, name: String, onClick: () -> Unit) = Box(Modifier.width(48.dp).fillMaxHeight().padding(horizontal = 2.dp, vertical = 2.dp)) {
    Icon(
        icon, name,
        Modifier.fillMaxSize().clip(MaterialTheme.shapes.small).background(Color.Black.copy(alpha = .45f)).clickable(role = Role.Button, onClick = onClick).padding(6.dp),
        tint = Ink.text,
    )
}
