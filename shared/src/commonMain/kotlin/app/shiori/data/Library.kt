package app.shiori.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

enum class WatchStatus(val label: String) {
    Watching("Watching"), Planned("Plan to watch"), Completed("Completed"), Paused("Paused"), Dropped("Dropped")
}

/** Where someone is with one title. Times are in seconds, so that two devices can tell which change is newer. */
@Serializable
data class Tracked(
    val title: String = "",
    val status: WatchStatus = WatchStatus.Planned,
    val progress: Int = 0,
    /** 1 to 10. */
    val score: Int? = null,
    val added: Long = 0,
    val updated: Long = 0,
    /** The day it was completed, as [Day.number], with zeros for unknown parts. 0 when the user does not know, null when nobody said. */
    val finished: Int? = null,
)

@Serializable
data class CustomList(val id: String, val name: String, val uids: List<String> = emptyList()) {
    /** Lists are the same when their names are, everywhere: here, in imports and at the services. */
    val key get() = keyOf(name)
    companion object {
        private val gap = Regex("[\\s,]+")
        /** Without commas, which end a name at MyAnimeList. */
        fun keyOf(name: String) = name.lowercase().replace(gap, " ").trim()
    }
}

@Serializable
data class Person(val name: String = "", val picture: String? = null) {
    /** [picture] is a web address, a built-in face or a photo held right here, so that it moves along with the profile. */
    companion object {
        const val FACE = "face:"
        const val PHOTO = "data:image/jpeg;base64,"
        fun photo(jpeg: ByteArray) = PHOTO + kotlin.io.encoding.Base64.encode(jpeg)

        fun allowed(picture: String) = picture.startsWith("https://") || picture.startsWith(FACE) || picture.startsWith(PHOTO) && picture.length < 400_000
    }
}

/** Everything that belongs to the user, apart from how the app looks. Titles are keyed by [Anime.uid]. */
@Serializable
data class Profile(
    val person: Person = Person(),
    val tracked: Map<String, Tracked> = emptyMap(),
    val lists: List<CustomList> = emptyList(),
    /** When titles were removed, so that a sync removes them elsewhere instead of bringing them back. */
    val removed: Map<String, Long> = emptyMap(),
    /** Lists that were deleted or renamed, by [CustomList.key], for the same reason. */
    val removedLists: Map<String, Long> = emptyMap(),
    /** Never to be suggested, and since when. */
    val hidden: Map<String, Long> = emptyMap(),
) {
    fun with(status: WatchStatus): List<String> =
        tracked.entries.filter { it.value.status == status }.sortedByDescending { it.value.updated }.map { it.key }

    /** Joins two devices: the newer change to a title wins, and lists of the same name become one. */
    fun merge(other: Profile): Profile {
        val both = tracked.toMutableMap()
        for ((uid, theirs) in other.tracked) if (both[uid].let { it == null || it.updated < theirs.updated }) both[uid] = theirs
        val joined = lists.toMutableList()
        for (list in other.lists) {
            val i = joined.indexOfFirst { it.id == list.id || it.name.equals(list.name, ignoreCase = true) }
            if (i < 0) joined += list else joined[i] = joined[i].copy(uids = (joined[i].uids + list.uids).distinct())
        }
        return Profile(if (person.name.isBlank()) other.person else person, both, joined, removed - both.keys, removedLists - joined.map { it.key }.toSet(), other.hidden + hidden)
    }
}

/** The profile in memory and on disk. Changes show at once and are written in the background, in order. */
class ProfileStore(private val folder: String, private val scope: CoroutineScope, private val now: () -> Long = ::nowSeconds) {
    private val path = "$folder/profile.json"
    private val writing = Mutex()
    private val lock = Any()

    var value by mutableStateOf(load())
        private set

    /** Set when the last write failed, for instance because the phone is full. */
    var unsaved by mutableStateOf(false)
        private set

    private fun load(): Profile {
        val text = runCatching { readTextOrNull(path) }.getOrNull() ?: return Profile()
        return runCatching { json.decodeFromString<Profile>(text) }.getOrElse {
            // Never write over a library that could not be read: put it aside where it can be rescued.
            runCatching { writeText("$folder/profile-unreadable-${now()}.json", text) }
            Profile()
        }
    }

    fun replace(new: Profile) = update { new }

    /** For changes that come from a service, which keep the times they were made at. */
    fun sync(change: (Profile) -> Profile) = update(change)

    private fun update(change: (Profile) -> Profile) {
        // A sync works in the background while the user may be tapping, and neither may undo the other.
        val same = locked(lock) { val old = value; value = change(old); value == old }
        if (same) return
        scope.launch {
            // Several quick changes need only the last one written, which is what `value` holds by then.
            writing.withLock { unsaved = runCatching { writeText(path, json.encodeToString(value)) }.isFailure }
        }
    }

    private fun track(anime: Anime, change: (Tracked) -> Tracked) = update {
        val old = it.tracked[anime.uid] ?: Tracked(added = now())
        val new = change(old).copy(title = anime.title, updated = now())
        val done = if (new.status == WatchStatus.Completed && old.status != WatchStatus.Completed) new.copy(finished = new.finished ?: localDay(now()).number) else new
        it.copy(tracked = it.tracked + (anime.uid to done), removed = it.removed - anime.uid)
    }

    fun status(anime: Anime, status: WatchStatus) = track(anime) {
        it.copy(status = status, progress = if (status == WatchStatus.Completed) maxOf(anime.episodes, it.progress) else it.progress)
    }

    /** Watching an episode says something about the status too, so that nobody has to set both. */
    fun progress(anime: Anime, episode: Int) = track(anime) {
        val total = anime.episodes.takeIf { n -> n > 0 }
        val at = episode.coerceIn(0, total ?: 9999)
        it.copy(
            progress = at,
            status = when {
                at == it.progress -> it.status
                total != null && at == total -> WatchStatus.Completed
                at == 0 -> if (it.status == WatchStatus.Completed) WatchStatus.Planned else it.status
                else -> WatchStatus.Watching
            },
        )
    }

    /** Gives titles that are only in custom lists a place in the library, because the services keep no title without a status. */
    fun plan(titles: Collection<Anime>) = update { p ->
        val new = titles.filter { it.uid !in p.tracked }.associate { it.uid to Tracked(it.title, WatchStatus.Planned, added = now(), updated = now()) }
        p.copy(tracked = p.tracked + new, removed = p.removed - new.keys)
    }

    fun score(anime: Anime, score: Int?) = track(anime) { it.copy(score = score?.coerceIn(1, 10)) }

    /** Not a change the services have to hear about, so the time of the last one stays. */
    fun finished(uid: String, day: Int) = update { p -> p.tracked[uid]?.let { p.copy(tracked = p.tracked + (uid to it.copy(finished = day))) } ?: p }

    fun remove(uid: String) = update {
        it.copy(tracked = it.tracked - uid, removed = if (uid in it.tracked) it.removed + (uid to now()) else it.removed, lists = it.lists.map { l -> l.copy(uids = l.uids - uid) })
    }

    /** Keeps a title out of the suggestions. */
    fun hide(uid: String) = update { it.copy(hidden = it.hidden + (uid to now())) }
    fun showHidden() = update { it.copy(hidden = emptyMap()) }

    fun person(person: Person) = update { it.copy(person = person) }

    /** Returns the id of the list, which is an existing one when the name is taken. */
    fun createList(name: String): String {
        val clean = name.trim()
        value.lists.firstOrNull { it.name.equals(clean, ignoreCase = true) }?.let { return it.id }
        val id = "${now()}-${value.lists.size}-${clean.hashCode().toUInt()}"
        update { it.copy(lists = it.lists + CustomList(id, clean), removedLists = it.removedLists - CustomList.keyOf(clean)) }
        return id
    }

    /** Returns false when another list has that name already. */
    fun renameList(id: String, name: String): Boolean {
        val key = CustomList.keyOf(name)
        if (value.lists.any { it.id != id && it.key == key }) return false
        update { p ->
            val old = p.lists.firstOrNull { it.id == id } ?: return@update p
            val gone = if (old.key == key) p.removedLists else p.removedLists + (old.key to now())
            p.copy(lists = p.lists.map { if (it.id == id) it.copy(name = name.trim()) else it }, removedLists = gone - key)
        }
        return true
    }
    fun deleteList(id: String) = update { p ->
        val old = p.lists.firstOrNull { it.id == id } ?: return@update p
        p.copy(lists = p.lists - old, removedLists = p.removedLists + (old.key to now()))
    }
    fun flip(id: String, uid: String) = update { p ->
        p.copy(lists = p.lists.map { if (it.id != id) it else it.copy(uids = if (uid in it.uids) it.uids - uid else listOf(uid) + it.uids) })
    }

    private companion object {
        val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; encodeDefaults = true }
    }
}
