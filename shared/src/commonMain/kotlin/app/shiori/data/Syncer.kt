package app.shiori.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** Links that open the app, on their way from the system to whoever waits for them. */
object Links {
    val incoming = Channel<String>(Channel.CONFLATED)
    /** Titles to show, by [Anime.uid], from a tapped notification. */
    val titles = Channel<String>(Channel.CONFLATED)
}

@Serializable
data class Account(
    val access: String, val refresh: String? = null, val expires: Long = 0, val user: String = "", val name: String = "",
    /** False until the user has seen what the first sync will do and agreed. */
    val active: Boolean = false,
    /** What this phone and the service last agreed on. */
    val base: Map<String, Mark> = emptyMap(),
    val last: Long = 0,
    /** Whether custom lists take part, and what both sides last agreed is in each. */
    val lists: Boolean = true,
    val baseLists: Map<String, Set<String>> = emptyMap(),
    /** Whether every tag at MyAnimeList becomes a list, or only those named like one that is here. */
    val allTags: Boolean = false,
    /** Titles in the list over there that the catalogue does not have. */
    val unknown: Int = 0,
)

/** A sign-in that was started here, without which no answer is accepted. */
@Serializable
data class Pending(val service: Service, val client: String, val secret: String, val state: String, val at: Long)

@Serializable
data class Accounts(
    val clients: Map<Service, String> = emptyMap(),
    val pending: Pending? = null,
    val accounts: Map<Service, Account> = emptyMap(),
)

/** What the first sync with a service will do. */
data class Preview(val addHere: Int, val changeHere: Int, val addThere: Int, val changeThere: Int, val unknown: Int, val listsHere: Int = 0, val listsThere: Int = 0)

/**
 * Keeps the library in step with the services. Everything about the accounts stays in one file in the folder that is
 * neither backed up nor exported, because it holds the keys to them.
 */
class Syncer(
    folder: String, private val profile: ProfileStore, private val scope: CoroutineScope,
    private val http: suspend (HttpCall) -> HttpReply = ::httpSend, private val now: () -> Long = ::nowSeconds,
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
    private val path = "$folder/accounts.json"
    private val working = Mutex()
    private var catalogue: Catalogue? = null
    private val lock = Any()

    var value by mutableStateOf(runCatching { readTextOrNull(path)?.let { json.decodeFromString<Accounts>(it) } }.getOrNull() ?: Accounts())
        private set

    /** What is going on with each service, and what went wrong last, to show to the user. */
    val busy = mutableStateMapOf<Service, String>()
    val problems = mutableStateMapOf<Service, String>()
    val previews = mutableStateMapOf<Service, Preview>()

    /** The library as the last sync left it, to tell the user's changes from our own. */
    private var seen: Pair<Map<String, Tracked>, List<CustomList>>? = null

    val connected get() = value.accounts.filterValues { it.active }.keys

    fun attach(catalogue: Catalogue) { this.catalogue = catalogue }

    private fun update(change: (Accounts) -> Accounts) = locked(lock) {
        value = change(value)
        runCatching { writeText(path, json.encodeToString(value)) }
        Unit
    }

    private fun update(service: Service, change: (Account) -> Account) = update { all ->
        val account = all.accounts[service] ?: return@update all
        all.copy(accounts = all.accounts + (service to change(account)))
    }

    /** Remembers the sign-in and returns the page to open for it, or null when the client ID cannot be right. */
    fun begin(service: Service, client: String): String? {
        val clean = client.trim()
        service.check(clean)?.let { problems[service] = it; return null }
        problems -= service
        val pending = Pending(service, clean, secureToken(50), secureToken(16), now())
        update { it.copy(clients = it.clients + (service to clean), pending = pending) }
        return Api.loginPage(service, clean, pending.secret, pending.state)
    }

    /** Takes the link that the service sends people back with. */
    fun arrive(link: String) {
        val pending = value.pending ?: return
        val service = pending.service
        if (link.substringBefore('?').substringBefore('#').trimEnd('/') != service.link || now() - pending.at > 15 * 60) return
        val parts = Api.parts(link)
        if (service == Service.MyAnimeList && parts["state"].let { it != null && it != pending.state }) return
        update { it.copy(pending = null) }
        launch(service, "Signing in") {
            if ("error" in parts) throw SyncProblem("The sign-in was cancelled")
            val tokens = when (service) {
                Service.AniList -> Tokens(parts["access_token"] ?: throw SyncProblem("AniList sent no sign-in along. Try again"), null, now() + (parts["expires_in"]?.toLongOrNull() ?: YEAR))
                Service.MyAnimeList -> {
                    val reply = http(Api.tokenCall(pending.client, parts["code"] ?: throw SyncProblem("MyAnimeList sent no sign-in along. Try again"), pending.secret))
                    if (reply.code !in 200..299) throw SyncProblem("MyAnimeList refused the sign-in. Check that the client ID is right and its app type is Android")
                    Api.tokens(reply.body, now())
                }
            }
            val fresh = Account(tokens.access, tokens.refresh, tokens.expires)
            val (user, name) = Api(service) { send(service, fresh, it) }.name()
            val old = value.accounts[service]
            // The same person signing in again carries on where they were.
            val account = if (old != null && old.user == user) old.copy(access = fresh.access, refresh = fresh.refresh, expires = fresh.expires, name = name) else fresh.copy(user = user, name = name)
            update { it.copy(accounts = it.accounts + (service to account)) }
            if (account.active) sync(setOf(service)) else look(service)
        }
    }

    /** Finds out what a first sync would do, without doing it. */
    fun preview(service: Service) = launch(service, "Reading your list") { look(service) }

    private suspend fun look(service: Service) {
        busy[service] = "Reading your list"
        val got = fetch(service)
        val before = profile.value
        val lists = got.lists(value.accounts.getValue(service))
        val after = pull(before, got, emptyMap(), emptyMap(), lists)
        val pushes = Merge.push(after, emptyMap(), got.remote, got.ids(after.tracked.keys).keys, emptySet()).filterIsInstance<Push.Save>()
        val there = lists?.names.orEmpty().keys
        previews[service] = Preview(
            addHere = after.tracked.keys.count { it !in before.tracked },
            changeHere = before.tracked.count { (uid, t) -> after.tracked[uid]?.mark != t.mark },
            addThere = pushes.count { it.new }, changeThere = pushes.count { !it.new }, unknown = got.unknown,
            listsHere = after.lists.size - before.lists.size, listsThere = if (lists == null) 0 else after.lists.count { l -> l.key !in there && l.uids.any { it in after.tracked } },
        )
    }

    fun start(service: Service) {
        previews -= service
        update(service) { it.copy(active = true, base = emptyMap(), baseLists = emptyMap()) }
        syncNow()
    }

    fun disconnect(service: Service) {
        previews -= service; problems -= service
        update { it.copy(accounts = it.accounts - service, pending = null) }
    }

    /** After the library was swapped for another one, missing titles must not count as removed. */
    fun forget() = update { all -> all.copy(accounts = all.accounts.mapValues { it.value.copy(base = emptyMap(), baseLists = emptyMap()) }) }

    /** Switches custom lists on or off for one service. Lists that were synced before stay on both sides. */
    fun lists(service: Service, on: Boolean) { update(service) { it.copy(lists = on, baseLists = emptyMap()) }; if (value.accounts[service]?.active == true) syncNow() }
    fun allTags(on: Boolean) { update(Service.MyAnimeList) { it.copy(allTags = on) }; if (on && value.accounts[Service.MyAnimeList]?.active == true) syncNow() }

    /** The services that have a title just as it is here. */
    fun holding(uid: String): List<Service> = profile.value.tracked[uid]?.mark.let { mark -> value.accounts.filterValues { it.active && mark != null && it.base[uid] == mark }.keys.toList() }

    fun syncNow() { scope.launch { sync(connected) } }

    /** Called when the app opens or comes back. */
    fun refresh() { if (changed() || value.accounts.values.any { it.active && now() - it.last > 15 * 60 }) syncNow() }

    /** Called when the app is left: a change that is still waiting for more to come goes out now. */
    fun flush() { if (seen != null && changed()) syncNow() }

    /** True when the library changed in some other way than by a sync. */
    fun changed(): Boolean = connected.isNotEmpty() && profile.value.let { it.tracked to it.lists } != seen

    private class Fetched(val remote: Map<String, Remote>, val unknown: Int, val listing: Api.Listing, private val catalogue: Catalogue, private val service: Service) {
        suspend fun ids(uids: Collection<String>) = catalogue.idsOf(service, uids)

        /** Null when custom lists are off or the service said nothing about them, in which case they are left alone. */
        fun lists(account: Account): Lists? {
            if (!account.lists) return null
            if (service == Service.AniList) return listing.lists?.let { names -> Lists(names.associateBy(CustomList::keyOf), complete = true) }
            if (remote.isNotEmpty() && remote.values.all { it.lists == null }) return null
            return Lists(remote.values.flatMap { it.lists.orEmpty() }.distinct().associateBy(CustomList::keyOf), complete = false, all = account.allTags)
        }
    }

    private suspend fun fetch(service: Service): Fetched {
        val books = catalogue ?: throw SyncProblem("The catalogue is not open yet")
        val list = api(service).list(value.accounts.getValue(service).user)
        val names = books.named(service, list.titles.keys)
        return Fetched(list.titles.mapNotNull { (id, r) -> names[id]?.let { (uid, title) -> uid to r.copy(title = title) } }.toMap(), list.titles.size - names.size, list, books, service)
    }

    private suspend fun pull(profile: Profile, got: Fetched, base: Map<String, Mark>, baseLists: Map<String, Set<String>>, lists: Lists?): Profile {
        val known = got.ids(profile.lists.flatMap { it.uids }).keys
        return take(profile, got, base, baseLists, lists, known)
    }

    private fun take(profile: Profile, got: Fetched, base: Map<String, Mark>, baseLists: Map<String, Set<String>>, lists: Lists?, known: Set<String>): Profile {
        val pulled = Merge.pull(profile, base, got.remote, now())
        return if (lists == null) pulled else Merge.pullLists(pulled, baseLists, lists, got.remote, known, now())
    }

    /**
     * Reads all lists first, then takes over what changed in them, and then tells each service what it lacks, so that a
     * change made at one of them reaches the other in the same go.
     */
    private suspend fun sync(services: Set<Service>) = working.withLock {
        val got = mutableMapOf<Service, Fetched>()
        for (service in services) attempt(service, "Reading your list") {
            val fetched = fetch(service)
            if (Merge.suspicious(value.accounts.getValue(service).base, fetched.remote)) {
                throw SyncProblem("${service.label} returned far fewer titles than last time, so nothing was changed. If you did clear your list there, disconnect and connect again.")
            }
            got[service] = fetched
        }
        if (got.isEmpty()) return@withLock
        val lists = got.mapValues { (service, f) -> value.accounts[service]?.let(f::lists) }
        val listed = got.mapValues { (_, f) -> f.ids(profile.value.lists.flatMap { it.uids }).keys }
        profile.sync { start ->
            got.entries.fold(start) { p, (service, f) -> value.accounts[service].let { take(p, f, it?.base.orEmpty(), it?.baseLists.orEmpty(), lists[service], listed.getValue(service)) } }
        }
        val settled = profile.value
        seen = settled.tracked to settled.lists
        val again = got.values.flatMap { f -> f.remote.filterValues { it.again }.keys }.toSet()
        for ((service, fetched) in got) attempt(service, "Updating ${service.label}") {
            val base = value.accounts.getValue(service).base
            val baseLists = value.accounts.getValue(service).baseLists
            val theirs = lists[service]
            val ids = fetched.ids(settled.tracked.keys + settled.removed.keys)
            val todo = Merge.push(settled, base, fetched.remote, ids.keys, again, theirs, baseLists)
            if (service == Service.AniList && theirs != null) {
                // A list has to exist before anything can go into it.
                val missing = settled.lists.filter { it.key !in theirs.names }.map { it.name }
                if (missing.isNotEmpty()) api(service).addLists(fetched.listing.options ?: JsonObject(emptyMap()), missing)
            }
            val waiting = todo.map { it.uid }.toSet()
            // Where both agree already, that is the new base. The rest keeps its old one until it has arrived.
            fun agreed(done: Set<String>): Map<String, Mark> = buildMap {
                for ((uid, t) in settled.tracked) if (uid in ids && (uid !in waiting || uid in done)) put(uid, t.mark)
                for (uid in waiting - done) base[uid]?.let { put(uid, it) }
            }
            fun agreedLists(done: Set<String>): Map<String, Set<String>> {
                if (theirs == null) return baseLists
                val now = settled.lists.associate { l ->
                    val old = baseLists[l.key].orEmpty()
                    l.key to l.uids.filter { uid -> uid in ids && uid in settled.tracked && (if (uid in waiting && uid !in done) uid in old else true) }.toSet() + old.filter { it in waiting && it !in done }
                }
                // A deleted list is forgotten once it is empty there too.
                return now + baseLists.filterKeys { it !in now && it in settled.removedLists && baseLists.getValue(it).any { uid -> uid in waiting && uid !in done } }
            }
            val done = mutableSetOf<String>()
            val batch = if (service == Service.AniList) 20 else 5
            for (some in todo.chunked(batch)) {
                if (todo.size > batch) busy[service] = "Updating ${service.label}, ${done.size} of ${todo.size}"
                done += api(service).save(some.map { ids.getValue(it.uid) to it }).map { it.uid }
                update(service) { it.copy(base = agreed(done), baseLists = agreedLists(done)) }
                pause(if (service == Service.AniList) 700 else 300)
            }
            val left = agreedLists(done)
            if (service == Service.AniList && theirs != null) {
                val here = settled.lists.map { it.key }.toSet()
                for ((key, name) in theirs.names) if (key in baseLists && key !in here && key !in left && key in settled.removedLists) api(service).deleteList(name)
            }
            update(service) { it.copy(base = agreed(done), baseLists = left, last = now(), unknown = fetched.unknown) }
            val failed = waiting.size - done.size
            if (failed > 0) throw SyncProblem("${service.label} did not accept $failed ${if (failed == 1) "change" else "changes"}. Shiori will try again next time.")
        }
        // Removed titles need remembering only as long as some service may still have them.
        val bases = value.accounts.values.filter { it.active }.flatMap { it.base.keys }.toSet()
        val names = value.accounts.values.filter { it.active }.flatMap { it.baseLists.keys }.toSet()
        profile.sync { it.copy(removed = it.removed.filterKeys { uid -> uid in bases }, removedLists = it.removedLists.filterKeys { key -> key in names }) }
    }

    private fun launch(service: Service, doing: String, work: suspend () -> Unit) { scope.launch { attempt(service, doing, work) } }

    /** Runs [work] and turns whatever goes wrong into words. */
    private suspend fun attempt(service: Service, doing: String, work: suspend () -> Unit) {
        busy[service] = doing
        problems -= service
        try {
            work()
        } catch (e: CancellationException) {
            throw e
        } catch (e: SyncProblem) {
            if (e.signedOut) update(service) { it.copy(access = "") }
            problems[service] = e.message!!
        } catch (e: Api.Refused) {
            problems[service] = "${service.label} answered with error ${e.code}. Shiori will try again later."
        } catch (e: Exception) {
            problems[service] = "${service.label} could not be reached. Shiori will try again later."
        } finally {
            busy -= service
        }
    }

    private fun api(service: Service) = Api(service) { call -> send(service, value.accounts[service] ?: throw SyncProblem("Not connected"), call) }

    private suspend fun send(service: Service, account: Account, call: HttpCall): HttpReply {
        var key = account
        if (key.access.isEmpty()) throw signedOut(service)
        if (key.refresh != null && key.expires - now() < DAY) key = renew(service, key)
        var tries = 0
        while (true) {
            val reply = http(HttpCall(call.method, call.url, call.headers + mapOf("Authorization" to "Bearer ${key.access}", "Accept" to "application/json"), call.json, call.form))
            when {
                reply.code in 200..299 -> return reply
                reply.code == 429 || reply.code in 500..599 -> {
                    if (++tries > 3) throw Api.Refused(reply.code, reply.body)
                    pause(1000L * (reply.wait ?: (if (reply.code == 429) 60 else 3 * tries)).coerceIn(1, 120))
                }
                reply.code == 401 || reply.code == 400 && "Invalid token" in reply.body -> {
                    if (key.refresh == null || tries++ > 0) throw signedOut(service)
                    key = renew(service, key)
                }
                else -> throw Api.Refused(reply.code, reply.body)
            }
        }
    }

    private suspend fun renew(service: Service, account: Account): Account {
        val reply = http(Api.refreshCall(value.clients[service].orEmpty(), account.refresh!!))
        if (reply.code in 400..499 && reply.code != 429) throw signedOut(service)
        if (reply.code !in 200..299) throw Api.Refused(reply.code, reply.body)
        val fresh = Api.tokens(reply.body, now())
        // Each refresh key works once, so the new one is kept before anything else can go wrong.
        fun renewed(it: Account) = it.copy(access = fresh.access, refresh = fresh.refresh ?: it.refresh, expires = fresh.expires)
        update(service, ::renewed)
        return renewed(account)
    }

    private fun signedOut(service: Service) = SyncProblem("${service.label} has signed you out. Sign in again to go on.", signedOut = true)

    private companion object {
        const val DAY = 24 * 3600L
        const val YEAR = 365 * DAY
        val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    }
}
