package app.shiori.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.FrameRateCategory
import androidx.compose.ui.Modifier
import androidx.compose.ui.preferredFrameRate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.shiori.data.*
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

/** Everything that can be opened on top of a tab. */
@Serializable sealed interface Route
@Serializable data class SettingsRoute(val topic: Topic) : Route
@Serializable data class LibraryListRoute(val status: String? = null, val list: String? = null) : Route
@Serializable data class DetailRoute(val uid: String) : Route
@Serializable data object PicksRoute : Route
@Serializable data object CalendarRoute : Route
@Serializable data object StatsRoute : Route
@Serializable data class GuideRoute(val uid: String) : Route
/** The starting filter, spelled in names because it has to survive the app being closed by the phone. */
@Serializable data class ResultsRoute(
    val title: String, val genre: String? = null, val tagId: Long? = null, val format: String? = null,
    val airing: String? = null, val decade: Int? = null, val sort: String = Sort.Rating.name, /** Lists series and opens their watch order. */ val guides: Boolean = false,
) : Route {
    fun filter() = Filter(
        genres = setOfNotNull(genre?.let(Genre::valueOf)),
        tags = setOfNotNull(tagId?.let { Tag(it, title) }),
        formats = setOfNotNull(format?.let(Format::valueOf)),
        airing = airing?.let(Airing::valueOf),
        decade = decade,
        seriesOnly = guides,
        sort = Sort.valueOf(sort),
    )
}

/** Outlives the screens, so that leaving the app does not cut off a write. */
private val saving = CoroutineScope(SupervisorJob() + ioDispatcher)

/** One of each for the whole app, because a turned phone starts the screens anew while a sync may be running. */
private object Shared {
    val store by lazy { SettingsStore(configFolder()) }
    val profile by lazy { ProfileStore(configFolder(), saving) }
    val syncer by lazy { Syncer(dataFolder(), profile, saving) }
    private var data: AppData? = null
    suspend fun data() = data ?: AppData.open().also { data = it }
}

@Composable
fun App(
    store: SettingsStore = Shared.store,
    profile: ProfileStore = Shared.profile,
    syncer: Syncer = Shared.syncer,
    open: suspend () -> AppData = { Shared.data() },
) = ShioriTheme(store.value) {
    FullRefreshRate(store.value.fullRefreshRate)
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        var attempt by remember { mutableIntStateOf(0) }
        val data by produceState<Result<AppData>?>(null, attempt) {
            value = null
            value = try { Result.success(open()) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { e.printStackTrace(); Result.failure(e) }
        }
        val result = data
        when {
            result == null -> Opening()
            result.isSuccess -> Box(Modifier.preferredFrameRate(if (store.value.fullRefreshRate) FrameRateCategory.High else FrameRateCategory.Default)) {
                Main(result.getOrThrow(), store, profile, syncer)
                if (store.value.showFrameRate) FrameMeter(Modifier.statusBarsPadding().padding(start = 16.dp))
            }
            else -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                Message("The catalogue could not be opened", "It needs about 45 MB of free space. Free some up, then try again.") {
                    FluidButton("Try again") { attempt++ }
                }
            }
        }
    }
}

@Composable
private fun Opening() = Column(
    Modifier.fillMaxSize(), Arrangement.spacedBy(20.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
) {
    Text("Shiori", style = MaterialTheme.typography.displaySmall)
    LinearProgressIndicator(Modifier.width(120.dp))
}

@OptIn(FlowPreview::class)
@Composable
private fun Main(data: AppData, store: SettingsStore, profile: ProfileStore, syncer: Syncer) {
    KeepInStep(data, profile, syncer)
    val pages = rememberPages()
    val backdrop = rememberHazeState()
    val catalogue = data.catalogue
    // The tapped card, so that the details page can draw its poster on the very first frame.
    val tapped = remember { mutableMapOf<String, Anime>() }
    val openAnime: OpenAnime = remember(pages) { { anime, origin -> tapped[anime.uid] = anime; pages.open(DetailRoute(anime.uid), origin?.let { "$it/${anime.uid}" }) } }
    val openGuide: OpenAnime = remember(pages) { { anime, _ -> pages.open(GuideRoute(anime.uid)) } }
    val open: (Route) -> Unit = remember(pages) { { pages.open(it) } }
    val back = pages::back
    val cards = remember(catalogue) { Cards(catalogue) }
    LaunchedEffect(catalogue.version) { if (catalogue.version > 0) cards.refresh() }
    LaunchedEffect(pages) { for (uid in Links.titles) pages.open(DetailRoute(uid)) }
    val ai = data.ai
    val picks = remember(data) { Picks(ai) }
    LaunchedEffect(picks) { snapshotFlow { listOf(profile.value.tracked, profile.value.hidden, ai.packs.pack, ai.own?.run { if (suggest) listOf(key, address, wishes) else null }) }.debounce { if (picks.items == null) 0 else 800 }.collectLatest { picks.refresh(profile.value) } }

    CompositionLocalProvider(LocalProfile provides profile, LocalSyncer provides syncer, LocalSchedule provides data.schedule, LocalCards provides cards, LocalNow provides catalogue.now) {
        PageHost(
            pages, Modifier.hazeSource(backdrop),
            bar = { CompositionLocalProvider(LocalBackdrop provides backdrop) { Bar(pages, profile) } },
            tab = { index ->
                when (index) {
                    0 -> HomeScreen(catalogue, ai, picks, openAnime, open, { pages.select(2) }) { pages.select(1) }
                    1 -> SearchScreen(data, openAnime, open, openGuide) { open(SettingsRoute(Topic.Ai)) }
                    2 -> LibraryScreen(openAnime, open) { pages.select(1) }
                    else -> ProfileScreen(store, open)
                }
            },
        ) { page ->
            when (val route = page.route) {
                is DetailRoute -> DetailScreen(data, route, tapped[route.uid], openAnime, { openGuide(it, null) }, open, back)
                PicksRoute -> PicksScreen(picks, openAnime, { open(SettingsRoute(Topic.Ai)) }, back)
                CalendarRoute -> CalendarScreen(data, store, openAnime, back)
                StatsRoute -> StatsScreen(data, openAnime, onBack = back)
                is GuideRoute -> GuideScreen(data, route.uid, openAnime, back)
                is ResultsRoute -> ResultsScreen(catalogue, route, if (route.guides) openGuide else openAnime, back)
                is LibraryListRoute -> LibraryListScreen(route, openAnime, back)
                is SettingsRoute -> SettingsScreen(route.topic, data, store, back)
            }
        }
    }
}

/** Syncs when the app opens or comes back, and shortly after a change. */
@OptIn(FlowPreview::class)
@Composable
private fun KeepInStep(data: AppData, profile: ProfileStore, syncer: Syncer) {
    remember(syncer, data) { syncer.attach(data.catalogue) }
    val scope = rememberCoroutineScope()
    suspend fun schedule() { data.schedule.refresh(profile.value, data.catalogue); withContext(ioDispatcher) { arrangeReminders() } }
    LifecycleResumeEffect(data) { scope.launch { schedule() }; onPauseOrDispose { } }
    LifecycleResumeEffect(data.updates) {
        val looking = scope.launch {
            delay(3000) // the first seconds belong to the screen
            if (data.updates.run()) { data.schedule.forgetWeek(); if (syncer.value.accounts.values.any { it.unknown > 0 }) syncer.syncNow() }
        }
        onPauseOrDispose { looking.cancel() }
    }
    // Every watched episode counts here too, since it decides which one to tell about.
    LaunchedEffect(data) { snapshotFlow { profile.value.tracked.mapValues { it.value.mark } }.drop(1).debounce(2000).collect { schedule() } }
    LifecycleResumeEffect(syncer) { syncer.refresh(); onPauseOrDispose { syncer.flush() } }
    LaunchedEffect(syncer) { for (link in Links.incoming) syncer.arrive(link) }
    LaunchedEffect(syncer) { snapshotFlow { profile.value.run { tracked to lists } }.drop(1).debounce(2000).collect { if (syncer.changed()) syncer.syncNow() } }
}

@Composable
private fun Bar(pages: Pages, profile: ProfileStore) = Box(Modifier.fillMaxSize(), Alignment.BottomCenter) {
    Box(
        Modifier.navigationBarsPadding().padding(horizontal = 28.dp, vertical = 14.dp).widthIn(max = 420.dp)
            .glass(RoundedCornerShape(34.dp), dense = true).padding(5.dp),
    ) {
        val tab = pages.tab
        LiquidRow(tab, color = Color.White.copy(alpha = 0.15f)) { item ->
            Tab("Home", tab == 0, item(0).weight(1f), { pages.select(0) }) { Icon(TabIcons.Home, null, it, tint = LocalContentColor.current) }
            Tab("Search", tab == 1, item(1).weight(1f), { pages.select(1) }) { Icon(TabIcons.Search, null, it, tint = LocalContentColor.current) }
            Tab("Library", tab == 2, item(2).weight(1f), { pages.select(2) }) { Icon(TabIcons.Library, null, it, tint = LocalContentColor.current) }
            Tab("Profile", tab == 3, item(3).weight(1f), { pages.select(3) }) { Avatar(profile.value.person, it) }
        }
    }
}

@Composable
private fun Tab(label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit, icon: @Composable (Modifier) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val tint by animateColorAsState(if (selected) scheme.primary else scheme.onSurfaceVariant)
    Column(
        modifier.fluidClick(RoundedCornerShape(30.dp), role = Role.Tab, depth = 0.1f, glow = false, onClick = onClick).semantics { this.selected = selected }.height(58.dp),
        Arrangement.spacedBy(3.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
    ) {
        CompositionLocalProvider(LocalContentColor provides tint) { icon(Modifier.size(28.dp)) }
        Text(label, color = tint, style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false)
    }
}
