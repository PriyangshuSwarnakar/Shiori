package app.shiori.ui

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.shiori.data.*
import app.shiori.res.Res
import app.shiori.res.cabin
import app.shiori.res.poppins
import app.shiori.res.rokkitt
import org.jetbrains.compose.resources.Font
import org.jetbrains.compose.resources.FontResource

val LocalSettings = compositionLocalOf { Settings() }

/** The phone's own accent colour, on Android 12 and newer. */
@Composable
expect fun wallpaperAccent(): Color?

/** Reads a font the user supplied. */
expect fun fontFromFile(path: String, weight: FontWeight): Font

/** Throws when [path] is not a font this device can draw. */
expect fun checkFont(path: String)

/** Lets the user choose a file and reads it. The bytes are empty when that fails. */
@Composable
expect fun rememberFilePicker(onPicked: (name: String, bytes: ByteArray) -> Unit): () -> Unit

/** Lets the user choose where to save [content], which is asked for only once a place is chosen. */
@Composable
expect fun rememberFileSaver(content: suspend () -> ByteArray, onDone: (Boolean) -> Unit): (name: String) -> Unit

/** Asks the display for its highest refresh rate while the app is on screen. */
@Composable
expect fun FullRefreshRate(enabled: Boolean)

fun Accent.color(): Color = when (this) {
    Accent.Lantern, Accent.Wallpaper -> Color(0xFFFFB077)
    Accent.Sakura -> Color(0xFFFFB1C8)
    Accent.Matcha -> Color(0xFFB4D88B)
    Accent.Sky -> Color(0xFF9CCBFF)
    Accent.Wisteria -> Color(0xFFCDBDFF)
    Accent.Moon -> Color(0xFFE3E2E6)
}

private fun scheme(accent: Color, black: Boolean): ColorScheme {
    val back = if (black) Color.Black else Color(0xFF0A0D14)
    // On black, a blend would leave the panels too dark to tell apart, so these greys are fixed.
    fun raised(amount: Float, onBlack: Long) = if (black) Color(onBlack) else lerp(back, Color(0xFF39435A), amount)
    return darkColorScheme(
        primary = accent, onPrimary = lerp(accent, Color.Black, 0.78f),
        primaryContainer = lerp(accent, Color.Black, 0.62f), onPrimaryContainer = lerp(accent, Color.White, 0.55f),
        secondary = lerp(accent, Color(0xFFA9C7E8), 0.6f), onSecondary = Color(0xFF10212F),
        secondaryContainer = lerp(accent, back, 0.7f), onSecondaryContainer = lerp(accent, Color.White, 0.6f),
        background = back, onBackground = Color(0xFFE9ECF3), surface = back, onSurface = Color(0xFFE9ECF3),
        surfaceVariant = raised(0.55f, 0xFF38383B), onSurfaceVariant = Color(0xFFB4BBCB),
        surfaceContainerLowest = back, surfaceContainerLow = raised(0.14f, 0xFF131314), surfaceContainer = raised(0.24f, 0xFF1B1B1D),
        surfaceContainerHigh = raised(0.38f, 0xFF29292B), surfaceContainerHighest = raised(0.55f, 0xFF38383B),
        outline = Color(0xFF7E8699), outlineVariant = Color(0xFF353C4C),
    )
}

@Composable
private fun family(slot: FontSlot, custom: CustomFont?, bundled: FontResource, vararg weights: Int): FontFamily {
    if (custom != null) return remember(custom) { FontFamily(fontFromFile(custom.path, FontWeight.Normal)) }
    return FontFamily(
        weights.map { w ->
            Font(bundled, FontWeight(w), variationSettings = if (slot == FontSlot.Bold) FontVariation.Settings() else FontVariation.Settings(FontVariation.weight(w)))
        },
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ShioriTheme(settings: Settings, content: @Composable () -> Unit) {
    val accent = (if (settings.accent == Accent.Wallpaper) wallpaperAccent() else null) ?: settings.accent.color()
    val colors = remember(accent, settings.black) { scheme(accent, settings.black) }
    val bold = family(FontSlot.Bold, settings.fonts[FontSlot.Bold], Res.font.poppins, 600)
    val text = family(FontSlot.Text, settings.fonts[FontSlot.Text], Res.font.cabin, 400, 500)
    val reading = family(FontSlot.Reading, settings.fonts[FontSlot.Reading], Res.font.rokkitt, 400, 500)
    val scale = settings.textScale

    fun style(family: FontFamily, size: Float, line: Float, weight: Int, spacing: Float = 0f) = TextStyle(
        fontFamily = family, fontWeight = FontWeight(weight), fontSize = (size * scale).sp, lineHeight = (line * scale).sp,
        letterSpacing = spacing.em,
    )
    fun head(size: Float, line: Float) = style(bold, size, line, 600, -0.02f)
    val typography = Typography(
        displaySmall = head(33f, 40f), headlineLarge = head(29f, 35f), headlineMedium = head(25f, 31f),
        headlineSmall = head(22f, 28f), titleLarge = head(18f, 25f), titleMedium = head(15f, 21f), titleSmall = head(13f, 18f),
        bodyLarge = style(reading, 17.5f, 25f, 400), bodyMedium = style(text, 15f, 21f, 400), bodySmall = style(reading, 14f, 18f, 400),
        labelLarge = style(text, 15f, 20f, 500), labelMedium = style(text, 13f, 17f, 500), labelSmall = style(text, 12f, 15f, 500),
    )
    CompositionLocalProvider(LocalSettings provides settings) {
        MaterialTheme(
            colorScheme = colors, typography = typography, content = content,
            motionScheme = if (settings.motion == MotionLevel.Fluid) MotionScheme.expressive() else MotionScheme.standard(),
        )
    }
}
