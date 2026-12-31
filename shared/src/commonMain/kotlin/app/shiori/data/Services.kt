package app.shiori.data

import kotlin.math.roundToInt
import kotlinx.serialization.json.*

class HttpCall(
    val method: String, val url: String, val headers: Map<String, String> = emptyMap(),
    val json: String? = null, val form: Map<String, String>? = null,
    /** How many seconds the answer may take. */
    val patience: Int = 20,
)

/** [wait] is how many seconds the server asked to be left alone. */
class HttpReply(val code: Int, val body: String, val wait: Int? = null)

/** Something to tell the user in these words. */
class SyncProblem(message: String, val signedOut: Boolean = false) : Exception(message)

enum class Service(val label: String, val site: String) {
    AniList("AniList", "https://anilist.co/settings/developer"),
    MyAnimeList("MyAnimeList", "https://myanimelist.net/apiconfig");

    /** Where the service sends people back to after they have signed in. */
    val link get() = "shiori://auth/${name.lowercase()}"

    /** What is wrong with a client ID, if anything. */
    fun check(id: String): String? = when (this) {
        AniList -> if (id.isNotEmpty() && id.all { it in '0'..'9' }) null else "The AniList client ID is a plain number. The long text next to it is the secret, which Shiori does not need."
        MyAnimeList -> if (id.length == 32 && id.all { it in '0'..'9' || it in 'a'..'f' }) null else "The MyAnimeList client ID is 32 characters long, with only 0–9 and a–f."
    }
}

/** What signing in results in. Times are in seconds. */
class Tokens(val access: String, val refresh: String?, val expires: Long)

/** Speaks to one service. [send] adds the signed-in user's token, waits when asked to and refuses bad answers. */
class Api(private val service: Service, private val send: suspend (HttpCall) -> HttpReply) {
    suspend fun name(): Pair<String, String> = when (service) {
        Service.AniList -> graphql("{Viewer{id name}}").getValue("Viewer").jsonObject
        Service.MyAnimeList -> parse(send(HttpCall("GET", "$MAL/users/@me")).body)
    }.let { it.text("id") to it.text("name") }

    /** Everything a service has: titles by its own numbers, and the names of the custom lists, where it knows such a thing. */
    class Listing(val titles: Map<Long, Remote>, val lists: List<String>?, val options: JsonObject? = null)

    suspend fun list(user: String): Listing {
        var options: JsonObject? = null
        val titles = titles(user) { options = it }
        val names = (options?.get("customLists") as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }
        return Listing(titles, if (options == null) null else names.orEmpty(), options)
    }

    private suspend fun titles(user: String, options: (JsonObject?) -> Unit): Map<Long, Remote> = when (service) {
        Service.AniList -> buildMap {
            var chunk = 1
            do {
                val page = graphql(
                    "query(\$user:Int,\$chunk:Int){MediaListCollection(userId:\$user,type:ANIME,chunk:\$chunk,perChunk:500){hasNextChunk " +
                        "user{mediaListOptions{animeList{$OPTIONS}}} " +
                        "lists{entries{id mediaId status score(format:POINT_100) progress updatedAt completedAt{year month day} customLists(asArray:true)}}}}",
                    buildJsonObject { put("user", user.toLong()); put("chunk", chunk) },
                ).getValue("MediaListCollection").jsonObject
                putAll(aniList(page))
                options(((page["user"] as? JsonObject)?.get("mediaListOptions") as? JsonObject)?.get("animeList") as? JsonObject)
                chunk++
            } while (page["hasNextChunk"]?.jsonPrimitive?.booleanOrNull == true && chunk <= 100)
        }
        Service.MyAnimeList -> buildMap {
            var next: String? = "$MAL/users/@me/animelist?fields=$FIELDS&limit=1000&nsfw=true"
            while (next != null) {
                val page = parse(send(HttpCall("GET", next)).body)
                putAll(myAnimeList(page))
                val following = (page["paging"] as? JsonObject)?.get("next")?.jsonPrimitive?.contentOrNull
                // The address comes from outside and the token goes along, so it has to be the same place.
                next = following?.takeIf { it.startsWith("$MAL/") && it != next }
            }
        }
    }

    /** Adds lists to those there are. The other options go along as they were, so that none of them can get lost. */
    suspend fun addLists(options: JsonObject, new: List<String>) {
        val all = (options["customLists"] as? JsonArray).orEmpty().map { it.jsonPrimitive.content } + new
        val input = buildJsonObject {
            for ((key, value) in options) if (value != JsonNull && key != "customLists") put(key, value)
            putJsonArray("customLists") { all.forEach { add(it) } }
        }
        graphql("mutation(\$lists:MediaListOptionsInput){UpdateUser(animeListOptions:\$lists){id}}", buildJsonObject { put("lists", input) })
    }

    suspend fun deleteList(name: String) {
        graphql("mutation(\$name:String){DeleteCustomList(customList:\$name,type:ANIME){deleted}}", buildJsonObject { put("name", name) })
    }

    /** Sends one round of [changes] and returns those that arrived. */
    suspend fun save(changes: List<Pair<Long, Push>>): List<Push> = when (service) {
        Service.AniList -> {
            val query = changes.mapIndexed { i, (id, push) -> "a$i:" + mutation(id, push) }.joinToString(" ", "mutation{", "}")
            val data = graphql(query, partial = changes.size > 1)
            val done = changes.filterIndexed { i, _ -> data["a$i"].let { it != null && it != JsonNull } }
            // One bad line can hold up its neighbours, so those that failed get a turn alone.
            if (changes.size == 1) done.map { it.second } else done.map { it.second } + (changes - done.toSet()).flatMap { alone(it) }
        }
        Service.MyAnimeList -> changes.flatMap { alone(it) }
    }

    private suspend fun alone(change: Pair<Long, Push>): List<Push> = try {
        when (service) {
            Service.AniList -> save(listOf(change))
            Service.MyAnimeList -> {
                val url = "$MAL/anime/${change.first}/my_list_status"
                when (val push = change.second) {
                    is Push.Delete -> send(HttpCall("DELETE", url))
                    is Push.Save -> send(HttpCall("PUT", url, form = form(push)))
                }
                listOf(change.second)
            }
        }
    } catch (e: Refused) {
        // Already gone is as good as removed.
        if (e.code == 404 && change.second is Push.Delete) listOf(change.second) else emptyList()
    }

    private suspend fun graphql(query: String, variables: JsonObject? = null, partial: Boolean = false): JsonObject {
        val body = buildJsonObject { put("query", query); if (variables != null) put("variables", variables) }.toString()
        val reply = try { send(HttpCall("POST", "https://graphql.anilist.co", json = body)).body } catch (e: Refused) { if (partial) e.body else throw e }
        val data = runCatching { parse(reply)["data"] as? JsonObject }.getOrNull()
        return data ?: if (partial) JsonObject(emptyMap()) else throw SyncProblem("AniList sent an answer Shiori does not understand")
    }

    /** The service understood and said no. */
    class Refused(val code: Int, val body: String) : Exception("HTTP $code")

    companion object {
        private const val MAL = "https://api.myanimelist.net/v2"
        private const val OPTIONS = "customLists sectionOrder splitCompletedSectionByFormat advancedScoring advancedScoringEnabled"
        // Spelled out, because tags only come when asked for. The brackets are { and }.
        private const val FIELDS = "list_status%7Bstatus,score,num_episodes_watched,is_rewatching,updated_at,finish_date,tags%7D"
        private const val MAL_LOGIN = "https://myanimelist.net/v1/oauth2"
        private val json = Json { ignoreUnknownKeys = true }
        private fun parse(text: String) = json.parseToJsonElement(text).jsonObject
        private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
        private fun JsonObject.long(key: String) = get(key)?.jsonPrimitive?.doubleOrNull?.toLong() ?: 0L

        private val aniListNames = mapOf(
            "CURRENT" to WatchStatus.Watching, "REPEATING" to WatchStatus.Watching, "PLANNING" to WatchStatus.Planned,
            "COMPLETED" to WatchStatus.Completed, "PAUSED" to WatchStatus.Paused, "DROPPED" to WatchStatus.Dropped,
        )
        private val myAnimeListNames = mapOf(
            "watching" to WatchStatus.Watching, "plan_to_watch" to WatchStatus.Planned, "completed" to WatchStatus.Completed,
            "on_hold" to WatchStatus.Paused, "dropped" to WatchStatus.Dropped,
        )

        /** Titles that are in several of the user's own lists come several times, which the map takes care of. */
        internal fun aniList(page: JsonObject): Map<Long, Remote> = buildMap {
            for (list in page["lists"] as? JsonArray ?: return@buildMap) for (e in list.jsonObject["entries"] as? JsonArray ?: continue) {
                val o = e as? JsonObject ?: continue
                val name = o["status"]?.jsonPrimitive?.contentOrNull
                val status = aniListNames[name] ?: continue
                val score = o.long("score").takeIf { it > 0 }?.let { (it / 10.0).roundToInt().coerceIn(1, 10) }
                put(o.long("mediaId"), Remote(Mark(status, o.long("progress").toInt(), score), o.long("updatedAt"), again = name == "REPEATING", entry = o.long("id"), lists = lists(o["customLists"]), finished = (o["completedAt"] as? JsonObject)?.let { day(it.long("year"), it.long("month"), it.long("day")) }))
            }
        }

        private fun day(year: Long, month: Long, day: Long): Int? = if (year in 1960..2200) (year * 10_000 + month.coerceIn(0, 12) * 100 + day.coerceIn(0, 31)).toInt() else null

        /** Comes as an array of names with a switch each, and as an empty value for people without any lists. */
        private fun lists(e: JsonElement?): Set<String>? = when (e) {
            is JsonArray -> e.mapNotNull { it as? JsonObject }.filter { it["enabled"]?.jsonPrimitive?.booleanOrNull == true }.mapNotNull { it["name"]?.jsonPrimitive?.contentOrNull }.toSet()
            is JsonObject -> e.filterValues { (it as? JsonPrimitive)?.booleanOrNull == true }.keys
            JsonNull -> emptySet()
            else -> null
        }

        internal fun myAnimeList(page: JsonObject): Map<Long, Remote> = buildMap {
            for (e in page["data"] as? JsonArray ?: throw SyncProblem("MyAnimeList sent an answer Shiori does not understand")) {
                val node = e.jsonObject["node"] as? JsonObject ?: continue
                val o = e.jsonObject["list_status"] as? JsonObject ?: continue
                val again = o["is_rewatching"]?.jsonPrimitive?.booleanOrNull == true
                val status = if (again) WatchStatus.Watching else myAnimeListNames[o["status"]?.jsonPrimitive?.contentOrNull] ?: continue
                val updated = runCatching { kotlin.time.Instant.parse(o.text("updated_at")).epochSeconds }.getOrDefault(0)
                val finished = o["finish_date"]?.jsonPrimitive?.contentOrNull?.split('-')?.map { it.toLongOrNull() ?: 0 }?.let { day(it[0], it.getOrElse(1) { 0 }, it.getOrElse(2) { 0 }) }
                val tags = (o["tags"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.ifEmpty { null } }?.toSet()
                put(node.long("id"), Remote(Mark(status, o.long("num_episodes_watched").toInt(), o.long("score").toInt().takeIf { it in 1..10 }), updated, node["title"]?.jsonPrimitive?.contentOrNull.orEmpty(), again, lists = tags, finished = finished))
            }
        }

        /** Names of lists are written as in JSON, whose escapes GraphQL shares. The rest is numbers and fixed names. */
        internal fun mutation(id: Long, push: Push): String = when (push) {
            is Push.Delete -> "DeleteMediaListEntry(id:${push.entry}){deleted}"
            is Push.Save -> listOfNotNull(
                "mediaId:$id",
                push.status?.let { s -> "status:" + if (push.again) "REPEATING" else aniListNames.entries.first { it.value == s }.key },
                push.progress?.let { "progress:$it" },
                push.score?.let { "scoreRaw:${it * 10}" },
                push.lists?.let { lists -> "customLists:" + lists.joinToString(",", "[", "]") { JsonPrimitive(it).toString() } },
            ).joinToString(",", "SaveMediaListEntry(", "){id}")
        }

        internal fun form(push: Push.Save): Map<String, String> = buildMap {
            push.status?.let { s ->
                // MyAnimeList keeps a title that is watched again among the completed ones.
                put("status", if (push.again) "completed" else myAnimeListNames.entries.first { it.value == s }.key)
                put("is_rewatching", "${push.again}")
            }
            push.progress?.let { put("num_watched_episodes", "$it") }
            push.score?.let { put("score", "$it") }
            // A comma would end the tag.
            push.lists?.let { put("tags", it.joinToString(",") { name -> name.replace(',', ' ') }) }
        }

        /** The page to sign in on. [secret] is made up for this one sign-in and proves later that it was ours. */
        fun loginPage(service: Service, client: String, secret: String, state: String) = when (service) {
            Service.AniList -> "https://anilist.co/api/v2/oauth/authorize?client_id=$client&response_type=token"
            Service.MyAnimeList -> "$MAL_LOGIN/authorize?response_type=code&client_id=$client&code_challenge=$secret&state=$state"
        }

        fun tokenCall(client: String, code: String, secret: String) =
            HttpCall("POST", "$MAL_LOGIN/token", form = mapOf("client_id" to client, "grant_type" to "authorization_code", "code" to code, "code_verifier" to secret))

        fun refreshCall(client: String, refresh: String) =
            HttpCall("POST", "$MAL_LOGIN/token", form = mapOf("client_id" to client, "grant_type" to "refresh_token", "refresh_token" to refresh))

        fun tokens(body: String, now: Long): Tokens = parse(body).let { Tokens(it.text("access_token"), it["refresh_token"]?.jsonPrimitive?.contentOrNull, now + it.long("expires_in")) }

        /** What follows the ? or # of a link. */
        fun parts(link: String): Map<String, String> = link.split('?', '#').drop(1).flatMap { it.split('&') }.filter { '=' in it }
            .associate { it.substringBefore('=') to unescape(it.substringAfter('=')) }

        private fun unescape(text: String): String {
            val out = ArrayList<Byte>()
            var i = 0
            while (i < text.length) {
                val code = if (text[i] == '%' && i + 2 < text.length) text.substring(i + 1, i + 3).toIntOrNull(16) else null
                if (code != null) { out += code.toByte(); i += 3 } else { text[i].toString().encodeToByteArray().forEach { out += it }; i++ }
            }
            return out.toByteArray().decodeToString()
        }
    }
}
