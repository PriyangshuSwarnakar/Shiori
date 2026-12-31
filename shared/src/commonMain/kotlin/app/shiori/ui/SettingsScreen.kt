package app.shiori.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.shiori.data.*
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

const val VERSION = "0.8.0"

/** The pages behind the Profile tab, in the order they are listed. */
enum class Topic(val label: String, val detail: String, val icon: ImageVector) {
    Accounts("Accounts and sync", "AniList and MyAnimeList", Icons.Rounded.Sync),
    Transfer("Export and import", "Move your whole profile to another device", Icons.Rounded.SwapVert),
    Ai("AI", "Suggestions and search by description", Icons.Rounded.AutoAwesome),
    Home("Home screen", "Shelves, their order and the banner", Icons.Rounded.ViewDay),
    Appearance("Appearance", "Colours, glass, text size and fonts", Icons.Rounded.Palette),
    Layout("Layout", "Grid, posters and what is on them", Icons.Rounded.GridView),
    Motion("Motion", "Animations and refresh rate", Icons.Rounded.Animation),
    Catalogue("Catalogue", "New anime, stacking and English titles", Icons.Rounded.AutoStories),
    Storage("Storage", "Saved details and resetting", Icons.Rounded.Storage),
    About("About", "Version, sources and licences", Icons.Rounded.Info),
}

@Composable
fun ProfileScreen(store: SettingsStore, onOpen: (Route) -> Unit) {
    val profile = LocalProfile.current
    val person = profile.value.person
    val tracked = profile.value.tracked
    val synced = LocalSyncer.current.connected
    val cards = LocalCards.current
    LaunchedEffect(tracked.keys) { cards.load(tracked.keys) }
    var editing by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(28.dp)
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).statusBarsPadding().padding(horizontal = 16.dp).padding(top = 24.dp, bottom = BarClearance),
        Arrangement.spacedBy(14.dp),
    ) {
        Text("Profile", Modifier.padding(start = 4.dp, bottom = 4.dp), style = MaterialTheme.typography.displaySmall)
        Column(Modifier.fillMaxWidth().fluidClick(shape, "Edit profile", depth = 0.03f) { editing = true }.background(MaterialTheme.colorScheme.surfaceContainer).padding(18.dp), Arrangement.spacedBy(18.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Avatar(person, Modifier.size(68.dp))
                Column(Modifier.weight(1f)) {
                    Text(person.name.ifBlank { "Your profile" }, style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        if (person.name.isBlank()) "Tap to choose a name and picture" else if (synced.isEmpty()) "Kept on this device" else "Synced with " + synced.joinToString(" and ") { it.label },
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(Icons.Rounded.Edit, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val hours = tracked.entries.sumOf { (uid, t) -> t.progress * cards.minutes(uid) } / 60
            val scores = tracked.values.mapNotNull { it.score }
            Row {
                Stat("${tracked.size}", if (tracked.size == 1) "title" else "titles")
                Stat("${tracked.values.sumOf { it.progress }}", "episodes")
                Stat(if (hours >= 48) "${hours / 24}" else "$hours", if (hours >= 48) "days" else "hours")
                Stat(if (scores.isEmpty()) "–" else scores.average().oneDecimal(), "mean score")
            }
        }
        if (profile.unsaved) Text(
            "Your last change could not be saved. Free up some space on this phone.",
            Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
        )
        Column(Modifier.clip(shape).background(MaterialTheme.colorScheme.surfaceContainer)) {
            PageRow(Icons.Rounded.BarChart, "Stats", "Hours, favourite genres and your years in anime") { onOpen(StatsRoute) }
            HorizontalDivider(Modifier.padding(start = 76.dp), color = Color.White.copy(alpha = 0.06f))
            PageRow(Icons.Rounded.CalendarMonth, "Calendar", "When new episodes come out") { onOpen(CalendarRoute) }
        }
        for (group in listOf(listOf(Topic.Accounts, Topic.Ai, Topic.Transfer), listOf(Topic.Home, Topic.Layout, Topic.Appearance, Topic.Motion), listOf(Topic.Catalogue, Topic.Storage, Topic.About))) {
            Column(Modifier.clip(shape).background(MaterialTheme.colorScheme.surfaceContainer)) {
                group.forEachIndexed { i, page ->
                    if (i > 0) HorizontalDivider(Modifier.padding(start = 76.dp), color = Color.White.copy(alpha = 0.06f))
                    PageRow(page.icon, page.label, page.detail) { onOpen(SettingsRoute(page)) }
                }
            }
        }
    }
    if (editing) PersonSheet { editing = false }
}

@Composable
private fun PageRow(icon: ImageVector, label: String, detail: String, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().fluidClick(RectangleShape, depth = 0.03f, onClick = onClick).padding(horizontal = 16.dp, vertical = 14.dp),
    Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
) {
    Box(Modifier.size(44.dp).background(MaterialTheme.colorScheme.surfaceContainerHighest, RoundedCornerShape(14.dp)), Alignment.Center) { Icon(icon, null, Modifier.size(23.dp)) }
    Box(Modifier.weight(1f)) { Label(label, detail) }
    Icon(Icons.Rounded.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun RowScope.Stat(value: String, label: String) = Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
    Text(value, style = MaterialTheme.typography.titleLarge, maxLines = 1)
    Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PersonSheet(onClose: () -> Unit) {
    val store = LocalProfile.current
    val person = store.value.person
    var name by remember { mutableStateOf(person.name) }
    fun save() { store.person(store.value.person.copy(name = name.trim())); onClose() }
    fun picture(new: String) = store.person(store.value.person.copy(picture = new))
    var problem by remember { mutableStateOf(false) }
    val choosePhoto = rememberPhotoPicker { jpeg -> problem = jpeg == null; if (jpeg != null) picture(Person.photo(jpeg)) }
    val uids = remember { store.value.tracked.entries.sortedByDescending { it.value.score ?: 0 }.map { it.key }.take(24) }
    val posters = cardsOf(uids).filter { it.picture != null }
    Sheet({ save() }) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp), Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally) {
            Avatar(person, Modifier.size(112.dp))
            FluidButton("Choose a photo", strong = false, onClick = choosePhoto)
            if (problem) Text("That file could not be read as a picture.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            OutlinedTextField(
                name, { name = it.take(40) }, Modifier.fillMaxWidth().padding(horizontal = 24.dp), singleLine = true, shape = RoundedCornerShape(28.dp),
                textStyle = MaterialTheme.typography.bodyMedium, placeholder = { Text("Your name", style = MaterialTheme.typography.bodyMedium) },
            )
            val current = Face.of(person.picture)
            for ((title, faces) in listOf("Animals" to Face.entries.filter { it.animal }, "People" to Face.entries.filter { !it.animal })) {
                PictureRow(title) { items(faces) { f -> Choice(f.picture, current == f, f.label) { picture(f.picture) } } }
            }
            if (posters.isNotEmpty()) PictureRow("From your library") {
                items(posters, key = { it.uid }) { a -> Choice(a.picture!!, person.picture == a.picture, a.title) { picture(a.picture) } }
            }
            FluidButton("Done", Modifier.fillMaxWidth().padding(horizontal = 24.dp)) { save() }
        }
    }
}

@Composable
internal fun PictureRow(title: String, content: LazyListScope.() -> Unit) = Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
    Text(title, Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), content = content)
}

@Composable
internal fun Choice(picture: String, on: Boolean, label: String, onPick: () -> Unit) = Box(
    Modifier.size(70.dp).fluidClick(CircleShape, label, Role.RadioButton, depth = 0.14f, onClick = onPick).semantics { contentDescription = label; selected = on }
        .then(if (on) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, CircleShape) else Modifier).padding(5.dp),
) { Avatar(Person(picture = picture), Modifier.fillMaxSize()) }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(page: Topic, data: AppData, store: SettingsStore, onBack: () -> Unit) {
    val s = store.value
    val backdrop = rememberHazeState()
    CompositionLocalProvider(LocalBackdrop provides backdrop) {
        Box(Modifier.fillMaxSize()) {
            Column(
                Modifier.fillMaxSize().hazeSource(backdrop).verticalScroll(rememberScrollState()).statusBarsPadding()
                    .padding(horizontal = 16.dp).padding(top = 84.dp, bottom = BarClearance),
                Arrangement.spacedBy(14.dp),
            ) {
                when (page) {
                    Topic.Accounts -> AccountsPage()
                    Topic.Transfer -> Transfer(store)
                    Topic.Appearance -> {
                        Group("Colour") {
                            Line("Accent colour") {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    val wallpaper = wallpaperAccent()
                                    Accent.entries.filter { it != Accent.Wallpaper || wallpaper != null }.forEach { accent ->
                                        val on = accent == s.accent
                                        val corner by animateDpAsState(if (on) 14.dp else 24.dp, s.motion.spring(0.45f, 420f))
                                        val shape = RoundedCornerShape(corner.coerceAtLeast(0.dp))
                                        Box(
                                            Modifier.size(48.dp).fluidClick(shape, accent.label, Role.RadioButton, depth = 0.14f) { store.update { it.copy(accent = accent) } }
                                                .semantics { contentDescription = accent.label; selected = on }
                                                .background(if (accent == Accent.Wallpaper) wallpaper!! else accent.color())
                                                .then(if (on) Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, shape) else Modifier),
                                        )
                                    }
                                }
                            }
                            Switch("Pure black background", "Saves power on OLED screens", s.black) { on -> store.update { it.copy(black = on) } }
                        }
                        Group("Glass and text") {
                            Slide("Text size", s.textScale, 0.85f..1.3f, 8) { v -> store.update { it.copy(textScale = v) } }
                            Slide("Glass blur", s.glass, 0f..1.5f, 14, zero = "Off") { v -> store.update { it.copy(glass = v) } }
                        }
                        Group("Fonts") {
                            Text(
                                "Cabin and Rokkitt stand in for Gill Sans and Rockwell, which are sold by Monotype and cannot be included. " +
                                    "If you have those as .ttf or .otf files, choose them here.",
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            FontSlot.entries.forEach { slot -> FontLine(slot, store) }
                        }
                    }
                    Topic.Storage -> Stored(data, store)
                    Topic.About -> About(data)
                    Topic.Ai -> AiPage(data.ai)
                    Topic.Home -> HomePage(data.catalogue, store)
                    Topic.Layout -> LayoutPage(data.catalogue, store)
                    Topic.Motion -> Group {
                        Line("Animations") { LiquidChoice(MotionLevel.entries, s.motion, { it.label }, Modifier.fillMaxWidth()) { m -> store.update { it.copy(motion = m) } } }
                        Switch("Highest refresh rate", "Ask the screen for its fastest mode. Uses more battery", s.fullRefreshRate) { on ->
                            store.update { it.copy(fullRefreshRate = on) }
                        }
                        Switch("Show frame rate", "A small counter in the corner, to see how fast your screen really runs", s.showFrameRate) { on ->
                            store.update { it.copy(showFrameRate = on) }
                        }
                    }
                    Topic.Catalogue -> Group("New anime") { NewAnime(data.updates) }
                }
                if (page == Topic.Catalogue) Group {
                        Switch("Stack series", "One card for all seasons, films and spin-offs", s.stacked) { on -> store.update { it.copy(stacked = on) } }
                        Switch("English titles", "On details and watch orders, where known", s.englishTitles) { on -> store.update { it.copy(englishTitles = on) } }
                }
            }
            GlassTopBar(page.label, onBack)
        }
    }
}

@Composable
private fun NewAnime(updates: Updates) {
    val scope = rememberCoroutineScope()
    val today = remember { Day.today() }
    val s = updates.state
    val last = if (s.checked == 0L) "Not checked yet" else "Checked " + localDay(s.checked).label(today).let { if (it == "Today" || it == "Yesterday") it.lowercase() else "on $it" }
    Label(
        "Once a day from AniList",
        when {
            updates.busy -> "Looking for new anime. The first time takes about a minute and a half."
            updates.failed -> "It did not finish. What was found is kept, and Shiori tries again later."
            else -> last + if (s.added > 0) ". ${s.added} new since the catalogue that came with the app" else ""
        },
    )
    if (updates.busy) LinearProgressIndicator(Modifier.fillMaxWidth()) else FluidButton("Check now", strong = false) { scope.launch { updates.run(force = true) } }
}

@Composable
private fun Stored(data: AppData, store: SettingsStore) {
    val s = store.value
    val scope = rememberCoroutineScope()
    var kept by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(Unit) { kept = data.online.keptCount() }
    Group {
        Line("Saved synopses and series", kept?.let { if (it == 0) "Nothing saved yet" else "$it titles, readable offline" }) {
            FluidButton("Clear saved details", strong = false, enabled = (kept ?: 0) > 0) { scope.launch { data.online.clear(); kept = data.online.keptCount() } }
        }
        FluidButton("Reset all settings", strong = false, enabled = s != Settings(since = s.since)) {
            FontSlot.entries.forEach(store::standardFont)
            store.update { Settings() }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun About(data: AppData) {
    var updated by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { updated = data.catalogue.lastUpdate() }
    Group {
        val uri = LocalUriHandler.current
        Text("Shiori $VERSION", style = MaterialTheme.typography.titleMedium)
        Text(
            "Catalogue from $updated, by anime-offline-database under the ODbL. Newer titles, series relations, trailers and airing times from AniList. Synopses from Kitsu and AniList. " +
                "AI packs: all-MiniLM-L6-v2 from sentence-transformers, Apache 2.0, and bge-small-en-v1.5 from BAAI, MIT licence. " +
                "Fonts: Poppins, Cabin and Rokkitt under the SIL Open Font License. Faces: Fluent Emoji by Microsoft, MIT licence.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FluidChip("Dataset", false) { uri.openUri("https://github.com/manami-project/anime-offline-database") }
            FluidChip("Kitsu", false) { uri.openUri("https://kitsu.app") }
            FluidChip("AniList", false) { uri.openUri("https://anilist.co") }
        }
    }
}

@Composable
private fun Transfer(store: SettingsStore) {
    val profile = LocalProfile.current
    val syncer = LocalSyncer.current
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    var note by remember { mutableStateOf<String?>(null) }
    var offered by remember { mutableStateOf<ProfileFile?>(null) }
    val save = rememberFileSaver({ ProfileFile.export(profile.value, store.value) }) { ok -> note = if (ok) "Saved. Open that file in Shiori on the other device." else "The file could not be saved there." }
    val open = rememberFilePicker { _, bytes ->
        note = null
        try { offered = ProfileFile.read(bytes) } catch (e: IllegalArgumentException) { note = e.message }
    }
    Group("Export") {
        Text("Puts your name, picture, library, progress, scores, lists, settings and fonts into one file. Sign-ins to AniList and MyAnimeList and the key to your own AI stay on this device.", style = MaterialTheme.typography.bodyMedium, color = muted)
        FluidButton("Export profile", Modifier.fillMaxWidth()) {
            note = null
            val name = profile.value.person.name.filter { it.isLetterOrDigit() }.ifEmpty { "profile" }
            save("shiori-$name-${dateOf(nowSeconds())}.json")
        }
    }
    Group("Import") {
        Text("Opens a file exported on another device. You can look at what is in it before anything changes.", style = MaterialTheme.typography.bodyMedium, color = muted)
        FluidButton("Choose a file", Modifier.fillMaxWidth(), strong = false, onClick = open)
    }
    note?.let { Text(it, Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary) }

    offered?.let { file ->
        val theirs = remember(file) { file.checkedProfile() }
        AlertDialog(
            { offered = null },
            title = { FullRefreshRate(LocalSettings.current.fullRefreshRate); Text(theirs.person.name.ifBlank { "Unnamed profile" }) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("${contents(theirs)}, exported on ${dateOf(file.exported)}.", style = MaterialTheme.typography.bodyLarge)
                    Text("Combine keeps your settings and joins both libraries. Where both have a title, the newer change wins.", style = MaterialTheme.typography.bodyMedium)
                    Text("Replace removes your ${contents(profile.value)} and takes over everything, settings included.", style = MaterialTheme.typography.bodyMedium)
                }
            },
            confirmButton = { TextButton({ profile.replace(profile.value.merge(theirs)); offered = null; note = "Combined with your library." }) { Text("Combine") } },
            dismissButton = {
                Row {
                    TextButton({ offered = null }) { Text("Cancel") }
                    TextButton({ syncer.forget(); profile.replace(theirs); file.applySettings(store, ::checkFont); offered = null; note = "Your profile was replaced." }) { Text("Replace") }
                }
            },
        )
    }
}

private fun contents(p: Profile): String {
    fun count(n: Int, one: String) = if (n == 1) "1 $one" else "$n ${one}s"
    return "${count(p.tracked.size, "title")} and ${count(p.lists.size, "list")}"
}

/** 2026-12-30 */
private fun dateOf(seconds: Long) = kotlin.time.Instant.fromEpochSeconds(seconds).toString().take(10)

@Composable
internal fun Group(title: String? = null, content: @Composable ColumnScope.() -> Unit) = Column(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(MaterialTheme.colorScheme.surfaceContainer).padding(20.dp),
    Arrangement.spacedBy(20.dp),
) {
    if (title != null) Text(title, style = MaterialTheme.typography.titleLarge)
    content()
}

@Composable
internal fun Label(title: String, detail: String?, style: TextStyle = MaterialTheme.typography.labelLarge) = Column {
    Text(title, style = style)
    if (detail != null) Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun Line(title: String, detail: String? = null, content: @Composable () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
    Label(title, detail)
    content()
}

@Composable
internal fun Switch(title: String, detail: String, on: Boolean, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().fluidClick(RectangleShape, role = Role.Switch, depth = 0.03f) { onChange(!on) }.heightIn(min = 48.dp),
    Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
) {
    Box(Modifier.weight(1f)) { Label(title, detail) }
    Switch(on, null)
}

@Composable
internal fun Slide(title: String, value: Float, range: ClosedFloatingPointRange<Float>, steps: Int, zero: String? = null, onChange: (Float) -> Unit) {
    // Applied on release: restyling the whole app on every step of a drag would stutter.
    var dragged by remember(value) { mutableFloatStateOf(value) }
    Column {
        Row {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            val percent = (dragged * 100).roundToInt()
            Text(if (percent == 0 && zero != null) zero else "$percent%", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
        Slider(dragged, { dragged = it }, Modifier.semantics { contentDescription = title }, valueRange = range, steps = steps, onValueChangeFinished = { onChange(dragged) })
    }
}

@Composable
private fun FontLine(slot: FontSlot, store: SettingsStore) {
    val custom = store.value.fonts[slot]
    var failed by remember { mutableStateOf(false) }
    val pick = rememberFilePicker { name, bytes ->
        failed = runCatching { store.useFont(slot, name.substringBeforeLast('.'), bytes, ::checkFont) }.isFailure
    }
    val style = when (slot) {
        FontSlot.Text -> MaterialTheme.typography.labelLarge
        FontSlot.Bold -> MaterialTheme.typography.titleMedium
        FontSlot.Reading -> MaterialTheme.typography.bodyLarge
    }
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { Label(slot.label, if (failed) "That file isn't a usable font" else custom?.name ?: slot.standard, style) }
        if (custom != null) FluidChip("Undo", false) { failed = false; store.standardFont(slot) }
        FluidChip("Choose file", false, pick)
    }
}
