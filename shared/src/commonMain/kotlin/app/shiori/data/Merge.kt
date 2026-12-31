package app.shiori.data

import kotlinx.serialization.Serializable

/** The part of [Tracked] that AniList and MyAnimeList keep too. */
@Serializable
data class Mark(val status: WatchStatus, val progress: Int = 0, val score: Int? = null)

val Tracked.mark get() = Mark(status, progress, score)

/**
 * A title as a service has it. [updated] is in seconds, [entry] the service's own name for the line in the list, if it
 * has one. Someone who is watching a title again counts as watching it, with [again] set.
 */
data class Remote(
    val mark: Mark, val updated: Long, val title: String = "", val again: Boolean = false, val entry: Long? = null,
    /** The names of the custom lists it is in there, or the tags at MyAnimeList. Null when the service did not say. */
    val lists: Set<String>? = null,
    /** See [Tracked.finished]. */
    val finished: Int? = null,
)

/** The custom lists at a service: how each [CustomList.key] is spelled there. */
class Lists(
    val names: Map<String, String>,
    /** Whether a list that is missing here does not exist. Tags are only known by the titles that carry them. */
    val complete: Boolean,
    /** Whether lists that Shiori does not have are to be made. */
    val all: Boolean = true,
)

/** One change to send to a service. Whatever is null stays as it is there; a [score] of 0 removes it. */
sealed interface Push {
    val uid: String
    data class Save(
        override val uid: String, val status: WatchStatus?, val again: Boolean, val progress: Int?, val score: Int?, val new: Boolean,
        /** All lists it is in from now on, not only the new ones. */
        val lists: Set<String>? = null,
    ) : Push
    data class Delete(override val uid: String, val entry: Long?) : Push
}

/**
 * Compares three states of the library: this phone, the service, and what both had when they last agreed (the base).
 * Only the third tells who changed something, and whether a missing title was removed or never there.
 */
object Merge {
    /** Takes over what changed at the service. */
    fun pull(profile: Profile, base: Map<String, Mark>, remote: Map<String, Remote>, now: Long): Profile {
        val tracked = profile.tracked.toMutableMap()
        val removed = profile.removed.toMutableMap()
        for (uid in remote.keys + base.keys) {
            val here = tracked[uid]
            val there = remote[uid]
            val agreed = base[uid]
            if (there == null) {
                // Removed over there, unless it has moved on here since.
                if (here != null && here.mark == agreed) { tracked -= uid; removed[uid] = now }
            } else if (here == null) {
                // Removed here, unless it has moved on over there since. Without a base it was never in both.
                val gone = removed[uid]
                if (gone == null || agreed == null || there.mark != agreed && there.updated > gone) {
                    val at = if (there.updated > 0) there.updated else now
                    tracked[uid] = Tracked(there.title, there.mark.status, there.mark.progress, there.mark.score, added = at, updated = at, finished = there.finished)
                    removed -= uid
                }
            } else {
                val mark = if (agreed == null) first(here, there) else both(here, there, agreed)
                val finished = here.finished ?: there.finished
                if (mark != here.mark) {
                    tracked[uid] = here.copy(status = mark.status, progress = mark.progress, score = mark.score, updated = maxOf(here.updated, there.updated), finished = finished)
                } else if (finished != here.finished) tracked[uid] = here.copy(finished = finished)
            }
        }
        return profile.copy(tracked = tracked, removed = removed)
    }

    /** The first meeting: whoever is further along is right, and no score is lost. */
    private fun first(here: Tracked, there: Remote): Mark {
        val a = here.mark
        val b = there.mark
        val theirs = b.progress > a.progress || b.progress == a.progress && there.updated > here.updated
        return if (theirs) b.copy(score = b.score ?: a.score) else a.copy(score = a.score ?: b.score)
    }

    private fun both(here: Tracked, there: Remote, agreed: Mark): Mark {
        val newer = there.updated > here.updated
        fun <T> pick(part: (Mark) -> T): T {
            val (a, b) = part(here.mark) to part(there.mark)
            return when (part(agreed)) { a -> b; b -> a; else -> if (newer) b else a }
        }
        // Status and progress belong together; a score is a matter of its own.
        val (status, progress) = pick { it.status to it.progress }
        return Mark(status, progress, pick { it.score })
    }

    /**
     * What the service still lacks after [pull]. [known] are the titles it has at all, [again] those being watched
     * again according to any service.
     */
    fun push(
        profile: Profile, base: Map<String, Mark>, remote: Map<String, Remote>, known: Set<String>, again: Set<String>,
        /** Leaves the lists alone when null. */
        lists: Lists? = null, baseLists: Map<String, Set<String>> = emptyMap(),
    ): List<Push> = buildList {
        val wanted = if (lists == null) emptyMap() else profile.lists.flatMap { l -> l.uids.map { it to l } }.groupBy({ it.first }, { it.second })
        // What nobody here has heard of, such as other tags at MyAnimeList, stays as it is.
        val ours = profile.lists.map { it.key }.toSet() + baseLists.keys.filter { it in profile.removedLists }
        fun listsOf(uid: String, there: Set<String>?): Set<String>? {
            if (lists == null || there == null) return null
            val want = wanted[uid].orEmpty()
            val keys = want.map { it.key }.toSet()
            val kept = there.filter { CustomList.keyOf(it).let { key -> key in keys || key !in ours } }
            val have = kept.map(CustomList::keyOf).toSet()
            val all = kept.toSet() + want.filter { it.key !in have }.map { lists.names[it.key] ?: it.name }
            return all.takeIf { it != there }
        }
        for ((uid, here) in profile.tracked) {
            if (uid !in known) continue
            val there = remote[uid]
            val moved = listsOf(uid, if (there == null) emptySet() else there.lists)
            val rewatch = uid in again && here.status == WatchStatus.Watching
            if (there == null) {
                add(Push.Save(uid, here.status, rewatch, here.progress.takeIf { it > 0 }, here.score, new = true, lists = moved))
            } else if (there.mark != here.mark || moved != null) {
                add(
                    Push.Save(
                        uid, here.status.takeIf { it != there.mark.status }, rewatch, here.progress.takeIf { it != there.mark.progress },
                        (here.score ?: 0).takeIf { here.score != there.mark.score }, new = false, lists = moved,
                    ),
                )
            }
        }
        for ((uid, there) in remote) if (uid !in profile.tracked && uid in profile.removed && uid in base) add(Push.Delete(uid, there.entry))
    }

    /**
     * Takes over what changed in the custom lists of a service. [base] has the members both sides last agreed on.
     * Sets need no clock: whatever one side added or took out since then simply happens on the other.
     */
    fun pullLists(profile: Profile, base: Map<String, Set<String>>, there: Lists, remote: Map<String, Remote>, known: Set<String>, now: Long): Profile {
        val members = HashMap<String, MutableSet<String>>()
        for ((uid, r) in remote) if (uid in profile.tracked) r.lists?.forEach { members.getOrPut(CustomList.keyOf(it)) { linkedSetOf() } += uid }
        val lists = profile.lists.toMutableList()
        val removed = profile.removedLists.toMutableMap()
        for (key in there.names.keys + members.keys + base.keys) {
            val i = lists.indexOfFirst { it.key == key }
            val theirs = members[key].orEmpty()
            val agreed = base[key]
            if (i < 0) {
                // Deleted here, unless something new was put into it over there since.
                val gone = key in removed && agreed != null && agreed.containsAll(theirs)
                val exists = theirs.isNotEmpty() || there.complete && key in there.names
                if (gone || !exists || !there.all && agreed == null) continue
                val name = there.names[key] ?: key
                lists += CustomList("$now-${lists.size}-${key.hashCode().toUInt()}", name, theirs.toList())
                removed -= key
                continue
            }
            val mine = lists[i]
            // Titles the service does not have, or said nothing about, are no concern of this sync.
            val silent = { uid: String -> remote[uid].let { it != null && it.lists == null } }
            if (there.complete && key !in there.names && agreed != null && mine.uids.filter { it in known }.toSet() == agreed) {
                lists.removeAt(i); removed[key] = now
                continue
            }
            // A list that is gone there but went on here is made again, with everything in it.
            if (there.complete && key !in there.names) continue
            val out = agreed.orEmpty().filter { it !in theirs && !silent(it) }.toSet()
            val new = theirs - agreed.orEmpty() - mine.uids.toSet()
            if (out.isNotEmpty() || new.isNotEmpty()) lists[i] = mine.copy(uids = new.toList() + (mine.uids - out))
        }
        return profile.copy(lists = lists, removedLists = removed)
    }

    /** True when a service suddenly returns so little that something must be wrong with the answer. */
    fun suspicious(base: Map<String, Mark>, remote: Map<String, Remote>): Boolean =
        base.size >= 10 && base.keys.count { it !in remote } > base.size / 2
}
