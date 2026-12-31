package app.shiori.data

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.execSQL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

/** From Kitsu. */
@Serializable
data class Extras(val synopsis: String? = null, val englishTitle: String? = null, val youtubeId: String? = null)

/** From AniList: how an entry connects to others, and when it really came out. */
@Serializable
data class Media(
    val id: Long,
    val status: String? = null,
    /** As a number, 20110406, with zeros for unknown parts. */
    val released: Int? = null,
    val englishTitle: String? = null,
    val trailer: String? = null,
    val links: List<Link> = emptyList(),
    /** In total, or null when AniList does not say. */
    val episodes: Int? = null,
    /** The next episode and when it airs, in seconds. */
    val next: Int? = null,
    val nextAt: Long? = null,
) {
    @Serializable data class Link(val type: String, val to: Long)
}

/**
 * What the bundled catalogue lacks, fetched for the title being looked at and never in bulk, then
 * kept so that the second visit is instant and works offline.
 */
class Online(
    private val cache: SQLiteConnection,
    private val io: CoroutineDispatcher,
    private val get: suspend (String) -> String = ::httpGet,
    private val post: suspend (String, String) -> String = ::httpPostJson,
    private val now: () -> Long = ::nowSeconds,
) {
    private val mutex = Mutex()

    init {
        cache.execSQL("DROP TABLE IF EXISTS extras") // version 0.1
        cache.execSQL("CREATE TABLE IF NOT EXISTS kept(source TEXT, id INTEGER, body TEXT, at INTEGER, PRIMARY KEY(source, id))")
    }

    /** Throws when the title is not kept and the network fails. */
    suspend fun extras(kitsuId: Long): Extras = withContext(io) {
        kept(KITSU, listOf(kitsuId))[kitsuId]?.let { return@withContext json.decodeFromString<Extras>(it.body) }
        parseExtras(get("https://kitsu.app/api/edge/anime/$kitsuId"))
            .also { keep(KITSU, mapOf(kitsuId to json.encodeToString(it))) }
    }

    /** What AniList says a title is about, for those Kitsu has nothing on. */
    suspend fun story(anilistId: Long): String? = withContext(io) {
        kept(STORY, listOf(anilistId))[anilistId]?.takeIf { it.body.isNotEmpty() || now() - it.at < FRESH_SECONDS }?.let { return@withContext it.body.ifEmpty { null } }
        val body = buildJsonObject { put("query", "{Media(id:$anilistId){description(asHtml:false)}}") }.toString()
        val said = ((json.parseToJsonElement(post("https://graphql.anilist.co", body)) as? JsonObject)?.get("data") as? JsonObject)?.get("Media")
        val text = plainText(((said as? JsonObject)?.get("description") as? JsonPrimitive)?.contentOrNull.orEmpty())
        keep(STORY, mapOf(anilistId to text))
        text.ifEmpty { null }
    }

    /**
     * Looks up entries by AniList id, up to 50 in one request. Airing shows change, so what is kept
     * expires, but an expired answer still beats none when offline. [Batch.complete] tells whether
     * everything asked for was available.
     */
    suspend fun media(ids: List<Long>): Batch = withContext(io) {
        val wanted = ids.distinct().take(MOST)
        val have = kept(ANILIST, wanted)
        val found = have.mapValues { json.decodeFromString<Media>(it.value.body) }.toMutableMap()
        val stale = wanted.filter { id -> have[id]?.let { now() - it.at > FRESH_SECONDS || (found[id]?.nextAt ?: Long.MAX_VALUE) < now() } ?: true }
        var complete = true
        for (chunk in stale.chunked(50)) {
            try {
                val fresh = parseMedia(post("https://graphql.anilist.co", request(chunk)))
                // An id AniList has dropped is kept as empty, or it would be asked for again every time.
                val all = chunk.associateWith { id -> fresh[id] ?: Media(id) }
                keep(ANILIST, all.mapValues { json.encodeToString(it.value) })
                found += all
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (chunk.any { it !in found }) complete = false
            }
        }
        Batch(found, complete)
    }

    class Batch(val media: Map<Long, Media>, val complete: Boolean)

    suspend fun keptCount(): Int = withContext(io) {
        mutex.withLock { read("SELECT count(*) FROM kept") { it.getLong(0).toInt() }.first() }
    }

    suspend fun clear() = withContext(io) { mutex.withLock { cache.execSQL("DELETE FROM kept") } }

    private class Kept(val body: String, val at: Long)

    private suspend fun kept(source: String, ids: List<Long>): Map<Long, Kept> = mutex.withLock {
        if (ids.isEmpty()) emptyMap()
        else read("SELECT id, body, at FROM kept WHERE source = '$source' AND id IN (${ids.joinToString()})") {
            it.getLong(0) to Kept(it.getText(1), it.getLong(2))
        }.toMap()
    }

    private suspend fun keep(source: String, bodies: Map<Long, String>) = mutex.withLock {
        val s = cache.prepare("INSERT OR REPLACE INTO kept VALUES('$source', ?, ?, ${now()})")
        try {
            for ((id, body) in bodies) {
                s.bindLong(1, id)
                s.bindText(2, body)
                s.step()
                s.reset()
            }
        } finally {
            s.close()
        }
    }

    private fun <T> read(sql: String, row: (SQLiteStatement) -> T): List<T> {
        val s = cache.prepare(sql)
        try {
            return buildList { while (s.step()) add(row(s)) }
        } finally {
            s.close()
        }
    }

    companion object {
        private const val KITSU = "kitsu"
        private const val ANILIST = "anilist"
        private const val STORY = "story"
        private val breaks = Regex("(?i)\\s*<br\\s*/?>\\s*")
        private val marks = Regex("</?[a-zA-Z][^>]*>|~!|!~|__|\\*\\*")
        private val source = Regex("(?i)\\s*\\((source|written by)[^)]*\\)\\s*$")
        internal fun plainText(html: String) = html.replace(breaks, "\n").replace(marks, "").replace("&quot;", "\"").replace("&#039;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
            .replace(Regex("\n{2,}"), "\n\n").trim().replace(source, "").trim()
        private const val MOST = 200
        private const val FRESH_SECONDS = 7 * 24 * 3600L
        private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
        private val videoId = Regex("[\\w-]{5,20}")

        private const val QUERY = "query(\$ids:[Int]){Page(perPage:50){media(id_in:\$ids,type:ANIME){id status episodes " +
            "startDate{year month day} title{english} trailer{id site} nextAiringEpisode{episode airingAt} relations{edges{relationType(version:2) node{id type}}}}}}"

        private fun request(ids: List<Long>) = buildJsonObject {
            put("query", QUERY)
            putJsonObject("variables") { putJsonArray("ids") { ids.forEach { add(it) } } }
        }.toString()

        internal fun parseExtras(body: String): Extras {
            val a = json.decodeFromString<KitsuReply>(body).data.attributes
            return Extras(
                synopsis = a.synopsis.tidy(),
                englishTitle = a.titles["en"].tidy() ?: a.titles["en_us"].tidy(),
                youtubeId = a.youtubeVideoId.tidy()?.takeIf(videoId::matches),
            )
        }

        internal fun parseMedia(body: String): Map<Long, Media> =
            json.decodeFromString<AniListReply>(body).data.page.media.associate { m ->
                val trailer = m.trailer?.id.tidy()?.takeIf(videoId::matches)
                m.id to Media(
                    id = m.id,
                    status = m.status,
                    released = m.startDate?.let { d -> d.year?.let { it * 10_000 + (d.month ?: 0) * 100 + (d.day ?: 0) } },
                    englishTitle = m.title?.english.tidy(),
                    trailer = when (m.trailer?.site) {
                        "youtube" -> trailer?.let(::youtube)
                        "dailymotion" -> trailer?.let { "https://www.dailymotion.com/video/$it" }
                        else -> null
                    },
                    links = m.relations?.edges.orEmpty().filter { it.node?.type == "ANIME" && it.relationType != null }
                        .map { Media.Link(it.relationType!!, it.node!!.id) },
                    episodes = m.episodes,
                    next = m.nextAiringEpisode?.episode,
                    nextAt = m.nextAiringEpisode?.airingAt,
                )
            }

        fun youtube(id: String) = "https://www.youtube.com/watch?v=$id"

        private fun String?.tidy() = this?.trim()?.ifEmpty { null }
    }

    @Serializable private class KitsuReply(val data: KitsuData)
    @Serializable private class KitsuData(val attributes: KitsuAttributes)
    @Serializable private class KitsuAttributes(
        val synopsis: String? = null, val titles: Map<String, String?> = emptyMap(), val youtubeVideoId: String? = null,
    )

    @Serializable private class AniListReply(val data: AniListData)
    @Serializable private class AniListData(@SerialName("Page") val page: AniListPage)
    @Serializable private class AniListPage(val media: List<AniListMedia>)
    @Serializable private class AniListMedia(
        val id: Long, val status: String? = null, val episodes: Int? = null, val startDate: Day? = null, val title: Title? = null,
        val trailer: Trailer? = null, val relations: Relations? = null, val nextAiringEpisode: Next? = null,
    )
    @Serializable private class Next(val episode: Int, val airingAt: Long)
    @Serializable private class Day(val year: Int? = null, val month: Int? = null, val day: Int? = null)
    @Serializable private class Title(val english: String? = null)
    @Serializable private class Trailer(val id: String? = null, val site: String? = null)
    @Serializable private class Relations(val edges: List<Edge> = emptyList())
    @Serializable private class Edge(val relationType: String? = null, val node: Node? = null)
    @Serializable private class Node(val id: Long, val type: String? = null)
}
