package app.shiori.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.shiori.data.*
import kotlinx.coroutines.launch

class BrowseModel(catalogue: Catalogue) : ViewModel() {
    /** A face for each genre, never the same one twice. */
    var genres by mutableStateOf<List<Pair<Genre, Anime?>>>(Genre.entries.map { it to null }); private set
    var tags by mutableStateOf<List<Tag>>(emptyList()); private set
    var guides by mutableStateOf<List<Anime>>(emptyList()); private set

    init {
        viewModelScope.launch {
            tags = catalogue.tags().filter { it.theme }.sortedBy { it.name }
            guides = catalogue.browse(Filter(seriesOnly = true), stacked = true, limit = 16)
            val used = mutableSetOf<Long>()
            genres = Genre.entries.map { genre ->
                genre to catalogue.browse(Filter(genres = setOf(genre), sort = Sort.Rating), limit = 30)
                    .firstOrNull { it.picture != null && used.add(it.id) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Discover(catalogue: Catalogue, onResults: (ResultsRoute) -> Unit, onGuide: OpenAnime, modifier: Modifier) {
    val model = viewModel { BrowseModel(catalogue) }
    LazyVerticalGrid(
        GridCells.Adaptive(148.dp), modifier.fillMaxSize(),
        contentPadding = WindowInsets.statusBars.asPaddingValues().let {
            PaddingValues(ScreenPadding, it.calculateTopPadding() + 148.dp, ScreenPadding, BarClearance)
        },
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (model.guides.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
            // Runs to the screen edges, out of the grid's own margin.
            Box(Modifier.layout { measurable, constraints ->
                val extra = (ScreenPadding * 2).roundToPx()
                val placeable = measurable.measure(constraints.copy(minWidth = constraints.maxWidth + extra, maxWidth = constraints.maxWidth + extra))
                layout(constraints.maxWidth, placeable.height) { placeable.place(-extra / 2, 0) }
            }) {
                Shelf(
                    "Watch orders", model.guides, onGuide, stacked = true, hint = "Where to start, spin-offs and alternate versions",
                    onMore = { onResults(ResultsRoute("Watch orders", guides = true)) },
                )
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) { Text("Genres", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleLarge) }
        items(model.genres, key = { it.first.name }) { (genre, face) ->
            Box(
                Modifier.height(96.dp).fluidClick(PosterShape) { onResults(ResultsRoute(genre.label, genre = genre.name)) }
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                if (face != null) Artwork(face, Modifier.fillMaxSize(), showName = false)
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xD9000000)))))
                Text(genre.label, Modifier.align(Alignment.BottomStart).padding(14.dp), style = MaterialTheme.typography.titleLarge)
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(Modifier.padding(top = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Themes", style = MaterialTheme.typography.titleLarge)
                Text(
                    "Combine these, and hundreds more tags, with the filter button in any list.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    model.tags.forEach { tag -> FluidChip(tag.name, false) { onResults(ResultsRoute(tag.name, tagId = tag.id)) } }
                }
            }
        }
    }
}
