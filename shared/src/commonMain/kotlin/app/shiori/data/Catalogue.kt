package app.shiori.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.execSQL
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The catalogue on this phone: the one in the app and what [Updates] adds to it. One connection, so calls take turns. */
class Catalogue(private val db: SQLiteConnection, private val io: CoroutineDispatcher, val now: Season) {
    private val mutex = Mutex()

    /** How many episodes unfinished titles really have, by uid, as AniList says now. 0 when it does not know either. */
    private var totals by mutableStateOf(emptyMap<String, Int>())
    fun learn(new: Map<String, Int>) { if (new.any { totals[it.key] != it.value }) locked(this) { totals = totals + new } }

    /** The same title with what has been learned since it was read. */
    fun current(anime: Anime): Anime = totals[anime.uid]?.takeIf { it != anime.episodes && anime.rawStatus != "FINISHED" }?.let { anime.copy(episodes = it) } ?: anime

    /** Goes up when titles were added or changed, for screens that show them. */
    var version by mutableStateOf(0); private set
    internal fun changed() { version++ }

    /** All or nothing, and with nobody reading in between. */
    internal suspend fun <T> write(work: (SQLiteConnection) -> T): T = withContext(io) {
        mutex.withLock {
            db.execSQL("BEGIN IMMEDIATE")
            try { work(db).also { db.execSQL("COMMIT") } } catch (e: Throwable) { runCatching { db.execSQL("ROLLBACK") }; throw e }
        }
    }

    suspend fun lastUpdate(): String =
        query("SELECT v FROM meta WHERE k='lastUpdate'") { it.getText(0) }.first()

    /** Every tag, most used first. */
    private var tags: List<Tag>? = null
    suspend fun tags(): List<Tag> = tags ?: query("SELECT id, name, theme, uses FROM tag ORDER BY uses DESC", read = ::tag).also { tags = it }

    /** With [stacked], a series takes one place, shown by its first entry if that matches, else its best match. */
    suspend fun browse(filter: Filter, stacked: Boolean = false, limit: Int = PAGE, offset: Int = 0): List<Anime> {
        val (where, args) = where(filter)
        val newest = filter.sort == Sort.Newest
        val soonest = newest && filter.airing == Airing.Upcoming
        val order = when {
            soonest -> "season IS NULL, season, id" // soonest first when looking ahead
            newest -> "season DESC, id"
            filter.sort == Sort.Rating -> "rank DESC, id"
            filter.sort == Sort.Title -> "title COLLATE NOCASE, id"
            else -> "pop DESC, id"
        }
        // SQLite takes the other columns from the row that holds the min or max.
        val pick = if (!stacked) "" else if (soonest) ", min(season)" else if (newest) ", max(season)" else ", min(place)"
        val group = if (stacked) "GROUP BY series" else ""
        return query("SELECT $CARD$pick FROM anime WHERE $where $group ORDER BY $order LIMIT $limit OFFSET $offset", args, ::card)
    }

    suspend fun count(filter: Filter, stacked: Boolean = false): Int {
        val (where, args) = where(filter)
        val what = if (stacked) "count(DISTINCT series)" else "count(*)"
        return query("SELECT $what FROM anime WHERE $where", args) { it.getLong(0).toInt() }.first()
    }

    private fun where(f: Filter): Pair<String, List<Any>> {
        val clauses = mutableListOf("adult = 0")
        val args = mutableListOf<Any>()
        fun add(sql: String, vararg values: Any) { clauses += sql; args.addAll(values) }

        if (f.genres.isNotEmpty()) {
            val mask = f.genres.fold(0L) { m, g -> m or g.mask }
            add("genres & ? = ?", mask, mask)
        }
        // One lookup per tag, joined by AND, so that a title needs all of them.
        f.tags.forEach { add("id IN (SELECT anime FROM anime_tag WHERE tag = ?)", it.id) }
        if (f.seriesOnly) add("series_size >= 3")
        if (f.formats.isNotEmpty()) {
            add("type IN (${f.formats.joinToString { "?" }})", *f.formats.map { it.name }.toTypedArray())
        }
        when (f.airing) {
            Airing.Now -> add("season = ?", now.index.toLong())
            Airing.Upcoming -> add("(season > ? OR (season IS NULL AND status = 'UPCOMING'))", now.index.toLong())
            Airing.Aired -> add("(season <= ? OR (season IS NULL AND status = 'FINISHED'))", now.index.toLong())
            // "Newest" should not open on shows announced for years from now.
            null -> if (f.sort == Sort.Newest) add("season <= ?", now.index.toLong())
        }
        f.decade?.let { add("year BETWEEN ? AND ?", it.toLong(), it + 9L) }
        f.minScore?.let { add("score >= ?", it.toDouble()) }
        return clauses.joinToString(" AND ") to args
    }

    /** Finds titles in any language by the beginnings of words, best match first. */
    suspend fun search(text: String, stacked: Boolean = false): List<Anime> {
        val words = words(text)
        if (words.isEmpty()) return emptyList()
        val match = words.joinToString(" ") { "\"$it\"*" }
        // The best known come first by id, except for those added later, which are looked through from the other end.
        val hits = listOf("" to 400, "DESC" to 100).flatMap { (way, most) ->
            query(
                "SELECT $CARD, anime.synonyms, pop FROM search JOIN anime ON anime.id = search.rowid " +
                    "WHERE search MATCH ? AND adult = 0 ORDER BY search.rowid $way LIMIT $most",
                listOf(match),
            ) { Triple(card(it), it.getText(CARD_COLUMNS), it.getLong(CARD_COLUMNS + 1)) }
        }.distinctBy { it.first.id }.sortedWith(compareBy({ -it.third }, { it.first.id }))

        return hits.map { (anime, synonyms, _) ->
            val own = closeness(anime.title, words)
            val other = synonyms.lineSequence().filter { it.isNotEmpty() }
                .map { it to closeness(it, words) }.minByOrNull { it.second }
            if (other != null && other.second < own) anime.copy(matchedName = other.first) to other.second
            else anime to own
        }.sortedWith(
            // Sequels are often listed under the plain name too. The original has the shorter title.
            // The sort is stable, so popularity settles whatever is left.
            compareBy({ it.second }, { if (it.second == 0) it.first.title.length else 0 }),
        ).map { it.first }
            .let { found -> if (stacked) found.distinctBy { it.series } else found }.take(80)
    }

    /** 0 the exact name, 1 starts with it, 2 has every word, 3 anything else. */
    private fun closeness(name: String, query: List<String>): Int {
        val have = words(name)
        return when {
            have == query -> 0
            have.size >= query.size && query.indices.all { i ->
                if (i == query.lastIndex) have[i].startsWith(query[i]) else have[i] == query[i]
            } -> 1
            query.all { q -> have.any { it.startsWith(q) } } -> 2
            else -> 3
        }
    }

    suspend fun details(uid: String): AnimeDetails? {
        val base = query(
            "SELECT $CARD, status, season, minutes, studios, synonyms, mal, anilist, kitsu, anidb, simkl " +
                "FROM anime WHERE uid = ?", listOf(uid),
        ) { s ->
            fun id(i: Int) = if (s.isNull(CARD_COLUMNS + i)) null else s.getLong(CARD_COLUMNS + i)
            fun lines(i: Int) = s.getText(CARD_COLUMNS + i).split("\n").filter { it.isNotEmpty() }
            AnimeDetails(
                anime = card(s),
                rawStatus = s.getText(CARD_COLUMNS),
                season = id(1)?.let { Season(it.toInt()) },
                minutes = id(2)?.toInt(),
                studios = lines(3),
                tags = emptyList(),
                synonyms = lines(4),
                series = emptyList(),
                related = emptyList(),
                links = listOfNotNull(
                    id(5)?.let { ServiceLink("MyAnimeList", "https://myanimelist.net/anime/$it") },
                    id(6)?.let { ServiceLink("AniList", "https://anilist.co/anime/$it") },
                    id(7)?.let { ServiceLink("Kitsu", "https://kitsu.app/anime/$it") },
                    id(8)?.let { ServiceLink("AniDB", "https://anidb.net/anime/$it") },
                    id(9)?.let { ServiceLink("Simkl", "https://simkl.com/anime/$it") },
                ),
                kitsuId = id(7),
                anilistId = id(6),
            )
        }.firstOrNull() ?: return null
        val anime = base.anime
        return base.copy(
            tags = query(
                "SELECT tag.id, name, theme, uses FROM anime_tag JOIN tag ON tag.id = tag WHERE anime = ? ORDER BY theme DESC, uses",
                listOf(anime.id), ::tag,
            ),
            series = series(anime.series).takeIf { it.size > 1 }.orEmpty(),
            related = query(
                "SELECT $CARD FROM anime WHERE adult = 0 AND series != ? AND id IN (SELECT other FROM relation WHERE anime = ?) " +
                    "ORDER BY season IS NULL, season, id", listOf(anime.series, anime.id), ::card,
            ),
        )
    }

    /** Cards for titles saved by their lasting id, with their episode length. Unknown ones are left out. */
    suspend fun byUid(uids: Collection<String>): Map<String, Pair<Anime, Int>> = uids.distinct().chunked(500).flatMap { some ->
        query("SELECT $CARD, minutes FROM anime WHERE uid IN (${some.joinToString { "?" }})", some) { s ->
            card(s) to if (s.isNull(CARD_COLUMNS)) 0 else s.getLong(CARD_COLUMNS).toInt()
        }
    }.associateBy { it.first.uid }

    suspend fun studiosOf(uids: Collection<String>): Map<String, List<String>> = uids.distinct().chunked(500).flatMap { some ->
        query("SELECT uid, studios FROM anime WHERE uid IN (${some.joinToString { "?" }})", some) { it.getText(0) to it.getText(1).split("\n").filter(String::isNotEmpty) }
    }.toMap()

    /** Cards in the order asked for. */
    suspend fun cards(ids: List<Long>): List<Anime> {
        val found = ids.distinct().chunked(500).flatMap { some -> query("SELECT $CARD FROM anime WHERE id IN (${some.joinToString()})", emptyList(), ::card) }.associateBy { it.id }
        return ids.mapNotNull(found::get)
    }

    /** What the [Advisor] weighs, for every title it may suggest. Fetched as one text, since asking for 400,000 values one by one takes a phone seconds. */
    internal suspend fun facts(): Map<Long, Fact> {
        val all = query(
            "SELECT group_concat(id || char(31) || uid || char(31) || title || char(31) || series || char(31) || place || char(31) || pop || char(31) || rank || char(31) || " +
                "genres || char(31) || ifnull(year, '') || char(31) || ifnull(season, '') || char(31) || type, char(30)) FROM anime WHERE adult = 0",
        ) { it.getText(0) }.first()
        return all.splitToSequence('\u001E').associate { row ->
            val v = row.split('\u001F')
            v[0].toLong() to Fact(v[1], v[2], v[3].toLong(), v[4] == "0", v[5].toInt(), v[6].toFloat(), v[7].toLong(), v[8].toIntOrNull(), v[9].toIntOrNull(), Format.of(v[10]))
        }
    }

    internal suspend fun tagsOf(ids: Collection<Long>): Map<Long, List<Tag>> = ids.distinct().chunked(500).flatMap { some ->
        query("SELECT anime, id, name, theme, uses FROM anime_tag JOIN tag ON tag.id = anime_tag.tag WHERE anime IN (${some.joinToString()})", emptyList()) { s ->
            s.getLong(0) to Tag(s.getLong(1), s.getText(2), s.getLong(3) != 0L, s.getLong(4).toInt())
        }
    }.groupBy({ it.first }, { it.second })

    internal suspend fun withAnyTag(tags: List<Long>): Set<Long> =
        query("SELECT anime FROM anime_tag WHERE tag IN (${tags.joinToString()})", emptyList()) { it.getLong(0) }.toSet()

    /** What a service calls these titles, as far as it has them. */
    suspend fun idsOf(service: Service, uids: Collection<String>): Map<String, Long> = uids.distinct().chunked(500).flatMap { some ->
        val id = service.column
        query("SELECT uid, $id FROM anime WHERE $id IS NOT NULL AND uid IN (${some.joinToString { "?" }})", some) { it.getText(0) to it.getLong(1) }
    }.toMap()

    /** The other way round, with the title. */
    suspend fun named(service: Service, ids: Collection<Long>): Map<Long, Pair<String, String>> = ids.chunked(500).flatMap { some ->
        val id = service.column
        query("SELECT $id, uid, title FROM anime WHERE $id IN (${some.joinToString()})") { it.getLong(0) to (it.getText(1) to it.getText(2)) }
    }.toMap()

    private val Service.column get() = when (this) { Service.AniList -> "anilist"; Service.MyAnimeList -> "mal" }

    /** Everything in a series by release date, as far as the catalogue knows it. */
    suspend fun series(id: Long): List<Entry> = query(
        "SELECT $CARD, status, season, minutes, anilist, mal FROM anime WHERE series = ? AND adult = 0 " +
            "ORDER BY season IS NULL, season, place", listOf(id),
    ) { s ->
        fun number(i: Int) = if (s.isNull(CARD_COLUMNS + i)) null else s.getLong(CARD_COLUMNS + i)
        Entry(
            card(s), s.getText(CARD_COLUMNS), number(1)?.let { Season(it.toInt()) }, number(2)?.toInt(), number(3),
            listed = number(3) != null || number(4) != null,
        )
    }

    private suspend fun <T> query(sql: String, args: List<Any> = emptyList(), read: (SQLiteStatement) -> T): List<T> =
        withContext(io) {
            mutex.withLock {
                val statement = db.prepare(sql)
                try {
                    args.forEachIndexed { i, arg ->
                        when (arg) {
                            is Long -> statement.bindLong(i + 1, arg)
                            is Double -> statement.bindDouble(i + 1, arg)
                            else -> statement.bindText(i + 1, arg.toString())
                        }
                    }
                    buildList { while (statement.step()) add(read(statement)) }
                } finally {
                    statement.close()
                }
            }
        }

    companion object {
        const val PAGE = 60
        private const val CARD = "anime.id, uid, anime.title, type, episodes, year, score, picture, genres, series, series_size, season, status"
        private const val CARD_COLUMNS = 13
        private val BETWEEN = Regex("[^\\p{L}\\p{N}]+")

        /**
         * Before a show starts it is often listed with one episode, and one without an end with those so far. Neither
         * is a total, and taking it for one would complete the show too early.
         */
        private fun plausible(episodes: Int, format: String, status: String) = when {
            status == "FINISHED" || format == "MOVIE" -> episodes
            episodes == 1 || status == "ONGOING" && episodes > 60 -> 0
            else -> episodes
        }

        private fun card(s: SQLiteStatement) = Anime(
            id = s.getLong(0),
            uid = s.getText(1),
            title = s.getText(2),
            format = Format.of(s.getText(3)),
            episodes = plausible(s.getLong(4).toInt(), s.getText(3), s.getText(12)),
            year = if (s.isNull(5)) null else s.getLong(5).toInt(),
            score = if (s.isNull(6)) null else s.getDouble(6),
            picture = if (s.isNull(7)) null else s.getText(7),
            genres = Genre.fromMask(s.getLong(8)),
            series = s.getLong(9),
            seriesSize = s.getLong(10).toInt(),
            season = if (s.isNull(11)) null else Season(s.getLong(11).toInt()),
            rawStatus = s.getText(12),
        )

        private fun tag(s: SQLiteStatement) = Tag(s.getLong(0), s.getText(1), s.getLong(2) == 1L, s.getLong(3).toInt())

        /** Splits the way the search index does: letters and digits only. */
        internal fun words(text: String): List<String> =
            foldAccents(text).lowercase().split(BETWEEN).filter { it.isNotEmpty() }
    }
}
