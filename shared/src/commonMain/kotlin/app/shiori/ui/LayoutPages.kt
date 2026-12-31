package app.shiori.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.shiori.data.*
import kotlin.math.roundToInt

/** Which shelves Home has, and in what order. */
@Composable
fun HomePage(catalogue: Catalogue, store: SettingsStore) {
    val s = store.value
    val lists = LocalProfile.current.value.lists
    // Shelves of deleted lists are passed over here and go away with the next change.
    val shelves = s.home.filter { Shelves.label(it, lists) != null }
    fun set(new: List<String>) = store.update { it.copy(home = new) }
    Group("Banner") { Chips(Banner.entries, { it.label }, { it == s.banner }) { b -> store.update { it.copy(banner = b) } } }
    Group("Your shelves") {
        if (shelves.isEmpty()) Text("None yet. Add some below.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        else Text("Drag to change the order.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Ordered(shelves, { Shelves.label(it, lists)!! }, ::set) { set(shelves - it) }
        if (s.home != Shelves.standard) FluidButton("Back to the standard shelves", Modifier.fillMaxWidth(), strong = false) { set(Shelves.standard) }
    }
    Group("Add a shelf") {
        val add = { id: String -> set(shelves + id) }
        Adding("General", Shelves.general - shelves.toSet(), lists, add)
        Adding("Your library", Shelves.library + lists.map { Shelves.of(it) } - shelves.toSet(), lists, add)
        Adding("Genres", Shelves.genres - shelves.toSet(), lists, add)
        Adding("Decades", Shelves.decades - shelves.toSet(), lists, add)
        val tags by produceState(emptyList<Tag>()) { value = catalogue.tags() }
        var find by remember { mutableStateOf("") }
        Line("Tags") {
            OutlinedTextField(
                find, { find = it.take(40) }, Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(28.dp),
                textStyle = MaterialTheme.typography.bodyMedium, placeholder = { Text("Find a tag, like ghost or cooking", style = MaterialTheme.typography.bodyMedium) },
            )
            val found = remember(find, tags) {
                if (find.isBlank()) tags.filter { it.theme }.sortedByDescending { it.uses }.take(12)
                else tags.filter { find.trim().lowercase() in it.name.lowercase() }.sortedBy { it.name.length }.take(16)
            }.map { Shelves.of(it) }.filter { it !in shelves }
            Spacer(Modifier.height(10.dp))
            Chips(found, { Shelves.label(it)!! }, { false }) { find = ""; add(it) }
        }
    }
}

@Composable
private fun Adding(title: String, ids: List<String>, lists: List<CustomList>, onAdd: (String) -> Unit) {
    if (ids.isNotEmpty()) Line(title) { Chips(ids, { Shelves.label(it, lists).orEmpty() }, { false }, onAdd) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Chips(options: List<T>, label: (T) -> String, on: (T) -> Boolean, onPick: (T) -> Unit) =
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { options.forEach { o -> key(o) { FluidChip(label(o), on(o)) { onPick(o) } } } }

/** Lines that can be dragged into another order. Each has a fixed place, and all but the dragged one glide to theirs. */
@Composable
private fun Ordered(ids: List<String>, label: (String) -> String, onOrder: (List<String>) -> Unit, onRemove: (String) -> Unit) {
    val height = 60.dp
    val step = with(LocalDensity.current) { height.toPx() }
    var order by remember { mutableStateOf(ids) }
    var held by remember { mutableStateOf<String?>(null) }
    var pulled by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(ids) { if (held == null) order = ids }
    val shown = order.filter { it in ids } + ids.filter { it !in order }
    val latest by rememberUpdatedState(shown)
    val save by rememberUpdatedState(onOrder)
    val motion = LocalSettings.current.motion
    Box(Modifier.fillMaxWidth().height(height * shown.size)) {
        shown.sorted().forEach { id ->
            key(id) {
                val at = shown.indexOf(id)
                val up = held == id
                val rest by animateFloatAsState(at * step, motion.spring(0.8f, 500f))
                val lift by animateFloatAsState(if (up) 1f else 0f, motion.spring(0.7f, 500f))
                fun move(by: Int) { val to = (at + by).coerceIn(latest.indices); save(latest.toMutableList().apply { add(to, removeAt(indexOf(id))) }) }
                Row(
                    Modifier.fillMaxWidth().height(height).zIndex(if (up) 1f else 0f)
                        .graphicsLayer { translationY = if (up) pulled else rest; scaleX = 1 + lift * 0.02f; scaleY = scaleX }
                        .padding(vertical = 4.dp).clip(RoundedCornerShape(18.dp)).background(if (up) MaterialTheme.colorScheme.surfaceBright else MaterialTheme.colorScheme.surfaceContainerHighest)
                        .semantics { customActions = listOf(CustomAccessibilityAction("Move up") { move(-1); true }, CustomAccessibilityAction("Move down") { move(1); true }) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.fillMaxHeight().width(52.dp).semantics { contentDescription = "Drag ${label(id)}" }.pointerInput(id, step) {
                            fun drop() { if (held == id) { held = null; save(latest) } }
                            detectVerticalDragGestures({ order = latest; pulled = latest.indexOf(id) * step; held = id }, ::drop, ::drop) { change, by ->
                                change.consume()
                                pulled = (pulled + by).coerceIn(0f, latest.lastIndex * step)
                                val from = order.indexOf(id)
                                val to = (pulled / step).roundToInt().coerceIn(order.indices)
                                if (from >= 0 && from != to) order = order.toMutableList().apply { add(to, removeAt(from)) }
                            }
                        },
                        Alignment.Center,
                    ) { Icon(Icons.Rounded.DragHandle, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                    Text(label(id), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    IconButton({ onRemove(id) }) { Icon(Icons.Rounded.Close, "Remove ${label(id)}", Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
        }
    }
}

/** How posters stand together, with a few to see it on. */
@Composable
fun LayoutPage(catalogue: Catalogue, store: SettingsStore) {
    val s = store.value
    val samples by produceState(emptyList<Anime>()) { value = catalogue.browse(Filter(), stacked = true, limit = 5) }
    Group("Preview") {
        val gap = Arrangement.spacedBy(s.gap.size.dp)
        if (s.asRows) Column { samples.take(2).forEach { GridCard(it, { _, _ -> }) } }
        else BoxWithConstraints {
            val n = if (s.columns > 0) s.columns else ((maxWidth + s.gap.size.dp) / (s.posters.grid.dp + s.gap.size.dp)).toInt().coerceIn(1, 5)
            Row(Modifier.fillMaxWidth(), gap) { samples.take(n).forEach { key(it.id) { GridCard(it, { _, _ -> }, Modifier.weight(1f)) } } }
        }
    }
    Group("Grid") {
        Line("Show titles as") { LiquidChoice(listOf(false, true), s.asRows, { if (it) "Rows" else "Posters" }, Modifier.fillMaxWidth()) { r -> store.update { it.copy(asRows = r) } } }
        if (!s.asRows) {
            Line("Side by side") { LiquidChoice(listOf(0, 2, 3, 4, 5), s.columns, { if (it == 0) "Auto" else "$it" }, Modifier.fillMaxWidth()) { n -> store.update { it.copy(columns = n) } } }
            Line("Space between") { LiquidChoice(GridGap.entries, s.gap, { it.label }, Modifier.fillMaxWidth()) { g -> store.update { it.copy(gap = g) } } }
        }
    }
    Group("Posters") {
        Line("Poster size", if (s.columns > 0) "On shelves. In grids the number side by side decides" else "On shelves and in grids") {
            LiquidChoice(PosterSize.entries, s.posters, { it.label }, Modifier.fillMaxWidth()) { p -> store.update { it.copy(posters = p) } }
        }
        Line("Title") { LiquidChoice(Captions.entries, s.captions, { it.label }, Modifier.fillMaxWidth()) { c -> store.update { it.copy(captions = c) } } }
        Switch("Badges", "Such as Top rated, Movie or your status", s.badges) { on -> store.update { it.copy(badges = on) } }
        Slide("Rounded corners", s.corners / 28f, 0f..1f, 13, zero = "Off") { v -> store.update { it.copy(corners = (v * 28).roundToInt()) } }
    }
}
