package app.shiori.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.shiori.data.*
import kotlin.math.roundToInt

val LocalProfile = staticCompositionLocalOf<ProfileStore> { error("No profile") }

/** "Episode 5 of 25" */
fun Tracked.where(anime: Anime): String = when {
    anime.episodes == 1 -> status.label
    status == WatchStatus.Completed -> "${maxOf(anime.episodes, progress)} episodes"
    anime.episodes > 0 -> "Episode $progress of ${anime.episodes}"
    else -> "Episode $progress"
}

fun Tracked.part(anime: Anime): Float = if (anime.episodes > 0) (progress.toFloat() / anime.episodes).coerceIn(0f, 1f) else 0f

@Composable
fun ProgressLine(part: Float, modifier: Modifier = Modifier) {
    val shown by androidx.compose.animation.core.animateFloatAsState(part, LocalSettings.current.motion.spring(0.6f, 260f))
    val color = MaterialTheme.colorScheme.primary
    Box(
        modifier.height(4.dp).drawBehind {
            val round = CornerRadius(size.height / 2)
            drawRoundRect(Color.White.copy(alpha = 0.22f), cornerRadius = round)
            if (shown > 0f) drawRoundRect(color, size = Size((size.width * shown).coerceIn(size.height, size.width), size.height), cornerRadius = round)
        },
    )
}

@Composable
fun RoundButton(icon: ImageVector, label: String, strong: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier.size(48.dp).fluidClick(CircleShape, label, enabled = enabled, depth = 0.14f, onClick = onClick)
            .background(if (strong) scheme.primary else Color.White.copy(alpha = 0.12f)),
        Alignment.Center,
    ) { Icon(icon, label, tint = (if (strong) scheme.onPrimary else scheme.onSurface).copy(alpha = if (enabled) 1f else 0.35f)) }
}

/** Status, episode, score and lists of one title. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TrackSheet(anime: Anime, onClose: () -> Unit) {
    val store = LocalProfile.current
    val profile = store.value
    val tracked = profile.tracked[anime.uid]
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    var naming by remember { mutableStateOf("") }
    fun addList() { if (naming.isNotBlank()) { val id = store.createList(naming); if (anime.uid !in store.value.lists.first { it.id == id }.uids) store.flip(id, anime.uid); naming = "" } }

    Sheet(onClose) {
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp),
            Arrangement.spacedBy(20.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Artwork(anime, Modifier.size(52.dp, 76.dp).clip(RoundedCornerShape(10.dp)), showName = false)
                Column {
                    Text(anime.title, style = MaterialTheme.typography.titleMedium)
                    Text(anime.summary(), style = MaterialTheme.typography.bodySmall, color = muted)
                }
            }
            Part("Status") {
                WatchStatus.entries.forEach { s -> FluidChip(s.label, tracked?.status == s) { store.status(anime, s) } }
            }
            if (tracked?.status == WatchStatus.Completed) Part("Finished") {
                val today = remember { Day.today() }
                val on = tracked.finished ?: 0
                val years = (0..3).map { (today.year - it) * 10_000 }
                if (on > 0 && on != today.number && on !in years) FluidChip(Day.text(on), true) { }
                FluidChip("Today", on == today.number) { store.finished(anime.uid, today.number) }
                years.forEach { y -> FluidChip(Day.text(y), on == y) { store.finished(anime.uid, y) } }
                FluidChip("Not sure", on == 0) { store.finished(anime.uid, 0) }
            }
            if (anime.episodes != 1) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val at = tracked?.progress ?: 0
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Episodes watched", style = MaterialTheme.typography.titleSmall, color = muted)
                        Text(if (anime.episodes > 0) "$at of ${anime.episodes}" else "$at", style = MaterialTheme.typography.headlineSmall)
                    }
                    RoundButton(Icons.Rounded.Remove, "One episode less", enabled = at > 0) { store.progress(anime, at - 1) }
                    RoundButton(Icons.Rounded.Add, "One episode more", strong = true, enabled = anime.episodes == 0 || at < anime.episodes) { store.progress(anime, at + 1) }
                }
                if (anime.episodes > 3) {
                    var dragged by remember(at) { mutableFloatStateOf(at.toFloat()) }
                    Slider(
                        dragged, { dragged = it }, Modifier.semantics { contentDescription = "Episodes watched" },
                        valueRange = 0f..anime.episodes.toFloat(), onValueChangeFinished = { store.progress(anime, dragged.roundToInt()) },
                    )
                }
            }
            Part("Your score") {
                (1..10).forEach { n -> FluidChip("$n", tracked?.score == n) { store.score(anime, n.takeIf { it != tracked?.score }) } }
            }
            Part("Lists") {
                profile.lists.forEach { l -> FluidChip(l.name, anime.uid in l.uids) { store.flip(l.id, anime.uid) } }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    naming, { naming = it.take(40) }, Modifier.weight(1f), singleLine = true, shape = RoundedCornerShape(28.dp),
                    textStyle = MaterialTheme.typography.bodyMedium, placeholder = { Text("New list", style = MaterialTheme.typography.bodyMedium) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { addList() }),
                )
                RoundButton(Icons.Rounded.Add, "Create list", enabled = naming.isNotBlank()) { addList() }
            }
            val syncer = LocalSyncer.current
            val services = syncer.connected
            if (services.isNotEmpty() && (tracked != null || profile.lists.any { anime.uid in it.uids })) {
                val held = syncer.holding(anime.uid)
                Text(
                    when {
                        tracked == null -> "Give it a status to have it on ${services.joinToString(" and ") { it.label }} too."
                        held.size == services.size -> "Saved on ${held.joinToString(" and ") { it.label }} too."
                        services.any { it in syncer.problems } -> "Not on ${(services - held.toSet()).joinToString(" and ") { it.label }} yet. Shiori keeps trying."
                        else -> "Goes to ${(services - held.toSet()).joinToString(" and ") { it.label }} in a moment."
                    },
                    style = MaterialTheme.typography.bodySmall, color = muted,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (tracked != null) FluidButton("Remove", strong = false) { store.remove(anime.uid); onClose() }
                FluidButton("Done", Modifier.weight(1f), onClick = onClose)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Part(title: String, content: @Composable () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
}
