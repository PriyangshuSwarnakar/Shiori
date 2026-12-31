package app.shiori.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** A title with the reason it is shown. */
data class Suggestion(val anime: Anime, val reason: String)

/** The few things about a title that decide whether and how high it is suggested. */
class Fact(val uid: String, val title: String, val series: Long, val first: Boolean, val listed: Int, val rank: Float, val genres: Long, val year: Int?, val season: Int?, val format: Format) {
    /** The name without what follows it, because not every spin-off is on record as belonging to its series. */
    val name: String get() = title.lowercase().substringBefore(": ").substringBefore(" x ").let(Catalogue::words).joinToString(" ")
}

/** Suggests titles, by a description or by the library. All of it happens on the phone, with whatever [pack] is there; without one nothing is found. */
class Advisor(private val catalogue: Catalogue, private val pack: () -> AiPack?, private val load: suspend () -> ByteArray?) {
    private class Known(val pack: AiPack, val reader: Reader?, val meaning: Meaning, val facts: Array<Fact?>, val places: Map<String, Int>, /** The place that stands for each series. */ val heads: Map<Long, Int>)

    private val lock = Mutex()
    private var known: Known? = null

    private suspend fun known(): Known? = lock.withLock {
        val wanted = pack() ?: return@withLock null.also { known = null }
        known?.takeIf { it.pack == wanted }?.let { return@withLock it }
        // The old one goes first, since two at once may be too much for a phone.
        known = null
        val open = AiPack.open(load() ?: return@withLock null)
        open.meaning.let { meaning ->
            val byId = catalogue.facts()
            val facts = Array(meaning.size) { byId[meaning.ids[it].toLong()] }
            Known(wanted, open.reader, meaning, facts, facts.withIndex().mapNotNull { (i, f) -> f?.let { it.uid to i } }.toMap(), facts.withIndex().mapNotNull { (i, f) -> f?.takeIf { it.first }?.let { it.series to i } }.toMap())
        }.also { known = it }
    }

    /** Reads the files ahead of the first description. */
    suspend fun prepare() = withContext(Dispatchers.Default) { known(); Unit }

    /** [stacked] shows whole series by their first part, whichever part fitted best. */
    suspend fun describe(text: String, stacked: Boolean = true, limit: Int = 40): List<Suggestion> = withContext(Dispatchers.Default) {
        val k = known() ?: return@withContext emptyList()
        val wish = Wish.of(text, catalogue.tags())
        val model = wish.like?.let { name ->
            catalogue.search(name, stacked = true).firstOrNull { Catalogue.words(it.matchedName ?: it.title) == Catalogue.words(name) }
        }
        val said = if (model != null) wish.rest else wish.text
        if (said.isBlank() && model == null && wish.formats.isEmpty() && wish.years == null) return@withContext emptyList()
        val score = FloatArray(k.meaning.size)
        if (said.isNotBlank()) {
            val near = k.reader?.let { k.meaning.byText(it.read(said)) } ?: FloatArray(score.size)
            val words = k.meaning.byWords(Meaning.roots(said).toSet().associateWith { 1f })
            for (i in score.indices) score[i] = near[i] + words[i] * (if (k.reader == null) ALONE else WORDS)
        }
        val example = model?.let { k.places[it.uid] }
        if (example != null) closeTo(k.meaning, example).forEachIndexed { i, s -> score[i] += s }
        val without = if (wish.notTags.isEmpty()) emptySet() else catalogue.withAnyTag(wish.notTags.map { it.id })
        for (i in score.indices) {
            val f = k.facts[i]
            val fits = f != null && f.genres and wish.notGenres == 0L && (wish.formats.isEmpty() || f.format in wish.formats) &&
                (wish.years == null || f.year != null && f.year in wish.years) && k.meaning.ids[i].toLong() !in without && f.series != model?.series
            // Nudges what people have heard of ahead of its near twins, no more than that.
            score[i] = if (fits) score[i] + f.listed / 600f + f.rank * 0.018f else Float.NEGATIVE_INFINITY
        }
        val picked = best(k, score, limit).map { i -> if (stacked) k.heads[k.facts[i]!!.series]?.takeIf { score[it] > Float.NEGATIVE_INFINITY } ?: i else i }
        val cards = catalogue.cards(picked.map { k.meaning.ids[it].toLong() })
        val tags = catalogue.tagsOf(cards.map { it.id })
        val roots = Meaning.roots(text).toSet()
        cards.map { anime ->
            val shared = (anime.genres.map { it.label } + tags[anime.id].orEmpty().map { it.name }).distinctBy { it.lowercase() }
                .filter { name -> Meaning.roots(name).let { it.isNotEmpty() && roots.containsAll(it) } && wish.notGenres and (anime.genres.firstOrNull { it.label == name }?.mask ?: 0) == 0L }
            val lead = if (model != null) listOf("Like ${model.title}") else emptyList()
            Suggestion(anime, (lead + shared.take(3)).ifEmpty { anime.genres.take(3).map { it.label } }.joinToString(" · "))
        }
    }

    /** What to watch next, going by what is in the library and how it was rated. */
    suspend fun recommend(profile: Profile, limit: Int = 40): List<Suggestion> = withContext(Dispatchers.Default) {
        if (profile.tracked.isEmpty()) return@withContext emptyList()
        val k = known() ?: return@withContext emptyList()
        val known = profile.tracked.mapNotNull { (uid, t) -> k.places[uid]?.let { Seen(it, k.facts[it]!!.series, t, weigh(t)) } }
        // One title speaks for each series, or a long one would drown out the rest.
        val seen = known.groupBy { it.series }.values.map { all -> all.maxBy { kotlin.math.abs(it.weight) } }
        val liked = seen.filter { it.weight > 0 }.sortedWith(compareByDescending<Seen> { it.weight }.thenByDescending { it.tracked.updated }).take(LIKED)
        if (liked.isEmpty()) return@withContext emptyList()
        val disliked = seen.filter { it.weight < 0 }.sortedBy { it.weight }.take(LIKED / 2)

        val n = k.meaning.size
        // The three liked titles closest to each candidate, best first.
        val top = Array(3) { FloatArray(n) }
        val from = IntArray(n)
        liked.forEachIndexed { which, one ->
            val near = closeTo(k.meaning, one.place)
            for (i in 0 until n) {
                val s = near[i] * (0.6f + 0.4f * one.weight)
                if (s > top[0][i]) { top[2][i] = top[1][i]; top[1][i] = top[0][i]; top[0][i] = s; from[i] = which }
                else if (s > top[1][i]) { top[2][i] = top[1][i]; top[1][i] = s }
                else if (s > top[2][i]) top[2][i] = s
            }
        }
        val against = FloatArray(n)
        for (one in disliked) closeTo(k.meaning, one.place).forEachIndexed { i, s -> against[i] = maxOf(against[i], -one.weight * s) }

        val out = profile.tracked.keys + profile.hidden.keys
        val gone = out.mapNotNull { k.places[it]?.let { i -> k.facts[i]!!.series } }.toSet()
        val names = out.mapNotNull { k.places[it]?.let { i -> k.facts[i]!!.name } }.toSet()
        val counted = minOf(3, liked.size)
        val score = FloatArray(n) { i ->
            val f = k.facts[i]
            if (!worthSuggesting(f) || f!!.series in gone) Float.NEGATIVE_INFINITY
            else (top[0][i] * 2 + (if (counted > 1) top[1][i] else top[0][i]) + (if (counted > 2) top[2][i] else top[0][i])) / 4 - against[i] * 0.4f + f.rank * 0.035f
        }
        // Takes turns between the liked titles, so that the first row is not all about one of them.
        val pool = best(k, score, limit * 5).filter { k.facts[it]!!.name !in names }.toMutableList()
        val used = IntArray(liked.size)
        val picked = ArrayList<Int>()
        while (picked.size < limit && pool.isNotEmpty()) {
            val next = pool.maxBy { score[it] - 0.03f * used[from[it]] }
            pool -= next; picked += next; used[from[next]]++
        }
        explain(k, picked) { liked[from[it]] }
    }

    /** Other series in the same vein as one title. */
    suspend fun similar(uid: String, limit: Int = 14): List<Anime> = withContext(Dispatchers.Default) {
        val k = known() ?: return@withContext emptyList()
        val place = k.places[uid] ?: return@withContext emptyList()
        val own = k.facts[place]!!.series
        val name = k.facts[place]!!.name
        val near = closeTo(k.meaning, place)
        for (i in near.indices) near[i] = k.facts[i].let { if (!worthSuggesting(it) || it!!.series == own) Float.NEGATIVE_INFINITY else near[i] + it.rank * 0.02f }
        catalogue.cards(best(k, near, limit + 10).filter { k.facts[it]!!.name != name }.take(limit).map { k.meaning.ids[it].toLong() })
    }

    private class Seen(val place: Int, val series: Long, val tracked: Tracked, val weight: Float)

    private suspend fun explain(k: Known, picked: List<Int>, source: (Int) -> Seen): List<Suggestion> {
        val sources = picked.map(source)
        val cards = catalogue.cards(picked.map { k.meaning.ids[it].toLong() }).associateBy { it.id }
        val names = catalogue.cards(sources.map { k.meaning.ids[it.place].toLong() }.distinct()).associateBy { it.id }
        val tags = catalogue.tagsOf(cards.keys + names.keys)
        return picked.zip(sources).mapNotNull { (place, seen) ->
            val anime = cards[k.meaning.ids[place].toLong()] ?: return@mapNotNull null
            val old = names[k.meaning.ids[seen.place].toLong()] ?: return@mapNotNull null
            // The rarest themes both have say the most.
            val shared = tags[anime.id].orEmpty().toSet().intersect(tags[old.id].orEmpty().toSet()).filter { it.theme }.sortedBy { it.uses }.map { it.name }
                .ifEmpty { anime.genres.filter { it in old.genres }.map { it.label } }
            val why = when {
                (seen.tracked.score ?: 0) >= 7 -> "Because you liked"
                seen.tracked.status == WatchStatus.Planned -> "Because you plan to watch"
                seen.tracked.status == WatchStatus.Watching -> "Because you're watching"
                else -> "Because you watched"
            }
            Suggestion(anime, "$why ${old.title}" + shared.take(2).joinToString("") { " · $it" })
        }
    }

    private fun worthSuggesting(f: Fact?) = f != null && f.first && f.listed >= 12 && f.rank > 0 && (f.season == null || f.season <= catalogue.now.index)

    /** Feel by genres and tags, together with what the story is about. */
    private fun closeTo(meaning: Meaning, place: Int): FloatArray {
        val feel = meaning.byFeel(meaning.feel(place))
        if (!meaning.hasText) return feel
        val text = meaning.byText(meaning.text(place))
        return FloatArray(feel.size) { feel[it] * 0.55f + text[it] * 0.45f }
    }

    /** From -1, hated, to 1, loved. */
    private fun weigh(t: Tracked): Float = when (val score = t.score) {
        null -> when (t.status) { WatchStatus.Completed -> 0.5f; WatchStatus.Watching -> 0.45f; WatchStatus.Planned -> 0.15f; WatchStatus.Paused -> 0f; WatchStatus.Dropped -> -0.6f }
        else -> (score - 5.5f) / 4.5f
    }

    /** The highest places, at most one for each series. */
    private fun best(k: Known, score: FloatArray, limit: Int): List<Int> {
        val taken = HashSet<Any>()
        return score.indices.filter { score[it] > Float.NEGATIVE_INFINITY }.sortedByDescending { score[it] }.asSequence().filter { k.facts[it]!!.let { f -> taken.add(f.series) and taken.add(f.name) } }.take(limit).toList()
    }

    private companion object { const val WORDS = 0.015f; const val ALONE = 0.05f; const val LIKED = 40 }
}

/** A description with the parts taken out that are plain conditions: "a 90s film like Akira without romance". */
internal class Wish(
    val text: String, val rest: String, val like: String?, val formats: Set<Format>, val years: IntRange?, val notGenres: Long, val notTags: List<Tag>,
) {
    companion object {
        private val not = Regex("\\b(?:no|without|not|non|isn't|nothing with)\\s+(?:any\\s+|too much\\s+|much\\s+|a\\s+)?([\\p{L}-]+(?:\\s[\\p{L}-]+)?)", RegexOption.IGNORE_CASE)
        private val decade = Regex("\\b(?:from\\s+|in\\s+)?(?:the\\s+)?(19[6-9]0|20[0-2]0|[6-9]0|00)'?s\\b", RegexOption.IGNORE_CASE)
        private val film = Regex("\\b(?:movies?|films?)\\b", RegexOption.IGNORE_CASE)
        private val making = Regex("\\b(making|make|makes|shoot|director)\\b", RegexOption.IGNORE_CASE)
        private val gap = Regex("\\s+")
        private val like = Regex("\\b(?:like|similar to)\\s+(.+?)(?=,|\\s+(?:but|with|without|set|where|and)\\b|$)", RegexOption.IGNORE_CASE)

        fun of(text: String, tags: List<Tag>): Wish {
            var rest = text
            var genres = 0L
            val unwanted = ArrayList<Tag>()
            fun same(a: String, b: String) = Meaning.roots(a).let { it.isNotEmpty() && it == Meaning.roots(b) }
            for (match in not.findAll(text)) {
                val said = match.groupValues[1]
                // "no romance please" may have caught a word too many.
                for (name in listOf(said, said.substringBefore(' ')).distinct()) {
                    val genre = Genre.entries.firstOrNull { same(it.label, name) || it == Genre.Romance && same("romantic", name) }
                    val named = tags.filter { same(it.name, name) }
                    if (genre == null && named.isEmpty()) continue
                    if (genre != null) genres = genres or genre.mask
                    unwanted += named
                    rest = rest.replace(match.value.removeSuffix(said) + name, " ")
                    break
                }
            }
            val years = decade.find(rest)?.let { m ->
                val said = m.groupValues[1].toInt()
                rest = rest.replace(m.value, " ")
                val start = when { said >= 1900 -> said; said == 0 -> 2000; else -> 1900 + said }
                start..start + 9
            }
            // Film as a subject, such as a club making films, is not a wish for one.
            val formats = if (film.containsMatchIn(rest) && !making.containsMatchIn(rest)) setOf(Format.MOVIE) else emptySet()
            if (formats.isNotEmpty()) rest = film.replace(rest, " ")
            val example = like.find(rest)
            return Wish(clean(rest), clean(example?.let { rest.replace(it.value, " ") } ?: rest), example?.groupValues?.get(1)?.trim(), formats, years, genres, unwanted)
        }

        private val filler = Regex("^(?:(?:i|want|wanna|would|like|to|watch|find|me|show|an?|anime|something|some|about|where|that|which|is|series|please|but|with|and)\\b[\\s,]*)+", RegexOption.IGNORE_CASE)
        private fun clean(text: String) = filler.replace(text.replace(gap, " ").trim(' ', ',', '.'), "").trim(' ', ',', '.')
            .let { if (it.any(Char::isLetterOrDigit)) it else "" }
    }
}
