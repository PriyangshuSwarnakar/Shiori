package app.shiori

import app.shiori.data.*
import java.nio.file.Files
import kotlin.math.abs
import kotlin.test.*
import kotlin.time.measureTime
import kotlinx.coroutines.runBlocking

class AdvisorTest {
    companion object {
        private val data by lazy { runBlocking { withPack(AiPack.Standard) } }
        private val reader by lazy { AiPack.open(java.io.File(PACKS, AiPack.Standard.file).readBytes()).reader!! }
    }

    private fun alike(a: FloatArray, b: FloatArray) = a.indices.sumOf { (a[it] * b[it]).toDouble() }

    @Test fun readsLikeTheOriginalModel() = runBlocking {
        val happy = reader.read("That is a happy person")
        // What the model's authors publish for these sentences.
        for ((text, expected) in listOf("That is a happy dog" to 0.695, "That is a very happy person" to 0.943, "Today is a sunny day" to 0.257))
            assertTrue(abs(alike(happy, reader.read(text)) - expected) < 0.02, "$text: ${alike(happy, reader.read(text))}")
        println("READ " + measureTime { repeat(20) { reader.read("a boy finds a notebook that kills anyone whose name is written in it") } } / 20)
    }

    @Test fun splitsWordsLikeTheOriginalModel() {
        assertContentEquals(intArrayOf(101, 7592, 1010, 2088, 999, 102), reader.tokens("Hello, WORLD!"))
        assertContentEquals(intArrayOf(101, 102), reader.tokens("  "))
        assertEquals(64, reader.tokens("word ".repeat(300)).size)
        assertEquals(3, reader.tokens("\uD83D\uDE00").size)
    }

    @Test fun findsTitlesByTheirStory() = runBlocking {
        val wanted = File("description-queries.txt").readLines().filter { '|' in it }.map { it.split('|') }
        for ((pack, atLeast) in listOf(AiPack.Light to 0.25, AiPack.Standard to 0.75, AiPack.Strong to 0.75)) {
        val data = withPack(pack)
        println("$pack " + measureTime { data.ai.advisor.describe("a boy finds a notebook") })
        println("$pack again " + measureTime { data.ai.advisor.describe("a girl who wants to become a pilot") })
        val places = wanted.map { (text, title) -> title to data.ai.advisor.describe(text).indexOfFirst { title.lowercase() in it.anime.title.lowercase() } }
        println("PLACES $pack first ${places.count { it.second == 0 }}, top three ${places.count { it.second in 0..2 }}, top ten ${places.count { it.second in 0..9 }} of ${places.size}; missed ${places.filter { it.second !in 0..9 }}")
        assertTrue(places.count { it.second in 0..9 } >= places.size * atLeast, "$pack $places")
        assertEquals(14, data.ai.advisor.similar(data.catalogue.search("Death Note").first().uid).size)
        }
    }

    @Test fun plainConditionsAreKept() = runBlocking {
        val tags = data.catalogue.tags()
        val wish = Wish.of("a sad movie from the 90s without romance", tags)
        assertEquals(setOf(Format.MOVIE), wish.formats); assertEquals(1990..1999, wish.years); assertEquals(Genre.Romance.mask, wish.notGenres); assertEquals("sad", wish.text)
        assertEquals("Death Note", Wish.of("something like Death Note but in space", tags).like)
        assertEquals("in space", Wish.of("something like Death Note but in space", tags).rest)
        // Not every "no" is about a genre, and not every "like" about a title.
        assertEquals("boy with no friends", Wish.of("boy with no friends", tags).text)
        assertTrue(Wish.of("school club making movies", tags).formats.isEmpty())
        val found = data.ai.advisor.describe("a sad movie from the 90s without romance")
        assertTrue(found.size >= 10 && found.all { it.anime.format == Format.MOVIE && it.anime.year in 1990..1999 && Genre.Romance !in it.anime.genres })
        assertEquals(emptyList(), data.ai.advisor.describe("  "))
        val like = data.ai.advisor.describe("something like Death Note")
        assertTrue(like.none { it.anime.title == "Death Note" } && like.all { it.reason.startsWith("Like Death Note") })
    }

    private suspend fun library(vararg titles: Triple<String, WatchStatus, Int?>) = Profile(tracked = titles.associate { (name, status, score) ->
        data.catalogue.search(name, stacked = true).first().uid to Tracked(name, status, score = score, updated = 1)
    })

    @Test fun suggestsWhatFitsTheLibrary() = runBlocking {
        val profile = library(
            Triple("Yuru Camp", WatchStatus.Completed, 10), Triple("K-On!", WatchStatus.Completed, 9), Triple("Non Non Biyori", WatchStatus.Completed, 9), Triple("Berserk", WatchStatus.Dropped, 2),
        )
        lateinit var picks: List<Suggestion>
        println("RECOMMEND " + measureTime { picks = data.ai.advisor.recommend(profile) })
        picks.take(12).forEach { println("PICK ${it.anime.title} — ${it.reason}") }
        assertEquals(40, picks.size)
        assertEquals(40, picks.map { it.anime.series }.distinct().size)
        val own = data.catalogue.byUid(profile.tracked.keys.toList()).values.map { it.first.series }
        assertTrue(picks.none { it.anime.series in own }, "Suggests something already there")
        assertTrue(picks.take(12).count { Genre.SliceOfLife in it.anime.genres } >= 9)
        assertTrue(picks.none { Genre.Horror in it.anime.genres })
        assertTrue(picks.take(6).map { it.reason.substringBefore(" · ") }.distinct().size >= 2, "Only goes by one title")

        val first = picks.first().anime.uid
        assertTrue(data.ai.advisor.recommend(profile.copy(hidden = mapOf(first to 1))).none { it.anime.uid == first })
        assertEquals(emptyList(), data.ai.advisor.recommend(Profile()))
        assertEquals(emptyList(), data.ai.advisor.recommend(library(Triple("Berserk", WatchStatus.Dropped, 1))))
    }

    @Test fun factsAreComplete() = runBlocking {
        val facts = data.catalogue.facts()
        println("FACTS " + measureTime { data.catalogue.facts() })
        val note = data.catalogue.search("Death Note").first()
        val fact = facts.getValue(note.id)
        assertEquals(listOf(note.uid, note.title, note.series, true, note.year, note.season?.index, note.format), listOf(fact.uid, fact.title, fact.series, fact.first, fact.year, fact.season, fact.format))
        assertTrue(facts.size > 39_000 && facts.values.any { it.year == null })
    }

    @Test fun manyTitlesAreNoTrouble() = runBlocking {
        val many = data.catalogue.browse(Filter(sort = Sort.Popularity), limit = 600)
        val time = measureTime { assertEquals(40, data.ai.advisor.recommend(Profile(tracked = many.associate { it.uid to Tracked(it.title, WatchStatus.Completed) })).size) }
        println("RECOMMEND600 $time")
    }

    @Test fun similarTitlesBelongToOtherSeries() = runBlocking {
        val note = data.catalogue.search("Death Note").first()
        val found = data.ai.advisor.similar(note.uid)
        println("SIMILAR ${found.map { it.title }}")
        assertEquals(14, found.size)
        assertTrue(found.none { it.series == note.series })
        assertEquals(emptyList(), data.ai.advisor.similar("mal:0"))
    }
}

private fun File(name: String) = java.io.File("src/jvmTest/resources/$name")

internal val PACKS: String = System.getProperty("shiori.packs")

/** The app's data with an AI pack in place, as if it had been downloaded. */
internal suspend fun withPack(pack: AiPack, folder: String = Files.createTempDirectory("shiori").toString()): AppData {
    val from = java.io.File(PACKS, pack.file)
    check(from.exists()) { "Build the packs with tools/build_ai.py into $PACKS first" }
    Files.createSymbolicLink(java.io.File(folder, "ai-${pack.sha256.take(12)}-${pack.file}").toPath(), from.toPath())
    return AppData.open(folder, Season.of(2026, 12))
}
