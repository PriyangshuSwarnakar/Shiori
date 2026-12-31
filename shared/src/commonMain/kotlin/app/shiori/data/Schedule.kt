package app.shiori.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

/** One episode and when it is first shown in Japan, in seconds. */
@Serializable
data class Slot(val media: Long, val uid: String, val title: String, val number: Int, val at: Long)

/** What is known about coming episodes. [asked] are the titles [mine] was fetched for, with their AniList numbers. */
@Serializable
data class Plan(
    val mine: List<Slot> = emptyList(), val asked: Map<String, Long> = emptyMap(), val at: Long = 0,
    /** Episodes in total of the titles in [asked], or 0 when AniList does not know. */
    val totals: Map<String, Int> = emptyMap(),
    /** Everything that airs in the coming week. */
    val week: List<Slot> = emptyList(), val weekAt: Long = 0,
) {
    fun next(uid: String, now: Long): Slot? = mine.firstOrNull { it.uid == uid && it.at > now }

    /** How many episodes are out, as far as the schedule tells. */
    fun out(uid: String, now: Long): Int {
        val of = mine.filter { it.uid == uid }
        return of.filter { it.at <= now }.maxOfOrNull { it.number } ?: of.minOfOrNull { it.number }?.minus(1) ?: 0
    }

    /** Titles being watched that have episodes out which were not seen yet, with how many. */
    fun waiting(profile: Profile, now: Long): Map<String, Int> = profile.with(WatchStatus.Watching)
        .associateWith { out(it, now) - profile.tracked.getValue(it).progress }.filterValues { it > 0 }

    /** Worth a notification: the next episodes of what is being watched, and the start of what is planned. */
    fun worthTelling(profile: Profile): List<Slot> = mine.filter { slot ->
        val t = profile.tracked[slot.uid]
        t != null && (t.status == WatchStatus.Watching && t.progress < slot.number || t.status == WatchStatus.Planned && slot.number == 1)
    }
}

/** Fetches the airing schedule from AniList and keeps it, so that the calendar and notifications work offline. */
class Schedule(private val folder: String, private val post: suspend (String, String) -> String = ::httpPostJson, private val now: () -> Long = ::nowSeconds) {
    private val path = "$folder/schedule.json"
    private val fetching = Mutex()

    var plan by mutableStateOf(runCatching { readTextOrNull(path)?.let { json.decodeFromString<Plan>(it) } }.getOrNull() ?: Plan())
        private set
    var busy by mutableStateOf(false)
        private set
    /** Set when the last attempt failed. What was known before is still there. */
    var failed by mutableStateOf(false)
        private set

    /** Brings the user's own titles up to date, when they changed or some hours have passed. */
    suspend fun refresh(profile: Profile, catalogue: Catalogue) = withContext(ioDispatcher) {
        val open = profile.tracked.filterValues { it.status == WatchStatus.Watching || it.status == WatchStatus.Planned }.keys
        // The catalogue may be behind on what has started, but not on what is over.
        val running = catalogue.byUid(open).filterValues { it.first.rawStatus != "FINISHED" }.keys
        val ids = catalogue.idsOf(Service.AniList, running)
        catalogue.learn(plan.totals)
        fetch({ ids != plan.asked || stale(plan.at) }) { mine(ids) }
        catalogue.learn(plan.totals)
    }

    /** The same titles again, for when the app is not open. */
    suspend fun again() = withContext(ioDispatcher) { fetch({ stale(plan.at) }) { mine(plan.asked) } }

    suspend fun week(catalogue: Catalogue) = withContext(ioDispatcher) {
        fetch({ stale(plan.weekAt) }) {
            val from = now() - DAY
            val found = slots(null, from, from + 8 * DAY)
            val known = catalogue.named(Service.AniList, found.map { it.mediaId }.distinct())
            plan.copy(week = found.mapNotNull { f -> known[f.mediaId]?.let { (uid, title) -> Slot(f.mediaId, uid, title, f.episode, f.airingAt) } }, weekAt = now())
        }
    }

    /** When the catalogue has grown, the week may have more in it. */
    fun forgetWeek() { plan = plan.copy(weekAt = 0) }

    private suspend fun mine(ids: Map<String, Long>): Plan {
        val from = now() - 14 * DAY
        val uids = ids.entries.associate { it.value to it.key }
        val found = uids.keys.chunked(200).flatMap { slots(it, from, from + 49 * DAY) }
        return plan.copy(mine = found.sortedBy { it.airingAt }.mapNotNull { f -> uids[f.mediaId]?.let { Slot(f.mediaId, it, f.media?.title?.romaji.orEmpty(), f.episode, f.airingAt) } }, asked = ids, at = now(), totals = totals(uids))
    }

    private suspend fun totals(uids: Map<Long, String>): Map<String, Int> = uids.keys.chunked(50).flatMap { ids ->
        val body = buildJsonObject { put("query", TOTALS); putJsonObject("variables") { putJsonArray("ids") { ids.forEach { add(it) } } } }.toString()
        json.decodeFromString<Reply>(post("https://graphql.anilist.co", body)).data.page.media.map { uids.getValue(it.id) to (it.episodes ?: 0) }
    }.toMap()

    private fun stale(at: Long) = now() - at !in 0..FRESH

    private suspend fun fetch(needed: () -> Boolean, get: suspend () -> Plan) = fetching.withLock {
        if (!needed()) return@withLock
        busy = true
        try {
            plan = get()
            failed = false
            writeText(path, json.encodeToString(plan))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed = true
        } finally {
            busy = false
        }
    }

    private suspend fun slots(ids: List<Long>?, from: Long, to: Long): List<Aired> = buildList {
        var page = 1
        do {
            val body = buildJsonObject {
                put("query", if (ids == null) WEEK else MINE)
                putJsonObject("variables") {
                    put("page", page); put("from", from); put("to", to)
                    if (ids != null) putJsonArray("ids") { ids.forEach { add(it) } }
                }
            }.toString()
            val reply = json.decodeFromString<Reply>(post("https://graphql.anilist.co", body)).data.page
            addAll(reply.airingSchedules.filter { it.media?.isAdult != true })
            page++
        } while (reply.pageInfo.hasNextPage && page <= 12)
    }

    @Serializable private class Reply(val data: Data)
    @Serializable private class Data(@SerialName("Page") val page: Page)
    @Serializable private class Page(val pageInfo: Info = Info(), val airingSchedules: List<Aired> = emptyList(), val media: List<Total> = emptyList())
    @Serializable private class Total(val id: Long, val episodes: Int? = null)
    @Serializable private class Info(val hasNextPage: Boolean = false)
    @Serializable private class Aired(val mediaId: Long, val episode: Int, val airingAt: Long, val media: About? = null)
    @Serializable private class About(val isAdult: Boolean? = null, val title: Name? = null)
    @Serializable private class Name(val romaji: String? = null)

    companion object {
        private const val DAY = 24 * 3600L
        private const val FRESH = 3 * 3600L
        private const val REST = "{pageInfo{hasNextPage} airingSchedules(airingAt_greater:\$from,airingAt_lesser:\$to,sort:TIME"
        private const val WEEK = "query(\$page:Int,\$from:Int,\$to:Int){Page(page:\$page,perPage:50)$REST){mediaId episode airingAt media{isAdult}}}}"
        private const val MINE = "query(\$page:Int,\$from:Int,\$to:Int,\$ids:[Int]){Page(page:\$page,perPage:50)$REST,mediaId_in:\$ids){mediaId episode airingAt media{title{romaji}}}}}"
        private const val TOTALS = "query(\$ids:[Int]){Page(perPage:50){media(id_in:\$ids,type:ANIME){id episodes}}}"
        private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

        private val open = HashMap<String, Schedule>()
        /** The one for this folder, which the app shares with its work in the background. */
        fun at(folder: String): Schedule = locked(open) { open.getOrPut(folder) { Schedule(folder) } }
    }
}
