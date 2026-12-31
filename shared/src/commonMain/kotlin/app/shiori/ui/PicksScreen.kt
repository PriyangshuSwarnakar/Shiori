package app.shiori.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.shiori.data.*
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.launch

/** The suggestions for this library, worked out anew when it changes. */
@Stable
class Picks(private val ai: Ai) {
    /** Null until worked out. */
    var items by mutableStateOf<List<Suggestion>?>(null); private set
    /** The user's own AI, when it was the one that picked. */
    var by by mutableStateOf<String?>(null); private set
    var busy by mutableStateOf(false); private set
    var problem by mutableStateOf<String?>(null); private set
    val canAsk get() = ai.own?.suggest == true
    val possible get() = ai.suggests

    /** [again] asks the user's own AI even if it has answered not long ago. */
    suspend fun refresh(profile: Profile, again: Boolean = false) {
        problem = null
        val own = ai.own?.takeIf { it.suggest }
        if (own != null) try {
            busy = true
            items = ai.recommend(profile, again); by = own.label
            return
        } catch (e: SyncProblem) { problem = e.message } finally { busy = false }
        // Without an answer, the pack on the phone steps in. With neither, what was there may stay.
        val found = ai.advisor.recommend(profile)
        if (found.isNotEmpty() || own == null || items == null) { items = found; by = null }
    }
}

@Composable
fun PicksScreen(picks: Picks, onOpen: OpenAnime, onAi: () -> Unit, onBack: () -> Unit) {
    val backdrop = rememberHazeState()
    val store = LocalProfile.current
    val stacked = LocalSettings.current.stacked
    val hidden = store.value.hidden
    val items = picks.items.orEmpty().filter { it.anime.uid !in hidden }
    CompositionLocalProvider(LocalBackdrop provides backdrop) {
        Box(Modifier.fillMaxSize()) {
            val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
            val scope = rememberCoroutineScope()
            if (!picks.possible) Message("Suggestions need an AI", "Choose one that runs on your phone, or connect your own.", Modifier.align(Alignment.Center)) { FluidButton("Choose an AI", onClick = onAi) }
            else if (picks.items != null && items.isEmpty() && picks.problem == null) Message(
                "Nothing to go by yet", "Add titles you liked to your library and rate them. The more there are, the better this gets.", Modifier.align(Alignment.Center),
            )
            LazyColumn(Modifier.fillMaxSize().hazeSource(backdrop), contentPadding = PaddingValues(top = top + 88.dp, bottom = BarClearance)) {
                picks.problem?.let { item(key = "problem") { Text(it, Modifier.padding(horizontal = ScreenPadding, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) } }
                items(items, key = { it.anime.id }) { (anime, reason) ->
                    Hit(anime, stacked, Modifier.animateItem(), reason, "picks", end = {
                        IconButton({ store.hide(anime.uid) }) { Icon(Icons.Rounded.Block, "Not for me", Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }) { onOpen(anime, "picks") }
                }
                if (hidden.isNotEmpty()) item(key = "hidden") {
                    TextButton(store::showHidden, Modifier.fillMaxWidth().padding(16.dp)) { Text("Bring back ${hidden.size} hidden") }
                }
            }
            GlassTopBar(FOR_YOU, onBack, detail = if (picks.busy) "Thinking…" else picks.by?.let { "Picked by $it" } ?: "Worked out on your phone") {
                if (picks.canAsk) IconButton({ scope.launch { picks.refresh(store.value, again = true) } }, enabled = !picks.busy) { Icon(Icons.Rounded.Refresh, "Ask again") }
            }
        }
    }
}
