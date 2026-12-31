package app.shiori.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.shiori.data.MotionLevel
import kotlin.math.abs
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/*
 * Movement here behaves like something with weight: springs instead of fixed durations, so a motion
 * that is interrupted carries on from its current speed. Springs are evaluated once per display
 * frame, which makes them exactly as smooth as the screen's refresh rate.
 */

/** A spring for the chosen motion level. Lower [bounce] swings more, higher [speed] arrives sooner. */
fun <T> MotionLevel.spring(bounce: Float = 0.7f, speed: Float = 380f, threshold: T? = null): FiniteAnimationSpec<T> = when (this) {
    MotionLevel.Fluid -> androidx.compose.animation.core.spring(bounce, speed, threshold)
    MotionLevel.Calm -> androidx.compose.animation.core.spring(1f, speed * 1.4f, threshold)
    MotionLevel.Off -> snap()
}

/** Shrinks a little under the finger, evenly in both directions, and springs back. [glow] lights it up while held. */
@Composable
fun Modifier.fluidClick(
    shape: Shape, label: String? = null, role: Role = Role.Button, enabled: Boolean = true, depth: Float = 0.06f, glow: Boolean = true, onClick: () -> Unit,
): Modifier {
    val source = remember { MutableInteractionSource() }
    return squeeze(source, shape, depth, glow).clickable(source, null, enabled, label, role, onClick)
}

@Composable
private fun Modifier.squeeze(source: MutableInteractionSource, shape: Shape?, depth: Float, glow: Boolean): Modifier {
    val motion = LocalSettings.current.motion
    val press = remember { Animatable(0f) }
    // Apart from the press, because a light that follows a bouncing spring flickers.
    val light = remember { Animatable(0f) }
    LaunchedEffect(source, motion) {
        source.interactions.collectLatest { event ->
            kotlinx.coroutines.coroutineScope {
                if (event is PressInteraction.Press) {
                    launch { light.animateTo(1f, tween(90)) }
                    press.animateTo(1f, motion.spring(1f, 1100f))
                } else {
                    launch { light.animateTo(0f, tween(220)) }
                    // A quick tap ends before it shows, so finish the squeeze first.
                    if (motion == MotionLevel.Fluid && press.value < 0.6f) press.animateTo(0.7f, tween(60))
                    press.animateTo(0f, motion.spring(0.6f, 420f))
                }
            }
        }
    }
    val moves = if (motion == MotionLevel.Fluid) 1f else 0f
    return graphicsLayer {
        val scale = 1f - depth * press.value * moves
        scaleX = scale
        scaleY = scale
    }.then(if (shape == null) Modifier else Modifier.clip(shape).drawWithContent {
        drawContent()
        if (glow) drawRect(Color.White, alpha = 0.08f * light.value)
    })
}

/**
 * A row whose highlight flows to the selected item: the leading edge hurries ahead, the trailing one
 * follows, and the drop thins while it is stretched.
 */
@Composable
fun LiquidRow(selected: Int, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary, content: @Composable RowScope.(item: (Int) -> Modifier) -> Unit) {
    val motion = LocalSettings.current.motion
    val places = remember { mutableStateMapOf<Int, Pair<Float, Float>>() }
    val left = remember { Animatable(0f) }
    val right = remember { Animatable(0f) }
    // Apart from the position, which a spring may well carry below zero for a moment.
    var placed by remember { mutableStateOf(false) }
    val target = places[selected]
    LaunchedEffect(target, motion) {
        if (target == null) return@LaunchedEffect
        val (start, end) = target
        if (!placed) { left.snapTo(start); right.snapTo(end); placed = true; return@LaunchedEffect }
        val forward = start > left.value
        launch { left.animateTo(start, motion.spring(0.72f, if (forward) 260f else 900f)) }
        launch { right.animateTo(end, motion.spring(0.72f, if (forward) 900f else 260f)) }
    }
    Row(
        modifier.drawBehind {
            if (!placed || target == null) return@drawBehind
            // At either end the drop is pressed against the wall instead of going through it.
            val from = left.value.coerceIn(0f, size.width)
            val width = (right.value.coerceAtMost(size.width) - from).coerceAtLeast(size.height * 0.4f)
            val stretch = (abs(width - (target.second - target.first)) / size.width).coerceIn(0f, 1f)
            val height = size.height * (1f - 0.35f * stretch)
            drawRoundRect(color, Offset(from, (size.height - height) / 2), Size(width, height), CornerRadius(height / 2))
        },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        content { index -> Modifier.onPlaced { val x = it.positionInParent().x; places[index] = x to x + it.size.width } }
    }
}

/** A short list of exclusive choices with a flowing highlight. */
@Composable
fun <T> LiquidChoice(options: List<T>, selected: T, label: (T) -> String, modifier: Modifier = Modifier, onSelect: (T) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    LiquidRow(options.indexOf(selected), modifier.clip(CircleShape).background(scheme.surfaceContainerHigh).padding(4.dp)) { item ->
        options.forEachIndexed { i, option ->
            val on = option == selected
            val color by animateColorAsState(if (on) scheme.onPrimary else scheme.onSurface)
            Box(
                item(i).weight(1f).clip(CircleShape)
                    .selectable(on, remember { MutableInteractionSource() }, null, role = Role.RadioButton) { onSelect(option) }
                    .heightIn(min = 44.dp).padding(horizontal = 6.dp),
                Alignment.Center,
            ) { Text(label(option), color = color, style = MaterialTheme.typography.labelLarge, maxLines = 1) }
        }
    }
}

/**
 * A tag that rounds off and fills when chosen. There can be a hundred at once, so it paints itself in one go: colours and
 * corners change without composing anything again, and nothing is clipped.
 */
@Composable
fun FluidChip(text: String, selected: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val motion = LocalSettings.current.motion
    val corner = animateFloatAsState(if (selected) 0.5f else 0.28f, motion.spring(0.5f, 500f))
    val fill = animateColorAsState(if (selected) scheme.primary else scheme.surfaceContainerHigh)
    val ink = animateColorAsState(if (selected) scheme.onPrimary else scheme.onSurface)
    val source = remember { MutableInteractionSource() }
    Box(
        Modifier.squeeze(source, null, 0.1f, false).clickable(source, null, role = Role.Checkbox, onClick = onClick)
            .drawBehind { drawRoundRect(fill.value, cornerRadius = CornerRadius(size.minDimension * corner.value.coerceIn(0f, 0.5f))) }
            .heightIn(min = 40.dp).padding(horizontal = 15.dp, vertical = 9.dp),
        Alignment.Center,
    ) { BasicText(text, style = MaterialTheme.typography.labelLarge, color = { ink.value }) }
}

@Composable
fun FluidButton(text: String, modifier: Modifier = Modifier, strong: Boolean = true, enabled: Boolean = true, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier.graphicsLayer { alpha = if (enabled) 1f else 0.4f }.fluidClick(CircleShape, enabled = enabled, onClick = onClick)
            .background(if (strong) scheme.primary else scheme.surfaceContainerHighest).heightIn(min = 50.dp).padding(horizontal = 24.dp),
        Alignment.Center,
    ) { Text(text, color = if (strong) scheme.onPrimary else scheme.onSurface, style = MaterialTheme.typography.titleSmall) }
}
