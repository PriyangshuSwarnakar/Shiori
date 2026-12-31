package app.shiori

import app.shiori.data.*
import java.nio.file.Files
import kotlin.test.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*

/** Answers like AniList's schedule: 50 lines a page, by time. */
class FakeAiring(private val now: () -> Long = ::nowSeconds) {
    class Row(val media: Long, val number: Int, val at: Long)
    val rows = mutableListOf<Row>()
    var calls = 0
    /** Episodes in total, or null when nobody knows. */
    val totals = mutableMapOf<Long, Int>()
    var offline = false

    /** [out] episodes are out, and the next airs in [wait] seconds. */
    fun weekly(media: Long, out: Int, wait: Long) { for (n in 1..12) rows += Row(media, n, now() + wait + (n - out - 1) * 7 * 86400L) }

    suspend fun answer(url: String, body: String): String {
        calls++
        if (offline) throw java.io.IOException("offline")
        val v = Json.parseToJsonElement(body).jsonObject.getValue("variables").jsonObject
        fun long(key: String) = v.getValue(key).jsonPrimitive.long
        val ids = v["ids"]?.jsonArray?.map { it.jsonPrimitive.long }
        if ("from" !in v) return """{"data":{"Page":{"media":[${v.getValue("ids").jsonArray.joinToString(",") { """{"id":$it,"episodes":${totals[it.jsonPrimitive.long]}}""" }}]}}}"""
        val all = rows.filter { it.at > long("from") && it.at < long("to") && (ids == null || it.media in ids) }.sortedBy { it.at }
        val page = all.drop((long("page").toInt() - 1) * 50).take(50)
        return """{"data":{"Page":{"pageInfo":{"hasNextPage":${all.size > long("page") * 50}},"airingSchedules":[${page.joinToString(",") { """{"mediaId":${it.media},"episode":${it.number},"airingAt":${it.at},"media":{"isAdult":false,"title":{"romaji":"T${it.media}"}}}""" }}]}}}"""
    }
}

class ScheduleTest {
    private val folder = Files.createTempDirectory("shiori").toString()
    private var clock = 1_798_700_000L
    private val fake = FakeAiring { clock }
    private val profile = ProfileStore(folder, CoroutineScope(Dispatchers.Unconfined)) { clock }
    private val schedule = Schedule(folder, fake::answer) { clock }
    private val running = runBlocking { books.browse(Filter(airing = Airing.Now, formats = setOf(Format.TV)), limit = 60) }
    private val ids = runBlocking { books.idsOf(Service.AniList, running.map { it.uid }) }
    private val shows = running.filter { it.uid in ids && it.rawStatus != "FINISHED" }
    private fun refresh() = runBlocking { schedule.refresh(profile.value, books) }

    @Test fun knowsWhatIsOutWhatIsNextAndWhatToTellAbout() {
        val (a, b, c) = shows
        listOf(a, b, c).forEach { fake.weekly(ids.getValue(it.uid), 4, 3600) }
        fake.weekly(ids.getValue(shows[3].uid), 0, 7200)
        profile.progress(a, 2); profile.progress(b, 5); profile.status(c, WatchStatus.Planned); profile.status(shows[3], WatchStatus.Planned)
        refresh()
        val plan = schedule.plan
        assertEquals(mapOf(a.uid to 2), plan.waiting(profile.value, clock))
        assertEquals(5, plan.next(a.uid, clock)!!.number)
        val coming = plan.worthTelling(profile.value).filter { it.at > clock }
        // Not the one of B that was seen already, and of planned titles only the first.
        assertEquals(setOf(a.uid to 5, a.uid to 6, a.uid to 7, a.uid to 8, a.uid to 9, b.uid to 6, b.uid to 7, b.uid to 8, b.uid to 9, shows[3].uid to 1), coming.map { it.uid to it.number }.toSet())
        assertEquals(coming.sortedBy { it.at }, coming)
        assertEquals(plan, Schedule(folder, fake::answer) { clock }.plan, "It is still there after a restart")
    }

    @Test fun asksOnlyWhenNeededAndKeepsWhatItHasWhenOffline() {
        fake.weekly(ids.getValue(shows[0].uid), 4, 3600); profile.progress(shows[0], 2)
        refresh(); refresh(); assertEquals(2, fake.calls)
        val before = schedule.plan
        clock += 4 * 3600; fake.offline = true; refresh()
        assertTrue(schedule.failed); assertEquals(before, schedule.plan)
        assertEquals(5, schedule.plan.out(shows[0].uid, clock))
        fake.offline = false; runBlocking { schedule.again() }
        assertFalse(schedule.failed); assertEquals(5, fake.calls)
        profile.remove(shows[0].uid); refresh()
        assertTrue(schedule.plan.mine.isEmpty()); assertEquals(5, fake.calls, "Nothing to ask about")
    }

    @Test fun theWeekComesInSeveralPages() {
        shows.take(30).forEachIndexed { i, a -> repeat(3) { fake.rows += FakeAiring.Row(ids.getValue(a.uid), it + 1, clock + i * 60 + it * 86400L) } }
        fake.rows += FakeAiring.Row(999_999_999, 1, clock)
        runBlocking { schedule.week(books) }
        assertEquals(2, fake.calls); assertEquals(shows.take(30).size * 3, schedule.plan.week.size)
    }

    @Test fun statsCountHoursGenresAndYears() {
        val names = listOf("Death Note", "Monster", "Steins;Gate").map { n -> runBlocking { books.search(n).first() } }
        names.forEach { profile.status(it, WatchStatus.Completed) }
        profile.score(names[0], 8); profile.score(names[1], 10)
        profile.finished(names[0].uid, 20250309); profile.finished(names[1].uid, 20250000); profile.finished(names[2].uid, 0)
        val known = runBlocking { books.byUid(names.map { it.uid }) }.mapValues { Stats.Known(it.value.first, it.value.second) }
        val all = Stats.of(profile.value, known)
        assertEquals(names.sumOf { it.episodes }, all.episodes); assertEquals(9.0, all.score)
        assertEquals(known.values.sumOf { it.minutes * it.anime.episodes }, all.minutes)
        assertEquals(1, all.undated); assertEquals(listOf("2025" to 2), all.finished)
        assertEquals(names[1].uid, all.longest!!.first); assertEquals(names[1].uid, all.best.first())
        assertEquals(all.genres.sortedByDescending { it.minutes }, all.genres)
        val year = Stats.of(profile.value, known, 2025)
        assertEquals(2, year.titles); assertEquals(1, year.finished[2].second); assertEquals(1, year.finished.sumOf { it.second }, "A date without a month is in no month")
        assertEquals(listOf(2025), Stats.years(profile.value))
        assertEquals(0, Stats.of(profile.value, known, 2024).titles)
        assertEquals("9 March 2025", Day.text(20250309)); assertEquals("2025", Day.text(20250000))
    }

    @Test fun aPlaceholderCountCompletesNothing() {
        // Listed with one episode, because it had not started when the catalogue was made.
        val show = shows.first { it.episodes == 0 }
        profile.progress(show, 1)
        assertEquals(WatchStatus.Watching, profile.value.tracked.getValue(show.uid).status)
        fake.totals[ids.getValue(show.uid)] = 13; refresh()
        val now = books.current(show)
        assertEquals(13, now.episodes)
        profile.progress(now, 13)
        assertEquals(WatchStatus.Completed, profile.value.tracked.getValue(show.uid).status)
        assertTrue(runBlocking { books.browse(Filter(airing = Airing.Aired), limit = 200) }.none { it.rawStatus == "FINISHED" && books.current(it) != it })
    }

    @Test fun completingSetsTheDay() {
        profile.status(shows[0], WatchStatus.Completed)
        assertEquals(localDay(clock).number, profile.value.tracked.getValue(shows[0].uid).finished)
        profile.finished(shows[0].uid, 0); profile.score(shows[0], 7)
        assertEquals(0, profile.value.tracked.getValue(shows[0].uid).finished)
    }

    private companion object { val books: Catalogue by lazy { runBlocking { AppData.open(Files.createTempDirectory("shiori").toString(), Season.of(2026, 12)).catalogue } } }
}
