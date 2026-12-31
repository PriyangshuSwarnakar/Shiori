package app.shiori.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.execSQL
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

/**
 * Keeps the catalogue current. The one in the app is as old as its source, so whatever AniList got since then is added
 * to the copy on this phone, and shows that were not over yet are brought up to date. Added titles come after all
 * others by id, which is how the AI packs keep fitting.
 */
class Updates(private val catalogue: Catalogue, private val post: suspend (String, String) -> String = ::httpPostJson, private val now: () -> Long = ::nowSeconds, private val pause: suspend (Long) -> Unit = ::delay) {
    /** [checked] is when everything was last looked through, in seconds, or 0. */
    data class State(val checked: Long = 0, val added: Int = 0)

    var state by mutableStateOf(State()); private set
    var busy by mutableStateOf(false); private set
    var failed by mutableStateOf(false); private set
    private val running = Mutex()
    private var tried = 0L

    /** Looks for something new when a day has passed, or now with [force]. Returns whether anything changed. */
    suspend fun run(force: Boolean = false): Boolean = withContext(ioDispatcher) {
        running.withLock {
            catalogue.write(::prepare)
            state = catalogue.write(::stateOf)
            // After a failure there is no hurry either.
            if (!force && (now() - state.checked in 0..DAY || now() - tried in 0..600)) return@withLock false
            tried = now(); busy = true; failed = false
            var changed = 0
            var first = true
            suspend fun page(arguments: String, page: Int): Page {
                // AniList allows 30 requests a minute, and the rest of the app wants some too.
                if (!first) pause(3000)
                first = false
                val query = "{Page(page:$page,perPage:50){pageInfo{hasNextPage} media(type:ANIME,$arguments){$FIELDS}}}"
                val body = buildJsonObject { put("query", query) }.toString()
                return json.decodeFromString<Reply>(post("https://graphql.anilist.co", body)).data.page
            }
            try {
                // Each page is saved by itself, so nothing is lost when this is cut off.
                val known = catalogue.write { it.meta("newest")?.toLong() ?: it.number("SELECT ifnull(max(anilist), 0) FROM anime WHERE id <= ${it.meta("base")}") }
                var newest = known
                for (n in 1..40) {
                    val got = page("sort:ID_DESC", n)
                    newest = maxOf(newest, got.media.maxOfOrNull { it.id } ?: 0)
                    changed += catalogue.write { db -> save(db, got.media.filter { it.id > known }) }
                    if (!got.pageInfo.hasNextPage || got.media.any { it.id <= known }) break
                }
                catalogue.write { it.keep("newest", "$newest") }

                val since = state.checked.takeIf { it > 0 }?.let { localDay(it).run { Season.of(year, month) } } ?: catalogue.lastUpdate().split('-').let { Season.of(it[0].toInt(), it[1].toInt()) }
                for (index in minOf(since.index - 1, catalogue.now.index - 1)..catalogue.now.index + 2) {
                    val key = "season:$index"
                    if (!force && now() - (catalogue.write { it.meta(key) }?.toLong() ?: 0) in 0..3 * DAY) continue
                    var n = 1
                    do {
                        val got = page("season:${SEASONS[index % 4]},seasonYear:${index / 4}", n++)
                        changed += catalogue.write { save(it, got.media) }
                    } while (got.pageInfo.hasNextPage && n <= 20)
                    catalogue.write { it.keep(key, "${now()}") }
                }
                catalogue.write { it.keep("checked", "${now()}") }
            } catch (e: CancellationException) {
                tried = 0
                throw e
            } catch (e: Exception) {
                failed = true
            } finally {
                busy = false
                if (changed > 0) catalogue.changed()
            }
            state = catalogue.write(::stateOf)
            changed > 0
        }
    }

    private fun prepare(db: SQLiteConnection) {
        db.execSQL("CREATE TABLE IF NOT EXISTS fresh(id INTEGER PRIMARY KEY)") // what has been touched since the catalogue was made
        if (db.meta("base") == null) db.keep("base", "${db.number("SELECT max(id) FROM anime")}")
        db.execSQL("CREATE INDEX IF NOT EXISTS a_pop ON anime(pop DESC, id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS a_anilist ON anime(anilist)")
        db.execSQL("CREATE INDEX IF NOT EXISTS a_mal ON anime(mal)")
    }

    private fun stateOf(db: SQLiteConnection) = State(db.meta("checked")?.toLong() ?: 0, db.number("SELECT count(*) FROM anime WHERE adult = 0 AND id > ${db.meta("base")}").toInt())

    /** Returns how many titles are new or different now. */
    private fun save(db: SQLiteConnection, media: List<Media>): Int {
        val base = db.meta("base")!!.toLong()
        // Known elsewhere, but not yet as one of AniList's.
        val nameless = db.rows("SELECT lower(title), id, year FROM anime WHERE anilist IS NULL AND mal IS NULL AND (status != 'FINISHED' OR year IS NOT NULL)") { it.getText(0) to (it.getLong(1) to if (it.isNull(2)) null else it.getLong(2).toInt()) }.toMap()
        val tags = db.rows("SELECT id, name FROM tag") { plain(it.getText(1)) to it.getLong(0) }.toMap()
        var changed = 0
        for (m in media) {
            val title = m.title?.romaji?.trim()?.ifEmpty { null } ?: m.title?.english ?: m.title?.native ?: continue
            val season = m.seasonYear?.let { y -> SEASONS.indexOf(m.season).takeIf { it >= 0 }?.let { y * 4 + it } } ?: m.startDate?.let { d -> d.year?.let { y -> d.month?.let { Season.of(y, it).index } } }
            val year = m.seasonYear ?: m.startDate?.year
            val status = when (m.status) { "RELEASING" -> "ONGOING"; "NOT_YET_RELEASED" -> "UPCOMING"; null -> "UNKNOWN"; else -> m.status }
            val pop = (4.15 * ln(m.popularity + 1.0) - 7.1).roundToInt().coerceIn(1, 70)
            // Scores given before a show has aired are wishes, not ratings.
            val score = m.averageScore?.takeIf { status != "UPCOMING" && it > 0 }?.let { it / 10.0 }
            val trust = pop / (pop + 25.0)
            val rank = if (score == null) 0.0 else trust * score + (1 - trust) * MEAN
            val adult = m.isAdult == true || "Hentai" in m.genres
            val traits = (m.genres + m.tags.filter { it.rank >= 40 && it.isAdult != true && it.isMediaSpoiler != true }.map { it.name }).map(::plain)
            val genres = traits.fold(0L) { mask, name -> mask or (GENRES[name]?.mask ?: 0) }
            val marks = traits.mapNotNull { tags[THEMES[it] ?: it] }.distinct()
            val studios = m.studios?.nodes.orEmpty().joinToString("\n") { it.name }
            val format = when (m.format) { "TV", "TV_SHORT" -> "TV"; "MOVIE", "OVA", "ONA", "SPECIAL" -> m.format; "MUSIC" -> "SPECIAL"; else -> "UNKNOWN" }

            val old = db.rows("SELECT id FROM anime WHERE anilist = ?", m.id) { it.getLong(0) }.firstOrNull()
                ?: m.idMal?.let { mal -> db.rows("SELECT id FROM anime WHERE mal = ?", mal) { it.getLong(0) }.firstOrNull() }
                ?: nameless[title.lowercase()]?.takeIf { it.second == null || year == null || it.second == year }?.first
            if (old != null) {
                val open = db.number("SELECT count(*) FROM anime WHERE id = $old AND (status != 'FINISHED' OR id IN (SELECT id FROM fresh))") > 0
                db.run("UPDATE anime SET anilist = ifnull(anilist, ?), mal = ifnull(mal, ?) WHERE id = ?", m.id, m.idMal, old)
                if (!open) continue
                val before = db.rows(LOOK, old) { row -> (0..7).map { if (row.isNull(it)) null else row.getText(it) } }
                db.run(
                    "UPDATE anime SET status = ?, episodes = ?, season = ifnull(?, season), year = ifnull(?, year), minutes = ifnull(?, minutes), score = ?, rank = ?, pop = ?, picture = ifnull(picture, ?), " +
                        "type = CASE WHEN type = 'UNKNOWN' THEN ? ELSE type END, genres = genres | ?, studios = CASE WHEN studios = '' THEN ? ELSE studios END WHERE id = ?",
                    status, m.episodes ?: 0, season, year, m.duration, score, rank, pop, m.coverImage?.large, format, genres, studios, old,
                )
                for (t in marks) db.run("INSERT OR IGNORE INTO anime_tag VALUES(?, ?)", t, old)
                db.run("INSERT OR IGNORE INTO fresh VALUES(?)", old)
                if (before != db.rows(LOOK, old) { row -> (0..7).map { if (row.isNull(it)) null else row.getText(it) } }) changed++
                continue
            }
            if (status == "CANCELLED") continue
            val id = db.number("SELECT max(id) FROM anime") + 1
            val others = (listOf(m.title?.english, m.title?.native) + m.synonyms).mapNotNull { it?.replace('\n', ' ')?.trim() }.filter { it.isNotEmpty() && !it.equals(title, ignoreCase = true) }.distinct().joinToString("\n")
            db.run(
                "INSERT INTO anime VALUES(${List(25) { "?" }.joinToString()})", id, if (m.idMal != null) "mal:${m.idMal}" else "anilist:${m.id}", title, format, m.episodes ?: 0, status, season, year,
                m.duration, score, rank, pop, m.coverImage?.large, studios, genres, others, m.idMal, m.id, null, null, null, if (adult) 1 else 0, id, 0, 1,
            )
            db.run("INSERT INTO search(rowid, title, synonyms) VALUES(?, ?, ?)", id, title, others)
            for (t in marks) db.run("INSERT OR IGNORE INTO anime_tag VALUES(?, ?)", t, id)
            db.run("INSERT INTO fresh VALUES(?)", id)
            connect(db, id, m.relations?.edges.orEmpty().filter { it.node?.type == "ANIME" }, base)
            changed++
        }
        return changed
    }

    /** Puts a new title into the series it belongs to. What it is related to may itself be new, or still to come and then finds this one. */
    private fun connect(db: SQLiteConnection, id: Long, edges: List<Edge>, base: Long) {
        for (e in edges.sortedBy { KIN.indexOf(it.relationType).let { i -> if (i < 0) KIN.size else i } }) {
            val other = db.rows("SELECT id, series FROM anime WHERE anilist = ?", e.node!!.id) { it.getLong(0) to it.getLong(1) }.firstOrNull() ?: continue
            db.run("INSERT OR IGNORE INTO relation VALUES(?, ?)", id, other.first)
            db.run("INSERT OR IGNORE INTO relation VALUES(?, ?)", other.first, id)
            val own = db.number("SELECT series FROM anime WHERE id = $id")
            // Two series that stood apart in the catalogue stay apart.
            if (e.relationType !in KIN || own == other.second || own <= base && other.second <= base) continue
            val (into, from) = if (own <= base) own to other.second else other.second to own
            db.run("UPDATE anime SET series = ? WHERE series = ?", into, from)
            // One that is new altogether is stood for by its earliest part, any other by the same as before.
            val head = if (into <= base) into else db.number("SELECT id FROM anime WHERE series = $into ORDER BY season IS NULL, season, type != 'TV', id LIMIT 1")
            val size = db.number("SELECT count(*) FROM anime WHERE series = $into AND (mal IS NOT NULL OR anilist IS NOT NULL)")
            db.run("UPDATE anime SET series = ?, series_size = max(1, ?), place = CASE WHEN id = ? THEN 0 WHEN id > ? THEN 1000 + id ELSE place END WHERE series = ?", head, size, head, base, into)
        }
    }

    @Serializable private class Reply(val data: Data)
    @Serializable private class Data(@SerialName("Page") val page: Page)
    @Serializable private class Page(val pageInfo: Info = Info(), val media: List<Media> = emptyList())
    @Serializable private class Info(val hasNextPage: Boolean = false)
    @Serializable private class Media(
        val id: Long, val idMal: Long? = null, val isAdult: Boolean? = null, val title: Title? = null, val synonyms: List<String> = emptyList(), val format: String? = null, val status: String? = null,
        val season: String? = null, val seasonYear: Int? = null, val startDate: Start? = null, val episodes: Int? = null, val duration: Int? = null, val averageScore: Int? = null, val popularity: Int = 0,
        val coverImage: Cover? = null, val genres: List<String> = emptyList(), val tags: List<Mark> = emptyList(), val studios: Studios? = null, val relations: Relations? = null,
    )
    @Serializable private class Title(val romaji: String? = null, val english: String? = null, val native: String? = null)
    @Serializable private class Start(val year: Int? = null, val month: Int? = null)
    @Serializable private class Cover(val large: String? = null)
    @Serializable private class Mark(val name: String, val rank: Int = 0, val isAdult: Boolean? = null, val isMediaSpoiler: Boolean? = null)
    @Serializable private class Studios(val nodes: List<Studio> = emptyList())
    @Serializable private class Studio(val name: String)
    @Serializable private class Relations(val edges: List<Edge> = emptyList())
    @Serializable private class Edge(val relationType: String? = null, val node: Node? = null)
    @Serializable private class Node(val id: Long, val type: String? = null)

    private companion object {
        const val DAY = 24 * 3600L
        /** The average of all scores, see tools/build_catalogue.py. */
        const val MEAN = 6.25
        const val LOOK = "SELECT status, episodes, season, minutes, score, pop, genres, picture FROM anime WHERE id = ?"
        const val FIELDS = "id idMal isAdult title{romaji english native} synonyms format status season seasonYear startDate{year month} episodes duration averageScore popularity coverImage{large:extraLarge} " +
            "genres tags{name rank isAdult isMediaSpoiler} studios(isMain:true){nodes{name}} relations{edges{relationType(version:2) node{id type}}}"
        val SEASONS = listOf("WINTER", "SPRING", "SUMMER", "FALL")
        /** Relations that make two titles one series, the closest first. */
        val KIN = listOf("PREQUEL", "PARENT", "SEQUEL", "SIDE_STORY", "SUMMARY", "COMPILATION", "CONTAINS", "ALTERNATIVE", "SPIN_OFF")
        val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

        /** Tags are written a little differently everywhere. */
        fun plain(name: String) = name.lowercase().replace('-', ' ').trim().removeSuffix("s")
        val GENRES = Genre.entries.associateBy { plain(it.label) } + mapOf("mahou shoujo" to Genre.MagicalGirl, "real robot" to Genre.Mecha, "super robot" to Genre.Mecha, "iyashikei" to Genre.SliceOfLife)
        /** AniList's words for the themes, where they differ. */
        val THEMES = mapOf(
            "time manipulation" to "time travel", "time loop" to "time travel", "super power" to "super power", "death game" to "survival", "work" to "work life", "robot" to "robots & ai", "android" to "robots & ai",
            "artificial intelligence" to "robots & ai", "video game" to "game", "virtual world" to "game", "e sport" to "game", "found family" to "family", "family life" to "family", "iyashikei" to "healing", "space opera" to "space", "organized crime" to "crime",
        ).mapValues { plain(it.value) }

        fun bind(s: SQLiteStatement, args: Array<out Any?>) = args.forEachIndexed { i, a ->
            when (a) {
                null -> s.bindNull(i + 1)
                is Int -> s.bindLong(i + 1, a.toLong())
                is Long -> s.bindLong(i + 1, a)
                is Double -> s.bindDouble(i + 1, a)
                else -> s.bindText(i + 1, a.toString())
            }
        }
        fun SQLiteConnection.run(sql: String, vararg args: Any?) { val s = prepare(sql); try { bind(s, args); s.step() } finally { s.close() } }
        fun <T> SQLiteConnection.rows(sql: String, vararg args: Any?, read: (SQLiteStatement) -> T): List<T> { val s = prepare(sql); try { bind(s, args); return buildList { while (s.step()) add(read(s)) } } finally { s.close() } }
        fun SQLiteConnection.number(sql: String): Long = rows(sql) { it.getLong(0) }.first()
        fun SQLiteConnection.meta(key: String): String? = rows("SELECT v FROM meta WHERE k = ?", key) { it.getText(0) }.firstOrNull()
        fun SQLiteConnection.keep(key: String, value: String) = run("INSERT OR REPLACE INTO meta VALUES(?, ?)", key, value)
    }
}
