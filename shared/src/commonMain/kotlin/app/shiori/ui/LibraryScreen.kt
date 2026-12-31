package app.shiori.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.shiori.data.*
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState

/** Cards for the titles in the library, kept so that screens do not start empty when returned to. */
class Cards(private val catalogue: Catalogue) {
    private val known = mutableStateMapOf<String, Pair<Anime, Int>>()
    /** Asked for but not in this catalogue. */
    private val unknown = mutableStateMapOf<String, Unit>()

    /** Everything again, after the catalogue has changed. */
    suspend fun refresh() {
        val found = catalogue.byUid(known.keys + unknown.keys)
        known.putAll(found)
        found.keys.forEach(unknown::remove)
    }

    suspend fun load(uids: Collection<String>) {
        val wanted = uids.filter { it !in known && it !in unknown }
        if (wanted.isEmpty()) return
        val found = catalogue.byUid(wanted)
        known.putAll(found)
        wanted.forEach { if (it !in found) unknown[it] = Unit }
    }

    fun of(uids: List<String>): List<Anime> = uids.mapNotNull { known[it]?.first?.let(catalogue::current) }
    fun minutes(uid: String): Int = known[uid]?.second ?: 0
    fun missing(uids: Collection<String>): Int = uids.count { it in unknown }
    fun ready(uids: Collection<String>): Boolean = uids.all { it in known || it in unknown }
}

val LocalCards = staticCompositionLocalOf<Cards> { error("No cards") }

/** Loads what is missing whenever [uids] changes, and returns what is there. */
@Composable
fun cardsOf(uids: List<String>): List<Anime> {
    val cards = LocalCards.current
    LaunchedEffect(uids) { cards.load(uids) }
    return cards.of(uids)
}

@Composable
fun LibraryScreen(onOpen: OpenAnime, onList: (Route) -> Unit, onFind: () -> Unit) {
    val profile = LocalProfile.current.value
    val cards = LocalCards.current
    val all = remember(profile) { (profile.tracked.keys + profile.lists.flatMap { it.uids }).toList() }
    LaunchedEffect(all) { cards.load(all) }
    val watching = cards.of(profile.with(WatchStatus.Watching))
    LazyColumn(
        Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(20.dp),
        contentPadding = PaddingValues(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 24.dp, bottom = BarClearance),
    ) {
        item(key = "title") {
            Column(Modifier.padding(horizontal = ScreenPadding)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Library", Modifier.weight(1f), style = MaterialTheme.typography.displaySmall)
                    RoundButton(Icons.Rounded.CalendarMonth, "Calendar") { onList(CalendarRoute) }
                }
                if (profile.tracked.isNotEmpty()) Text(
                    WatchStatus.entries.mapNotNull { s -> profile.tracked.values.count { it.status == s }.takeIf { it > 0 }?.let { "$it ${s.label.lowercase()}" } }.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (all.isEmpty() && profile.lists.isEmpty()) item(key = "empty") {
            Message("Nothing here yet", "Open a title and add it to keep track of episodes, scores and lists.") {
                Spacer(Modifier.height(8.dp))
                FluidButton("Find something to watch", onClick = onFind)
            }
        }
        if (watching.isNotEmpty()) item(key = "watching") {
            Column(Modifier.animateItem()) {
                ShelfTitle("Continue watching", onMore = { onList(LibraryListRoute(status = WatchStatus.Watching.name)) }.takeIf { watching.size > 4 })
                watching.take(4).forEach { anime -> key(anime.uid) { WatchRow(anime, onOpen) } }
            }
        }
        items(WatchStatus.entries - WatchStatus.Watching, key = { it.name }) { status ->
            val titles = cards.of(profile.with(status))
            if (titles.isNotEmpty()) Shelf(status.label, titles.take(14), onOpen, origin = "library:${status.name}", showStatus = false, onMore = { onList(LibraryListRoute(status = status.name)) })
        }
        items(profile.lists, key = { it.id }) { list ->
            val titles = cards.of(list.uids)
            Column(Modifier.animateItem()) {
                val open = { onList(LibraryListRoute(list = list.id)) }
                if (titles.isNotEmpty()) Shelf(list.name, titles.take(14), onOpen, origin = "list:${list.id}", onMore = open)
                else ShelfTitle(list.name, hint = "Empty. Add titles from their page.", onMore = open)
            }
        }
        val missing = cards.missing(all)
        if (missing > 0) item(key = "missing") {
            Text(
                "$missing saved ${if (missing == 1) "title isn't" else "titles aren't"} in this version of the catalogue. They stay in your profile.",
                Modifier.padding(horizontal = ScreenPadding), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** A title being watched, with the next episode one tap away. */
@Composable
private fun WatchRow(anime: Anime, onOpen: OpenAnime, modifier: Modifier = Modifier) {
    val store = LocalProfile.current
    val tracked = store.value.tracked[anime.uid] ?: return
    Row(
        modifier.padding(horizontal = ScreenPadding, vertical = 5.dp).fillMaxWidth().fluidClick(RoundedCornerShape(20.dp), depth = 0.04f) { onOpen(anime, "watching") }
            .background(MaterialTheme.colorScheme.surfaceContainer).padding(10.dp),
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        Artwork(anime, Modifier.size(56.dp, 80.dp).travels("watching/${anime.uid}").clip(RoundedCornerShape(12.dp)), showName = false)
        Column(Modifier.weight(1f), Arrangement.spacedBy(6.dp)) {
            Text(anime.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(tracked.where(anime), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val plan = LocalSchedule.current.plan
            val airs = remember(plan, tracked) {
                val now = nowSeconds()
                val ready = plan.out(anime.uid, now) - tracked.progress
                if (ready > 0) "$ready more ${if (ready == 1) "episode is" else "episodes are"} out" else plan.next(anime.uid, now)?.let { "Next: ${localDay(it.at).label(localDay(now))}, ${clockTime(it.at)}" }
            }
            if (airs != null) Text(airs, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            if (anime.episodes > 0) ProgressLine(tracked.part(anime), Modifier.fillMaxWidth())
        }
        RoundButton(Icons.Rounded.Add, "One episode more") { store.progress(anime, tracked.progress + 1) }
    }
}

private enum class Arrange(val label: String) { Recent("Recently changed"), Score("Your score"), Title("A to Z") }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryListScreen(route: LibraryListRoute, onOpen: OpenAnime, onBack: () -> Unit) {
    val store = LocalProfile.current
    val profile = store.value
    val list = profile.lists.firstOrNull { it.id == route.list }
    val status = route.status?.let(WatchStatus::valueOf)
    val uids = remember(profile) { status?.let(profile::with) ?: list?.uids.orEmpty() }
    var order by remember { mutableStateOf(Arrange.Recent) }
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val titles = cardsOf(uids).let { found ->
        when (order) {
            Arrange.Recent -> found
            Arrange.Score -> found.sortedByDescending { profile.tracked[it.uid]?.score ?: 0 }
            Arrange.Title -> found.sortedBy { it.title.lowercase() }
        }
    }
    val backdrop = rememberHazeState()
    val settings = LocalSettings.current
    CompositionLocalProvider(LocalBackdrop provides backdrop) {
        Box(Modifier.fillMaxSize()) {
            val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
            if (uids.isEmpty()) Message("Nothing in here", "Titles appear once you add them from their page.", Modifier.align(Alignment.Center))
            LazyVerticalGrid(
                settings.cells(status != WatchStatus.Watching), Modifier.fillMaxSize().hazeSource(backdrop),
                contentPadding = PaddingValues(ScreenPadding, top + 88.dp, ScreenPadding, BarClearance),
                horizontalArrangement = Arrangement.spacedBy(settings.gap.size.dp), verticalArrangement = Arrangement.spacedBy(if (settings.asRows) 0.dp else settings.gap.size.dp),
            ) {
                if (status == WatchStatus.Watching) items(titles, key = { it.uid }, span = { GridItemSpan(maxLineSpan) }) { anime ->
                    WatchRow(anime, onOpen, Modifier.animateItem())
                } else items(titles, key = { it.uid }) { GridCard(it, onOpen, Modifier.animateItem(), showStatus = status == null) }
            }
            GlassTopBar(status?.label ?: list?.name ?: "List", onBack, detail = "${uids.size} ${if (uids.size == 1) "title" else "titles"} · ${order.label}") {
                Box {
                    IconButton({ menu = true }) { Icon(Icons.Rounded.MoreVert, "Sort and edit") }
                    DropdownMenu(menu, { menu = false }, shape = RoundedCornerShape(20.dp)) {
                        Arrange.entries.forEach { o -> DropdownMenuItem({ Text(o.label, color = if (o == order) MaterialTheme.colorScheme.primary else Color.Unspecified) }, { order = o; menu = false }) }
                        if (list != null) {
                            HorizontalDivider()
                            DropdownMenuItem({ Text("Rename list") }, { menu = false; renaming = true })
                            DropdownMenuItem({ Text("Delete list") }, { menu = false; deleting = true })
                        }
                    }
                }
            }
        }
    }
    if (renaming && list != null) {
        var name by remember { mutableStateOf(list.name) }
        var taken by remember { mutableStateOf(false) }
        AlertDialog(
            { renaming = false }, title = { FullRefreshRate(LocalSettings.current.fullRefreshRate); Text("Rename list") },
            text = { OutlinedTextField(name, { name = it.take(40); taken = false }, singleLine = true, isError = taken, supportingText = if (taken) ({ Text("Another list has that name") }) else null, textStyle = MaterialTheme.typography.bodyMedium) },
            confirmButton = { TextButton({ if (store.renameList(list.id, name)) renaming = false else taken = true }, enabled = name.isNotBlank()) { Text("Rename") } },
            dismissButton = { TextButton({ renaming = false }) { Text("Cancel") } },
        )
    }
    if (deleting && list != null) AlertDialog(
        { deleting = false }, title = { FullRefreshRate(LocalSettings.current.fullRefreshRate); Text("Delete “${list.name}”?") }, text = { Text("Its titles keep their status and progress." + if (LocalSyncer.current.connected.isEmpty()) "" else " The list is deleted on the services you sync with too.") },
        confirmButton = { TextButton({ deleting = false; onBack(); store.deleteList(list.id) }) { Text("Delete") } },
        dismissButton = { TextButton({ deleting = false }) { Text("Cancel") } },
    )
}
