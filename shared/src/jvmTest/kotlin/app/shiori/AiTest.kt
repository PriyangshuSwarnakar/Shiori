package app.shiori

import app.shiori.data.*
import java.io.File
import java.nio.file.Files
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

/** Stands in for the AI services. Every model answers unless it is in [refused]. */
class FakeAi(var titles: String = """{"titles":[{"title":"Mushishi","year":2005,"reason":"Quiet and strange."},{"title":"No Such Show At All","year":2001,"reason":"x"},{"title":"Shingeki no Kyojin","year":2013,"reason":"Loud."}]}""") {
    val calls = mutableListOf<HttpCall>()
    val refused = mutableMapOf<String, Int>()
    var plainOnly = false
    var stop = false
    var offline = false
    val asked get() = calls.filter { it.method == "POST" }

    fun answer(call: HttpCall): HttpReply {
        calls += call
        if (offline) throw java.io.IOException("offline")
        if (call.headers.values.any { "wrong" in it }) return HttpReply(401, """{"error":{"message":"invalid key"}}""")
        val body = call.json?.let { Json.parseToJsonElement(it).jsonObject }
        if (body != null) {
            refused.entries.firstOrNull { it.key in call.json!! || it.key in call.url }?.let { return HttpReply(it.value, """{"error":{"message":"no"}}""") }
            if (plainOnly && ("response_format" in body || "output_config" in body)) return HttpReply(400, """{"error":"unknown field"}""")
        }
        fun q(text: String) = JsonPrimitive(text).toString()
        return HttpReply(200, when {
            "anthropic" in call.url && body == null -> """{"data":[{"id":"claude-haiku-5-5","created_at":"2026-11-01T00:00:00Z"},{"id":"claude-fable-5-2","created_at":"2026-12-01T00:00:00Z"},{"id":"claude-opus-5","display_name":"Claude Opus 5","created_at":"2026-05-01T00:00:00Z"},{"id":"claude-opus-5-6","created_at":"2026-12-01T00:00:00Z"},{"id":"claude-sonnet-5-6","created_at":"2026-12-02T00:00:00Z"}]}"""
            "anthropic" in call.url -> """{"stop_reason":"${if (stop) "refusal" else "end_turn"}","content":[{"type":"thinking","thinking":""},{"type":"text","text":${q(titles)}}]}"""
            "googleapis" in call.url && body == null -> """{"models":[{"name":"models/gemini-3.8-flash","supportedGenerationMethods":["generateContent"]},{"name":"models/gemini-4-hydrogen","displayName":"Gemini 4 Hydrogen","supportedGenerationMethods":["generateContent"]},{"name":"models/gemini-embedding-2","supportedGenerationMethods":["embedContent"]},{"name":"models/gemini-4-flash-image","supportedGenerationMethods":["generateContent"]},{"name":"models/gemini-9-flash-lite","supportedGenerationMethods":["generateContent"]}]}"""
            "googleapis" in call.url -> """{"candidates":[{"finishReason":"STOP","content":{"parts":[{"text":"hm","thought":true},{"text":${q(titles)}}]}}]}"""
            call.url.endsWith("/key") -> "{}"
            "openrouter" in call.url && body == null -> """{"data":[{"id":"a/dearest","name":"Dearest","pricing":{"completion":"0.00005"}},{"id":"b/clever","name":"Clever","pricing":{"completion":"0.00001"}},{"id":"c/less","name":"Less","pricing":{"completion":"0.000001"}}]}"""
            "openai" in call.url && body == null -> """{"data":[{"id":"gpt-5-mini"},{"id":"gpt-4o"},{"id":"gpt-5.4-pro"},{"id":"gpt-5.6-sol"},{"id":"gpt-5.5"},{"id":"gpt-5.6-luna"},{"id":"whisper-1"},{"id":"gpt-realtime-2"},{"id":"text-embedding-3-large"},{"id":"gpt-image-2"},{"id":"gpt-5.5-2026-04-01"}]}"""
            body == null -> """{"object":"list","data":[{"id":"nomic-embed-text"},{"id":"llama-3.2-3b"},{"id":"qwen3-32b"}]}"""
            else -> """{"choices":[{"finish_reason":"stop","message":{"content":${q("Sure!\n```json\n$titles\n```")}}}]}"""
        })
    }
}

class AiTest {
    private val folder = Files.createTempDirectory("shiori").toString()
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val fake = FakeAi()
    private var clock = 1_000_000L
    private fun ai() = Ai(folder, books, scope, fake::answer, { clock })
    private val ai = ai()
    private fun problem(work: suspend () -> Unit) = assertFailsWith<SyncProblem> { runBlocking { work() } }.message!!

    @Test fun aCapableModelIsChosenByItself() = runBlocking {
        for ((provider, wanted) in listOf(Provider.Claude to "claude-opus-5-6", Provider.OpenAI to "gpt-5.6-sol", Provider.Gemini to "gemini-4-hydrogen", Provider.OpenRouter to "b/clever")) {
            val models = ai.connect(OwnAi(provider, " key1 "))
            assertEquals(wanted, models.first().id, "$provider"); assertEquals(wanted, ai.own!!.using)
            assertEquals(listOf("Mushishi", "Shingeki no Kyojin"), ai.describe("spirits", stacked = false).map { it.anime.title })
            assertTrue(wanted in fake.asked.last().let { it.json + it.url })
            assertFalse(fake.calls.any { "key1" in it.url }, "A key has no place in an address")
        }
        assertFalse(OwnAiApi(OwnAi(Provider.OpenAI, "k"), fake::answer).models().any { it.id in setOf("whisper-1", "gpt-realtime-2", "gpt-image-2", "text-embedding-3-large") })
        ai.connect(OwnAi(Provider.Other, address = "http://192.168.1.5:11434/v1/"))
        assertEquals("qwen3-32b", ai.own!!.using); assertEquals("http://192.168.1.5:11434/v1/models", fake.calls.last().url)
        assertTrue(fake.calls.last().headers.isEmpty())
        assertEquals("Quiet and strange.", ai.describe("spirits", stacked = true).first().reason)
    }

    @Test fun whatGoesWrongIsSaidPlainly() {
        assertTrue("did not accept the key" in problem { ai.connect(OwnAi(Provider.Claude, "wrong")) }); assertNull(ai.own)
        assertTrue("Paste your" in problem { ai.connect(OwnAi(Provider.OpenAI)) })
        assertTrue("characters" in problem { ai.connect(OwnAi(Provider.OpenAI, "a\nb")) })
        for (bad in listOf("http://example.com/v1", "http://10.0.0.1.evil.com/v1", "http://10.0.0.1@evil.com", "ftp://x", "")) assertNotNull(OwnAiApi.checkAddress(bad), bad)
        for (good in listOf("https://api.groq.com/openai/v1", "http://localhost:1234/v1", "http://10.0.2.2:8080", "http://nas.local/v1")) assertNull(OwnAiApi.checkAddress(good), good)
        runBlocking { ai.connect(OwnAi(Provider.Claude, "k")) }
        fake.stop = true; assertTrue("declined" in problem { ai.describe("x", true) }); fake.stop = false
        fake.titles = "I would rather talk."; assertTrue("does not understand" in problem { ai.describe("x", true) })
        fake.offline = true; assertTrue("could not be reached" in problem { ai.describe("x", true) })
    }

    @Test fun plainServicesAndRetiredModelsStillWork() = runBlocking {
        ai.connect(OwnAi(Provider.OpenAI, "k")); fake.plainOnly = true
        assertEquals(2, ai.describe("x", true).size); assertEquals(2, fake.asked.size)
        fake.plainOnly = false; fake.refused["gpt-5.6-sol"] = 404
        assertEquals(2, ai.describe("x", true).size); assertEquals("gpt-5.5", ai.own!!.using)
        // A model that was chosen by hand is never swapped for another.
        ai.change { it.copy(model = "gpt-5.6-sol") }
        assertTrue("could not find" in problem { ai.describe("x", true) })
        // A better one that appears later is taken after a week.
        ai.change { it.copy(model = null) }; fake.refused.clear(); clock += 8 * 24 * 3600
        ai.describe("x", true); assertEquals("gpt-5.6-sol", ai.own!!.using)
    }

    @Test fun suggestionsAreKeptAndPayAttention() = runBlocking {
        val note = books.search("Death Note").first(); val titan = books.search("Shingeki no Kyojin").first()
        val profile = Profile(tracked = mapOf(note.uid to Tracked(note.title, WatchStatus.Completed, score = 9)))
        ai.connect(OwnAi(Provider.Claude, "k", wishes = "Only short ones"))
        assertEquals(emptyList(), ai.recommend(Profile())); assertEquals(0, fake.asked.size)
        assertEquals(listOf("Mushishi", "Shingeki no Kyojin"), ai.recommend(profile).map { it.anime.title })
        val said = fake.asked.single().json!!
        for (part in listOf("Death Note: completed, rated 9 of 10", "Only short ones", "\"effort\":\"low\"", "\"fallbacks\":\"default\"")) assertTrue(part in said, part)
        assertEquals(2, ai().recommend(profile).size); assertEquals(1, fake.asked.size)
        // A change waits for the next day, but what is no longer fitting is left out at once.
        val more = profile.copy(tracked = profile.tracked + (titan.uid to Tracked(titan.title, WatchStatus.Watching)))
        assertEquals(listOf("Mushishi"), ai.recommend(more).map { it.anime.title }); assertEquals(1, fake.asked.size)
        clock += 25 * 3600; ai.recommend(profile); assertEquals(1, fake.asked.size)
        ai.recommend(more); assertEquals(2, fake.asked.size); ai.recommend(more, again = true); assertEquals(3, fake.asked.size)
        // The key is only in its own file.
        assertEquals(ai.own, ai().own); ai.disconnect(); assertNull(ai().own); assertTrue(File(folder).list()!!.none { it.startsWith("own") })
    }

    @Test fun packsAreCheckedKeptAndRemoved() = runBlocking {
        val light = File(PACKS, AiPack.Light.file)
        var broken = false
        val packs = AiPacks(folder, scope, "https://example.com/ai") { url, path, on ->
            assertEquals("https://example.com/ai/light.shiori-ai", url)
            light.copyTo(File(path), overwrite = true); if (broken) File(path).appendText("x"); on(light.length())
        }
        fun files() = File(folder).list()!!.filter { it.startsWith("ai-") }
        suspend fun wait() { while (packs.coming != null) delay(5) }
        assertNull(packs.pack); assertTrue(ai.advisor.describe("a sad movie").isEmpty())
        broken = true; packs.get(AiPack.Light); wait()
        assertTrue("damaged" in packs.problem!!); assertNull(packs.pack); assertEquals(emptyList(), files())
        broken = false; packs.get(AiPack.Light); wait()
        assertEquals(AiPack.Light, packs.pack); assertNull(packs.problem); assertEquals(1, files().size)
        packs.add(ByteArray(100)); assertTrue("isn't an AI pack" in packs.problem!!)
        packs.add(ByteArray(AiPack.Light.bytes.toInt())); assertTrue("isn't an AI pack" in packs.problem!!); assertEquals(AiPack.Light, packs.pack); assertEquals(1, files().size)
        packs.add(File(PACKS, AiPack.Standard.file).readBytes())
        assertEquals(AiPack.Standard, packs.pack); assertEquals(1, files().size)
        assertEquals(AiPack.Standard, AiPacks(folder, scope).pack); assertFalse(AiPacks(folder, scope, "").canDownload)
        // The advisor changes over by itself, and stops when there is none.
        assertTrue(ai().advisor.describe("a sad movie").isNotEmpty())
        packs.remove(); assertNull(packs.pack); assertEquals(emptyList(), files())
        val stuck = AiPacks(folder, scope, "https://example.com") { _, path, _ -> File(path).writeText("x"); awaitCancellation() }
        stuck.get(AiPack.Light); assertEquals(AiPack.Light, stuck.coming); stuck.cancel()
        while (stuck.coming != null) delay(5)
        assertNull(stuck.problem); assertEquals(emptyList(), files())
    }

    @Test fun shelvesHaveNamesAndDestinations() = runBlocking {
        val lists = listOf(CustomList("1", "Mine"))
        for (id in Shelves.general + Shelves.library + Shelves.genres + Shelves.decades + Shelves.of(lists[0]) + Shelves.of(Tag(1, "Ghost"))) assertFalse(Shelves.label(id, lists).isNullOrBlank(), id)
        assertNull(Shelves.label("list:gone", lists)); assertNull(Shelves.label("later:thing"))
        assertTrue(Shelves.standard.all { Shelves.label(it) != null })
    }

    private companion object { val books: Catalogue by lazy { runBlocking { AppData.open(Files.createTempDirectory("shiori").toString(), Season.of(2026, 12)).catalogue } } }
}
