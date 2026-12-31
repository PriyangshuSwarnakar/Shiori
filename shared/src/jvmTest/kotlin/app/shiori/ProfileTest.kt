package app.shiori

import app.shiori.data.*
import app.shiori.ui.checkFont
import app.shiori.ui.shadeOf
import app.shiori.ui.sharp
import java.io.File
import java.nio.file.Files
import kotlin.test.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

class ProfileTest {
    private var clock = 1000L
    private val folder = Files.createTempDirectory("shiori").toString()
    private fun store(at: String = folder) = ProfileStore(at, CoroutineScope(Dispatchers.Unconfined)) { clock }
    private fun anime(uid: String, episodes: Int = 12) = Anime(1, uid, "Title $uid", Format.TV, episodes, 2020, 8.0, null, emptyList(), 1, 1)

    @Test fun progressMovesTheStatusAlong() {
        val s = store(); val a = anime("mal:1")
        fun now() = s.value.tracked.getValue("mal:1")
        s.status(a, WatchStatus.Planned)
        s.progress(a, 1); assertEquals(WatchStatus.Watching, now().status)
        s.progress(a, 99); assertEquals(12, now().progress); assertEquals(WatchStatus.Completed, now().status)
        s.progress(a, 11); assertEquals(WatchStatus.Watching, now().status)
        s.status(a, WatchStatus.Completed); assertEquals(12, now().progress)
        s.score(a, 9); s.progress(a, -5); assertEquals(0, now().progress); assertEquals(9, now().score)
        // Without a known length there is no end to reach.
        val endless = anime("mal:2", episodes = 0)
        s.progress(endless, 1200); assertEquals(WatchStatus.Watching, s.value.tracked.getValue("mal:2").status)
    }

    @Test fun libraryAndListsSurviveARestart() {
        val s = store(); val a = anime("mal:1")
        s.status(a, WatchStatus.Paused)
        val id = s.createList(" Rainy days ")
        assertEquals(id, s.createList("rainy DAYS"))
        s.flip(id, a.uid); s.person(Person("Yan"))
        val again = store().value
        assertEquals(s.value, again)
        assertEquals("Rainy days", again.lists.single().name)
        s.remove(a.uid)
        assertTrue(store().value.let { it.tracked.isEmpty() && it.lists.single().uids.isEmpty() })
    }

    @Test fun anUnreadableLibraryIsPutAsideNotOverwritten() {
        writeText("$folder/profile.json", "{half a fi")
        store().status(anime("mal:1"), WatchStatus.Planned)
        val rescued = File(folder).listFiles()!!.single { "unreadable" in it.name }
        assertEquals("{half a fi", rescued.readText())
    }

    @Test fun aProfileFileCarriesEverythingToAnotherDevice() {
        val settings = SettingsStore(folder); val s = store()
        settings.update { it.copy(accent = Accent.Sky, posters = PosterSize.Large) }
        settings.useFont(FontSlot.Reading, "Mine", File("src/commonMain/composeResources/font/cabin.ttf").readBytes(), ::checkFont)
        s.person(Person("Yan", "https://x/y.jpg")); s.progress(anime("mal:1"), 5); s.flip(s.createList("Best"), "mal:1")
        val bytes = ProfileFile.export(s.value, settings.value)

        val other = Files.createTempDirectory("shiori").toString()
        val file = ProfileFile.read(bytes); val theirs = store(other); val look = SettingsStore(other)
        theirs.replace(file.checkedProfile()); file.applySettings(look, ::checkFont)
        assertEquals(s.value, store(other).value)
        assertEquals(Accent.Sky to PosterSize.Large, SettingsStore(other).value.let { it.accent to it.posters })
        val font = look.value.fonts.getValue(FontSlot.Reading)
        assertTrue(font.path.startsWith(other))
        assertContentEquals(File("src/commonMain/composeResources/font/cabin.ttf").readBytes(), File(font.path).readBytes())
        look.useFont(FontSlot.Reading, "Again", File(font.path).readBytes(), ::checkFont) // within the same second
        assertTrue(File(look.value.fonts.getValue(FontSlot.Reading).path).length() > 0)
        File(look.value.fonts.getValue(FontSlot.Reading).path).writeBytes(ByteArray(0))
        assertTrue(SettingsStore(other).value.fonts.isEmpty())
        assertFalse(folder in bytes.decodeToString()) // nothing about this device's folders leaks out
    }

    @Test fun wrongAndTamperedFilesDoNoHarm() {
        for (bad in listOf("", "hello", "{}", "[1]", """{"format":"shiori-profile","version":99}""")) assertFailsWith<IllegalArgumentException> { ProfileFile.read(bad.encodeToByteArray()) }
        val victim = File(folder, "keep.txt").apply { writeText("x") }
        val file = ProfileFile.read(
            """{"format":"shiori-profile","version":1,"profile":{"person":{"name":"A","picture":"file:///etc/passwd"},
            "tracked":{"mal:1":{"progress":-4,"score":99,"status":"Nonsense"}}},"settings":{"textScale":50,"fonts":{"Text":{"name":"x","path":"$victim"}}},
            "fonts":{"Bold":{"name":"b","data":"aGVsbG8="}}}""".encodeToByteArray(),
        )
        val p = file.checkedProfile()
        assertNull(p.person.picture)
        assertEquals(Tracked(progress = 0, score = null), p.tracked.getValue("mal:1"))
        for (good in listOf("face:Fox", "https://x/y.jpg", Person.photo(ByteArray(9)))) assertTrue(Person.allowed(good))
        for (bad in listOf("/etc/passwd", "content://x", "data:text/html;base64,AAAA", Person.photo(ByteArray(400_000)))) assertFalse(Person.allowed(bad))
        assertEquals(app.shiori.ui.Face.Fox, app.shiori.ui.Face.of("face:Gone"))
        val look = SettingsStore(folder)
        file.applySettings(look, ::checkFont); look.standardFont(FontSlot.Text)
        assertTrue(victim.exists() && look.value.fonts.isEmpty())
        assertEquals(1.3f, look.value.textScale)
    }

    @Test fun combiningKeepsTheNewerChange() {
        val mine = Profile(Person("Me"), mapOf("a" to Tracked(progress = 3, updated = 5), "b" to Tracked(progress = 1, updated = 9)), listOf(CustomList("1", "Best", listOf("a"))))
        val theirs = Profile(Person("Tablet"), mapOf("a" to Tracked(progress = 7, updated = 8), "b" to Tracked(progress = 0, updated = 2), "c" to Tracked()), listOf(CustomList("2", "best", listOf("a", "c"))))
        val both = mine.merge(theirs)
        assertEquals("Me", both.person.name)
        assertEquals(listOf(7, 1, 0), listOf("a", "b", "c").map { both.tracked.getValue(it).progress })
        assertEquals(listOf("a", "c"), both.lists.single().uids)
    }

    @Test fun shadesStayDarkEnoughForWhiteText() {
        for (argb in listOf(0xFFFFFFFF, 0xFFFFE600, 0xFF00FFCC, 0xFF101010, 0xFF000000)) {
            val shade = shadeOf(IntArray(32 * 48) { argb.toInt() }, 32, 48)
            assertTrue(maxOf(shade.red, shade.green, shade.blue) <= 0.31f, argb.toString(16))
        }
        assertEquals("https://cdn.myanimelist.net/images/anime/5/79697l.jpg", sharp("https://cdn.myanimelist.net/images/anime/5/79697.jpg"))
        assertEquals("https://x/a.jpg", sharp("https://x/a.jpg"))
    }
}
