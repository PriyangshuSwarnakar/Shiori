package app.shiori.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FormatListNumbered
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.shiori.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

sealed interface SynopsisState {
    object Loading : SynopsisState
    object Failed : SynopsisState
    class Ready(val extras: Extras) : SynopsisState
}

class DetailModel(private val data: AppData, uid: String) : ViewModel() {
    var details by mutableStateOf<AnimeDetails?>(null); private set
    var missing by mutableStateOf(false); private set
    var synopsis by mutableStateOf<SynopsisState>(SynopsisState.Loading); private set
    var media by mutableStateOf<Map<Long, Media>>(emptyMap()); private set
    /** Whether AniList has been asked, successfully or not. */
    var asked by mutableStateOf(false); private set
    var guide by mutableStateOf<WatchGuide?>(null); private set
    var similar by mutableStateOf<List<Anime>>(emptyList()); private set
    private var job: Job? = null

    init { show(uid) }

    /** Switches to another part of the series without leaving the page. */
    fun show(uid: String) {
        job?.cancel()
        job = viewModelScope.launch {
            val found = data.catalogue.details(uid)
            if (found == null) { missing = details == null; return@launch }
            synopsis = SynopsisState.Loading
            details = found
            if (guide == null) sort(found, complete = false)
            launch { loadSynopsis() }
            launch { similar = data.ai.advisor.similar(uid) }
            val ids = (found.series.mapNotNull { it.anilistId } + listOfNotNull(found.anilistId)).distinct()
            if (!asked || found.anilistId !in media) {
                val batch = data.online.media(ids)
                media = media + batch.media
                data.catalogue.learn((found.series.map { it.anime.uid to it.anilistId } + (uid to found.anilistId)).mapNotNull { (who, id) ->
                    val m = batch.media[id]
                    // Kept answers from before totals were asked for say nothing.
                    (m?.episodes ?: if (m?.nextAt != null) 0 else null)?.let { who to it }
                }.toMap())
                sort(found, batch.complete)
                asked = true
            }
        }
    }

    private fun sort(found: AnimeDetails, complete: Boolean) {
        if (found.series.isNotEmpty()) guide = watchGuide(found.series, media, found.anime.series, complete)
    }

    fun retry() { viewModelScope.launch { loadSynopsis() } }

    private suspend fun loadSynopsis() {
        val id = details?.kitsuId
        val anilist = details?.anilistId
        synopsis = SynopsisState.Loading
        synopsis = try {
            val extras = id?.let { data.online.extras(it) } ?: Extras()
            SynopsisState.Ready(if (extras.synopsis == null && anilist != null) extras.copy(synopsis = data.online.story(anilist)) else extras)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SynopsisState.Failed
        }
    }
}

private const val STAGES = 3

@Composable
fun DetailScreen(
    data: AppData, route: DetailRoute, tapped: Anime?, onOpen: OpenAnime, onGuide: (Anime) -> Unit, onResults: (ResultsRoute) -> Unit, onBack: () -> Unit,
) {
    val model = viewModel { DetailModel(data, route.uid) }
    val anime = (model.details?.anime ?: tapped)?.let(data.catalogue::current)
    val page = LocalPage.current
    val settled = page?.settled ?: true
    // Whatever is not there when the page starts to move waits until it has arrived, so that nothing jumps on the way.
    var details by remember { mutableStateOf(model.details) }
    var media by remember { mutableStateOf<Media?>(null) }
    var extras by remember { mutableStateOf<Extras?>(null) }
    val freshMedia = model.media[model.details?.anilistId]
    val freshExtras = (model.synopsis as? SynopsisState.Ready)?.extras
    LaunchedEffect(model.details, freshMedia, freshExtras, settled) {
        if (settled || page?.progress?.value == 0f) { details = model.details; media = freshMedia; extras = freshExtras }
        if (details != null) page?.ready()
    }
    // The rest is then added over a few frames instead of all in one.
    var stage by remember { mutableIntStateOf(if (settled) STAGES else 0) }
    LaunchedEffect(settled) { if (settled) while (stage < STAGES) { withFrameNanos { }; stage++ } }
    Box(Modifier.fillMaxSize()) {
            if (anime != null) {
                val scroll = rememberScrollState()
                Box(Modifier.fillMaxSize()) {
                    Backdrop(anime, Modifier.graphicsLayer { translationY = -(scroll.value / 4).toFloat() })
                    Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
                        Spacer(Modifier.statusBarsPadding().height(PosterTop))
                        Box(
                            Modifier.align(Alignment.CenterHorizontally).width(PosterWidth).aspectRatio(2f / 3f)
                                .shadow(24.dp, PosterShape).clip(PosterShape),
                        ) { Crossfade(anime, animationSpec = tween(320)) { Artwork(it, Modifier.fillMaxSize()) } }
                        when (val it = details) {
                            null -> Title(null, anime.title, emptyList())
                            else -> Content(it.copy(anime = data.catalogue.current(it.anime)), model, media, extras, data.catalogue.now, scroll, route.uid, stage, onOpen, onGuide, onResults)
                        }
                    }
                }
            } else if (model.missing) {
                Message("This title is no longer in the catalogue", "It may have been merged with another entry.", Modifier.align(Alignment.Center))
            }
            Box(
                Modifier.statusBarsPadding().padding(start = 16.dp, top = 8.dp).size(48.dp).fluidClick(CircleShape, "Back", depth = 0.14f, onClick = onBack)
                    .background(Color.Black.copy(alpha = 0.3f)).stillGlass(CircleShape), Alignment.Center,
            ) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = Color.White) }
    }
}

@Composable
private fun Backdrop(anime: Anime, modifier: Modifier) {
    val background = MaterialTheme.colorScheme.background
    Box(modifier.fillMaxWidth().fillMaxHeight(0.72f)) {
        // Blurred once when loaded. A live blur would be redone for every frame the page moves.
        Crossfade(rememberTone(anime.picture), animationSpec = tween(400)) { tone ->
            if (tone != null) Image(tone.blur, null, Modifier.fillMaxSize().padding(bottom = 8.dp), contentScale = ContentScale.Crop, filterQuality = FilterQuality.High)
        }
        // The fade is solid before the picture ends. If both ended together, the last row of pixels would
        // be half covered while scrolling and show as a line across the page.
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(0f to background.copy(alpha = 0.35f), 0.5f to background.copy(alpha = 0.55f), 0.96f to background),
            ),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
/** Grows softly when the English title arrives later than the rest. */
@Composable
private fun Title(english: String?, title: String, studios: List<String>, airs: String? = null) = Column(
    Modifier.fillMaxWidth().animateContentSize(LocalSettings.current.motion.spring(1f, 300f)).padding(horizontal = ScreenPadding).padding(top = 20.dp),
    Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally,
) {
    val typography = MaterialTheme.typography
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Text(english ?: title, style = typography.headlineMedium, textAlign = TextAlign.Center)
    if (english != null) Text(title, style = typography.bodyMedium, color = muted, textAlign = TextAlign.Center)
    if (studios.isNotEmpty()) Text(studios.take(2).joinToString(", "), style = typography.bodyMedium, color = muted, textAlign = TextAlign.Center)
    if (airs != null) Text(airs, style = typography.labelLarge, color = MaterialTheme.colorScheme.primary, textAlign = TextAlign.Center)
}

@Composable
private fun ColumnScope.Content(
    details: AnimeDetails, model: DetailModel, media: Media?, extras: Extras?, now: Season, scroll: androidx.compose.foundation.ScrollState, routeUid: String, stage: Int,
    onOpen: OpenAnime, onGuide: (Anime) -> Unit, onResults: (ResultsRoute) -> Unit,
) {
    val anime = details.anime
    val side = Modifier.padding(horizontal = ScreenPadding)
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val typography = MaterialTheme.typography
    val uri = LocalUriHandler.current
    val wantsEnglish = LocalSettings.current.englishTitles
    val english = (media?.englishTitle ?: extras?.englishTitle)?.takeIf { wantsEnglish && !it.equals(anime.title, ignoreCase = true) }

    val airs = media?.nextAt?.let { at -> remember(at) { nowSeconds().let { now -> if (at > now) "${if (anime.format == Format.MOVIE) "Comes out" else "Episode ${media.next} airs"} ${localDay(at).label(localDay(now)).let { if (it == "Today" || it == "Tomorrow") it.lowercase() else it }} at ${clockTime(at)}" else null } } }
    Title(english, anime.title, details.studios, airs)

    Row(side.padding(top = 20.dp).fillMaxWidth().stillGlass(RoundedCornerShape(24.dp)).padding(vertical = 16.dp, horizontal = 8.dp)) {
        Fact(anime.score?.oneDecimal() ?: "–", "Score", MaterialTheme.colorScheme.primary)
        if (anime.format == Format.MOVIE || anime.episodes == 1) Fact(details.minutes?.let(::duration) ?: "–", "Length")
        else Fact(if (anime.episodes > 0) "${anime.episodes}" else "–", details.minutes?.takeIf { anime.episodes > 0 }?.let { "× $it min" } ?: "Episodes")
        Fact(anime.format.label, details.season?.label ?: anime.year?.toString() ?: "No date")
        Fact(airingLabel(media?.status ?: details.rawStatus, details.season, now), "Status")
    }

    Tracking(anime, side.padding(top = 12.dp))

    Row(side.padding(top = 12.dp).fillMaxWidth(), Arrangement.spacedBy(12.dp)) {
        val trailer = media?.trailer ?: extras?.youtubeId?.let(Online::youtube)
        val looking = trailer == null && (stage == 0 || !model.asked || model.synopsis is SynopsisState.Loading)
        // Many older titles have no trailer on record, but there is often one to be found.
        ActionButton(Icons.Rounded.PlayArrow, if (trailer != null || looking) "Trailer" else "Find trailer", !looking) {
            uri.openUri(trailer ?: ("https://www.youtube.com/results?search_query=" + "${english ?: anime.title} anime trailer".urlEncoded()))
        }
        if (details.series.size > 1) ActionButton(Icons.Rounded.FormatListNumbered, "Watch order", true) { onGuide(anime) }
    }

    if (stage < 1) { Spacer(Modifier.height(600.dp)); return }
    val main = model.guide?.main.orEmpty()
    if (main.size > 1) Seasons(main, anime, model.media) { model.show(it.anime.uid) }

    Section("Synopsis", side)
    AnimatedContent(model.synopsis, transitionSpec = { fadeIn(tween(260)) togetherWith fadeOut(tween(120)) using SizeTransform(clip = false) }) { state ->
        when (state) {
            SynopsisState.Loading -> Box(side.fillMaxWidth().height(48.dp)) { LinearProgressIndicator(Modifier.width(96.dp)) }
            SynopsisState.Failed -> Row(side, verticalAlignment = Alignment.CenterVertically) {
                Text("Couldn't load it. Check your connection.", Modifier.weight(1f), style = typography.bodyMedium, color = muted)
                TextButton(model::retry) { Text("Try again") }
            }
            is SynopsisState.Ready -> {
                val text = state.extras.synopsis
                var open by remember { mutableStateOf(false) }
                if (text == null) Text("There is no synopsis for this title yet.", side, style = typography.bodyMedium, color = muted)
                else Text(
                    text, side.animateContentSize(LocalSettings.current.motion.spring(0.8f, 400f))
                        .clickable(null, null, onClickLabel = if (open) "Show less" else "Read all") { open = !open },
                    style = typography.bodyLarge, maxLines = if (open) Int.MAX_VALUE else 6, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }

    if (stage < 2) { Spacer(Modifier.height(600.dp)); return }

    if (anime.genres.isNotEmpty() || details.tags.isNotEmpty()) {
        var all by remember(anime.id) { mutableStateOf(false) }
        val tags = details.tags.filter { t -> anime.genres.none { it.label.equals(t.name, ignoreCase = true) } }
        val shown = if (all) tags else tags.filter { it.theme }.take(8)
        FlowRow(
            side.padding(top = 24.dp).animateContentSize(LocalSettings.current.motion.spring(0.8f, 400f)),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            anime.genres.forEach { GlassPill(it.label) { onResults(ResultsRoute(it.label, genre = it.name)) } }
            shown.forEach { GlassPill(it.name) { onResults(ResultsRoute(it.name, tagId = it.id)) } }
            if (tags.size > shown.size) GlassPill("+${tags.size - shown.size} more") { all = true }
        }
    }

    if (stage < 3) { Spacer(Modifier.height(600.dp)); return }

    // The rest of the series, by what it is to the main story.
    val scope = rememberCoroutineScope()
    model.guide?.parts.orEmpty().filterKeys { it != Part.Main }.forEach { (part, entries) ->
        Spacer(Modifier.height(20.dp))
        Shelf(part.label, entries.map { it.anime }, { picked, _ ->
            model.show(picked.uid)
            scope.launch { scroll.animateScrollTo(0) }
        }, origin = "part:$routeUid", cardWidth = 112.dp, hint = part.hint)
    }
    if (details.related.isNotEmpty()) {
        Spacer(Modifier.height(20.dp))
        Shelf("Also connected", details.related, onOpen, origin = "related:${anime.uid}", cardWidth = 112.dp)
    }
    if (model.similar.isNotEmpty()) {
        Spacer(Modifier.height(20.dp))
        Shelf("More like this", model.similar, onOpen, origin = "similar:${anime.uid}", cardWidth = 112.dp, stacked = LocalSettings.current.stacked)
    }
    // Latin-script names are stored first. Many differ only in case or punctuation, so show one of each.
    val otherNames = remember(details) {
        details.synonyms.distinctBy { Catalogue.words(it) }.filter { Catalogue.words(it) != Catalogue.words(anime.title) }
    }
    if (otherNames.isNotEmpty()) {
        Section("Also known as", side)
        Text(otherNames.take(8).joinToString("\n"), side, style = typography.bodyMedium, color = muted)
    }
    if (details.links.isNotEmpty()) {
        Section("Open on", side)
        FlowRow(side, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            details.links.forEach { GlassPill(it.service) { uri.openUri(it.url) } }
        }
    }
    Spacer(Modifier.navigationBarsPadding().height(32.dp))
}

/** Adds the title to the library, or shows where the user is with it. */
@Composable
private fun Tracking(anime: Anime, modifier: Modifier) {
    val store = LocalProfile.current
    val tracked = store.value.tracked[anime.uid]
    var editing by remember(anime.uid) { mutableStateOf(false) }
    if (tracked == null) FluidButton("Add to library", modifier.fillMaxWidth()) { store.status(anime, WatchStatus.Planned); editing = true }
    else Row(
        modifier.fillMaxWidth().fluidClick(RoundedCornerShape(24.dp), "Edit", depth = 0.03f) { editing = true }.stillGlass(RoundedCornerShape(24.dp))
            .padding(start = 18.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), Arrangement.spacedBy(5.dp)) {
            Text(tracked.status.label, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            Text(
                listOfNotNull(tracked.where(anime).takeIf { anime.episodes != 1 }, tracked.score?.let { "Your score $it" }).joinToString(" · ").ifEmpty { "Tap to rate or add to a list" },
                style = MaterialTheme.typography.bodySmall,
            )
            if (anime.episodes > 1) ProgressLine(tracked.part(anime), Modifier.fillMaxWidth())
        }
        if (anime.episodes == 0 || tracked.progress < anime.episodes) RoundButton(
            if (anime.episodes == 1) Icons.Rounded.Check else Icons.Rounded.Add, if (anime.episodes == 1) "Watched" else "One episode more", strong = true,
        ) { store.progress(anime, tracked.progress + 1) }
        else RoundButton(Icons.Rounded.Edit, "Edit") { editing = true }
    }
    if (editing) TrackSheet(anime) { editing = false }
}

/** Every season and film of the main story. Picking one changes the page in place. */
@Composable
private fun Seasons(main: List<Entry>, selected: Anime, media: Map<Long, Media>, onPick: (Entry) -> Unit) {
    val list = rememberLazyListState()
    val motion = LocalSettings.current.motion
    val at = main.indexOfFirst { it.anime.id == selected.id }
    LaunchedEffect(at) { if (at >= 0) list.animateScrollToItem(at, scrollOffset = -160) }
    val names = remember(main, media) { shortNames(main, media) }
    LazyRow(
        Modifier.padding(top = 24.dp), list, contentPadding = PaddingValues(horizontal = ScreenPadding),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        itemsIndexed(main, key = { _, e -> e.anime.id }) { i, entry ->
            val on = i == at
            val shape = RoundedCornerShape(20.dp)
            val edge by animateColorAsState(if (on) MaterialTheme.colorScheme.primary else Color.Transparent)
            val height by androidx.compose.animation.core.animateDpAsState(if (on) 84.dp else 76.dp, motion.spring(0.5f, 420f))
            Row(
                Modifier.height(84.dp).wrapContentHeight().fluidClick(shape) { onPick(entry) }.stillGlass(shape)
                    .border(2.dp, edge, shape).height(height).padding(8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Artwork(entry.anime, Modifier.fillMaxHeight().aspectRatio(0.72f).clip(RoundedCornerShape(13.dp)), showName = false)
                Column(Modifier.widthIn(max = 150.dp).padding(end = 8.dp)) {
                    Text(names[i], style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val tracked = LocalProfile.current.value.tracked[entry.anime.uid]?.takeIf { it.status != WatchStatus.Planned }
                    Text(
                        when {
                            tracked == null -> entry.anime.summary(short = true)
                            tracked.status == WatchStatus.Completed || entry.anime.episodes == 1 -> tracked.status.label
                            else -> "${tracked.status.label} · ${tracked.progress}${if (entry.anime.episodes > 0) "/${entry.anime.episodes}" else ""}"
                        },
                        style = MaterialTheme.typography.bodySmall, maxLines = 1,
                        color = if (tracked != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** "Season 2" rather than "Attack on Titan Season 2", when the first entry is "Attack on Titan". */
internal fun shortNames(entries: List<Entry>, media: Map<Long, Media>): List<String> {
    val names = entries.map { media[it.anilistId]?.englishTitle ?: it.anime.title }
    val stem = names.minByOrNull { it.length } ?: return names
    return names.map { name ->
        if (!name.startsWith(stem, ignoreCase = true) || name.length == stem.length) name
        else name.drop(stem.length).trim(' ', ':', '-', '–', '~', ',').ifEmpty { name }
            // "Fate/Zero" minus "Fate" or a leftover "!" would say nothing.
            .takeIf { short -> short.length > 1 && !name[stem.length].isLetterOrDigit() } ?: name
    }
}

@Composable
private fun RowScope.ActionButton(icon: ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    val alpha by androidx.compose.animation.core.animateFloatAsState(if (enabled) 1f else 0.5f)
    Row(
        Modifier.weight(1f).graphicsLayer { this.alpha = alpha }.fluidClick(CircleShape, enabled = enabled, depth = 0.08f, onClick = onClick)
            .stillGlass(CircleShape).heightIn(min = 52.dp).padding(horizontal = 12.dp),
        Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
        Text(label, style = MaterialTheme.typography.titleSmall, maxLines = 1)
    }
}

private fun duration(minutes: Int) = if (minutes < 60) "$minutes min" else "${minutes / 60} h ${minutes % 60} m"

internal fun String.urlEncoded(): String = encodeToByteArray().joinToString("") { b ->
    val c = b.toInt().toChar()
    if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9') c.toString() else "%" + b.toUByte().toString(16).uppercase().padStart(2, '0')
}

@Composable
private fun Section(title: String, modifier: Modifier) =
    Text(title, modifier.padding(top = 28.dp, bottom = 8.dp), style = MaterialTheme.typography.titleLarge)

@Composable
private fun RowScope.Fact(value: String, label: String, color: Color = MaterialTheme.colorScheme.onSurface) {
    // Shrinks to fit instead of breaking onto a second line.
    @Composable
    fun Line(text: String, style: TextStyle, tint: Color) = Text(
        text, style = style.merge(textAlign = TextAlign.Center), color = tint, maxLines = 1, softWrap = false,
        autoSize = TextAutoSize.StepBased(9.sp, style.fontSize, 0.5.sp),
    )
    Column(Modifier.weight(1f).padding(horizontal = 4.dp), Arrangement.spacedBy(2.dp), Alignment.CenterHorizontally) {
        Line(value, MaterialTheme.typography.titleMedium, color)
        Line(label, MaterialTheme.typography.bodySmall, MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
