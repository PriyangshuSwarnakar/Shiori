package app.shiori.ui

import org.jetbrains.compose.resources.painterResource
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.foundation.Image
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.shiori.data.*
import coil3.compose.AsyncImage
import kotlin.math.roundToInt

val PosterShape = RoundedCornerShape(16.dp)
val ScreenPadding = 20.dp
val LocalNow = staticCompositionLocalOf<Season> { error("No season") }

/** Room to scroll clear of the floating navigation bar. */
val BarClearance = 116.dp

fun Double.oneDecimal(): String = (this * 10).roundToInt().let { "${it / 10}.${it % 10}" }

/** "Movie · 1998", "TV · 24 episodes · 2011" */
fun Anime.summary(short: Boolean = false): String = listOfNotNull(
    format.label.takeIf { format != Format.UNKNOWN },
    episodes.takeIf { it > 1 }?.let { "$it ${if (short) "ep" else "episodes"}" },
    year?.toString(),
).joinToString(" · ")

/** Artwork over a colour of its own, which stays when there is no picture or no connection. */
@Composable
fun Artwork(anime: Anime, modifier: Modifier = Modifier, showName: Boolean = true) {
    var loaded by remember(anime.picture) { mutableStateOf(false) }
    val hue = (anime.id * 47 % 360).toFloat()
    Box(
        modifier.background(
            Brush.linearGradient(listOf(Color.hsl(hue, 0.42f, 0.36f), Color.hsl((hue + 40) % 360, 0.5f, 0.13f))),
        ),
    ) {
        if (!loaded && showName) {
            Text(
                anime.title, Modifier.align(Alignment.BottomStart).padding(12.dp),
                style = MaterialTheme.typography.titleSmall, color = Color.White.copy(alpha = 0.85f),
                maxLines = 5, overflow = TextOverflow.Ellipsis,
            )
        }
        // Falls back to the small poster where the sharper one does not exist.
        var picture by remember(anime.picture) { mutableStateOf(sharp(anime.picture)) }
        AsyncImage(
            picture, contentDescription = null, Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop, onSuccess = { loaded = true }, onError = { if (picture != anime.picture) picture = anime.picture },
        )
    }
}

/** Opens a title. The second value names where it was tapped, so that its poster can travel from there. */
typealias OpenAnime = (Anime, String?) -> Unit

/** The bundled address leads to a small poster. MyAnimeList keeps a sharper one next to it. */
fun sharp(picture: String?): String? =
    if (picture != null && "cdn.myanimelist.net" in picture && picture.endsWith(".jpg") && !picture.endsWith("l.jpg")) picture.removeSuffix(".jpg") + "l.jpg" else picture

/** Artwork that fades into a shade of itself, with the title on top. */
@Composable
fun PosterCard(
    anime: Anime, origin: String, onOpen: OpenAnime, modifier: Modifier = Modifier, stacked: Boolean = false, showStatus: Boolean = true,
    compact: Boolean = LocalSettings.current.posters != PosterSize.Large,
) {
    val settings = LocalSettings.current
    val on = settings.captions == Captions.On
    val poster = @Composable { m: Modifier -> Poster(anime, origin, onOpen, m, stacked, showStatus, compact, on) }
    if (settings.captions != Captions.Below) return poster(modifier)
    Column(modifier, Arrangement.spacedBy(6.dp)) {
        poster(Modifier.fillMaxWidth())
        val small = MaterialTheme.typography.let { if (compact) it.titleSmall.copy(fontSize = it.titleSmall.fontSize * 0.94f) else it.titleSmall }
        // Always two lines, so that rows of a grid line up.
        Text(anime.title, Modifier.padding(horizontal = 2.dp), style = small, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Poster(anime: Anime, origin: String, onOpen: OpenAnime, modifier: Modifier, stacked: Boolean, showStatus: Boolean, compact: Boolean, caption: Boolean) {
    val settings = LocalSettings.current
    val shape = remember(settings.corners) { RoundedCornerShape(settings.corners.dp) }
    val shade by animateColorAsState(rememberTone(anime.picture)?.shade ?: Color(0xFF17171A), tween(300))
    val tracked = LocalProfile.current.value.tracked[anime.uid]
    val typography = MaterialTheme.typography
    Box(modifier.travels("$origin/${anime.uid}", settings.corners.dp).fluidClick(shape, if (caption) null else anime.title, depth = 0.05f) { onOpen(anime, origin) }.aspectRatio(2f / 3f)) {
        Artwork(anime, Modifier.fillMaxSize(), showName = false)
        Box(
            Modifier.fillMaxSize().drawWithCache {
                val top = Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.34f), 0.24f to Color.Transparent)
                val bottom = Brush.verticalGradient(
                    0.4f to shade.copy(alpha = 0f), 0.62f to shade.copy(alpha = 0.72f), 0.8f to shade.copy(alpha = 0.96f), 1f to shade,
                )
                onDrawBehind { if (settings.badges) drawRect(top); if (caption) drawRect(bottom) }
            }.border(1.dp, CardEdge, shape),
        )
        if (settings.badges) Row(Modifier.fillMaxWidth().padding(if (compact) 7.dp else 9.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            val note = tracked?.status?.takeIf { showStatus && it != WatchStatus.Planned }?.label ?: anime.highlight(LocalNow.current)
            if (note != null) Badge(note, filled = true)
            Spacer(Modifier.weight(1f))
            // Small cards have room for one badge.
            if (!compact || note == null) Badge(if (stacked && anime.seriesSize > 1) "${anime.seriesSize} parts" else anime.format.label, filled = false)
        }
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = if (compact) 6.dp else 12.dp).padding(bottom = if (compact) 9.dp else 13.dp),
            Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally,
        ) {
            if (caption) Text(
                anime.title, style = if (compact) typography.titleSmall.copy(fontSize = typography.titleSmall.fontSize * 0.94f) else typography.titleMedium,
                color = Color.White, textAlign = TextAlign.Center, maxLines = if (compact) 2 else 3, overflow = TextOverflow.Ellipsis,
            )
            if (caption) Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                val kind = anime.genres.firstOrNull()?.label ?: anime.year?.toString() ?: anime.format.label
                val line = if (compact) typography.bodySmall.copy(fontSize = typography.bodySmall.fontSize * 0.93f) else typography.bodySmall
                Text(if (anime.score == null || compact) kind else "$kind ·", Modifier.weight(1f, fill = false), style = line, color = Color.White.copy(alpha = 0.78f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (anime.score != null) {
                    Icon(Icons.Rounded.Star, null, Modifier.size(14.dp), tint = Color.White.copy(alpha = 0.78f))
                    Text(anime.score.oneDecimal(), style = line, color = Color.White.copy(alpha = 0.78f), maxLines = 1)
                }
            }
            if (tracked?.status == WatchStatus.Watching && anime.episodes > 0) ProgressLine(tracked.part(anime), Modifier.fillMaxWidth().padding(top = 2.dp))
        }
    }
}

/** The columns of every grid. Turned or folded open, a phone gets as many more as fit at the same size. */
fun Settings.cells(rows: Boolean = true): GridCells = when {
    asRows && rows -> GridCells.Fixed(1)
    columns == 0 -> GridCells.Adaptive(posters.grid.dp)
    else -> object : GridCells {
        override fun Density.calculateCrossAxisCellSizes(availableSize: Int, spacing: Int): List<Int> {
            val wide = availableSize.toDp()
            val n = if (wide > 520.dp) (columns * (wide / 372.dp)).roundToInt() else columns
            val room = (availableSize - spacing * (n - 1)).coerceAtLeast(n)
            return List(n) { room / n + if (it < room % n) 1 else 0 }
        }
    }
}

/** One title in a grid, as a poster or as a line, whichever was chosen. */
@Composable
fun GridCard(anime: Anime, onOpen: OpenAnime, modifier: Modifier = Modifier, stacked: Boolean = false, showStatus: Boolean = true) {
    val settings = LocalSettings.current
    if (settings.asRows) return Hit(anime, stacked, modifier, origin = "grid", inset = 0.dp) { onOpen(anime, "grid") }
    PosterCard(anime, "grid", onOpen, modifier, stacked, showStatus, compact = if (settings.columns == 0) settings.posters != PosterSize.Large else settings.columns > 2)
}

private val CardEdge = Brush.verticalGradient(0f to Color.White.copy(alpha = 0.42f), 0.4f to Color.White.copy(alpha = 0.12f), 1f to Color.White.copy(alpha = 0.05f))

@Composable
private fun Badge(text: String, filled: Boolean) {
    val shape = RoundedCornerShape(6.dp)
    Text(
        text, (if (filled) Modifier.background(Color(0xE6F1F1F4), shape) else Modifier.background(Color(0x66000000), shape).border(1.dp, Color.White.copy(alpha = 0.55f), shape))
            .padding(horizontal = 7.dp, vertical = 3.dp),
        style = MaterialTheme.typography.labelSmall, color = if (filled) Color(0xFF17171A) else Color.White, maxLines = 1, softWrap = false,
    )
}

@Composable
fun ShelfTitle(title: String, hint: String? = null, onMore: (() -> Unit)? = null) = Row(
    Modifier.fillMaxWidth()
        .then(if (onMore != null) Modifier.fluidClick(RectangleShape, "See all", depth = 0.03f, onClick = onMore) else Modifier)
        .heightIn(min = 48.dp).padding(horizontal = ScreenPadding).padding(bottom = 10.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) {
        Text(title, style = MaterialTheme.typography.titleLarge)
        if (hint != null) Text(hint, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (onMore != null) Box(Modifier.size(34.dp).background(MaterialTheme.colorScheme.surfaceContainer, CircleShape), Alignment.Center) {
        Icon(Icons.Rounded.ChevronRight, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun Shelf(
    title: String, items: List<Anime>, onOpen: OpenAnime, origin: String = title, cardWidth: Dp = LocalSettings.current.posters.shelf.dp,
    stacked: Boolean = false, showStatus: Boolean = true, hint: String? = null, onMore: (() -> Unit)? = null,
) = Column {
    ShelfTitle(title, hint, onMore)
    LazyRow(contentPadding = PaddingValues(horizontal = ScreenPadding), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items(items, key = { it.id }) { PosterCard(it, origin, onOpen, Modifier.width(cardWidth), stacked, showStatus) }
    }
}

/** The user's picture: a built-in face, a photo of their own or a poster. */
@Composable
fun Avatar(person: Person, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    val face = Face.of(person.picture)
    val fill = face?.let { SolidColor(Color(it.colour)) } ?: Brush.linearGradient(listOf(scheme.primary, scheme.primaryContainer))
    Box(modifier.clip(CircleShape).background(fill), Alignment.Center) {
        if (face != null) Image(painterResource(face.image), null, Modifier.fillMaxSize(0.8f))
        else AsyncImage(sharp(person.picture!!), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alignment = BiasAlignment(0f, -0.6f))
    }
}

/** For the details page, whose backdrop is blurred already. */
@Composable
fun GlassPill(text: String, onClick: () -> Unit) {
    Box(
        Modifier.fluidClick(CircleShape, depth = 0.1f, onClick = onClick).stillGlass(CircleShape).heightIn(min = 40.dp)
            .padding(horizontal = 16.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = MaterialTheme.typography.labelLarge) }
}

/** The floating bar at the top of a screen. */
@Composable
fun GlassTopBar(title: String, onBack: () -> Unit, modifier: Modifier = Modifier, detail: String? = null, actions: @Composable RowScope.() -> Unit = {}) {
    Row(
        modifier.statusBarsPadding().padding(top = 8.dp).padding(horizontal = 12.dp).fillMaxWidth().heightIn(min = 56.dp)
            .glass(RoundedCornerShape(28.dp), dense = true).padding(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
        Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (detail != null) Text(
                detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        actions()
    }
}

@Composable
fun Message(title: String, detail: String, modifier: Modifier = Modifier, action: @Composable () -> Unit = {}) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 40.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        Text(
            detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        action()
    }
}
