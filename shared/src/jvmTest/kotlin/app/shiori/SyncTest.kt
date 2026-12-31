package app.shiori

import app.shiori.data.*
import java.io.File
import java.nio.file.Files
import kotlin.test.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/** Stands in for both services: keeps a list for each and answers in their formats. */
class FakeServices {
    class Row(var status: String, var progress: Int = 0, var score: Int = 0, var at: Long = 0, var again: Boolean = false, var lists: Set<String> = emptySet(), var done: String? = null)
    /** The custom lists that exist at AniList, whether or not anything is in them. */
    var names = listOf<String>()
    val aniList = sortedMapOf<Long, Row>()
    val mal = sortedMapOf<Long, Row>()
    val calls = mutableListOf<HttpCall>()
    var clock = 1000L
    var token = "good"
    var refuse = 0
    var offline = false
    var busyOnce = false
    val broken = mutableSetOf<Long>()

    suspend fun answer(call: HttpCall): HttpReply {
        calls += call
        if (offline) throw java.io.IOException("no network")
        if (busyOnce) { busyOnce = false; return HttpReply(429, "", 7) }
        if (call.url.endsWith("/oauth2/token")) {
            if (refuse > 0) return HttpReply(refuse, "{}")
            token = "good" + calls.size
            return HttpReply(200, """{"token_type":"Bearer","expires_in":2678400,"access_token":"$token","refresh_token":"r${calls.size}"}""")
        }
        val who = call.headers["Authorization"]
        if ("anilist" in call.url) {
            if (who != "Bearer ani") return HttpReply(400, """{"data":null,"errors":[{"message":"Invalid token","status":400}]}""")
            return aniList(call.json!!)
        }
        if (who != "Bearer $token") return HttpReply(401, """{"error":"invalid_token"}""")
        if (call.url.endsWith("/users/@me")) return HttpReply(200, """{"id":7,"name":"Yan"}""")
        Regex("/anime/(\\d+)/my_list_status").find(call.url)?.let { m ->
            val id = m.groupValues[1].toLong()
            if (id in broken) return HttpReply(400, "{}")
            if (call.method == "DELETE") return if (mal.remove(id) != null) HttpReply(200, "[]") else HttpReply(404, "{}")
            val row = mal.getOrPut(id) { Row("plan_to_watch") }
            call.form!!.let { f ->
                f["status"]?.let { row.status = it }; f["is_rewatching"]?.let { row.again = it == "true" }
                f["num_watched_episodes"]?.let { row.progress = it.toInt() }; f["score"]?.let { row.score = it.toInt() }
                f["tags"]?.let { t -> row.lists = t.split(",").filter { it.isNotEmpty() }.toSet() }
            }
            row.at = clock
            return HttpReply(200, "{}")
        }
        // Two pages, to see that the second is asked for.
        val second = "offset=" in call.url
        val rows = mal.entries.toList().let { if (second) it.drop(3) else it.take(3) }
        val next = if (!second && mal.size > 3) """"next":"https://api.myanimelist.net/v2/users/@me/animelist?offset=3"""" else ""
        return HttpReply(200, rows.joinToString(",", """{"data":[""", """],"paging":{$next}}""") { (id, r) ->
            """{"node":{"id":$id,"title":"x"},"list_status":{"status":"${r.status}","score":${r.score},"num_episodes_watched":${r.progress},"is_rewatching":${r.again},${r.done?.let { """"finish_date":"$it",""" }.orEmpty()}"tags":[${r.lists.joinToString(",") { "\"$it\"" }}],"updated_at":"${kotlin.time.Instant.fromEpochSeconds(r.at)}"}}"""
        })
    }

    private fun quoted(text: String) = Regex("\"([^\"]*)\"").findAll(text).map { it.groupValues[1] }.toList()

    private fun aniList(json: String): HttpReply {
        val call = kotlinx.serialization.json.Json.parseToJsonElement(json).let { it as kotlinx.serialization.json.JsonObject }
        val body = (call.getValue("query") as kotlinx.serialization.json.JsonPrimitive).content
        if ("UpdateUser" in body) {
            assertTrue("sectionOrder" in json, "The other options have to be sent along")
            names = quoted(call.getValue("variables").toString().substringAfter("customLists\":"))
            return HttpReply(200, """{"data":{"UpdateUser":{"id":5}}}""")
        }
        if ("DeleteCustomList" in body) {
            val name = quoted(call.getValue("variables").toString()).last()
            names = names - name; aniList.values.forEach { it.lists -= name }
            return HttpReply(200, """{"data":{"DeleteCustomList":{"deleted":true}}}""")
        }
        if ("Viewer" in body) return HttpReply(200, """{"data":{"Viewer":{"id":5,"name":"Yan"}}}""")
        if ("MediaListCollection" in body) return HttpReply(200, aniList.entries.joinToString(",", """{"data":{"MediaListCollection":{"hasNextChunk":false,"user":{"mediaListOptions":{"animeList":{"sectionOrder":["Watching"],"customLists":[${names.joinToString(",") { "\"$it\"" }}]}}},"lists":[{"entries":[""", "]}]}}}") { (id, r) ->
            """{"id":${id + 9000},"mediaId":$id,"status":"${r.status}","score":${r.score},"progress":${r.progress},"updatedAt":${r.at},"completedAt":${r.done?.split("-").let { d -> """{"year":${d?.get(0)},"month":${d?.get(1)?.toInt()},"day":${d?.get(2)?.toInt()}}""" }},"customLists":[${names.joinToString(",") { "{\"name\":\"$it\",\"enabled\":${it in r.lists}}" }}]}"""
        })
        val data = Regex("(a\\d+):(\\w+)\\(([^)]*)\\)").findAll(body).associate { m ->
            val (alias, name, text) = m.destructured
            val lists = if ("customLists:[" in text) quoted(text.substringAfter("customLists:[").substringBefore("]")) else null
            val args = text.substringBefore(",customLists:").split(",").associate { it.substringBefore(":") to it.substringAfter(":") }
            alias to if (name == "DeleteMediaListEntry") aniList.remove(args.getValue("id").toLong() - 9000) != null else {
                val id = args.getValue("mediaId").toLong()
                if (id in broken) false else {
                    val row = aniList.getOrPut(id) { Row("PLANNING") }
                    args["status"]?.let { row.status = it }; args["progress"]?.let { row.progress = it.toInt() }; args["scoreRaw"]?.let { row.score = it.toInt() }
                    // The real one ignores lists that do not exist.
                    lists?.let { assertTrue(names.containsAll(it), "$it has to be made first"); row.lists = it.toSet() }
                    row.at = clock
                    true
                }
            }
        }
        val fine = data.values.all { it }
        return HttpReply(if (fine) 200 else 400, data.entries.joinToString(",", """{"data":{""", "}}") { (a, ok) -> "\"$a\":" + if (ok) """{"id":1}""" else "null" })
    }
}

class SyncTest {
    private val folder = Files.createTempDirectory("shiori").toString()
    private val fake = FakeServices()
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val profile = ProfileStore(folder, scope) { fake.clock }
    private val waits = mutableListOf<Long>()
    private fun syncer() = Syncer(folder, profile, scope, fake::answer, { fake.clock }, { waits += it }).also { it.attach(books) }
    private val syncer = syncer()

    // Frieren, Cowboy Bebop, One Piece: number at MyAnimeList to number at AniList.
    private val frieren = 52991L to 154587L
    private val bebop = 1L to 1L
    private val onePiece = 21L to 21L
    private fun anime(mal: Long) = runBlocking { books.named(Service.MyAnimeList, listOf(mal)).getValue(mal).first.let { books.byUid(listOf(it)).getValue(it).first } }
    private fun here(mal: Long) = profile.value.tracked[anime(mal).uid]

    private fun until(what: String, check: () -> Boolean) { val end = System.currentTimeMillis() + 15_000; while (!check()) { if (System.currentTimeMillis() > end) fail("$what: ${syncer.problems.toMap()} ${syncer.busy.toMap()}"); Thread.sleep(5) } }
    private fun settle() = until("still busy") { syncer.busy.isEmpty() }
    private fun signIn(service: Service) {
        val page = assertNotNull(syncer.begin(service, if (service == Service.AniList) "123" else "0123456789abcdef0123456789abcdef"))
        syncer.arrive(if (service == Service.AniList) "shiori://auth/anilist#access_token=ani&token_type=Bearer&expires_in=31536000" else "shiori://auth/myanimelist?code=c&state=${page.substringAfter("state=")}")
        until("no preview") { syncer.previews[service] != null }
        settle()
    }
    private fun sync() { fake.clock += 100; val before = syncer.value.accounts.mapValues { it.value.last }; syncer.syncNow(); until("no sync") { syncer.busy.isEmpty() && (syncer.problems.isNotEmpty() || syncer.value.accounts.all { (s, a) -> !a.active || a.last > (before[s] ?: 0) }) } }
    private fun connect(service: Service) { signIn(service); fake.clock += 100; syncer.start(service); until("no first sync") { syncer.value.accounts[service]!!.last == fake.clock }; settle() }

    @Test fun theFirstSyncShowsWhatItWillDoAndLosesNothing() {
        fake.aniList[frieren.second] = FakeServices.Row("CURRENT", 9, 0, 500)
        fake.aniList[bebop.second] = FakeServices.Row("COMPLETED", 26, 95, 500)
        fake.aniList[999_999_999] = FakeServices.Row("CURRENT", 1)
        profile.progress(anime(frieren.first), 3); profile.score(anime(frieren.first), 7)
        profile.status(anime(onePiece.first), WatchStatus.Paused)
        val before = profile.value
        signIn(Service.AniList)
        assertEquals(Preview(1, 1, 1, 1, 1), syncer.previews[Service.AniList])
        assertEquals(before, profile.value); assertEquals(3, fake.aniList.size)

        syncer.start(Service.AniList); settle()
        assertEquals(Mark(WatchStatus.Watching, 9, 7), here(frieren.first)!!.mark)
        assertEquals(Mark(WatchStatus.Completed, 26, 10), here(bebop.first)!!.mark)
        assertEquals(70, fake.aniList.getValue(frieren.second).score)
        assertEquals("PAUSED", fake.aniList.getValue(onePiece.second).status)
        // 95 there is 10 here, which is no reason to write 100 there.
        assertEquals(95, fake.aniList.getValue(bebop.second).score)
        assertEquals(1, syncer.value.accounts.getValue(Service.AniList).unknown)
        fake.calls.clear(); sync()
        assertTrue(fake.calls.none { "mutation" in it.json!! }, "A second sync has nothing to do")
    }

    @Test fun finishDatesComeAlongAndNothingIsWrittenForThem() {
        fake.aniList[bebop.second] = FakeServices.Row("COMPLETED", 26, 95, 500, done = "2021-08-09")
        fake.mal[onePiece.first] = FakeServices.Row("completed", 1100, 0, 500, done = "2019-02-03")
        profile.status(anime(bebop.first), WatchStatus.Completed); profile.finished(anime(bebop.first).uid, 20200000)
        connect(Service.AniList); connect(Service.MyAnimeList)
        assertEquals(20200000, here(bebop.first)!!.finished, "What is set here stays")
        assertEquals(20190203, here(onePiece.first)!!.finished)
        // A library from before dates were kept gets them with the next sync.
        profile.sync { p -> p.copy(tracked = p.tracked.mapValues { it.value.copy(finished = null) }) }
        fake.calls.clear(); sync()
        assertEquals(20210809, here(bebop.first)!!.finished)
        assertTrue(fake.calls.none { it.method == "PUT" || "mutation" in it.json.orEmpty() })
    }

    @Test fun changesAndRemovalsTravelFromOneServiceToTheOther() {
        for (id in listOf(bebop, onePiece, frieren, 5L to 5L, 6L to 6L)) profile.progress(anime(id.first), 2)
        connect(Service.AniList); connect(Service.MyAnimeList)
        assertEquals(5, fake.aniList.size); assertEquals(5, fake.mal.size)

        fake.clock += 100
        fake.aniList.getValue(frieren.second).apply { progress = 6; at = fake.clock }
        fake.aniList.remove(bebop.second)
        profile.score(anime(onePiece.first), 9)
        sync()
        assertEquals(6, fake.mal.getValue(frieren.first).progress)
        assertNull(here(bebop.first)); assertNull(fake.mal[bebop.first])
        assertEquals(9, fake.mal.getValue(onePiece.first).score); assertEquals(90, fake.aniList.getValue(onePiece.second).score)

        profile.remove(anime(frieren.first).uid); sync()
        assertNull(fake.aniList[frieren.second]); assertNull(fake.mal[frieren.first])
        sync(); assertNull(here(frieren.first)); assertTrue(profile.value.removed.isEmpty())
        assertEquals(3, fake.aniList.size)
    }

    @Test fun watchingAgainDoesNotUndoACompletedTitle() {
        profile.status(anime(bebop.first), WatchStatus.Completed)
        connect(Service.AniList); connect(Service.MyAnimeList)
        fake.clock += 100
        fake.aniList.getValue(bebop.second).apply { status = "REPEATING"; progress = 4; at = fake.clock }
        sync()
        assertEquals(Mark(WatchStatus.Watching, 4), here(bebop.first)!!.mark)
        fake.mal.getValue(bebop.first).let { assertEquals("completed", it.status); assertTrue(it.again); assertEquals(4, it.progress) }
        profile.progress(anime(bebop.first), 5); sync()
        assertEquals("REPEATING", fake.aniList.getValue(bebop.second).status)
        profile.status(anime(bebop.first), WatchStatus.Completed); sync()
        assertEquals("COMPLETED", fake.aniList.getValue(bebop.second).status)
        assertFalse(fake.mal.getValue(bebop.first).again)
    }

    @Test fun anEmptyAnswerOrAnotherProfileNeverEmptiesALibrary() {
        val ids = runBlocking { books.named(Service.AniList, (1L..60L).toList()).keys.take(20) }
        ids.forEach { fake.aniList[it] = FakeServices.Row("COMPLETED", 1) }
        connect(Service.AniList)
        val kept = fake.aniList.toMap(); fake.aniList.clear(); sync()
        assertEquals(20, profile.value.tracked.size)
        assertTrue("far fewer" in syncer.problems.getValue(Service.AniList))
        fake.aniList.putAll(kept)
        syncer.forget(); profile.replace(Profile()); sync()
        assertEquals(20, fake.aniList.size); assertEquals(20, profile.value.tracked.size)
    }

    @Test fun oneRefusedTitleIsTriedAgainAndHoldsUpNoOther() {
        profile.progress(anime(bebop.first), 2); profile.progress(anime(onePiece.first), 2)
        fake.broken += bebop.second
        signIn(Service.AniList); syncer.start(Service.AniList); settle(); until("no problem") { syncer.problems.isNotEmpty() }
        assertEquals(setOf(onePiece.second), fake.aniList.keys.toSet())
        assertTrue("1 change." in syncer.problems.getValue(Service.AniList))
        fake.broken.clear(); sync()
        assertEquals(2, fake.aniList.getValue(bebop.second).progress); assertTrue(syncer.problems.isEmpty())
        // What happens without a network is caught up on later.
        fake.offline = true; profile.progress(anime(bebop.first), 3); sync()
        assertTrue("could not be reached" in syncer.problems.getValue(Service.AniList))
        fake.offline = false; fake.busyOnce = true; waits.clear(); sync()
        assertEquals(3, fake.aniList.getValue(bebop.second).progress); assertTrue(7000L in waits)
    }

    private fun list(name: String) = profile.value.lists.firstOrNull { it.name == name }
    private fun titles(name: String) = list(name)?.uids?.toSet()

    @Test fun customListsAreTheSameEverywhere() {
        for (id in listOf(bebop, onePiece, frieren)) profile.progress(anime(id.first), 2)
        val (b, o, f) = listOf(bebop, onePiece, frieren).map { anime(it.first).uid }
        val rainy = profile.createList("Rainy days"); profile.flip(rainy, b); profile.flip(rainy, o)
        fake.names = listOf("Comfy", "Empty one")
        fake.aniList[frieren.second] = FakeServices.Row("CURRENT", 2, 0, 500, lists = setOf("Comfy"))
        fake.mal[onePiece.first] = FakeServices.Row("watching", 2, 0, 500, lists = setOf("own tag"))
        signIn(Service.AniList)
        assertEquals(2 to 1, syncer.previews.getValue(Service.AniList).let { it.listsHere to it.listsThere })
        fake.clock += 100; syncer.start(Service.AniList); settle()
        connect(Service.MyAnimeList)
        assertEquals(setOf(f), titles("Comfy")); assertEquals(emptySet(), titles("Empty one"))
        assertEquals(setOf("Comfy", "Empty one", "Rainy days"), fake.names.toSet())
        assertEquals(setOf("Rainy days"), fake.aniList.getValue(bebop.second).lists)
        assertEquals(setOf("own tag", "Rainy days"), fake.mal.getValue(onePiece.first).lists); assertNull(list("own tag"))
        assertEquals(setOf("Comfy"), fake.mal.getValue(frieren.first).lists)
        fake.calls.clear(); sync()
        assertTrue(fake.calls.none { it.method == "PUT" || it.json?.contains("mutation") == true }, "Nothing is left to do")

        // In and out, on either side.
        fake.aniList.getValue(frieren.second).lists = setOf("Comfy", "Rainy days"); fake.aniList.getValue(bebop.second).lists = emptySet()
        profile.flip(list("Comfy")!!.id, o)
        sync()
        assertEquals(setOf(o, f), titles("Rainy days")); assertEquals(setOf(o, f), titles("Comfy"))
        assertEquals(setOf("own tag", "Rainy days", "Comfy"), fake.mal.getValue(onePiece.first).lists)
        assertEquals(emptySet(), fake.mal.getValue(bebop.first).lists); assertEquals(setOf("Rainy days", "Comfy"), fake.aniList.getValue(onePiece.second).lists)

        // A new name, and an end, travel too.
        assertTrue(profile.renameList(list("Comfy")!!.id, "Cosy")); assertFalse(profile.renameList(list("Cosy")!!.id, "rainy DAYS"))
        profile.deleteList(list("Rainy days")!!.id); sync()
        assertEquals(setOf("Cosy", "Empty one"), fake.names.toSet()); assertEquals(setOf("own tag", "Cosy"), fake.mal.getValue(onePiece.first).lists)
        fake.names -= "Cosy"; fake.aniList.values.forEach { it.lists -= "Cosy" }; sync()
        assertNull(list("Cosy")); assertEquals(setOf("own tag"), fake.mal.getValue(onePiece.first).lists)
        sync(); assertEquals(listOf("Empty one"), profile.value.lists.map { it.name }); assertEquals(3, profile.value.tracked.size); assertTrue(syncer.problems.isEmpty(), "${syncer.problems.toMap()}")
        assertTrue(profile.value.removedLists.isEmpty())

        syncer.allTags(true); settle()
        assertEquals(setOf(o), titles("own tag"))
    }

    @Test fun listsCanBeLeftOutAndLoseNothingWithALostProfile() {
        for (id in listOf(bebop, onePiece)) profile.progress(anime(id.first), 2)
        val a = profile.createList("A"); profile.flip(a, anime(bebop.first).uid); profile.flip(a, anime(frieren.first).uid)
        signIn(Service.AniList); syncer.lists(Service.AniList, false); fake.clock += 100; syncer.start(Service.AniList); settle()
        assertEquals(emptyList(), fake.names)
        syncer.lists(Service.AniList, true); settle(); sync()
        assertEquals(listOf("A"), fake.names)
        // A title without a status cannot be sent, stays here, and joins once it has one.
        assertEquals(1, fake.aniList.values.count { "A" in it.lists }); assertEquals(2, titles("A")!!.size)
        assertEquals(emptyList(), syncer.holding(anime(frieren.first).uid))
        profile.plan(listOf(anime(frieren.first))); sync()
        assertEquals("PLANNING" to setOf("A"), fake.aniList.getValue(frieren.second).let { it.status to it.lists })
        assertEquals(listOf(Service.AniList), syncer.holding(anime(frieren.first).uid))
        syncer.forget(); profile.replace(Profile()); sync()
        assertEquals(listOf("A"), fake.names); assertEquals(2, titles("A")!!.size)
        profile.progress(anime(bebop.first), 7); fake.calls.clear(); syncer.flush(); settle()
        assertEquals(7, fake.aniList.getValue(bebop.second).progress)
        fake.calls.clear(); syncer.flush(); settle(); assertTrue(fake.calls.isEmpty())
    }

    @Test fun signInsAreRenewedAndEndedCleanly() {
        profile.progress(anime(bebop.first), 2)
        connect(Service.MyAnimeList)
        fake.token = "other"; sync() // the old key stopped working early
        assertTrue(syncer.problems.isEmpty())
        fake.clock += 31 * 24 * 3600; sync()
        assertTrue(syncer.problems.isEmpty()); assertEquals(1, fake.mal.size)
        fake.token = "other"; fake.refuse = 400; sync()
        assertTrue("signed you out" in syncer.problems.getValue(Service.MyAnimeList))
        assertEquals("", syncer.value.accounts.getValue(Service.MyAnimeList).access)
        // Signing in again carries on without starting over.
        fake.refuse = 0; profile.progress(anime(bebop.first), 4)
        val page = syncer.begin(Service.MyAnimeList, "0123456789abcdef0123456789abcdef")!!
        syncer.arrive("shiori://auth/myanimelist?code=c&state=${page.substringAfter("state=")}")
        until("not carried on") { fake.mal.getValue(bebop.first).progress == 4 }
    }

    @Test fun onlyAnExpectedSignInIsAccepted() {
        val link = "shiori://auth/anilist#access_token=ani&expires_in=100"
        syncer.arrive(link); assertTrue(syncer.value.accounts.isEmpty())
        assertNull(syncer.begin(Service.AniList, "abc")); assertNull(syncer.begin(Service.MyAnimeList, "123"))
        syncer.begin(Service.AniList, "123")!!; fake.clock += 3600; syncer.arrive(link); assertTrue(syncer.value.accounts.isEmpty())
        val page = syncer.begin(Service.MyAnimeList, " 0123456789abcdef0123456789abcdef ")!!
        assertTrue(Regex("code_challenge=[A-Za-z0-9_-]{43,128}&").containsMatchIn(page))
        syncer.arrive("shiori://auth/myanimelist?code=c&state=wrong"); syncer.arrive(link); assertTrue(syncer.value.accounts.isEmpty())
        syncer.arrive("shiori://auth/myanimelist?error=access_denied&state=${page.substringAfter("state=")}"); settle()
        assertTrue("cancelled" in syncer.problems.getValue(Service.MyAnimeList))
    }

    @Test fun keysStayOnThisDeviceAndSurviveARestart() {
        profile.progress(anime(bebop.first), 2); connect(Service.AniList); connect(Service.MyAnimeList)
        val file = ProfileFile.export(profile.value, Settings()).decodeToString()
        for (secret in listOf("\"ani\"", fake.token, "123")) assertFalse(secret in file)
        assertFalse("ani" in File(folder, "profile.json").readText().replace("anime", ""))
        assertEquals(syncer.value, syncer().value)
        syncer.disconnect(Service.AniList)
        assertEquals(1, profile.value.tracked.size); assertFalse("\"ani\"" in File(folder, "accounts.json").readText())
    }

    private companion object { val books: Catalogue by lazy { runBlocking { AppData.open(Files.createTempDirectory("shiori").toString(), Season.of(2026, 12)).catalogue } } }
}
