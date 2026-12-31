package app.shiori.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

enum class Provider(val label: String, val address: String, /** Where to get a key. */ val keys: String?) {
    Claude("Claude", "https://api.anthropic.com/v1", "https://platform.claude.com/settings/keys"),
    OpenAI("OpenAI", "https://api.openai.com/v1", "https://platform.openai.com/api-keys"),
    Gemini("Gemini", "https://generativelanguage.googleapis.com/v1beta", "https://aistudio.google.com/apikey"),
    OpenRouter("OpenRouter", "https://openrouter.ai/api/v1", "https://openrouter.ai/settings/keys"),
    /** Anything that speaks like OpenAI, such as Ollama, LM Studio, Groq or Mistral. */
    Other("Other", "", null),
}

/** The user's own AI. The key stays in the folder that is neither backed up nor exported. */
@Serializable
data class OwnAi(
    val provider: Provider, val key: String = "", /** Only for [Provider.Other]. */ val address: String = "",
    val name: String = "", /** As in [Person.picture], or null for the standard one. */ val icon: String? = null,
    /** What was chosen by hand, or null to go by [auto]. */
    val model: String? = null,
    val auto: String = "", val checked: Long = 0,
    val describe: Boolean = true, val suggest: Boolean = true,
    /** Said along with every request. */
    val wishes: String = "",
) {
    val label get() = name.ifBlank { if (provider == Provider.Other) "Your AI" else provider.label }
    val using get() = model ?: auto
}

@Serializable
data class AiModel(val id: String, val name: String = id)

/** One title as an AI names it. */
class Named(val title: String, val year: Int, val reason: String)

/** Speaks to the service behind [own]. */
class OwnAiApi(private val own: OwnAi, private val http: suspend (HttpCall) -> HttpReply = ::httpSend) {
    private val base = if (own.provider == Provider.Other) own.address.trim().trimEnd('/') else own.provider.address
    private val auth = when {
        own.key.isEmpty() -> emptyMap()
        own.provider == Provider.Claude -> mapOf("x-api-key" to own.key)
        own.provider == Provider.Gemini -> mapOf("x-goog-api-key" to own.key)
        else -> mapOf("Authorization" to "Bearer ${own.key}")
    } + if (own.provider == Provider.Claude) mapOf("anthropic-version" to "2026-10-21") else emptyMap()

    /** Every model that can hold a conversation, the one to go for first. */
    suspend fun models(): List<AiModel> {
        // This one shows its models to everybody, so the key has to be tried elsewhere.
        if (own.provider == Provider.OpenRouter) get("$base/key")
        val list = get(base + when (own.provider) {
            Provider.Claude -> "/models?limit=1000"
            Provider.Gemini -> "/models?pageSize=1000"
            Provider.OpenRouter -> "/models?supported_parameters=structured_outputs&sort=intelligence-high-to-low"
            else -> "/models"
        })
        val found = ((list["data"] ?: list["models"]) as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        return Ranking.sort(own.provider, found).ifEmpty { throw SyncProblem("${own.label} has no model that Shiori can use.") }
    }

    private suspend fun get(url: String): JsonObject = parse(checked(http(HttpCall("GET", url, auth, patience = 30))).body)

    /** Asks for titles. What the reply has to look like is said twice, since not every service can be held to it. */
    suspend fun titles(model: String, task: String): List<Named> {
        val rules = RULES + if (own.wishes.isBlank()) "" else "\n\nThe person also asks of you: ${own.wishes.trim()}"
        var reply = http(call(model, rules, task, strict = true))
        // Older and home-made services turn down what they do not know, so the second try leaves the extras out.
        if (reply.code == 400 || reply.code == 422) reply = http(call(model, rules, task, strict = false))
        return read(text(parse(checked(reply).body)))
    }

    internal fun call(model: String, rules: String, task: String, strict: Boolean): HttpCall = when (own.provider) {
        Provider.Claude -> HttpCall("POST", "$base/messages", auth + if (strict) mapOf("anthropic-beta" to "server-side-fallback-2026-07-01") else emptyMap(), buildJsonObject {
            put("model", model); put("max_tokens", 16000); put("system", rules)
            putJsonArray("messages") { addJsonObject { put("role", "user"); put("content", task) } }
            if (strict) {
                put("fallbacks", "default")
                putJsonObject("output_config") { put("effort", "low"); putJsonObject("format") { put("type", "json_schema"); put("schema", SHAPE) } }
            }
        }.toString(), patience = PATIENCE)
        Provider.Gemini -> HttpCall("POST", "$base/models/$model:generateContent", auth, buildJsonObject {
            putJsonObject("systemInstruction") { putJsonArray("parts") { addJsonObject { put("text", rules) } } }
            putJsonArray("contents") { addJsonObject { put("role", "user"); putJsonArray("parts") { addJsonObject { put("text", task) } } } }
            putJsonObject("generationConfig") { put("responseMimeType", "application/json"); if (strict) put("responseJsonSchema", SHAPE) }
        }.toString(), patience = PATIENCE)
        else -> HttpCall("POST", "$base/chat/completions", auth, buildJsonObject {
            put("model", model)
            putJsonArray("messages") {
                addJsonObject { put("role", "system"); put("content", rules) }
                addJsonObject { put("role", "user"); put("content", task) }
            }
            if (strict) {
                putJsonObject("response_format") { put("type", "json_schema"); putJsonObject("json_schema") { put("name", "titles"); put("strict", true); put("schema", SHAPE) } }
                if (own.provider == Provider.OpenAI) put("reasoning_effort", "low")
            }
        }.toString(), patience = PATIENCE)
    }

    private fun text(reply: JsonObject): String {
        fun JsonElement?.at(key: String) = (this as? JsonObject)?.get(key)
        fun JsonElement?.first() = (this as? JsonArray)?.firstOrNull()
        fun JsonElement?.said() = (this as? JsonPrimitive)?.contentOrNull
        val (said, end) = when (own.provider) {
            Provider.Claude -> (reply["content"] as? JsonArray).orEmpty().filter { it.at("type").said() == "text" }.joinToString("") { it.at("text").said().orEmpty() } to reply["stop_reason"].said()
            Provider.Gemini -> reply["candidates"].first().let { c -> (c.at("content").at("parts") as? JsonArray).orEmpty().filter { (it.at("thought") as? JsonPrimitive)?.booleanOrNull != true }.joinToString("") { it.at("text").said().orEmpty() } to c.at("finishReason").said() }
            else -> reply["choices"].first().let { c -> c.at("message").at("content").said().orEmpty() to c.at("finish_reason").said() }
        }
        if (end == "refusal" || end == "content_filter" || end == "SAFETY") throw SyncProblem("${own.label} declined to answer that.")
        if (end == "max_tokens" || end == "length" || end == "MAX_TOKENS" || end == "schema_enforcement_failed") throw SyncProblem("${own.label} did not finish its answer. Try again.")
        return said
    }

    private fun read(text: String): List<Named> {
        // Some put a sentence or a fence around it.
        val from = text.indexOf('{'); val to = text.lastIndexOf('}')
        val titles = runCatching { parse(text.substring(from, to + 1))["titles"] as JsonArray }.getOrNull() ?: throw SyncProblem("${own.label} sent an answer Shiori does not understand.")
        return titles.mapNotNull { it as? JsonObject }.mapNotNull { o ->
            fun said(key: String) = (o[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
            said("title").takeIf { it.isNotBlank() }?.let { Named(it.take(200), said("year").toIntOrNull() ?: 0, said("reason").trim().take(140)) }
        }
    }

    /** [Refused.other] tells that another model may well work where this one did not. */
    class Refused(message: String, val other: Boolean) : Exception(message)

    private fun checked(reply: HttpReply): HttpReply {
        if (reply.code in 200..299) return reply
        val said = runCatching { parse(reply.body)["error"].let { ((it as? JsonObject)?.get("message") ?: it) as? JsonPrimitive }?.contentOrNull }.getOrNull()?.lineSequence()?.first()?.take(160)
        val why = when (reply.code) {
            401 -> "${own.label} did not accept the key."
            402 -> "Your ${own.label} account has no credit left."
            403 -> "${own.label} does not allow that with this key."
            404 -> "${own.label} could not find that. The model or the address may be wrong."
            429 -> "${own.label} is over its limit for now, or the account has no credit."
            in 500..599 -> "${own.label} has trouble at the moment. Try again later."
            else -> "${own.label} answered with error ${reply.code}."
        }
        throw Refused(if (said == null) why else "$why It says: $said", reply.code == 403 || reply.code == 404 || reply.code == 429 || reply.code == 503)
    }

    companion object {
        private const val PATIENCE = 150
        private fun parse(text: String) = Json.parseToJsonElement(text).jsonObject

        /** Keys may only go out encrypted, except to a machine at home. */
        fun checkAddress(address: String): String? {
            val clean = address.trim()
            val host = clean.substringAfter("://").substringBefore('/').substringAfterLast('@').let { if (it.startsWith("[")) it.substringBefore(']') + "]" else it.substringBefore(':') }
            val home = host == "localhost" || host.endsWith(".local") || host == "[::1]" ||
                Regex("(127|10)(\\.\\d{1,3}){3}|192\\.168(\\.\\d{1,3}){2}|172\\.(1[6-9]|2\\d|3[01])(\\.\\d{1,3}){2}").matches(host)
            return when {
                host.isEmpty() || '@' in clean -> "The address looks like https://api.example.com/v1"
                clean.startsWith("https://") || clean.startsWith("http://") && home -> null
                clean.startsWith("http://") -> "Addresses outside your home network have to start with https://"
                else -> "The address has to start with https://"
            }
        }

        private const val RULES = "You are the anime expert inside an anime app. Name only anime that really exist, never manga, games or live action, and nothing pornographic. " +
            "Give each by its romanised Japanese title as listed on MyAnimeList, with the year it first aired (0 if unsure), best match first, each series once. " +
            "The reason is one short plain sentence of at most 14 words, without spoilers. " +
            "Reply with JSON only, in this form: {\"titles\":[{\"title\":\"Mushishi\",\"year\":2005,\"reason\":\"...\"}]}"

        private val SHAPE = Json.parseToJsonElement(
            """{"type":"object","properties":{"titles":{"type":"array","items":{"type":"object","properties":{"title":{"type":"string"},"year":{"type":"integer"},"reason":{"type":"string"}},""" +
                """"required":["title","year","reason"],"additionalProperties":false}}},"required":["titles"],"additionalProperties":false}""",
        ).jsonObject
    }
}

/**
 * Puts the models of a service in order, the most sensible for this job first: capable, but not the dearest there is.
 * Goes by how each service names its models, so that new ones are picked up without an update.
 */
internal object Ranking {
    private val otherJobs = Regex("embed|whisper|tts|audio|speech|image|video|realtime|live|transcri|translat|moderation|guard|rerank|search|instruct-|codex|computer|robotics|customtools|dall|sora|vision-preview|babbage|davinci|veo|lyria|imagen|banana|aqa|ocr", RegexOption.IGNORE_CASE)
    private val gpt = Regex("gpt-(\\d+(?:\\.\\d+)?)(?:-([a-z]+))?")
    private val gemini = Regex("gemini-(\\d+(?:\\.\\d+)?)-(.+)")
    private val size = Regex("(\\d+(?:\\.\\d+)?)b\\b", RegexOption.IGNORE_CASE)

    private fun JsonObject.said(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull

    fun sort(provider: Provider, found: List<JsonObject>): List<AiModel> = found.mapIndexedNotNull { i, o ->
        val id = (o.said("id") ?: o.said("name") ?: return@mapIndexedNotNull null).removePrefix("models/")
        if (otherJobs.containsMatchIn(id)) return@mapIndexedNotNull null
        val name = o.said("display_name") ?: o.said("displayName") ?: o.said("name")?.takeIf { !it.startsWith("models/") } ?: id
        val rank = when (provider) {
            Provider.Claude -> listOf(claude(id), date(o.said("created_at")))
            Provider.OpenAI -> openAi(id) ?: return@mapIndexedNotNull null
            Provider.Gemini -> {
                if ((o["supportedGenerationMethods"] as? JsonArray)?.none { it.jsonPrimitive.contentOrNull == "generateContent" } == true) return@mapIndexedNotNull null
                google(id)
            }
            // Comes with the cleverest first. Past a certain price the rest is clever enough.
            Provider.OpenRouter -> {
                val price = ((o["pricing"] as? JsonObject)?.said("completion"))?.toDoubleOrNull() ?: -1.0
                listOf(if (price in 0.0..DEAR) 1.0 else 0.0, -i.toDouble())
            }
            Provider.Other -> any(id, o)
        }
        AiModel(id, name) to rank
    }.sortedWith { a, b -> a.second.indices.firstNotNullOfOrNull { i -> b.second[i].compareTo(a.second[i]).takeIf { it != 0 } } ?: 0 }.map { it.first }

    private fun claude(id: String) = when { "opus" in id -> 3.0; "sonnet" in id -> 2.0; "haiku" in id -> 1.0; else -> 0.0 }
    private fun date(text: String?) = runCatching { kotlin.time.Instant.parse(text!!).epochSeconds.toDouble() }.getOrDefault(0.0)

    private fun openAi(id: String): List<Double>? {
        val m = gpt.matchEntire(id) ?: return if (id.startsWith("gpt-") || id.startsWith("chatgpt") || Regex("o\\d").matchesAt(id, 0)) listOf(-1.0, 0.0) else null
        val tier = when (m.groupValues[2]) { "", "sol" -> 4.0; "terra" -> 3.0; "astra" -> 2.0; "mini", "luna" -> 1.0; else -> 0.0 }
        return listOf(tier, m.groupValues[1].toDouble())
    }

    private fun google(id: String): List<Double> {
        // Google keeps this name on its current all-rounder, which also answers people who do not pay.
        if (id == "gemini-flash-latest") return listOf(3.0, 0.0)
        val m = gemini.matchEntire(id) ?: return listOf(0.0, 0.0)
        return listOf(if ("lite" in id || "preview" in id || "exp" in id) 1.0 else 2.0, m.groupValues[1].toDouble())
    }

    /** For anything else: by family where the name gives it away, then by size, then by age. */
    private fun any(id: String, o: JsonObject): List<Double> {
        val plain = id.substringAfterLast('/').lowercase()
        val known = when {
            "claude" in plain -> 1 + claude(plain)
            gpt.matchEntire(plain) != null -> openAi(plain)!![0]
            "gemini" in plain -> 1 + google(plain)[0]
            else -> 0.0
        }
        val large = size.findAll(plain).mapNotNull { it.groupValues[1].toDoubleOrNull() }.maxOrNull() ?: if ("large" in plain || "-max" in plain) 100.0 else 0.0
        return listOf(known, large, o.said("created")?.toDoubleOrNull() ?: 0.0)
    }

    /** Dollars for one token of an answer. */
    private const val DEAR = 0.00002
}
