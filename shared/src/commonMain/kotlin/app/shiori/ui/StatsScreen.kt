package app.shiori.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.shiori.data.*
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlin.math.roundToInt

/** "45 min", "26 h". */
internal fun spent(minutes: Int): String = if (minutes < 60) "$minutes min" else "${(minutes / 60.0).roundToInt()} h"
private fun count(n: Int, one: String, more: String = one + "s") = "$n ${if (n == 1) one else more}"

@Composable
fun StatsScreen(data: AppData, onOpen: OpenAnime, thisYear: Int = remember { Day.today().year }, onBack: () -> Unit) {
    val profile = LocalProfile.current.value
    var year by rememberSaveable { mutableStateOf<Int?>(null) }
    val years = remember(profile) { (Stats.years(profile) + thisYear).distinct().sortedDescending() }
    val known by produceState<Map<String, Stats.Known>?>(null, profile.tracked.keys) {
        val studios = data.catalogue.studiosOf(profile.tracked.keys)
        value = data.catalogue.byUid(profile.tracked.keys).mapValues { (uid, v) -> Stats.Known(v.first, v.second, studios[uid].orEmpty()) }
    }
    val books = known
    val stats = remember(profile, books, year) { books?.let { Stats.of(profile, it, year) } }
    val backdrop = rememberHazeState()
    CompositionLocalProvider(LocalBackdrop provides backdrop) {
        Box(Modifier.fillMaxSize()) {
            Column(
                Modifier.fillMaxSize().hazeSource(backdrop).verticalScroll(rememberScrollState()).statusBarsPadding().padding(top = 84.dp, bottom = BarClearance),
                Arrangement.spacedBy(14.dp),
            ) {
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
                    FluidChip("All time", year == null) { year = null }
                    years.forEach { y -> FluidChip("$y", year == y) { year = y } }
                }
                if (stats != null && books != null) Page(stats, books, year, onOpen)
            }
            GlassTopBar("Stats", onBack)
        }
    }
}

@Composable
private fun Page(stats: Stats, known: Map<String, Stats.Known>, year: Int?, onOpen: OpenAnime) {
    if (stats.titles == 0) {
        if (year == null) Message("Nothing to count yet", "Mark some episodes as watched, or sync with AniList or MyAnimeList.")
        else Message("Nothing finished in $year", if (stats.undated > 0) "${count(stats.undated, "finished title")} in your library ${if (stats.undated == 1) "has" else "have"} no date. Set it where you set the status." else "Titles you complete this year are counted here.")
        return
    }
    Column(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(14.dp)) {
        Group {
            Column {
                Text(if (year == null) "You have watched" else "Finished in $year", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(count((stats.minutes / 60.0).roundToInt(), "hour"), style = MaterialTheme.typography.displaySmall)
                if (stats.minutes >= 2 * 24 * 60) Text("That is ${(stats.minutes / 1440.0).oneDecimal()} days without a break", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row {
                Stat("${stats.titles}", if (stats.titles == 1) "title" else "titles")
                Stat("${stats.episodes}", if (stats.episodes == 1) "episode" else "episodes")
                Stat(stats.score?.oneDecimal() ?: "–", "mean score")
            }
        }
        if (stats.genres.isNotEmpty()) Group("Favourite genres") { Bars(stats.genres.take(8)) }
        if (year != null) Group("Finished each month") { Columns(stats.finished.map { Column(it.first.take(1), "${it.first}: ${count(it.second, "title")}", it.second) }) }
        else if (stats.finished.size > 1) Group("Finished each year") { Columns(stats.finished.map { Column("’" + it.first.takeLast(2), "${it.first}: ${count(it.second, "title")}", it.second) }) }
        if (stats.scores.any { it > 0 }) Group("Your scores") { Columns(stats.scores.mapIndexed { i, n -> Column("${i + 1}", "${i + 1} out of 10: ${count(n, "title")}", n) }) }
        if (stats.studios.isNotEmpty()) Group("Studios") { Bars(stats.studios.take(5)) }
        if (stats.formats.size > 1) Group("Kinds") { Bars(stats.formats) }
        stats.longest?.let { (uid, minutes) ->
            Group("Most time with") { Label(known.getValue(uid).anime.title, spent(minutes)) }
        }
    }
    val best = stats.best.mapNotNull { known[it]?.anime }
    if (best.size > 2) Shelf(if (year == null) "Your highest rated" else "Your best of $year", best, onOpen, origin = "stats:$year")
    if (stats.undated > 0) Text(
        "${count(stats.undated, "finished title")} ${if (stats.undated == 1) "has" else "have"} no date, so no year counts ${if (stats.undated == 1) "it" else "them"}.",
        Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Lying bars, longest first, by the time spent. */
@Composable
private fun Bars(shares: List<Share>) = Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
    val most = shares.maxOf { it.minutes }.coerceAtLeast(1)
    for (s in shares) key(s.label) {
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                Text(s.label, Modifier.weight(1f).alignByBaseline(), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    listOfNotNull(s.minutes.takeIf { it > 0 }?.let(::spent), count(s.titles, "title"), s.score?.let { "★ " + it.oneDecimal() }).joinToString(" · "),
                    Modifier.alignByBaseline(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val part by animateFloatAsState(s.minutes.toFloat() / most, LocalSettings.current.motion.spring(0.9f, 200f))
            Box(Modifier.fillMaxWidth(part.coerceIn(0.01f, 1f)).height(8.dp).background(MaterialTheme.colorScheme.primary, RoundedCornerShape(topEnd = 4.dp, bottomEnd = 4.dp)))
        }
    }
}

private class Column(val label: String, val full: String, val value: Int)

/** Standing bars. The highest carries its number; a tap tells about any other. */
@Composable
private fun Columns(columns: List<Column>) {
    val most = columns.maxOf { it.value }.coerceAtLeast(1)
    val top = columns.indexOfFirst { it.value == most }
    var chosen by remember(columns.size) { mutableStateOf<Int?>(null) }
    val scheme = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(chosen?.let { columns[it].full } ?: "Tap a bar for its number", style = MaterialTheme.typography.bodySmall, color = if (chosen == null) scheme.onSurfaceVariant else scheme.onSurface)
        Row(Modifier.fillMaxWidth()) {
            columns.forEachIndexed { i, c ->
                Column(
                    Modifier.weight(1f).clickable(null, null) { chosen = if (chosen == i) null else i }.semantics(mergeDescendants = true) { contentDescription = c.full },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    val part by animateFloatAsState(c.value.toFloat() / most, LocalSettings.current.motion.spring(0.9f, 200f))
                    Column(Modifier.height(132.dp), Arrangement.Bottom, Alignment.CenterHorizontally) {
                        if (c.value > 0 && (i == chosen || i == top && chosen == null)) Text("${c.value}", style = MaterialTheme.typography.labelMedium, softWrap = false)
                        if (c.value > 0) Box(
                            Modifier.padding(top = 4.dp, start = 1.dp, end = 1.dp).widthIn(max = 24.dp).fillMaxWidth().height((108 * part.coerceIn(0f, 1f)).dp.coerceAtLeast(3.dp))
                                .background(if (chosen == null || chosen == i) scheme.primary else scheme.primary.copy(alpha = 0.45f), RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp)),
                        )
                    }
                    Box(Modifier.fillMaxWidth().height(1.dp).background(scheme.outlineVariant))
                    Text(c.label, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, softWrap = false)
                }
            }
        }
    }
}
