package app.shiori

import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.*
import app.shiori.data.*
import app.shiori.ui.App
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image

/** Walks through the app the way a person would and photographs each screen at phone size. */
@OptIn(ExperimentalTestApi::class)
abstract class Tour {
    // Each test process needs a picture cache of its own, or they write into each other's files.
    init { System.setProperty("java.io.tmpdir", TEMP) }
    private companion object { val TEMP: String = Files.createTempDirectory("shiori-test").toString() }

    /** Pages that would have been opened in the browser. */
    protected val opened = mutableListOf<String>()
    private val shots = File(System.getProperty("shiori.shots")).apply { mkdirs() }

    protected fun tour(walk: SkikoComposeUiTest.((String) -> Unit, (SemanticsMatcher) -> Unit) -> Unit) = runSkikoComposeUiTest(androidx.compose.ui.geometry.Size(824f, 1784f), androidx.compose.ui.unit.Density(2f)) {
        fun shoot(name: String) {
            repeat(8) { waitForIdle(); Thread.sleep(250) } // time for pictures to arrive
            val png = Image.makeFromBitmap(onAllNodes(isRoot()).onLast().captureToImage().asSkiaBitmap()).encodeToData(EncodedImageFormat.PNG)!!
            File(shots, "$name.png").writeBytes(png.bytes)
        }
        fun await(matcher: SemanticsMatcher) = waitUntil(timeoutMillis = 20_000) { onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }

        // Closing the test after a failure can throw again and hide the first error, so print it here.
        try { walk(::shoot, ::await) } catch (e: Throwable) { e.printStackTrace(); throw e }
    }

    /** Navigation insists on the main thread, which simulated touches do not run on. */
    protected fun SemanticsNodeInteraction.tap() = performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)

    protected fun SkikoComposeUiTest.start(http: suspend (HttpCall) -> HttpReply = { throw java.io.IOException("offline") }, pack: AiPack? = null, ai: suspend (HttpCall) -> HttpReply = { throw java.io.IOException("offline") }, airing: suspend (String, String) -> String = { _, _ -> throw java.io.IOException("offline") }): Pair<SettingsStore, ProfileStore> {
        val folder = Files.createTempDirectory("shiori").toString()
        val store = SettingsStore(folder)
        val profile = ProfileStore(folder, CoroutineScope(Dispatchers.IO))
        val syncer = Syncer(folder, profile, CoroutineScope(Dispatchers.IO), http, pause = {})
        val browser = object : androidx.compose.ui.platform.UriHandler { override fun openUri(uri: String) { opened += uri } }
        setContent { androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalUriHandler provides browser) { App(store, profile, syncer) { if (pack != null) withPack(pack, folder) else AppData.open(folder, Season.of(2026, 12), ai, Schedule(folder, airing), airing) } } }
        waitUntil(timeoutMillis = 20_000) { onAllNodes(hasText("Fall 2026")).fetchSemanticsNodes().isNotEmpty() }
        return store to profile
    }

    /** Lets a page finish sliding, since the one it leaves is still there until then. */
    protected fun SkikoComposeUiTest.back() { onAllNodesWithContentDescription("Back").onLast().tap(); Thread.sleep(200); waitForIdle(); mainClock.advanceTimeBy(700); waitForIdle() }

    /** Fails when a stray line crosses the page where the backdrop should fade out evenly. */
    protected fun checkFade(name: String) {
        val picture = javax.imageio.ImageIO.read(File(shots, "$name.png"))
        for (y in 200 until picture.height) {
            val (a, b) = picture.getRGB(6, y - 1) to picture.getRGB(6, y)
            for (shift in listOf(0, 8, 16)) assertTrue(kotlin.math.abs((a shr shift and 255) - (b shr shift and 255)) < 5, "Line at row $y of $name")
        }
    }
}

@OptIn(ExperimentalTestApi::class)
class BrowsingTour : Tour() {
    @Test fun browsing() = tour { shoot, await ->
        start(); shoot("1-home")
        onNode(hasScrollToIndexAction() and hasAnyChild(hasText("Fall 2026"))).performScrollToIndex(2); shoot("2-home-scrolled")

        onNodeWithText("Search").tap()
        await(hasText("Watch orders")); shoot("3-search")
        onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText("Horror")); onNodeWithText("Horror").tap()
        await(hasText("series · Top rated", substring = true)); shoot("4-results")
        onNodeWithContentDescription("Filter and sort").tap()
        await(hasSetTextAction())
        onAllNodes(hasSetTextAction()).onLast().performTextInput("ghost")
        await(hasText("Ghost")); onNodeWithText("Ghost").tap()
        onNode(hasText("Show", substring = true) and hasClickAction()).tap()
        await(hasContentDescription("Filter and sort")); back()

        onNode(hasSetTextAction()).performTextInput("attack on titan")
        await(hasText("Shingeki no Kyojin")); shoot("5-found")
    }
}

@OptIn(ExperimentalTestApi::class)
class DetailTour : Tour() {
    @Test fun details() = tour { shoot, await ->
        val (_, profile) = start()
        onNodeWithText("Search").tap(); await(hasSetTextAction())
        onNode(hasSetTextAction()).performTextInput("attack on titan")
        await(hasText("Shingeki no Kyojin")); onAllNodesWithText("Shingeki no Kyojin").onFirst().tap()
        await(hasText("Synopsis")); await(hasText("Watch order")); await(hasText("Spin-offs"))
        onNodeWithText("Add to library").tap()
        await(hasText("Your score")); onNodeWithText("Watching").tap()
        repeat(2) { onAllNodesWithContentDescription("One episode more").onLast().tap(); waitForIdle() }
        onNodeWithText("9").tap(); shoot("6-track")
        onNodeWithText("Done").tap(); await(hasText("Episode 2 of 25 · Your score 9")); shoot("7-details")
        assertEquals(2, profile.value.tracked.getValue("mal:16498").progress)
        onAllNodes(hasText("Season 2") and hasClickAction()).onFirst().tap()
        await(hasText("Spring 2017"))
        await(hasText("Spin-offs")); onNodeWithText("Spin-offs").performScrollTo(); shoot("8-details-parts"); checkFade("8-details-parts")
        onNodeWithText("Watch order").tap()
        await(hasText("Main story")); back(); await(hasText("Synopsis")); back(); await(hasSetTextAction())
    }
}

@OptIn(ExperimentalTestApi::class)
class ProfileTour : Tour() {
    @Test fun profile() = tour { shoot, await ->
        val (store, profile) = start()
        onNodeWithText("Library").tap(); await(hasText("Nothing here yet"))
        val catalogue = kotlinx.coroutines.runBlocking { AppData.open(Files.createTempDirectory("s").toString(), Season.of(2026, 12)).catalogue }
        val top = kotlinx.coroutines.runBlocking { catalogue.browse(Filter(formats = setOf(Format.TV)), stacked = true, limit = 12) }
        runOnIdle {
            top.take(3).forEachIndexed { i, a -> profile.progress(a, 3 + i * 4) }
            top.drop(3).take(5).forEach { profile.status(it, WatchStatus.Completed); profile.score(it, 9) }
            top.drop(8).forEach { profile.status(it, WatchStatus.Planned) }
            val list = profile.createList("Rainy days"); top.take(4).forEach { profile.flip(list, it.uid) }
            profile.person(Person("Yan", top[4].picture))
        }
        await(hasText("Continue watching")); shoot("9-library")
        onAllNodesWithContentDescription("One episode more").onFirst().tap(); waitForIdle()
        assertEquals(4, profile.value.tracked.getValue(top[0].uid).progress)
        onAllNodesWithText("Completed").onFirst().tap(); await(hasText("5 titles · Recently changed")); back()

        onNodeWithText("Profile").tap(); await(hasText("mean score")); shoot("10-profile")
        onNodeWithText("Yan").tap(); await(hasText("From your library"))
        val photo = java.awt.image.BufferedImage(900, 1600, 1).apply { createGraphics().apply { color = java.awt.Color.CYAN; fillRect(0, 0, 900, 1600); color = java.awt.Color.RED; fillOval(200, 350, 500, 500) } }
        val file = java.io.ByteArrayOutputStream().also { javax.imageio.ImageIO.write(photo, "png", it) }.toByteArray()
        runOnIdle { profile.person(profile.value.person.copy(picture = Person.photo(app.shiori.ui.squarePhoto(file)))) }
        Thread.sleep(500); waitForIdle(); shoot("13-photo")
        onNodeWithContentDescription("Penguin").tap(); waitForIdle(); shoot("14-faces")
        assertEquals("face:Penguin", profile.value.person.picture)
        onNodeWithText("Done").tap(); Thread.sleep(200); waitForIdle(); mainClock.advanceTimeBy(700)
        onNodeWithText("Appearance").tap(); await(hasText("Accent colour")); shoot("11-appearance")
        onNodeWithContentDescription("Sakura").tap(); back()
        onNodeWithText("Catalogue").tap(); await(hasText("Stack series")); onNodeWithText("Stack series").tap(); back()
        assertEquals(Accent.Sakura to false, store.value.let { it.accent to it.stacked })
        onNodeWithText("Export and import").tap(); await(hasText("Export profile")); shoot("12-transfer"); back()
        for (page in listOf("Home screen" to "Your shelves", "Layout" to "Poster size", "AI" to "On this phone", "Motion" to "Highest refresh rate", "Storage" to "Reset all settings", "About" to "Shiori ${app.shiori.ui.VERSION}")) {
            onNodeWithText(page.first).performScrollTo().tap(); await(hasText(page.second)); back()
        }
        onNodeWithText("Home").tap(); await(hasText("Continue watching"))
    }
}

@OptIn(ExperimentalTestApi::class)
class AccountsTour : Tour() {
    @Test fun signsInComparesAndSyncs() = tour { shoot, await ->
        val fake = FakeServices().apply {
            aniList[1] = FakeServices.Row("COMPLETED", 26, 95, 500); aniList[21] = FakeServices.Row("CURRENT", 1100, 0, 500); aniList[999_999_999] = FakeServices.Row("CURRENT", 1)
        }
        val (_, profile) = start(fake::answer)
        onNodeWithText("Profile").tap(); await(hasText("Accounts and sync")); shoot("20-profile-sync")
        onNodeWithText("Accounts and sync").tap(); await(hasText("AniList client ID")); shoot("21-accounts")
        onNodeWithText("AniList client ID").performTextInput("123")
        onNodeWithText("Sign in to AniList").performScrollTo().tap()
        assertEquals("https://anilist.co/api/v2/oauth/authorize?client_id=123&response_type=token", opened.last())
        Links.incoming.trySend("shiori://auth/anilist#access_token=ani&expires_in=31536000")
        await(hasText("Start syncing")); shoot("22-compare")
        assertTrue(profile.value.tracked.isEmpty())
        onNodeWithText("Start syncing").performScrollTo().tap()
        await(hasText("Synced just now", substring = true)); shoot("23-synced")
        assertEquals(2, profile.value.tracked.size)
        back(); await(hasText("Kept", substring = true) or hasText("Tap to choose", substring = true))
        // A change made here arrives there by itself a little later.
        val card = profile.value.tracked.keys.first { profile.value.tracked.getValue(it).progress == 26 }
        profile.remove(card); mainClock.advanceTimeBy(5000)
        waitUntil(timeoutMillis = 20_000) { mainClock.advanceTimeByFrame(); 1L !in fake.aniList }
    }
}

@OptIn(ExperimentalTestApi::class)
class BarTour : Tour() {
    /** The spring swings a little too far, and at the first tab that once made the highlight vanish for some frames. */
    @Test fun theHighlightNeverBlinks() = tour { _, _ ->
        start(); mainClock.autoAdvance = false
        for ((from, to, x) in listOf(Triple("Profile", "Home", 90), Triple("Home", "Profile", 730))) {
            onNodeWithText(from).tap(); repeat(8) { mainClock.advanceTimeBy(100) }
            onNodeWithText(to).performTouchInput { down(center) }
            val light = (0..45).map { i ->
                if (i == 4) onNodeWithText(to).performTouchInput { up() }
                mainClock.advanceTimeByFrame()
                val bar = onAllNodes(isRoot()).onLast().captureToImage().toPixelMap(x, 1690, 8, 8)
                (0 until 64).map { bar[it % 8, it / 8].green }.average()
            }
            val lit = light.indexOfFirst { it > (light.first() + light.last()) / 2 }
            assertTrue(lit in 1..30 && light.drop(lit).all { kotlin.math.abs(it - light.last()) < 0.03 }, "$to: $light")
        }
    }
}

@OptIn(ExperimentalTestApi::class)
class AdvisorTour : Tour() {
    @Test fun describingAndSuggestions() = tour { shoot, await ->
        val (_, profile) = start(pack = AiPack.Standard)
        await(hasText("Add a few titles you liked", substring = true))
        onNodeWithText("Search").tap()
        await(hasText("Describe it")); onNodeWithText("Describe it").tap()
        await(hasText("Say it in your own words")); shoot("40-describe")
        onNodeWithText("Players trapped in a game where dying is real").tap()
        await(hasText("Sword Art Online", substring = true)); shoot("41-described")
        onNodeWithContentDescription("Clear search").tap()

        // A title search that finds nothing takes the words as a description.
        onNodeWithText("By title").tap()
        onNode(hasSetTextAction()).performTextInput("chainsaw devil heart boy with dog")
        await(hasText("These fit it as a description")); shoot("42-instead")

        onNodeWithText("Home").tap()
        kotlinx.coroutines.runBlocking {
            val catalogue = AppData.open(Files.createTempDirectory("shiori").toString(), Season.of(2026, 12)).catalogue
            for (name in listOf("Death Note", "Monster", "Steins;Gate")) catalogue.search(name).first().let { profile.status(it, WatchStatus.Completed); profile.score(it, 9) }
        }
        await(hasText("Picked from what is in your library")); shoot("43-for-you")
        onNodeWithText("Picked from what is in your library").tap()
        await(hasText("Because you liked", substring = true)); shoot("44-picks")
        val first = profile.value.hidden.size
        onAllNodesWithContentDescription("Not for me").onFirst().tap()
        await(hasText("Because you liked", substring = true))
        assertEquals(first + 1, profile.value.hidden.size)
        onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Bring back 1 hidden"))
        onNodeWithText("Bring back 1 hidden").tap(); waitForIdle()
        assertTrue(profile.value.hidden.isEmpty())
    }
}

@OptIn(ExperimentalTestApi::class)
class ChoicesTour : Tour() {
    @Test fun arrangesHomeAndTheGrid() = tour { shoot, await ->
        val (store, _) = start()
        await(hasText("Suggestions need an AI", substring = true)); shoot("50-home-no-ai")
        onNodeWithText("Profile").tap(); await(hasText("Home screen")); onNodeWithText("Home screen").performScrollTo().tap()
        await(hasText("Your shelves")); shoot("51-arrange")
        val before = store.value.home
        onNodeWithContentDescription("Drag Top films").performScrollTo().performTouchInput { down(center); repeat(20) { moveBy(androidx.compose.ui.geometry.Offset(0f, -18f)); advanceEventTime(16) } }
        waitForIdle(); shoot("52-dragging")
        onNodeWithContentDescription("Drag Top films").performTouchInput { up() }; waitForIdle()
        assertEquals(before.toSet(), store.value.home.toSet()); assertEquals(before.indexOf("films") - 3, store.value.home.indexOf("films"))
        onNodeWithContentDescription("Remove For you").tap(); waitForIdle()
        onNodeWithText("Horror").performScrollTo().tap(); onNodeWithText("Best of the 1990s").performScrollTo().tap(); waitForIdle()
        onNode(hasSetTextAction()).performScrollTo().performTextInput("ghost"); await(hasText("Ghost")); shoot("53-shelves-to-add"); onNodeWithText("Ghost").tap(); waitForIdle()
        assertEquals(listOf("genre:Horror", "decade:1990", "tag:Ghost"), store.value.home.takeLast(3)); assertTrue(Shelves.PICKS !in store.value.home)
        onAllNodesWithText("Top rated").onFirst().performScrollTo().tap(); back()

        onNodeWithText("Layout").performScrollTo().tap(); await(hasText("Side by side")); shoot("54-layout")
        onNodeWithText("4").performScrollTo().tap(); onNodeWithText("Below it").performScrollTo().tap(); waitForIdle(); onNodeWithText("Preview").performScrollTo(); shoot("55-layout-four")
        assertEquals(4 to Captions.Below, store.value.let { it.columns to it.captions }); back()
        onNodeWithText("Home").tap()
        await(hasScrollToIndexAction()); onAllNodes(hasScrollToIndexAction()).onFirst().performScrollToNode(hasText("Arrange Home")); shoot("56-own-shelves")
        await(hasText("Ghost")); onNodeWithText("Ghost").tap(); await(hasText("series · Top rated", substring = true)); shoot("57-grid-four")
        runOnIdle { store.update { it.copy(asRows = true) } }; shoot("58-rows")
        runOnIdle { store.update { it.copy(asRows = false, captions = Captions.None, corners = 0, columns = 3, badges = false, gap = GridGap.Tight) } }; shoot("59-bare")
    }

    @Test fun connectsAnOwnAi() = tour { shoot, await ->
        val fake = FakeAi()
        val (_, profile) = start(ai = fake::answer)
        onNodeWithText("Search").tap(); await(hasText("Describe it")); onNodeWithText("Describe it").tap()
        await(hasText("This needs an AI")); shoot("60-needs-ai"); onNodeWithText("Choose an AI").tap()
        await(hasText("On this phone")); shoot("61-ai")
        onNodeWithText("Claude API key").performScrollTo().performTextInput("secret"); shoot("62-connect")
        onNodeWithText("Connect").performScrollTo().tap()
        await(hasText("Automatic: claude-opus-5-6")); onNodeWithText("Disconnect").performScrollTo(); shoot("63-connected")
        onNodeWithText("Change").performScrollTo().tap(); await(hasText("Now claude-opus-5-6")); shoot("64-models"); onNodeWithText("Claude Opus 5").tap()
        await(hasText("claude-opus-5"))
        Thread.sleep(200); waitForIdle(); mainClock.advanceTimeBy(700)
        onNodeWithText("Through your Claude account").tap(); await(hasContentDescription("Robot") or hasContentDescription("Penguin"))
        onNodeWithContentDescription("Penguin").tap(); onAllNodes(hasSetTextAction()).onLast().performTextInput("Sensei"); shoot("65-style")
        onNodeWithText("Done").performScrollTo().tap(); await(hasText("Sensei")); Thread.sleep(200); waitForIdle(); mainClock.advanceTimeBy(700); back()
        onNode(hasSetTextAction()).performTextInput("quiet stories about spirits")
        await(hasText("Ask Sensei")); assertTrue(fake.asked.isEmpty(), "Nothing is sent while typing")
        onNodeWithText("Ask Sensei").tap(); await(hasText("Quiet and strange.")); shoot("66-answered")
        onNodeWithText("Home").tap()
        kotlinx.coroutines.runBlocking {
            val catalogue = AppData.open(Files.createTempDirectory("shiori").toString(), Season.of(2026, 12)).catalogue
            catalogue.search("Death Note").first().let { profile.status(it, WatchStatus.Completed) }
        }
        await(hasText("Picked from what is in your library")); onNodeWithText("Picked from what is in your library").tap()
        await(hasText("Picked by Sensei")); shoot("67-picks")
    }
}

@OptIn(ExperimentalTestApi::class)
class NewAnimeTour : Tour() {
    @Test fun newTitlesShowUpByThemselves() = tour { shoot, await ->
        fun media(id: Int, name: String) = """{"id":$id,"title":{"romaji":"$name"},"format":"TV","status":"NOT_YET_RELEASED","season":"WINTER","seasonYear":2027,"popularity":90000,"genres":["Comedy"]}"""
        start(airing = { _, body -> if ("ID_DESC" in body) """{"data":{"Page":{"media":[${media(900_001, "Zyxqua Voyage")},${media(1, "Old")}]}}}""" else if ("season:" in body) """{"data":{"Page":{"media":[]}}}""" else throw java.io.IOException("offline") })
        mainClock.advanceTimeBy(40_000)
        onNodeWithText("Profile").tap(); await(hasText("Catalogue")); onNodeWithText("Catalogue").performScrollTo().tap()
        await(hasText("1 new since", substring = true)); shoot("90-new-anime")
    }
}

@OptIn(ExperimentalTestApi::class)
class CalendarTour : Tour() {
    @Test fun calendarAndStats() = tour { shoot, await ->
        val fake = FakeAiring()
        val (_, profile) = start(airing = fake::answer)
        val catalogue = kotlinx.coroutines.runBlocking { AppData.open(Files.createTempDirectory("s").toString(), Season.of(2026, 12)).catalogue }
        val running = kotlinx.coroutines.runBlocking { catalogue.browse(Filter(formats = setOf(Format.TV), airing = Airing.Now), limit = 60).filter { it.episodes == 0 || it.episodes > 8 } }
        val old = kotlinx.coroutines.runBlocking { catalogue.browse(Filter(formats = setOf(Format.TV)), stacked = true, limit = 24) }
        val ids = kotlinx.coroutines.runBlocking { catalogue.idsOf(Service.AniList, running.map { it.uid }) }
        val shows = running.filter { it.uid in ids }.take(20)
        shows.forEachIndexed { i, a -> fake.weekly(ids.getValue(a.uid), 6, i * 7 * 3600L + 1800) }
        runOnIdle {
            profile.progress(shows[0], 6); profile.progress(shows[1], 4); profile.progress(shows[5], 6)
            old.filter { a -> shows.none { it.uid == a.uid } }.forEachIndexed { i, a ->
                profile.status(a, WatchStatus.Completed); if (i % 3 != 0) profile.score(a, 10 - i % 5)
                if (i % 4 != 1) profile.finished(a.uid, (if (i % 4 == 0) 2025 else 2026) * 10_000 + (i % 12 + 1) * 100 + 9)
            }
        }
        mainClock.advanceTimeBy(5000)
        onNodeWithText("Library").tap(); await(hasText("Next: ", substring = true)); shoot("80-library-next")
        assertTrue(onAllNodes(hasText("2 more episodes are out")).fetchSemanticsNodes().isNotEmpty())
        onNodeWithContentDescription("Calendar").tap(); await(hasText("Ready to watch")); shoot("81-calendar")
        onNodeWithContentDescription("Episode 5 watched").tap(); waitForIdle()
        assertEquals(5, profile.value.tracked.getValue(shows[1].uid).progress)
        onNodeWithText("Everything").tap(); await(hasText("Watching", substring = true)); shoot("82-everything"); back()
        onNodeWithText("Profile").tap(); await(hasText("mean score")); shoot("83-profile")
        onNodeWithText("Stats").performScrollTo().tap(); await(hasText("You have watched")); shoot("84-stats")
        onNodeWithText("Your scores").performScrollTo(); onNodeWithContentDescription("9 out of 10", substring = true).tap(); shoot("85-stats-more")
        onAllNodesWithText("2025").onFirst().performScrollTo().tap(); await(hasText("Finished in 2025")); shoot("86-year")
        onNodeWithText("Your best of 2025").performScrollTo(); shoot("87-year-end")
    }
}
