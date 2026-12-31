package app.shiori.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.shiori.data.*
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class ResultsModel(private val catalogue: Catalogue, initial: Filter, private var stacked: Boolean) : ViewModel() {
    var filter by mutableStateOf(initial); private set
    var items by mutableStateOf<List<Anime>>(emptyList()); private set
    var total by mutableStateOf<Int?>(null); private set
    var tags by mutableStateOf<List<Tag>>(emptyList()); private set
    private var job: Job? = null

    init {
        viewModelScope.launch { tags = catalogue.tags() }
        change(initial)
    }

    fun change(new: Filter) {
        filter = new
        job?.cancel()
        job = viewModelScope.launch {
            val page = catalogue.browse(new, stacked)
            total = catalogue.count(new, stacked)
            items = page
        }
    }

    fun stack(on: Boolean) { if (on != stacked) { stacked = on; change(filter) } }

    fun more() {
        if (job?.isActive == true || items.size >= (total ?: 0)) return
        job = viewModelScope.launch { items = items + catalogue.browse(filter, stacked, offset = items.size) }
    }
}

@Composable
fun ResultsScreen(catalogue: Catalogue, route: ResultsRoute, onOpen: OpenAnime, onBack: () -> Unit) {
    val settings = LocalSettings.current
    val stacked = settings.stacked || route.guides
    val model = viewModel { ResultsModel(catalogue, route.filter(), stacked) }
    LaunchedEffect(stacked) { model.stack(stacked) }
    val backdrop = rememberHazeState()
    val grid = rememberLazyGridState()
    var filtering by remember { mutableStateOf(false) }

    LaunchedEffect(grid) {
        snapshotFlow { (grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) to model.items.size }
            .collect { (last, size) -> if (size > 0 && last > size - 18) model.more() }
    }
    // A changed filter is a new list, so start at its top.
    var shown by remember { mutableStateOf(model.filter) }
    LaunchedEffect(model.items) { if (shown != model.filter) { shown = model.filter; grid.scrollToItem(0) } }

    CompositionLocalProvider(LocalBackdrop provides backdrop) {
        Box(Modifier.fillMaxSize()) {
            val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
            if (model.total == 0) {
                Message("Nothing matches all of that", "Try removing a filter or two.", Modifier.align(Alignment.Center)) {
                    FluidButton("Change filters") { filtering = true }
                }
            }
            LazyVerticalGrid(
                settings.cells(), Modifier.fillMaxSize().hazeSource(backdrop), grid,
                contentPadding = PaddingValues(ScreenPadding, top + 88.dp, ScreenPadding, BarClearance),
                horizontalArrangement = Arrangement.spacedBy(settings.gap.size.dp), verticalArrangement = Arrangement.spacedBy(if (settings.asRows) 0.dp else settings.gap.size.dp),
            ) { items(model.items, key = { it.id }) { GridCard(it, onOpen, Modifier.animateItem(), stacked) } }

            GlassTopBar(
                route.title, onBack,
                detail = listOfNotNull(
                    model.total?.let { n -> if (stacked) "$n series" else if (n == 1) "1 title" else "$n titles" }, model.filter.sort.label,
                ).joinToString(" · "),
            ) {
                IconButton({ filtering = true }) {
                    BadgedBox({ if (model.filter.activeCount > 0) Badge(containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary) { Text("${model.filter.activeCount}") } }) {
                        Icon(Icons.Rounded.Tune, "Filter and sort")
                    }
                }
            }
        }
    }
    if (filtering) FilterSheet(model.filter, model.tags, model.total, catalogue.now, model::change) { filtering = false }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun FilterSheet(
    filter: Filter, tags: List<Tag>, total: Int?, now: Season, onChange: (Filter) -> Unit, onClose: () -> Unit,
) {
    // Groups come in one per frame, so that the panel can start to rise at once.
    var stage by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (stage < 7) { repeat(2) { withFrameNanos { } }; stage++ } }

    @Composable
    fun <T> Group(title: String, options: Iterable<T>, label: (T) -> String, on: (T) -> Boolean, toggle: (T) -> Unit) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // The same function every time, so that a tap only redoes the chip it was on.
                val press = rememberUpdatedState(toggle)
                options.forEach { key(it) { FluidChip(label(it), on(it), remember { { press.value(it) } }) } }
            }
        }
    }
    fun <T> Set<T>.flip(item: T) = if (item in this) this - item else this + item
    var find by remember { mutableStateOf("") }
    val chosen = filter.tags.map { it.id }.toSet()
    fun flipTag(tag: Tag) = onChange(filter.copy(tags = if (tag.id in chosen) filter.tags.filter { it.id != tag.id }.toSet() else filter.tags + tag))

    Sheet(onClose) {
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Genres and tags", style = MaterialTheme.typography.titleLarge)
                Text(
                    "Only titles that carry every one you pick are shown.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    find, { find = it }, Modifier.fillMaxWidth(), singleLine = true, textStyle = MaterialTheme.typography.bodyMedium, shape = RoundedCornerShape(28.dp),
                    placeholder = { Text("Find a tag, like ghost or cooking", style = MaterialTheme.typography.bodyMedium) }, leadingIcon = { Icon(Icons.Rounded.Search, null) },
                    trailingIcon = { if (find.isNotEmpty()) IconButton({ find = "" }) { Icon(Icons.Rounded.Close, "Clear") } },
                )
                val genres = Genre.entries.filter { it.label.contains(find.trim(), ignoreCase = true) }
                val named = if (find.isBlank()) filter.tags.toList() else
                    tags.filter { t -> t.name.contains(find.trim(), ignoreCase = true) }.sortedBy { !it.name.startsWith(find.trim(), ignoreCase = true) }.take(24)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    // While searching, what is already chosen stays in view.
                    if (find.isNotBlank()) {
                        filter.genres.filter { it !in genres }.forEach { FluidChip(it.label, true) { onChange(filter.copy(genres = filter.genres - it)) } }
                        filter.tags.filter { t -> named.none { it.id == t.id } }.forEach { FluidChip(it.name, true) { flipTag(it) } }
                    }
                    val tag = rememberUpdatedState(::flipTag)
                    val genre = rememberUpdatedState { g: Genre -> onChange(filter.copy(genres = filter.genres.flip(g))) }
                    named.forEach { key(it.id) { FluidChip(it.name, it.id in chosen, remember { { tag.value(it) } }) } }
                    genres.forEach { key(it) { FluidChip(it.label, it in filter.genres, remember { { genre.value(it) } }) } }
                }
                if (find.isNotBlank() && genres.isEmpty() && named.isEmpty()) Text(
                    "No tag by that name.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (stage > 0) Group("Sort by", Sort.entries, { it.label }, { it == filter.sort }) { onChange(filter.copy(sort = it)) }
            if (stage > 1) Group("Format", Format.entries - Format.UNKNOWN, { it.label }, { it in filter.formats }) { onChange(filter.copy(formats = filter.formats.flip(it))) }
            if (stage > 2) Group("Airing", Airing.entries, { it.label }, { it == filter.airing }) { onChange(filter.copy(airing = it.takeIf { a -> a != filter.airing })) }
            if (stage > 3) Group("Score", listOf(6, 7, 8), { "$it or higher" }, { it == filter.minScore }) { onChange(filter.copy(minScore = it.takeIf { s -> s != filter.minScore })) }
            if (stage > 4) Group("Decade", (now.index / 40 * 10 downTo 1960 step 10), { "${it}s" }, { it == filter.decade }) { onChange(filter.copy(decade = it.takeIf { d -> d != filter.decade })) }
            if (stage > 5) Group("Popular themes", remember(tags) { tags.filter { it.theme }.sortedBy { it.name } }, { it.name }, { it.id in chosen }) { flipTag(it) }
            Spacer(Modifier.height(4.dp))
        }
        Row(Modifier.padding(horizontal = 24.dp, vertical = 12.dp), Arrangement.spacedBy(12.dp)) {
            FluidButton("Clear", strong = false, enabled = filter.activeCount > 0) { onChange(Filter(sort = filter.sort, seriesOnly = filter.seriesOnly)) }
            FluidButton(if (total == 1) "Show 1 result" else "Show ${total ?: ""} results", Modifier.weight(1f), onClick = onClose)
        }
    }
}
