package app.shiori.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazePerformanceMode
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect
import dev.chrisbanes.haze.blur.hazeBlur

/** What the nearest glass surface looks through. Whoever draws the backdrop provides it. */
val LocalBackdrop = compositionLocalOf<HazeState?> { null }

private val Ink = Color(0xFF141416)
private val Edge = Brush.verticalGradient(
    0f to Color.White.copy(alpha = 0.26f), 0.5f to Color.White.copy(alpha = 0.06f), 1f to Color.White.copy(alpha = 0.16f),
)

/**
 * Frosted glass that blurs what moves behind it. Each use costs a blur on every frame, so this is for
 * the few floating bars and buttons. [dense] suits surfaces over sharp, busy content.
 */
@Composable
fun Modifier.glass(shape: Shape, dense: Boolean = false): Modifier {
    val state = LocalBackdrop.current ?: error("glass() needs a LocalBackdrop")
    val level = LocalSettings.current.glass
    if (level < 0.05f) return clip(shape).background(Ink.copy(alpha = 0.95f)).border(1.dp, Edge, shape)
    val style = remember(level, dense) {
        HazeBlurStyle {
            backgroundColor(Ink)
            blurRadius(28.dp * level)
            noiseFactor(0.04f)
            colorEffects(
                listOf(
                    HazeColorEffect.tint(Ink.copy(alpha = if (dense) 0.62f else 0.38f)),
                    HazeColorEffect.tint(Color.White.copy(alpha = 0.05f)),
                ),
            )
            // Android 11 and older cannot blur; a denser tint keeps text readable there.
            fallbackColorEffect(HazeColorEffect.tint(Ink.copy(alpha = 0.9f)))
        }
    }
    return clip(shape).hazeBlur(HazeInput.Sources(state), style, HazePerformanceMode.Performance).border(1.dp, Edge, shape)
}

/** Looks the same over a backdrop that is already blurred, and costs nothing. */
fun Modifier.stillGlass(shape: Shape): Modifier =
    clip(shape).background(Ink.copy(alpha = 0.36f)).background(Color.White.copy(alpha = 0.06f)).border(1.dp, Edge, shape)
