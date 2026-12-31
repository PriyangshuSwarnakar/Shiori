@file:Suppress("DEPRECATION") // The new clipboard needs platform code for plain text

package app.shiori.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Done
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import app.shiori.data.*

val LocalSyncer = staticCompositionLocalOf<Syncer> { error("No syncer") }

@Composable
fun AccountsPage() {
    Text(
        "Changes go both ways: status, episodes, scores, custom lists and removals. Whatever you add here, such as a title you plan to watch, is added there within seconds, and the other way round when the app opens.",
        Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Service.entries.forEach { key(it) { ServiceCard(it) } }
    // Only titles with a status can be sent, so those that are just in a list are offered one.
    val store = LocalProfile.current
    val loose = store.value.let { p -> p.lists.flatMap { it.uids }.distinct().filter { it !in p.tracked } }
    val cards = cardsOf(loose)
    if (LocalSyncer.current.connected.isNotEmpty() && cards.isNotEmpty()) Group {
        Label("${titles(cards.size)} only in custom lists", "The services keep no title without a status, so ${if (cards.size == 1) "it stays" else "they stay"} in Shiori until you give ${if (cards.size == 1) "it" else "them"} one.")
        FluidButton("Add as plan to watch", Modifier.fillMaxWidth(), strong = false) { store.plan(cards) }
    }
}

@Composable
private fun ServiceCard(service: Service) = Group(service.label) {
    val syncer = LocalSyncer.current
    val account = syncer.value.accounts[service]
    val busy = syncer.busy[service]
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    when {
        account == null || account.access.isEmpty() -> SignIn(service, busy != null)
        !account.active -> {
            val preview = syncer.previews[service]
            Text("Signed in as ${account.name}", style = MaterialTheme.typography.labelLarge)
            if (preview != null) {
                Text("Nothing has changed yet. The first sync will:", style = MaterialTheme.typography.bodyMedium, color = muted)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { summary(service, preview).forEach { Text("•  $it", style = MaterialTheme.typography.bodyMedium) } }
                Text("Where both have a title, whichever is further along counts.", style = MaterialTheme.typography.bodyMedium, color = muted)
                FluidButton("Start syncing", Modifier.fillMaxWidth()) { syncer.start(service) }
            } else if (busy == null) FluidButton("Compare lists", Modifier.fillMaxWidth()) { syncer.preview(service) }
            FluidButton("Disconnect", Modifier.fillMaxWidth(), strong = false) { syncer.disconnect(service) }
        }
        else -> {
            Label(account.name, if (account.last == 0L) "Not synced yet" else "Synced ${ago(account.last)} · ${titles(account.base.size)}")
            if (account.unknown > 0) Text("${titles(account.unknown)} on ${service.label} ${if (account.unknown == 1) "is not in Shiori's catalogue and stays as it is" else "are not in Shiori's catalogue and stay as they are"}.", style = MaterialTheme.typography.bodyMedium, color = muted)
            Switch(if (service == Service.AniList) "Custom lists" else "Custom lists as tags", if (service == Service.AniList) "Your lists are the same on both sides" else "MyAnimeList has no custom lists. Titles get a tag with the name of each list they are in", account.lists) { syncer.lists(service, it) }
            if (service == Service.MyAnimeList && account.lists) Switch("Turn every tag into a list", "Otherwise only tags named like one of your lists count, and the rest stay as they are", account.allTags) { syncer.allTags(it) }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FluidButton("Sync now", Modifier.weight(1f), enabled = busy == null) { syncer.syncNow() }
                FluidButton("Disconnect", Modifier.weight(1f), strong = false) { syncer.disconnect(service) }
            }
        }
    }
    if (busy != null) Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        Text(busy, style = MaterialTheme.typography.bodyMedium, color = muted)
    }
    syncer.problems[service]?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
}

@Composable
private fun SignIn(service: Service, busy: Boolean) {
    val syncer = LocalSyncer.current
    val uri = LocalUriHandler.current
    val clipboard = LocalClipboardManager.current
    var client by remember { mutableStateOf(syncer.value.clients[service].orEmpty()) }
    var steps by remember { mutableStateOf(client.isEmpty()) }
    var copied by remember { mutableStateOf(false) }
    if (steps) {
        Step(1, if (service == Service.AniList) "Open AniList's developer page and choose Create New Client. Any name will do." else "Open MyAnimeList's API page and choose Create ID. Set App Type to Android. Any name, description and homepage will do.") {
            FluidButton("Open the page", strong = false) { uri.openUri(service.site) }
        }
        Step(2, "Paste this as the redirect URL, exactly as it is:") {
            Row(
                Modifier.fluidClick(RoundedCornerShape(16.dp), "Copy the link") { clipboard.setText(AnnotatedString(service.link)); copied = true }
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest).padding(horizontal = 14.dp, vertical = 12.dp),
                Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
            ) {
                Text(service.link, style = MaterialTheme.typography.labelLarge)
                Icon(if (copied) Icons.Rounded.Done else Icons.Rounded.ContentCopy, null, Modifier.size(18.dp))
            }
        }
        Step(3, "Save, then copy the client ID here. Leave the secret where it is.") { }
    }
    OutlinedTextField(
        client, { client = it.trim().take(64) }, Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(28.dp),
        textStyle = MaterialTheme.typography.bodyMedium, placeholder = { Text("${service.label} client ID", style = MaterialTheme.typography.bodyMedium) },
    )
    FluidButton("Sign in to ${service.label}", Modifier.fillMaxWidth(), enabled = client.isNotEmpty() && !busy) { syncer.begin(service, client)?.let(uri::openUri) }
    if (!steps) FluidChip("Show the steps", false) { steps = true }
}

@Composable
private fun Step(number: Int, text: String, content: @Composable () -> Unit) = Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
    Box(Modifier.size(28.dp).background(MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape), Alignment.Center) { Text("$number", style = MaterialTheme.typography.labelLarge) }
    Column(Modifier.weight(1f).padding(top = 3.dp), Arrangement.spacedBy(10.dp)) {
        Text(text, style = MaterialTheme.typography.bodyMedium)
        content()
    }
}

private fun lists(n: Int) = if (n == 1) "1 custom list" else "$n custom lists"
private fun titles(n: Int) = if (n == 1) "1 title" else "$n titles"

private fun summary(service: Service, p: Preview) = listOfNotNull(
    "add ${titles(p.addHere)} to Shiori".takeIf { p.addHere > 0 },
    "update ${titles(p.changeHere)} in Shiori".takeIf { p.changeHere > 0 },
    "add ${titles(p.addThere)} to ${service.label}".takeIf { p.addThere > 0 },
    "update ${titles(p.changeThere)} on ${service.label}".takeIf { p.changeThere > 0 },
    "add ${lists(p.listsHere)} to Shiori".takeIf { p.listsHere > 0 },
    (if (service == Service.AniList) "add ${lists(p.listsThere)} to AniList" else "tag titles on MyAnimeList with ${lists(p.listsThere)}").takeIf { p.listsThere > 0 },
    "skip ${titles(p.unknown)} that Shiori's catalogue does not have".takeIf { p.unknown > 0 },
).ifEmpty { listOf("change nothing, both lists are the same") }

private fun ago(at: Long): String {
    val minutes = (nowSeconds() - at) / 60
    return when {
        minutes < 1 -> "just now"
        minutes < 60 -> "$minutes min ago"
        minutes < 48 * 60 -> "${minutes / 60} h ago"
        else -> "${minutes / 1440} days ago"
    }
}
