package app.shiori.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Everything clever: the pack on the phone and the user's own AI, either, both or none. */
class Ai(private val folder: String, private val catalogue: Catalogue, scope: CoroutineScope, private val http: suspend (HttpCall) -> HttpReply = ::httpSend, private val now: () -> Long = ::nowSeconds, val packs: AiPacks = AiPacks(folder, scope)) {
    private val path = "$folder/own-ai.json"
    private val memory = "$folder/own-picks.json"
    val advisor = Advisor(catalogue, { packs.pack }, packs::load)

    var own by mutableStateOf(runCatching { readTextOrNull(path)?.let { json.decodeFromString<OwnAi>(it) } }.getOrNull())
        private set

    val describes get() = packs.pack != null || own?.describe == true
    val suggests get() = packs.pack != null || own?.suggest == true

    /** Tries [new] and keeps it when it answers. Returns its models, the automatic choice first. */
    suspend fun connect(new: OwnAi): List<AiModel> {
        val clean = new.copy(key = new.key.trim(), address = new.address.trim())
        if (clean.provider == Provider.Other) OwnAiApi.checkAddress(clean.address)?.let { throw SyncProblem(it) }
        // A key is one line of plain signs. Anything else could not even be sent.
        else if (clean.key.isEmpty()) throw SyncProblem("Paste your ${clean.provider.label} key first.")
        if (clean.key.any { it.code !in 33..126 }) throw SyncProblem("That key has characters in it that no key has. Copy it again.")
        val models = plainly(clean) { OwnAiApi(clean, http).models() }
        change { clean.copy(auto = models.first().id, checked = now()) }
        return models
    }

    suspend fun models(): List<AiModel> = own!!.let { o -> plainly(o) { OwnAiApi(o, http).models() } }

    fun change(change: (OwnAi) -> OwnAi) { save(own.let { if (it == null) change(OwnAi(Provider.Claude)) else change(it) }) }
    private fun save(new: OwnAi) { own = new; runCatching { writeText(path, json.encodeToString(new)) } }
    fun disconnect() { own = null; deleteFile(path); deleteFile(memory) }

    /** Turns what went wrong into words. */
    private suspend fun <T> plainly(own: OwnAi, work: suspend () -> T): T = try { work() } catch (e: CancellationException) { throw e } catch (e: SyncProblem) { throw e } catch (e: OwnAiApi.Refused) {
        throw SyncProblem(e.message!!)
    } catch (e: Exception) { throw SyncProblem("${own.label} could not be reached. Check the connection${if (own.provider == Provider.Other) " and the address" else ""}.") }

    private suspend fun ask(task: String): List<Named> {
        val o = own ?: throw SyncProblem("No AI is connected.")
        return plainly(o) {
            val api = OwnAiApi(o, http)
            if (o.model != null) return@plainly api.titles(o.model, task)
            // New models appear all the time, so the automatic choice is looked at again now and then.
            var choices = if (o.auto.isEmpty() || now() - o.checked > WEEK) runCatching { api.models().map { it.id } }.getOrDefault(emptyList()) else emptyList()
            val first = choices.firstOrNull() ?: o.auto
            fun keep(id: String) = change { if (it.key == o.key && it.provider == o.provider) it.copy(auto = id, checked = now()) else it }
            try {
                api.titles(first, task).also { if (first != o.auto) keep(first) }
            } catch (e: OwnAiApi.Refused) {
                if (!e.other) throw e
                // Not every key may use every model, and some are retired. The next best ones get a chance.
                choices = choices.ifEmpty { api.models().map { it.id } }
                for (next in (choices - first).take(2)) try { return@plainly api.titles(next, task).also { keep(next) } } catch (again: OwnAiApi.Refused) { if (!again.other) throw again }
                throw e
            }
        }
    }

    /** What the user's own AI makes of a description. */
    suspend fun describe(text: String, stacked: Boolean): List<Suggestion> =
        found(ask("Someone is looking for an anime and describes it like this:\n\n${text.trim().take(1000)}\n\nIt may be one certain title they remember, or a kind of title they want. Name up to 20 that fit."), stacked, emptySet(), emptySet())

    @Serializable private data class Kept(val uid: String, val reason: String)
    @Serializable private data class Memory(val library: String = "", val at: Long = 0, val picks: List<Kept> = emptyList())

    /** Suggestions by the user's own AI. They are kept, and asked for anew at most once a day unless [again] is set, because every request may cost something. */
    suspend fun recommend(profile: Profile, again: Boolean = false): List<Suggestion> {
        val liked = profile.tracked.values.filter { it.score != null || it.status != WatchStatus.Planned }
        if (liked.isEmpty()) return emptyList()
        // Going one episode further is no reason to ask again.
        val library = profile.tracked.entries.sortedBy { it.key }.joinToString("") { (uid, t) -> "$uid ${t.status} ${t.score};" }.hashCode().toString() + own?.wishes
        val memory = runCatching { readTextOrNull(memory)?.let { json.decodeFromString<Memory>(it) } }.getOrNull()
        val out = profile.tracked.keys + profile.hidden.keys
        val cards = catalogue.byUid(out)
        val gone = cards.values.map { it.first.series }.toSet()
        if (!again && memory != null && memory.picks.isNotEmpty() && (memory.library == library || now() - memory.at < DAY)) {
            val known = catalogue.byUid(memory.picks.map { it.uid })
            return memory.picks.mapNotNull { p -> known[p.uid]?.first?.takeIf { it.series !in gone }?.let { Suggestion(it, p.reason) } }
        }
        fun title(uid: String, t: Tracked?) = cards[uid]?.first?.title ?: t?.title.orEmpty()
        val lines = profile.tracked.entries.sortedWith(compareByDescending<Map.Entry<String, Tracked>> { (_, t) -> abs((t.score ?: 6) - 6) + if (t.status == WatchStatus.Planned) -3 else 0 }.thenByDescending { it.value.updated }).take(120)
            .joinToString("\n") { (uid, t) -> "- ${title(uid, t)}: ${t.status.label.lowercase()}" + (t.score?.let { ", rated $it of 10" } ?: "") }
        val hidden = profile.hidden.entries.sortedByDescending { it.value }.take(40).joinToString("; ") { title(it.key, null) }
        val picks = found(
            ask("This is someone's anime library:\n\n$lines\n" + (if (hidden.isEmpty()) "" else "\nThey do not want to see: $hidden\n") +
                "\nName 40 anime they would most likely enjoy and that are not in the library, not even as another season. Mix well-known ones with less known ones. In each reason, say which of their titles it goes back to."),
            stacked = true, gone, out,
        )
        runCatching { writeText(this.memory, json.encodeToString(Memory(library, now(), picks.map { Kept(it.anime.uid, it.reason) }))) }
        return picks
    }

    /** Finds in the catalogue what an AI named, and drops what is not there. */
    private suspend fun found(named: List<Named>, stacked: Boolean, series: Set<Long>, uids: Set<String>): List<Suggestion> {
        val hits = named.mapNotNull { n -> find(n)?.let { it to n.reason } }
        val heads = if (stacked) catalogue.cards(hits.map { it.first.series }).associateBy { it.id } else emptyMap()
        return hits.map { (anime, reason) -> Suggestion((heads[anime.series] ?: anime).copy(matchedName = null), reason.ifEmpty { anime.genres.take(3).joinToString(" · ") { it.label } }) }
            .distinctBy { if (stacked) it.anime.series else it.anime.id }.filter { it.anime.series !in series && it.anime.uid !in uids }
    }

    private suspend fun find(n: Named): Anime? {
        val said = Catalogue.words(n.title)
        val short = n.title.substringBefore(':').trim()
        for (name in listOf(n.title, short).distinct()) {
            val hits = catalogue.search(name)
            fun Anime.same() = Catalogue.words(matchedName ?: title) == said
            fun Anime.near() = n.year == 0 || year == null || abs(year - n.year) <= 1
            // The right name counts even with a wrong year, and part of a name only with the right one.
            (hits.firstOrNull { it.same() && it.near() } ?: hits.firstOrNull { it.same() } ?: hits.firstOrNull { it.near() && (name == n.title || n.year != 0) })?.let { return it }
        }
        return null
    }

    private companion object {
        const val DAY = 24 * 3600L
        const val WEEK = 7 * DAY
        val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    }
}
