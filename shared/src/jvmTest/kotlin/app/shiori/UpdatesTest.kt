package app.shiori

import app.shiori.data.*
import java.nio.file.Files
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*

class UpdatesTest {
    private val folder = Files.createTempDirectory("shiori").toString()
    private var clock = 1_798_700_000L
    private val winter = Season.of(2026, 12)
    private val latest = mutableListOf<String>()
    private val seasonal = mutableMapOf<String, List<String>>()
    private var calls = 0
    private var failAfter = Int.MAX_VALUE
    private val data = runBlocking { AppData.open(folder, winter) }
    private val books = data.catalogue

    private fun answer(body: String): String {
        if (++calls > failAfter) throw java.io.IOException("offline")
        val q = Json.parseToJsonElement(body).jsonObject.getValue("query").jsonPrimitive.content
        val all = if ("sort:ID_DESC" in q) latest else seasonal[Regex("season:(\\w+),seasonYear:(\\d+)").find(q)!!.let { "${it.groupValues[1]} ${it.groupValues[2]}" }].orEmpty()
        val page = Regex("page:(\\d+)").find(q)!!.groupValues[1].toInt()
        return """{"data":{"Page":{"pageInfo":{"hasNextPage":${all.size > page * 50}},"media":[${all.drop((page - 1) * 50).take(50).joinToString(",")}]}}}"""
    }
    private val updates = Updates(books, { _, body -> answer(body) }, { clock }, {})
    private fun run(force: Boolean = false) = runBlocking { updates.run(force) }
    private fun find(name: String) = runBlocking { books.search(name) }

    private fun media(id: Long, title: String, mal: Long? = null, status: String = "RELEASING", episodes: Int? = 12, adult: Boolean = false, relations: String = "", popularity: Int = 50000, year: Int = 2026) =
        """{"id":$id,"idMal":$mal,"isAdult":$adult,"title":{"romaji":"$title","english":"$title in English","native":null},"synonyms":[],"format":"TV","status":"$status","season":"FALL","seasonYear":$year,
        "startDate":{"year":$year,"month":10},"episodes":$episodes,"duration":24,"averageScore":80,"popularity":$popularity,"coverImage":{"large":"https://x/$id.jpg"},"genres":["Fantasy"],
        "tags":[{"name":"Time Loop","rank":90,"isAdult":false,"isMediaSpoiler":false},{"name":"Pirates","rank":90,"isAdult":false,"isMediaSpoiler":true}],"studios":{"nodes":[{"name":"Studio Test"}]},"relations":{"edges":[$relations]}}"""
    private fun edge(type: String, id: Long) = """{"relationType":"$type","node":{"id":$id,"type":"ANIME"}}"""

    @Test fun addsNewTitlesOnceWithEverythingAboutThem() {
        latest += media(900_001, "Zyxqua Voyage"); latest += media(900_000, "Zyxqua Indecent", adult = true); latest += media(5, "Old thing")
        assertTrue(run())
        val anime = find("zyxqua").single()
        assertEquals("anilist:900001", anime.uid); assertEquals(8.0, anime.score); assertEquals(listOf(Genre.Fantasy), anime.genres); assertEquals(winter.index, anime.season!!.index)
        assertEquals("Zyxqua Voyage in English", find("voyage in english").first { it.uid == anime.uid }.matchedName)
        val tags = runBlocking { books.tagsOf(listOf(anime.id)) }.getValue(anime.id).map { it.name }
        assertTrue("Time travel" in tags, "$tags"); assertFalse("Pirates" in tags, "A spoiler")
        assertTrue(runBlocking { books.browse(Filter(airing = Airing.Now), limit = 400) }.any { it.uid == anime.uid })
        assertEquals(1, updates.state.added); assertEquals(1, books.version)
        val asked = calls
        assertFalse(run()); assertEquals(asked, calls, "Not again on the same day")
        clock += 90_000
        assertFalse(run()); assertEquals(asked + 1, calls, "Only the newest on the next day"); assertEquals(1, find("zyxqua").size)
    }

    @Test fun joinsSeriesInAnyOrder() {
        val old = find("sousou no frieren").first()
        val anilist = runBlocking { books.idsOf(Service.AniList, listOf(old.uid)) }.getValue(old.uid)
        val before = runBlocking { books.series(old.series) }.size
        // The third part is seen before the second, and a crossover joins nothing.
        latest += media(900_012, "Zyxqua Part 3", relations = edge("PREQUEL", 900_011), year = 2027); latest += media(900_011, "Zyxqua Part 2", relations = edge("SEQUEL", 900_012) + "," + edge("PREQUEL", anilist))
        latest += media(900_010, "Vorbla", relations = edge("CHARACTER", anilist))
        latest += media(900_022, "Qorv 2", relations = edge("PREQUEL", 900_021), year = 2027); latest += media(900_021, "Qorv", relations = edge("SEQUEL", 900_022))
        run()
        val all = runBlocking { books.series(old.series) }
        assertEquals(before + 2, all.size); assertTrue(find("zyxqua").all { it.series == old.series })
        assertEquals(old.uid, runBlocking { books.browse(Filter(), stacked = true, limit = 2000) }.first { it.series == old.series }.uid, "Still stood for by the first part")
        assertNotEquals(old.series, find("vorbla").first().series)
        val pair = find("qorv"); assertEquals(1, pair.map { it.series }.toSet().size); assertEquals("Qorv", pair.first { it.id == it.series }.title); assertTrue(pair.all { it.seriesSize == 2 })
    }

    @Test fun bringsOpenShowsUpToDateAndLeavesFinishedOnesAlone() {
        val open = runBlocking { books.browse(Filter(airing = Airing.Now, formats = setOf(Format.TV)), limit = 60) }.first { it.rawStatus != "FINISHED" && it.uid.startsWith("mal:") }
        val done = find("cowboy bebop").first()
        seasonal["FALL 2026"] = listOf(media(900_030, "Something", mal = open.uid.removePrefix("mal:").toLong(), status = "FINISHED", episodes = 13), media(900_031, "Else", mal = done.uid.removePrefix("mal:").toLong(), episodes = 99))
        run()
        val now = runBlocking { books.byUid(listOf(open.uid, done.uid)) }
        assertEquals("FINISHED", now.getValue(open.uid).first.rawStatus); assertEquals(13, now.getValue(open.uid).first.episodes); assertEquals(open.title, now.getValue(open.uid).first.title)
        assertEquals(done.episodes, now.getValue(done.uid).first.episodes); assertEquals(0, updates.state.added)
    }

    @Test fun keepsWhatItHasWhenTheConnectionBreaksAndGoesOnLater() {
        for (i in 120 downTo 1) latest += media(900_000L + i, "Zyxqua Number $i")
        failAfter = 1
        assertTrue(run()); assertTrue(updates.failed); assertEquals(50, updates.state.added); assertEquals(0, updates.state.checked)
        failAfter = Int.MAX_VALUE
        assertFalse(run(), "Not at once"); clock += 700
        assertTrue(run()); assertFalse(updates.failed); assertEquals(120, updates.state.added)
        assertEquals(120, runBlocking { AppData.open(folder, winter) }.catalogue.let { c -> runBlocking { Updates(c, { _, b -> answer(b) }, { clock }, {}).also { it.run() }.state.added } }, "Still there after a restart")
    }

    /** Against the real AniList, only when asked for: SHIORI_LIVE=1. */
    @Test fun live() {
        if (System.getenv("SHIORI_LIVE") == null) return
        val start = System.currentTimeMillis()
        val real = Updates(books)
        val upcoming = { runBlocking { books.count(Filter(airing = Airing.Upcoming)) to books.count(Filter(airing = Airing.Now)) } }
        val before = upcoming()
        runBlocking { real.run() }
        println("LIVE ${System.currentTimeMillis() - start} ms, failed ${real.failed}, ${real.state}, upcoming/now $before -> ${upcoming()}")
        println("LIVE now: " + runBlocking { books.browse(Filter(airing = Airing.Now, formats = setOf(Format.TV)), stacked = true, limit = 12) }.joinToString { "${it.title} (${it.score})" })
        java.io.File("$folder/catalogue-2.db").copyTo(java.io.File(System.getenv("SHIORI_LIVE")), true)
        assertFalse(real.failed)
    }
}
