package app.shiori

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import app.shiori.data.*
import app.shiori.ui.checkFont
import java.io.IOException
import java.nio.file.Files
import kotlin.test.*
import kotlinx.coroutines.runBlocking

class OnlineTest {
    @Test fun readsAniListsDescriptionsAsPlainText() = assertEquals(
        "The third season of MASHLE.\n\nMagic & \"muscles\".\nMore.",
        Online.plainText("The third season of <i>MASHLE</i>.\n<br><br>\nMagic &amp; &quot;muscles&quot;.<br>\nMore. <br><br>\n\n(Source: MASHLE Official USA Website)"),
    )

    private var clock = 1_000_000L
    private var offline = false
    private var calls = 0
    private val reply = """{"data":{"Page":{"media":[{"id":1,"status":"RELEASING","startDate":{"year":2011,"month":4,"day":null},
        "title":{"english":"One"},"trailer":{"id":"abc_DEF-123\t","site":"youtube"},
        "relations":{"edges":[{"relationType":"SEQUEL","node":{"id":2,"type":"ANIME"}},{"relationType":"ADAPTATION","node":{"id":3,"type":"MANGA"}}]}}]}}}"""

    private fun online(get: String = "") = Online(
        BundledSQLiteDriver().open(":memory:"), ioDispatcher,
        get = { calls++; if (offline) throw IOException() else get },
        post = { _, _ -> calls++; if (offline) throw IOException() else reply },
        now = { clock },
    )

    @Test fun readsAniListReplies() {
        val m = Online.parseMedia(reply).getValue(1)
        assertEquals("https://www.youtube.com/watch?v=abc_DEF-123", m.trailer)
        assertEquals(20110400, m.released)
        assertEquals(listOf(Media.Link("SEQUEL", 2)), m.links)
        // A trailer id that is not one must never become part of a link.
        assertNull(Online.parseMedia(reply.replace("abc_DEF-123", "x&evil=/y")).getValue(1).trailer)
    }

    @Test fun readsKitsuReplies() {
        val e = Online.parseExtras("""{"data":{"attributes":{"synopsis":" In 2071... ","titles":{"en":"Cowboy Bebop","ja_jp":null},"youtubeVideoId":"qig4KOK2R2g"}}}""")
        assertEquals(Extras("In 2071...", "Cowboy Bebop", "qig4KOK2R2g"), e)
        assertEquals(Extras(), Online.parseExtras("""{"data":{"attributes":{"synopsis":"","titles":{},"youtubeVideoId":""}}}"""))
    }

    @Test fun keepsAnswersUntilTheyAgeAndUsesOldOnesOffline() = runBlocking {
        val o = online()
        repeat(2) { assertEquals("One", o.media(listOf(1, 2)).media.getValue(1).englishTitle) } // 2 is unknown to AniList
        assertEquals(1, calls)
        clock += 30 * 24 * 3600
        offline = true
        val old = o.media(listOf(1, 2))
        assertEquals("One", old.media.getValue(1).englishTitle)
        assertTrue(old.complete)
        assertFalse(o.media(listOf(9)).complete)
        assertEquals(2, o.keptCount())
        o.clear()
        assertFalse(o.media(listOf(1)).complete)
    }

    @Test fun synopsesAreFetchedOnceAndFailuresAreNotKept() = runBlocking {
        val o = online("""{"data":{"attributes":{"synopsis":"Hi"}}}""")
        offline = true
        assertFails { o.extras(1) }
        offline = false
        repeat(2) { assertEquals("Hi", o.extras(1).synopsis) }
        assertEquals(2, calls)
    }
}

class WatchGuideTest {
    private fun entry(id: Long, title: String, year: Int, format: Format = Format.TV, listed: Boolean = true) = Entry(
        Anime(id, "x:$id", title, format, 12, year, null, "", emptyList(), 1, 9), "FINISHED", Season.of(year, 1), 24, id.takeIf { listed }, listed,
    )
    private fun media(id: Long, vararg links: Pair<String, Long>) = id to Media(id, links = links.map { Media.Link(it.first, it.second) })
    private fun WatchGuide.ids(part: Part) = parts[part]?.map { it.anime.id }

    // 3 came out last but is set first. 5 follows the spin-off, not the main story.
    private val entries = listOf(
        entry(1, "Show", 2010), entry(2, "Show 2", 2012), entry(3, "Show Zero", 2014, Format.MOVIE), entry(4, "Chibi Show", 2013),
        entry(5, "Chibi Show 2", 2015), entry(6, "Show Recap", 2011, Format.MOVIE), entry(7, "Show Remake", 2020), entry(8, "Show advert", 2009, listed = false),
        entry(9, "Show OVA", 2011, Format.OVA),
    )
    private val links = mapOf(
        media(1, "SEQUEL" to 2, "PREQUEL" to 3, "SPIN_OFF" to 4, "SUMMARY" to 6, "ALTERNATIVE" to 7, "SIDE_STORY" to 9),
        media(2, "PREQUEL" to 1), media(3, "SEQUEL" to 1), media(4, "PARENT" to 1, "SEQUEL" to 5), media(5, "PREQUEL" to 4),
        media(6, "PARENT" to 1), media(7, "ALTERNATIVE" to 1), media(9, "PARENT" to 1),
    )

    @Test fun sortsASeriesIntoParts() {
        val g = watchGuide(entries, links, first = 1)
        assertEquals(listOf(1L, 2, 3), g.ids(Part.Main))
        assertEquals(listOf(3L, 1, 2), g.story.map { it.anime.id })
        assertEquals(listOf(4L, 5), g.ids(Part.SpinOff))
        assertEquals(listOf(6L), g.ids(Part.Recap))
        assertEquals(listOf(7L), g.ids(Part.Alternate))
        assertEquals(listOf(9L), g.ids(Part.Side))
        assertNull(g.ids(Part.Extra)) // 8 is in neither service
        assertTrue(g.exact && g.ordersDiffer)
    }

    @Test fun losesNothingWithoutRelationsOrWithContradictoryOnes() {
        val offline = watchGuide(entries, emptyMap(), 1, complete = false)
        assertFalse(offline.exact)
        assertEquals(entries.size - 1, offline.parts.values.sumOf { it.size })
        val loop = mapOf(media(1, "PREQUEL" to 2), media(2, "PREQUEL" to 1))
        assertEquals(entries.size - 1, watchGuide(entries, loop, 1).parts.values.sumOf { it.size })
        assertEquals(2, watchGuide(entries, loop, 1).story.size)
    }
}

class SettingsTest {
    @Test fun choicesSurviveARestartAndDamage() {
        val folder = Files.createTempDirectory("shiori").toString()
        SettingsStore(folder).update { it.copy(accent = Accent.Sky, stacked = false, home = listOf(Shelves.of(Genre.Horror)), columns = 4) }
        val again = SettingsStore(folder).value
        assertEquals(Accent.Sky, again.accent)
        assertFalse(again.stacked)
        assertEquals(listOf("genre:Horror") to 4, again.home to again.columns)
        writeText("$folder/settings.json", """{"accent":"FromTheFuture","black":false,"since":3,"hiddenShelves":["Top films","For you"],"new":1}""")
        // Shelves hidden before 0.6 stay away.
        assertEquals(Settings(black = false, home = Shelves.standard - "films" - Shelves.PICKS, since = 4), SettingsStore(folder).value)
        // Settings from 0.2 move to the black background once, and a later choice sticks.
        writeText("$folder/settings.json", """{"accent":"Moon","black":false}""")
        assertEquals(Accent.Moon to true, SettingsStore(folder).value.let { it.accent to it.black })
        SettingsStore(folder).update { it.copy(black = false) }
        assertFalse(SettingsStore(folder).value.black)
        writeText("$folder/settings.json", "{oops")
        assertEquals(Settings(since = 4), SettingsStore(folder).value)
    }

    @Test fun settingsFromAnOlderOrAlteredFileAreMadeToFit() {
        val store = SettingsStore(Files.createTempDirectory("shiori").toString())
        ProfileFile.read("""{"format":"shiori-profile","version":1,"settings":{"since":3,"hiddenShelves":["Romance"],"columns":-3,"corners":900}}""".encodeToByteArray()).applySettings(store, ::checkFont)
        assertEquals(Shelves.standard - Shelves.of(Genre.Romance), store.value.home)
        assertEquals(0 to 28, store.value.columns to store.value.corners)
    }

    @Test fun badFontFilesAreRefused() {
        val folder = Files.createTempDirectory("shiori").toString()
        val store = SettingsStore(folder)
        assertFails { store.useFont(FontSlot.Text, "notes", "hello".encodeToByteArray(), ::checkFont) }
        assertTrue(store.value.fonts.isEmpty())
        assertTrue(java.io.File("$folder/fonts").list().isNullOrEmpty())
        val good = java.io.File("src/commonMain/composeResources/font/cabin.ttf").readBytes()
        store.useFont(FontSlot.Text, "Cabin", good, ::checkFont)
        assertEquals("Cabin", SettingsStore(folder).value.fonts[FontSlot.Text]?.name)
        store.standardFont(FontSlot.Text)
        assertTrue(java.io.File("$folder/fonts").list().isNullOrEmpty())
    }
}
