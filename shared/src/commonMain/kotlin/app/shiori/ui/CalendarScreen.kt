package app.shiori.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.shiori.data.*
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState

val LocalSchedule = staticCompositionLocalOf<Schedule> { error("No schedule") }

/** Asks to show notifications, unless that is allowed already. */
@Composable expect fun rememberNotificationPermission(onAnswer: (Boolean) -> Unit): () -> Unit
/** Opens the phone's own settings for them, the only way once somebody has said no. */
@Composable expect fun rememberNotificationSettings(): () -> Unit

private enum class Whose(val label: String) { Mine("My titles"), All("Everything") }

@Composable
fun CalendarScreen(data: AppData, store: SettingsStore, onOpen: OpenAnime, onBack: () -> Unit) {
    val schedule = data.schedule
    val profile = LocalProfile.current.value
    var whose by rememberSaveable { mutableStateOf(Whose.Mine) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(whose, attempt) { if (whose == Whose.Mine) schedule.refresh(profile, data.catalogue) else schedule.week(data.catalogue) }
    val plan = schedule.plan
    val now = remember(plan, whose) { nowSeconds() }
    val today = remember(now) { localDay(now) }
    val waiting = remember(plan, profile) { plan.waiting(profile, now) }
    val days = remember(plan, profile, whose) {
        val from = plan.mine.filter { it.at > now && profile.tracked[it.uid]?.status.let { s -> s == WatchStatus.Watching || s == WatchStatus.Planned } }
        (if (whose == Whose.Mine) from else plan.week.filter { localDay(it.at).count >= today.count }).groupBy { localDay(it.at) }.toList()
    }
    val uids = remember(days, waiting) { (waiting.keys + days.flatMap { d -> d.second.map { it.uid } }).distinct() }
    val cards = cardsOf(uids).associateBy { it.uid }
    val backdrop = rememberHazeState()
    CompositionLocalProvider(LocalBackdrop provides backdrop) {
        Box(Modifier.fillMaxSize()) {
            LazyColumn(
                Modifier.fillMaxSize().hazeSource(backdrop), verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 88.dp, bottom = BarClearance),
            ) {
                item(key = "whose") { LiquidChoice(Whose.entries, whose, { it.label }, Modifier.padding(horizontal = ScreenPadding).fillMaxWidth()) { whose = it } }
                if (whose == Whose.Mine && canRemind) item(key = "reminders") { Box(Modifier.padding(horizontal = ScreenPadding, vertical = 6.dp)) { Reminding(store) } }
                if (whose == Whose.Mine && waiting.isNotEmpty()) {
                    item(key = "waiting") { DayTitle("Ready to watch", null) }
                    items(waiting.toList(), key = { "waiting:${it.first}" }) { (uid, count) ->
                        val seen = profile.tracked.getValue(uid).progress
                        cards[uid]?.let { Row(it, "waiting", if (count == 1) "Episode ${seen + 1} is out" else "Episodes ${seen + 1}–${seen + count} are out", null, onOpen, Modifier.animateItem(), next = seen + 1) }
                    }
                }
                for ((day, slots) in days) {
                    item(key = "day:${day.count}") { DayTitle(day.label(today), if (day.count - today.count in 0..6) "${day.day} ${Day.MONTHS[day.month - 1]}" else null) }
                    items(slots, key = { "${it.media}:${it.number}" }) { slot ->
                        val mine = profile.tracked[slot.uid]
                        cards[slot.uid]?.let { anime ->
                            val part = if (anime.format == Format.MOVIE) "Film" else "Episode ${slot.number}" + if (anime.episodes in 1..slot.number) " · Last one" else ""
                            Row(anime, "day", listOfNotNull(part, mine?.status?.label?.takeIf { whose == Whose.All || mine.status == WatchStatus.Planned }).joinToString(" · "), if (slot.at <= now) "Out" else clockTime(slot.at), onOpen, Modifier.animateItem(), key = "${slot.media}:${slot.number}")
                        }
                    }
                }
                if (days.isEmpty() && waiting.isEmpty()) item(key = "none") {
                    when {
                        schedule.busy -> Box(Modifier.fillMaxWidth().padding(top = 80.dp), Alignment.Center) { LinearProgressIndicator(Modifier.width(120.dp)) }
                        schedule.failed -> Message("The schedule could not be loaded", "Check your connection.") { FluidButton("Try again") { attempt++ } }
                        whose == Whose.All -> Message("Nothing airs this week", "That is rare. Look again tomorrow.")
                        else -> Message("Nothing coming up", "New episodes of what you are watching or plan to watch show up here.")
                    }
                } else item(key = "note") {
                    Text(
                        (if (schedule.failed) "Could not be updated just now. " else "") + "Times are when an episode airs in Japan, shown in your time. Streaming services can be later. From AniList.",
                        Modifier.padding(horizontal = ScreenPadding, vertical = 12.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            GlassTopBar("Calendar", onBack)
        }
    }
}

@Composable
private fun Reminding(store: SettingsStore) {
    var refused by remember { mutableStateOf(false) }
    fun set(on: Boolean) { store.update { it.copy(reminders = on) }; arrangeReminders() }
    val ask = rememberNotificationPermission { allowed -> refused = !allowed; set(allowed) }
    val settings = rememberNotificationSettings()
    Group {
        Switch("Tell me about new episodes", if (refused) "Your phone does not let Shiori show notifications" else "A notification when one of these airs", store.value.reminders) { on -> if (on) ask() else set(false) }
        if (refused) FluidChip("Open phone settings", false, settings)
    }
}

@Composable
private fun DayTitle(title: String, detail: String?) = Row(
    Modifier.padding(horizontal = ScreenPadding).padding(top = 14.dp, bottom = 2.dp).fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.Bottom,
) {
    Text(title, Modifier.alignByBaseline(), style = MaterialTheme.typography.titleLarge)
    if (detail != null) Text(detail, Modifier.alignByBaseline(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** [next] is the episode a tap on the plus marks as seen. */
@Composable
private fun Row(anime: Anime, origin: String, detail: String, time: String?, onOpen: OpenAnime, modifier: Modifier, next: Int? = null, key: String = "") {
    val store = LocalProfile.current
    val place = "calendar:$origin$key"
    Row(
        modifier.padding(horizontal = ScreenPadding).fillMaxWidth().fluidClick(RoundedCornerShape(20.dp), depth = 0.04f) { onOpen(anime, place) }
            .background(MaterialTheme.colorScheme.surfaceContainer).padding(10.dp),
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        Artwork(anime, Modifier.size(46.dp, 66.dp).travels("$place/${anime.uid}").clip(RoundedCornerShape(10.dp)), showName = false)
        Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
            Text(anime.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (time != null) Text(time, Modifier.padding(end = 6.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        if (next != null) RoundButton(Icons.Rounded.Add, "Episode $next watched") { store.progress(anime, next) }
    }
}
