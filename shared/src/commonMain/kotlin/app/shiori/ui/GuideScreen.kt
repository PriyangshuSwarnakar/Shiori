package app.shiori.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.shiori.data.*
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.launch

class GuideModel(private val data: AppData, private val uid: String) : ViewModel() {
    var guide by mutableStateOf<WatchGuide?>(null); private set
    var media by mutableStateOf<Map<Long, Media>>(emptyMap()); private set
    var name by mutableStateOf(""); private set
    var loading by mutableStateOf(true); private set

    init { load() }

    fun load() {
        viewModelScope.launch {
            loading = true
            val series = data.catalogue.details(uid)?.anime?.series ?: return@launch
            val entries = data.catalogue.series(series)
            name = entries.firstOrNull { it.anime.id == series }?.anime?.title.orEmpty()
            if (guide == null) guide = watchGuide(entries, emptyMap(), series)
            val batch = data.online.media(entries.mapNotNull { it.anilistId })
            media = batch.media
            guide = watchGuide(entries, batch.media, series, batch.complete)
            entries.firstOrNull { it.anime.id == series }?.anilistId?.let { batch.media[it]?.englishTitle }?.let { english = it }
            loading = false
        }
    }

    var english by mutableStateOf<String?>(null); private set
}

private enum class Order(val label: String) { Release("Release order"), Story("Story order") }

@Composable
fun GuideScreen(data: AppData, uid: String, onOpen: OpenAnime, onBack: () -> Unit) {
    val model = viewModel { GuideModel(data, uid) }
    val backdrop = rememberHazeState()
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val englishTitles = LocalSettings.current.englishTitles
    var order by remember { mutableStateOf(Order.Release) }
    val guide = model.guide
    CompositionLocalProvider(LocalBackdrop provides backdrop) {
        Box(Modifier.fillMaxSize()) {
            LazyColumn(
                Modifier.fillMaxSize().hazeSource(backdrop),
                contentPadding = PaddingValues(
                    top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 84.dp,
                    bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 32.dp,
                ),
            ) {
                if (guide == null) return@LazyColumn
                item(key = "order") {
                    Column(Modifier.padding(horizontal = ScreenPadding, vertical = 8.dp).animateItem(), Arrangement.spacedBy(12.dp)) {
                        when {
                            model.loading -> LinearProgressIndicator(Modifier.width(96.dp))
                            !guide.exact -> Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "AniList has no full answer for this right now, so the grouping below is a guess from titles and formats.",
                                    Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = muted,
                                )
                                TextButton(model::load) { Text("Try again") }
                            }
                            guide.ordersDiffer -> {
                                LiquidChoice(Order.entries, order, { it.label }, Modifier.fillMaxWidth()) { order = it }
                                Text(
                                    if (order == Order.Release) "As it came out. The usual choice for a first watch."
                                    else "As events happen. Prequels come first, which can spoil later reveals.",
                                    style = MaterialTheme.typography.bodyMedium, color = muted,
                                )
                            }
                            guide.main.size > 1 -> Text("Release order and story order are the same here.", style = MaterialTheme.typography.bodyMedium, color = muted)
                        }
                    }
                }
                guide.parts.forEach { (part, byRelease) ->
                    val entries = if (part == Part.Main && order == Order.Story) guide.story else byRelease
                    item(key = part.name) {
                        Column(Modifier.padding(horizontal = ScreenPadding).padding(top = 20.dp, bottom = 6.dp).animateItem()) {
                            Text(part.label, style = MaterialTheme.typography.titleLarge)
                            val time = guide.mainMinutes.takeIf { part == Part.Main && it >= 60 }?.let { ", about ${(it + 30) / 60} hours in all" }.orEmpty()
                            Text(part.hint + time, style = MaterialTheme.typography.bodyMedium, color = muted)
                        }
                    }
                    itemsIndexed(entries, key = { _, e -> e.anime.id }) { i, entry ->
                        val english = model.media[entry.anilistId]?.englishTitle?.takeIf { englishTitles }
                        Step(entry, english, if (part == Part.Main) i + 1 else null, Modifier.animateItem(placementSpec = LocalSettings.current.motion.spring(0.7f, 260f))) {
                            onOpen(entry.anime, "guide")
                        }
                    }
                }
            }
            GlassTopBar(model.english?.takeIf { englishTitles } ?: model.name, onBack, detail = "Watch order")
        }
    }
}

@Composable
private fun Step(entry: Entry, english: String?, number: Int?, modifier: Modifier, onClick: () -> Unit) {
    val anime = entry.anime
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier.fillMaxWidth().fluidClick(RoundedCornerShape(20.dp), depth = 0.04f, onClick = onClick).padding(horizontal = ScreenPadding, vertical = 7.dp),
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        if (number != null) Box(Modifier.size(34.dp).clip(CircleShape).background(scheme.primaryContainer), Alignment.Center) {
            Text("$number", style = MaterialTheme.typography.titleSmall, color = scheme.onPrimaryContainer)
        }
        Artwork(
            anime, Modifier.size(width = 56.dp, height = 80.dp).travels("guide/${anime.uid}").clip(RoundedCornerShape(12.dp)), showName = false,
        )
        Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
            Text(english ?: anime.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(anime.summary().ifEmpty { null }, anime.score?.let { "★ ${it.oneDecimal()}" }).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
            )
        }
    }
}
