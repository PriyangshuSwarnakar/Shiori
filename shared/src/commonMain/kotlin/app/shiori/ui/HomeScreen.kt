package app.shiori.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.shiori.data.*
import kotlin.math.absoluteValue
import kotlinx.coroutines.launch

class HomeModel(private val catalogue: Catalogue) : ViewModel() {
    class Row(val route: ResultsRoute, val items: List<Anime>)

    var season by mutableStateOf<List<Anime>>(emptyList()); private set
    var top by mutableStateOf<List<Anime>>(emptyList()); private set
    /** By the id of the shelf. A shelf that turned up nothing has no items. */
    val rows = mutableStateMapOf<String, Row>()

    init { viewModelScope.launch { loadSeason() } }
    private suspend fun loadSeason() { season = catalogue.browse(Filter(airing = Airing.Now, formats = setOf(Format.TV), sort = Sort.Popularity), stacked = true, limit = 20) }

    private var seen = catalogue.version
    /** Shows what has been added since, without taking anything away in the meantime. */
    suspend fun renew(version: Int) {
        if (version == seen) return
        seen = version
        loadSeason()
        if (top.isNotEmpty()) top = catalogue.browse(Filter(), stacked = true, limit = 6)
        for ((id, row) in rows.toMap()) rows[id] = Row(row.route, catalogue.browse(row.route.filter(), stacked = true, limit = 14))
    }

    /** Looks up what is not there yet. */
    suspend fun load(shelves: List<String>, banner: Banner) {
        if (banner == Banner.Top && top.isEmpty()) top = catalogue.browse(Filter(), stacked = true, limit = 6)
        for (id in shelves) if (id !in rows) route(id)?.let { rows[id] = Row(it, catalogue.browse(it.filter(), stacked = true, limit = 14)) }
    }

    /** Where a shelf leads, or null when it shows the library. */
    private suspend fun route(id: String): ResultsRoute? {
        val label = Shelves.label(id) ?: return null
        val rating = Sort.Rating.name
        return when (id) {
            Shelves.WATCHING, Shelves.PICKS -> null
            Shelves.SEASON -> ResultsRoute(catalogue.now.label, format = Format.TV.name, airing = Airing.Now.name, sort = Sort.Popularity.name)
            "upcoming" -> ResultsRoute(label, airing = Airing.Upcoming.name, sort = Sort.Newest.name)
            "top" -> ResultsRoute(label, sort = rating)
            "films" -> ResultsRoute(label, format = Format.MOVIE.name, sort = rating)
            "popular" -> ResultsRoute(label, sort = Sort.Popularity.name)
            "new" -> ResultsRoute(label, sort = Sort.Newest.name)
            else -> Shelves.genre(id)?.let { ResultsRoute(label, genre = it.name, sort = rating) }
                ?: Shelves.decade(id)?.let { ResultsRoute(label, decade = it, sort = rating) }
                ?: Shelves.format(id)?.let { ResultsRoute(label, format = it.name, sort = rating) }
                ?: Shelves.tag(id)?.let { name -> catalogue.tags().firstOrNull { it.name == name }?.let { ResultsRoute(label, tagId = it.id, sort = rating) } }
        }
    }
}

@Composable
fun HomeScreen(catalogue: Catalogue, ai: Ai, picks: Picks, onOpen: OpenAnime, onRoute: (Route) -> Unit, onLibrary: () -> Unit, onSearch: () -> Unit) {
    val model = viewModel { HomeModel(catalogue) }
    val settings = LocalSettings.current
    val profile = LocalProfile.current.value
    LaunchedEffect(settings.home, settings.banner) { model.load(settings.home, settings.banner) }
    LaunchedEffect(catalogue.version) { model.renew(catalogue.version) }
    val watching = cardsOf(profile.with(WatchStatus.Watching).take(14))
    val background = MaterialTheme.colorScheme.background
    val (hero, caption) = when (settings.banner) {
        Banner.Season -> model.season.take(6) to "Airing in ${catalogue.now.label}"
        Banner.ForYou -> picks.items.orEmpty().take(6).map { it.anime } to "For you"
        Banner.Top -> model.top to "Top rated"
        Banner.Watching -> watching.take(6) to "Continue watching"
        Banner.Off -> emptyList<Anime>() to ""
    }
    // An empty shelf would still take up the space between two.
    val shelves = settings.home.distinct().filter { id ->
        val status = Shelves.status(id)
        val list = Shelves.list(id, profile.lists)
        when {
            id == Shelves.WATCHING -> watching.isNotEmpty()
            id == Shelves.PICKS -> !ai.suggests || picks.items != null
            status != null -> profile.with(status).isNotEmpty()
            list != null -> list.uids.isNotEmpty()
            else -> model.rows[id]?.items?.isNotEmpty() == true
        }
    }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = BarClearance), verticalArrangement = Arrangement.spacedBy(24.dp)) {
            if (hero.isNotEmpty()) item(key = ":hero") { key(settings.banner) { Hero(hero, caption) { onOpen(it, null) } } }
            else item(key = ":top") { Spacer(Modifier.statusBarsPadding().height(8.dp)) }
            items(shelves, key = { it }) { id ->
                val status = Shelves.status(id)
                val list = Shelves.list(id, profile.lists)
                when {
                    id == Shelves.WATCHING -> if (watching.isNotEmpty()) Shelf("Continue watching", watching, onOpen, onMore = onLibrary)
                    id == Shelves.PICKS -> PicksShelf(ai, picks, onOpen, onRoute, onSearch)
                    status != null -> cardsOf(profile.with(status).take(14)).let { if (it.isNotEmpty()) Shelf(status.label, it, onOpen, origin = id, showStatus = false) { onRoute(LibraryListRoute(status = status.name)) } }
                    list != null -> cardsOf(list.uids.take(14)).let { if (it.isNotEmpty()) Shelf(list.name, it, onOpen, origin = id) { onRoute(LibraryListRoute(list = list.id)) } }
                    else -> model.rows[id]?.let { row ->
                        // What the banner shows already need not come again right below it.
                        val items = if (id == Shelves.SEASON && settings.banner == Banner.Season) row.items.filter { a -> hero.none { it.id == a.id } } else row.items
                        if (items.isNotEmpty()) Shelf(row.route.title, items, onOpen, origin = id, stacked = settings.stacked, onMore = { onRoute(row.route) })
                    }
                }
            }
            item(key = ":arrange") {
                Box(Modifier.fillMaxWidth(), Alignment.Center) { FluidButton("Arrange Home", strong = false) { onRoute(SettingsRoute(Topic.Home)) } }
            }
        }
        // Keeps the clock readable over bright posters.
        Box(Modifier.fillMaxWidth().windowInsetsTopHeight(WindowInsets.statusBars).background(Brush.verticalGradient(listOf(background.copy(alpha = 0.8f), Color.Transparent))))
    }
}

@Composable
private fun PicksShelf(ai: Ai, picks: Picks, onOpen: OpenAnime, onRoute: (Route) -> Unit, onSearch: () -> Unit) {
    val items = picks.items
    when {
        !ai.suggests -> ShelfTitle(FOR_YOU, "Suggestions need an AI. Choose one that runs on your phone, or connect your own.") { onRoute(SettingsRoute(Topic.Ai)) }
        items == null -> Unit
        items.isEmpty() && picks.problem != null -> ShelfTitle(FOR_YOU, picks.problem) { onRoute(PicksRoute) }
        items.isEmpty() -> ShelfTitle(FOR_YOU, "Add a few titles you liked to your library, and suggestions based on them appear here.", onSearch)
        else -> Shelf(FOR_YOU, items.take(14).map { it.anime }, onOpen, stacked = LocalSettings.current.stacked, hint = "Picked from what is in your library", onMore = { onRoute(PicksRoute) })
    }
}

const val FOR_YOU = "For you"

@Composable
private fun Hero(items: List<Anime>, caption: String, onOpen: (Anime) -> Unit) {
    val pager = rememberPagerState { items.size }
    val background = MaterialTheme.colorScheme.background
    Box(Modifier.fillMaxWidth().height(540.dp)) {
        HorizontalPager(pager, Modifier.fillMaxSize(), key = { items[it].id }) { page ->
            val anime = items[page]
            Box(Modifier.fillMaxSize().clickable(role = Role.Button, onClickLabel = "Open details") { onOpen(anime) }) {
                Artwork(
                    anime,
                    // The picture lags behind the swipe, which gives the page some depth.
                    Modifier.fillMaxSize().graphicsLayer {
                        translationX = ((pager.currentPage - page) + pager.currentPageOffsetFraction) * size.width * 0.3f
                    },
                    showName = false,
                )
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(
                            0f to background.copy(alpha = 0.45f), 0.2f to Color.Transparent, 0.45f to Color.Transparent,
                            0.78f to background.copy(alpha = 0.88f), 0.9f to background,
                        ),
                    ),
                )
                Column(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 28.dp).padding(bottom = 40.dp)
                        .graphicsLayer {
                            val away = ((pager.currentPage - page) + pager.currentPageOffsetFraction).absoluteValue
                            alpha = 1f - (away * 1.6f).coerceIn(0f, 1f)
                        },
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(caption, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    Text(
                        anime.title, style = MaterialTheme.typography.headlineLarge, textAlign = TextAlign.Center,
                        maxLines = 3, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        anime.genres.take(3).joinToString(" · ") { it.label }.ifEmpty { anime.summary() },
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 14.dp), Arrangement.spacedBy(6.dp)) {
            repeat(items.size) { i ->
                val on = i == pager.currentPage
                val width by animateDpAsState(if (on) 22.dp else 6.dp, LocalSettings.current.motion.spring(0.5f, 500f))
                val color by animateColorAsState(if (on) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.3f))
                Box(
                    Modifier.size(width = width.coerceAtLeast(4.dp), height = 6.dp).clip(CircleShape).background(color),
                )
            }
        }
    }
}
