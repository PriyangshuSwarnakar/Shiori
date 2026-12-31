package app.shiori.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.shiori.data.*
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class SearchModel(private val catalogue: Catalogue, private val ai: Ai) : ViewModel() {
    enum class By(val label: String) { Title("By title"), Description("Describe it") }

    var by by mutableStateOf(By.Title); private set
    /** Titles whose story fits the words, when that was asked for or no title has them. */
    var described by mutableStateOf<List<Suggestion>?>(null); private set

    var text by mutableStateOf(""); private set
    /** Null until a search has finished for the current text. */
    var results by mutableStateOf<List<Anime>?>(null); private set
    /** The user's own AI is only asked on request, since every question may cost something. */
    var asking by mutableStateOf(false); private set
    var answered by mutableStateOf<String?>(null); private set
    var problem by mutableStateOf<String?>(null); private set
    private val advisor get() = ai.advisor
    private var job: Job? = null
    private var stacked = true

    fun ask() {
        val own = ai.own?.takeIf { it.describe && by == By.Description && text.isNotBlank() } ?: return
        job?.cancel()
        job = viewModelScope.launch {
            asking = true; problem = null
            try { described = ai.describe(text, stacked); answered = own.label } catch (e: SyncProblem) {
                problem = e.message
                if (described == null && ai.packs.pack != null) described = advisor.describe(text, stacked)
            } finally { asking = false }
        }
    }

    fun stack(on: Boolean) { if (on != stacked) { stacked = on; type(text) } }

    fun by(new: By) { if (new != by) { by = new; results = null; described = null; type(text); if (new == By.Description) viewModelScope.launch { advisor.prepare() } } }

    fun type(new: String) {
        text = new
        job?.cancel()
        answered = null; problem = null
        if (new.isBlank()) { results = null; described = null; return }
        job = viewModelScope.launch {
            // Let fast typing settle.
            if (by == By.Description) { if (ai.packs.pack == null) { described = null; return@launch }; delay(300); described = advisor.describe(new, stacked); return@launch }
            delay(120)
            val found = catalogue.search(new, stacked)
            if (found.isNotEmpty()) described = null
            results = found
            if (found.isEmpty() && ai.packs.pack != null) { delay(300); described = advisor.describe(new, stacked, 20) }
        }
    }
}

@Composable
fun SearchScreen(data: AppData, onOpen: OpenAnime, onResults: (ResultsRoute) -> Unit, onGuide: OpenAnime, onAi: () -> Unit) {
    val model = viewModel { SearchModel(data.catalogue, data.ai) }
    val describing = model.by == SearchModel.By.Description
    val ai = data.ai
    val own = ai.own?.takeIf { it.describe }
    // A pack that has just arrived should answer what is already typed.
    LaunchedEffect(ai.packs.pack) { if (model.text.isNotBlank() && model.described == null && model.results.isNullOrEmpty()) model.type(model.text) }
    val backdrop = rememberHazeState()
    val focusManager = LocalFocusManager.current
    val stacked = LocalSettings.current.stacked
    LaunchedEffect(stacked) { model.stack(stacked) }
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()

    CompositionLocalProvider(LocalBackdrop provides backdrop) {
        Box(Modifier.fillMaxSize().imePadding()) {
            if (describing && !ai.describes) Message("This needs an AI", "Choose one that runs on your phone, or connect your own. Then you can search by story, mood or place.", Modifier.align(Alignment.Center)) { FluidButton("Choose an AI", onClick = onAi) }
            else if (model.text.isBlank() && describing) Examples(top + 148.dp, own?.label, ai.packs.pack != null, model::type)
            else if (model.text.isBlank()) Discover(data.catalogue, onResults, onGuide, Modifier.hazeSource(backdrop))
            else LazyColumn(
                Modifier.fillMaxSize().hazeSource(backdrop),
                contentPadding = PaddingValues(top = top + 148.dp, bottom = BarClearance),
            ) {
                val results = model.results
                val described = model.described
                fun found(list: List<Suggestion>) = items(list, key = { it.anime.id }) {
                    Hit(it.anime, stacked, Modifier.animateItem(), it.reason) { focusManager.clearFocus(); onOpen(it.anime, "search") }
                }
                if (describing && own != null) item(key = "ask") { Asking(own, model) { focusManager.clearFocus(); model.ask() } }
                when {
                    describing && described == null && (model.asking || ai.packs.pack == null) -> Unit
                    describing && described == null -> item { Box(Modifier.fillMaxWidth().padding(top = 40.dp), Alignment.Center) { LinearProgressIndicator(Modifier.width(120.dp)) } }
                    describing && described!!.isEmpty() -> item { Message("Nothing fits that", "Say a little more about the story, the place or the mood.") }
                    describing -> found(described!!)
                    results != null && results.isEmpty() -> {
                        if (described.isNullOrEmpty()) item { Message("No title starts like that", "Check the spelling, or try fewer words.") }
                        else { item(key = "instead") { ShelfTitle("No title starts like that", "These fit it as a description") }; found(described) }
                    }
                    results != null -> items(results, key = { it.id }) { Hit(it, stacked, Modifier.animateItem()) { focusManager.clearFocus(); onOpen(it, "search") } }
                }
            }
            Column(Modifier.padding(top = top + 8.dp).padding(horizontal = 12.dp), Arrangement.spacedBy(8.dp)) { Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp)
                    .glass(RoundedCornerShape(28.dp), dense = true).padding(start = 18.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(Icons.Rounded.Search, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                BasicTextField(
                    model.text, model::type, Modifier.weight(1f).padding(vertical = 8.dp), singleLine = !describing, maxLines = if (describing) 4 else 1,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus(); model.ask() }),
                    decorationBox = { field ->
                        if (model.text.isEmpty()) Text(if (describing) "A story, a mood, a place…" else "Search in English, romaji or Japanese", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        field()
                    },
                )
                if (model.text.isNotEmpty()) IconButton({ model.type("") }) { Icon(Icons.Rounded.Close, "Clear search") }
            }
                LiquidChoice(SearchModel.By.entries, model.by, { it.label }, onSelect = model::by)
            }
        }
    }
}

@Composable
private fun Asking(own: OwnAi, model: SearchModel, onAsk: () -> Unit) = Column(Modifier.padding(horizontal = ScreenPadding, vertical = 6.dp), Arrangement.spacedBy(8.dp)) {
    Row(
        Modifier.fillMaxWidth().fluidClick(RoundedCornerShape(22.dp), enabled = !model.asking, depth = 0.03f, onClick = onAsk).background(MaterialTheme.colorScheme.surfaceContainer).padding(12.dp),
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        AiIcon(own, Modifier.size(40.dp))
        Text(when { model.asking -> "${own.label} is thinking…"; model.answered != null -> "Answered by ${model.answered}. Ask again"; else -> "Ask ${own.label}" }, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
        if (model.asking) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
    }
    model.problem?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
}

/** Shows what kind of thing can be said. */
@Composable
private fun Examples(top: Dp, own: String?, pack: Boolean, onPick: (String) -> Unit) = Column(
    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = top, bottom = BarClearance).padding(horizontal = ScreenPadding), Arrangement.spacedBy(10.dp),
) {
    Text("Say it in your own words", style = MaterialTheme.typography.titleLarge)
    Text(
        when { own == null -> "It is worked out on your phone, also without a connection."; pack -> "Your phone answers while you type. $own answers when you press search."; else -> "$own answers when you press search." },
         style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    listOf(
        "Girls camping outdoors in winter, cozy", "Players trapped in a game where dying is real", "A detective thriller without romance",
        "Something like Death Note but in space", "A sad film about time", "Giant robots from the 80s",
    ).forEach { example ->
        Text(
            example, Modifier.fillMaxWidth().fluidClick(RoundedCornerShape(20.dp), depth = 0.03f) { onPick(example) }
                .background(MaterialTheme.colorScheme.surfaceContainer).padding(horizontal = 18.dp, vertical = 16.dp),
            style = MaterialTheme.typography.bodyLarge,
        )
    }
}

@Composable
internal fun Hit(anime: Anime, stacked: Boolean, modifier: Modifier, reason: String? = null, origin: String = "search", inset: Dp = ScreenPadding, end: @Composable () -> Unit = {}, onOpen: () -> Unit) = Row(
    modifier.fillMaxWidth().fluidClick(RoundedCornerShape(20.dp), depth = 0.04f, onClick = onOpen).padding(horizontal = inset, vertical = 8.dp),
    horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Artwork(anime, Modifier.size(width = 60.dp, height = 88.dp).travels("$origin/${anime.uid}").clip(RoundedCornerShape(12.dp)), showName = false)
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        // The name that matched leads, since it is the one the person knows.
        Text(anime.matchedName ?: anime.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (anime.matchedName != null) Text(
            anime.title, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Text(
            listOfNotNull(anime.summary().ifEmpty { null }, anime.score?.let { "★ ${it.oneDecimal()}" }).joinToString(" · "),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (reason != null) Text(
            reason, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, maxLines = 2, overflow = TextOverflow.Ellipsis,
        ) else if (stacked && anime.seriesSize > 1) Text(
            "${anime.seriesSize} parts", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary,
        )
    }
    end()
}
