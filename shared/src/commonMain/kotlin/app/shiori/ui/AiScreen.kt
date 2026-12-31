package app.shiori.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.shiori.data.*
import kotlinx.coroutines.launch

/** The picture chosen for an AI, or stars. */
@Composable
fun AiIcon(own: OwnAi, modifier: Modifier) {
    if (own.icon != null) return Avatar(Person(picture = own.icon), modifier)
    val scheme = MaterialTheme.colorScheme
    Box(modifier.clip(CircleShape).background(Brush.linearGradient(listOf(scheme.primary, scheme.primaryContainer))), Alignment.Center) {
        Icon(Icons.Rounded.AutoAwesome, null, Modifier.fillMaxSize(0.55f), tint = scheme.onPrimary)
    }
}

@Composable
fun AiPage(ai: Ai) {
    Text(
        "An AI is optional. It adds suggestions, similar titles and search by description. Everything else works without one.",
        Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Packs(ai.packs)
    val own = ai.own
    if (own == null) Connect(ai) else Connected(ai, own)
}

@Composable
private fun Packs(packs: AiPacks) = Group("On this phone") {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val scope = rememberCoroutineScope()
    var adding by remember { mutableStateOf(false) }
    val pick = rememberFilePicker { _, bytes -> scope.launch { adding = true; packs.add(bytes); adding = false } }
    Text("Free, private and works offline. One at a time.", style = MaterialTheme.typography.bodyMedium, color = muted)
    AiPack.entries.forEach { pack ->
        val here = packs.pack == pack
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(MaterialTheme.colorScheme.surface).padding(16.dp), Arrangement.spacedBy(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
                    Text("${pack.name} · ${pack.megabytes} MB", style = MaterialTheme.typography.titleMedium)
                    Text("${pack.good}. ${pack.detail}.", style = MaterialTheme.typography.bodyMedium, color = muted)
                }
                if (here) Icon(Icons.Rounded.Check, "In use", tint = MaterialTheme.colorScheme.primary)
            }
            when {
                packs.coming == pack -> {
                    LinearProgressIndicator({ packs.progress }, Modifier.fillMaxWidth())
                    FluidButton("Cancel · ${(packs.progress * 100).toInt()}%", Modifier.fillMaxWidth(), strong = false) { packs.cancel() }
                }
                here -> FluidButton("Remove", Modifier.fillMaxWidth(), strong = false) { packs.remove() }
                packs.canDownload -> FluidButton(if (packs.pack == null) "Download" else "Switch to this", Modifier.fillMaxWidth(), enabled = packs.coming == null) { packs.get(pack) }
            }
        }
    }
    if (!packs.canDownload) Text("Downloads start once Shiori is on GitHub. Until then, add the .shiori-ai file you were given.", style = MaterialTheme.typography.bodyMedium, color = muted)
    FluidButton(if (adding) "Checking the file…" else "Add from a file", Modifier.fillMaxWidth(), strong = !packs.canDownload && packs.pack == null, enabled = !adding && packs.coming == null, onClick = pick)
    packs.problem?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
}

@Composable
private fun Field(value: String, hint: String, onChange: (String) -> Unit, secret: Boolean = false, lines: Int = 1, address: Boolean = false) = OutlinedTextField(
    value, onChange, Modifier.fillMaxWidth(), singleLine = lines == 1, minLines = 1, maxLines = lines, shape = RoundedCornerShape(28.dp),
    textStyle = MaterialTheme.typography.bodyMedium, placeholder = { Text(hint, style = MaterialTheme.typography.bodyMedium) },
    visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
    keyboardOptions = if (secret) KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false) else if (address) KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false) else KeyboardOptions.Default,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Connect(ai: Ai) = Group("Your own AI") {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val uri = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    var provider by remember { mutableStateOf(Provider.Claude) }
    var key by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    Text("Use your own API key. Shiori picks a capable model by itself.", style = MaterialTheme.typography.bodyMedium, color = muted)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Provider.entries.forEach { p -> FluidChip(p.label, p == provider) { provider = p; problem = null } }
    }
    if (provider == Provider.Other) {
        Text("For anything that works like OpenAI's API, such as Groq, Mistral, LM Studio or Ollama on a computer at home.", style = MaterialTheme.typography.bodyMedium, color = muted)
        Field(address, "https://api.example.com/v1", { address = it.trim().take(300) }, address = true)
    }
    Field(key, if (provider == Provider.Other) "API key, if it needs one" else "${provider.label} API key", { key = it.trim().take(400) }, secret = true)
    Text(
        "Your descriptions go to ${if (provider == Provider.Other) "that service" else provider.label}, and for suggestions the titles, statuses and scores in your library. Your account there pays for each request. The key stays on this phone.",
        style = MaterialTheme.typography.bodySmall, color = muted,
    )
    FluidButton(if (busy) "Connecting…" else "Connect", Modifier.fillMaxWidth(), enabled = !busy && (key.isNotEmpty() || provider == Provider.Other && address.isNotEmpty())) {
        busy = true; problem = null
        scope.launch { try { ai.connect(OwnAi(provider, key, address)) } catch (e: SyncProblem) { problem = e.message } finally { busy = false } }
    }
    provider.keys?.let { FluidButton("Get a key", Modifier.fillMaxWidth(), strong = false) { uri.openUri(it) } }
    problem?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
}

@Composable
private fun Connected(ai: Ai, own: OwnAi) = Group("Your own AI") {
    var styling by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().fluidClick(RoundedCornerShape(20.dp), "Change name and icon", depth = 0.03f) { styling = true }, Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        AiIcon(own, Modifier.size(52.dp))
        Box(Modifier.weight(1f)) { Label(own.label, if (own.provider == Provider.Other) own.address.substringAfter("://") else "Through your ${own.provider.label} account") }
        Icon(Icons.Rounded.Edit, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { Label("Model", if (own.model == null) "Automatic: ${own.auto}" else own.model) }
        FluidChip("Change", false) { choosing = true }
    }
    Switch("Search by description", "Answers when you press search", own.describe) { on -> ai.change { it.copy(describe = on) } }
    Switch("Suggestions", "Picks For you from your library. Asks at most once a day, and only after your library changed", own.suggest) { on -> ai.change { it.copy(suggest = on) } }
    var wishes by remember { mutableStateOf(own.wishes) }
    Line("Your own instructions", "Said along with every request") {
        Field(wishes, "Prefer shorter series, no gore…", { wishes = it.take(500) }, lines = 4)
        if (wishes != own.wishes) { Spacer(Modifier.height(10.dp)); FluidButton("Save", Modifier.fillMaxWidth()) { ai.change { it.copy(wishes = wishes) } } }
    }
    FluidButton("Disconnect", Modifier.fillMaxWidth(), strong = false) { ai.disconnect() }
    if (styling) Styling(ai, own) { styling = false }
    if (choosing) Models(ai, own) { choosing = false }
}

@Composable
private fun Styling(ai: Ai, own: OwnAi, onClose: () -> Unit) {
    var name by remember { mutableStateOf(own.name) }
    var problem by remember { mutableStateOf(false) }
    val photo = rememberPhotoPicker { jpeg -> problem = jpeg == null; if (jpeg != null) ai.change { it.copy(icon = Person.photo(jpeg)) } }
    fun save() { ai.change { it.copy(name = name.trim()) }; onClose() }
    Sheet({ save() }) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp), Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally) {
            AiIcon(own, Modifier.size(96.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FluidButton("Choose a picture", strong = false, onClick = photo)
                if (own.icon != null) FluidButton("Standard", strong = false) { ai.change { it.copy(icon = null) } }
            }
            if (problem) Text("That file could not be read as a picture.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            Box(Modifier.padding(horizontal = 24.dp)) { Field(name, own.copy(name = "").label, { name = it.take(30) }) }
            PictureRow("Icons") { items(Face.entries) { f -> Choice(f.picture, own.icon == f.picture, f.label) { ai.change { it.copy(icon = f.picture) } } } }
            FluidButton("Done", Modifier.fillMaxWidth().padding(horizontal = 24.dp)) { save() }
        }
    }
}

@Composable
private fun Models(ai: Ai, own: OwnAi, onClose: () -> Unit) {
    var models by remember { mutableStateOf<List<AiModel>?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var find by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { try { models = ai.models() } catch (e: SyncProblem) { problem = e.message } }
    Sheet(onClose) {
        Column(Modifier.padding(horizontal = 24.dp), Arrangement.spacedBy(12.dp)) {
            Text("Model", style = MaterialTheme.typography.titleLarge)
            if ((models?.size ?: 0) > 12) Field(find, "Find a model", { find = it })
            problem?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
            if (models == null && problem == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp), contentPadding = PaddingValues(top = 12.dp, bottom = 32.dp)) {
            val best = models?.first()?.id ?: own.auto
            item(key = "automatic") { Model("Automatic", "Now $best", own.model == null) { ai.change { it.copy(model = null, auto = best) }; onClose() } }
            items(models.orEmpty().filter { find.isBlank() || find.lowercase() in it.id.lowercase() || find.lowercase() in it.name.lowercase() }, key = { "model:" + it.id }) { m ->
                Model(m.name, m.id.takeIf { it != m.name }, own.model == m.id) { ai.change { it.copy(model = m.id) }; onClose() }
            }
        }
    }
}

@Composable
private fun Model(name: String, detail: String?, on: Boolean, onPick: () -> Unit) = Row(
    Modifier.fillMaxWidth().fluidClick(RoundedCornerShape(16.dp), depth = 0.03f, onClick = onPick).heightIn(min = 52.dp).padding(horizontal = 24.dp, vertical = 8.dp),
    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) {
        Text(name, style = MaterialTheme.typography.labelLarge, color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    if (on) Icon(Icons.Rounded.Check, "Chosen", tint = MaterialTheme.colorScheme.primary)
}
