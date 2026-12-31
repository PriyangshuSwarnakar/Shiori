package app.shiori

import app.shiori.data.*
import java.nio.file.Files
import kotlin.test.*
import kotlinx.coroutines.runBlocking

class CatalogueTest {
    companion object {
        private val fall2026 = Season.of(2026, 12)
        private val data by lazy {
            runBlocking { AppData.open(Files.createTempDirectory("shiori").toString(), fall2026) }
        }
    }

    private fun run(block: suspend Catalogue.() -> Unit) = runBlocking { data.catalogue.block() }

    @Test fun genreFilterNeedsEveryChosenGenre() = run {
        val both = setOf(Genre.SciFi, Genre.Romance)
        val found = browse(Filter(genres = both))
        assertEquals(Catalogue.PAGE, found.size)
        assertTrue(found.all { it.genres.containsAll(both) })
    }

    @Test fun tagFilterNeedsEveryChosenTagInTheSameEntry() = run {
        val ghost = tags().first { it.name == "Ghost" }
        val school = tags().first { it.name == "School club" }
        val f = Filter(genres = setOf(Genre.Horror, Genre.Supernatural), tags = setOf(ghost, school))
        for (stacked in listOf(false, true)) {
            val found = browse(f, stacked, limit = 1000)
            assertTrue(found.isNotEmpty())
            for (anime in found) {
                assertTrue(anime.genres.containsAll(f.genres), anime.title)
                assertTrue(details(anime.uid)!!.tags.map { it.id }.containsAll(listOf(ghost.id, school.id)), anime.title)
            }
            assertEquals(count(f, stacked), found.size)
        }
        assertTrue(count(f) < count(f.copy(tags = setOf(ghost))))
    }

    @Test fun stackingShowsEachSeriesOnce() = run {
        for (sort in Sort.entries) {
            val found = browse(Filter(sort = sort), stacked = true, limit = 300)
            assertEquals(300, found.map { it.series }.toSet().size, sort.name)
        }
        assertEquals(1, search("attack on titan", stacked = true).count { it.title.startsWith("Shingeki no Kyojin") && it.format == Format.TV })
        assertTrue(search("attack on titan").count { it.title.startsWith("Shingeki no Kyojin") } > 4)
        val f = Filter(sort = Sort.Rating)
        assertTrue(browse(f, true).map { it.series }.intersect(browse(f, true, offset = Catalogue.PAGE).map { it.series }.toSet()).isEmpty())
    }

    @Test fun pagesDoNotOverlap() = run {
        val f = Filter(sort = Sort.Title)
        assertTrue(browse(f).map { it.id }.intersect(browse(f, offset = Catalogue.PAGE).map { it.id }.toSet()).isEmpty())
    }

    @Test fun filtersCombine() = run {
        val f = Filter(formats = setOf(Format.MOVIE), decade = 1990, minScore = 8, sort = Sort.Rating)
        val found = browse(f, limit = 1000)
        assertEquals(count(f), found.size)
        assertTrue(found.isNotEmpty() && found.all { it.format == Format.MOVIE && it.year in 1990..1999 && it.score!! >= 8 })
    }

    @Test fun findsByEnglishJapaneseAndPartialNames() = run {
        val aot = search("attack on titan").first()
        assertEquals("Shingeki no Kyojin", aot.title)
        assertEquals("attack on titan", aot.matchedName?.lowercase())
        assertEquals("Steins;Gate", search("steins gate").first().title)
        assertEquals("Shingeki no Kyojin", search("進撃の巨人").first().title)
        assertTrue(search("full metal alch").any { it.title.startsWith("Fullmetal Alchemist") })
        assertTrue(search("nausicaa").any { it.title.contains("Nausicaä") })
    }

    @Test fun oddSearchTextIsHarmless() = run {
        listOf("", "  ", "\"", "* OR", "a' --", "NEAR(", "🙂").forEach { search(it) }
    }

    @Test fun adultTitlesAreHiddenButOrdinaryOnesAreNot() = run {
        assertTrue(search("boku no pico").none { it.title == "Boku no Pico" })
        assertTrue(search("hunter x hunter").any { it.title == "Hunter x Hunter (2011)" })
        assertTrue(search("parasyte").isNotEmpty())
    }

    @Test fun seasonsFollowTheClock() = run {
        assertTrue(browse(Filter(airing = Airing.Now)).all { it.year == 2026 })
        assertTrue(browse(Filter(sort = Sort.Newest)).all { it.year!! <= 2026 })
        assertEquals("Upcoming", airingLabel("UPCOMING", Season.of(2027, 1), now))
        assertEquals("Since Summer 2026", airingLabel("UPCOMING", Season.of(2026, 7), now))
        assertEquals("Finished", airingLabel("FINISHED", now, now))
    }

    @Test fun detailsIncludeRelationsAndServiceIds() = run {
        val d = assertNotNull(details("mal:9253"))
        assertEquals("Steins;Gate", d.anime.title)
        assertEquals("Spring 2011", d.season?.label)
        assertEquals(24, d.minutes)
        assertTrue(d.series.any { it.anime.title == "Steins;Gate 0" })
        assertTrue(d.tags.any { it.name == "Time travel" })
        assertTrue(d.related.none { it.series == d.anime.series })
        assertEquals("https://anilist.co/anime/9253", d.links.first { it.service == "AniList" }.url)
        assertNull(details("mal:0"))
    }
}
