package dev.pocketkvm.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Always dark: the remote screen is the brightest thing here and the controls should recede around
 * it. Green, amber and red only ever mean a state, never decoration.
 */
object Ink {
    val ground = Color(0xFF101316)
    val panel = Color(0xFF181C21)
    val raised = Color(0xFF232930)
    val pressed = Color(0xFF313A44)
    val line = Color(0xFF333C46)
    val text = Color(0xFFE6EBF0)
    val soft = Color(0xFF9DA9B5)
    val accent = Color(0xFF8EC1F0)
    val onAccent = Color(0xFF08243C)
    val accentSoft = Color(0xFF22394F)
    val on = Color(0xFF63CE90)
    val warn = Color(0xFFEBBB55)
    val bad = Color(0xFFF58177)
}

private val scheme = darkColorScheme(
    primary = Ink.accent, onPrimary = Ink.onAccent, primaryContainer = Ink.accentSoft, onPrimaryContainer = Ink.accent,
    secondary = Ink.accent, onSecondary = Ink.onAccent, secondaryContainer = Ink.accentSoft, onSecondaryContainer = Ink.text,
    tertiary = Ink.on, background = Ink.ground, onBackground = Ink.text, surface = Ink.ground, onSurface = Ink.text,
    surfaceVariant = Ink.raised, onSurfaceVariant = Ink.soft, surfaceContainerLowest = Ink.ground, surfaceContainerLow = Ink.panel,
    surfaceContainer = Ink.panel, surfaceContainerHigh = Ink.raised, surfaceContainerHighest = Ink.raised,
    outline = Ink.line, outlineVariant = Ink.line, error = Ink.bad, onError = Color(0xFF3A0905), errorContainer = Color(0xFF4A1E1A),
    onErrorContainer = Color(0xFFFFDAD5), inverseSurface = Ink.text, inverseOnSurface = Ink.ground, inversePrimary = Color(0xFF1D5E93),
)

private val base = TextStyle(letterSpacing = 0.sp)
private val type = Typography(
    headlineSmall = base.copy(fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Medium),
    titleLarge = base.copy(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.Medium),
    titleMedium = base.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
    titleSmall = base.copy(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium),
    bodyLarge = base.copy(fontSize = 14.sp, lineHeight = 20.sp),
    bodyMedium = base.copy(fontSize = 13.sp, lineHeight = 18.sp),
    bodySmall = base.copy(fontSize = 12.sp, lineHeight = 17.sp),
    labelLarge = base.copy(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium),
    labelMedium = base.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
    labelSmall = base.copy(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium),
)

/** [size] is in percent and makes everything but the remote picture bigger or smaller. */
@Composable
fun PocketTheme(size: Int = 100, content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = scheme, typography = type,
    shapes = Shapes(
        extraSmall = RoundedCornerShape(6.dp), small = RoundedCornerShape(8.dp), medium = RoundedCornerShape(10.dp),
        large = RoundedCornerShape(14.dp), extraLarge = RoundedCornerShape(20.dp),
    ),
    content = {
        val d = LocalDensity.current
        // A mouse hits smaller things than a finger does, and more of them fit
        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified, LocalDensity provides Density(d.density * size / 100, d.fontScale), content = content)
    },
)
