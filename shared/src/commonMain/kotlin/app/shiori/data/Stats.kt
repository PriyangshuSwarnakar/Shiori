package app.shiori.data

/** One bar: what it stands for, how much, and what the user thinks of it on average. */
data class Share(val label: String, val titles: Int, val minutes: Int, val score: Double? = null)

class Stats(
    val titles: Int, val episodes: Int, val minutes: Int, val score: Double?,
    val genres: List<Share>, val studios: List<Share>, val formats: List<Share>,
    /** How many titles got 1, 2, … 10. */
    val scores: List<Int>,
    /** Finished titles per month of the year asked for, or per year. Every step has a bar, also those without any. */
    val finished: List<Pair<String, Int>>,
    val best: List<String>,
    /** The title that took the most time, and how many minutes. */
    val longest: Pair<String, Int>?,
    /** Finished, but nobody knows when, so in no year at all. */
    val undated: Int,
) {
    /** What the catalogue adds to a tracked title. */
    class Known(val anime: Anime, val minutes: Int, val studios: List<String> = emptyList())

    companion object {
        /** The years something was finished in, newest first. */
        fun years(profile: Profile): List<Int> = profile.tracked.values.mapNotNull { it.year }.distinct().sortedDescending()

        private val Tracked.year get() = finished?.takeIf { status == WatchStatus.Completed && it / 10_000 in 1960..2200 }?.let { it / 10_000 }

        /** Over everything ever watched, or over what was finished in [year]. */
        fun of(profile: Profile, known: Map<String, Known>, year: Int? = null): Stats {
            val all = profile.tracked.filterValues { if (year == null) it.progress > 0 || it.status == WatchStatus.Completed else it.year == year }
            fun minutes(uid: String) = all.getValue(uid).progress * (known[uid]?.minutes ?: 0)
            fun mean(uids: Collection<String>) = uids.mapNotNull { all.getValue(it).score }.takeIf { it.isNotEmpty() }?.average()
            fun shares(labels: (Known) -> List<String>) = all.keys.flatMap { uid -> known[uid]?.let(labels).orEmpty().map { it to uid } }.groupBy({ it.first }, { it.second })
                .map { (label, uids) -> Share(label, uids.size, uids.sumOf(::minutes), mean(uids)) }.sortedWith(compareByDescending<Share> { it.minutes }.thenByDescending { it.titles }.thenBy { it.label })
            val years = all.values.mapNotNull { it.year }
            return Stats(
                titles = all.size, episodes = all.values.sumOf { it.progress }, minutes = all.keys.sumOf(::minutes), score = mean(all.keys),
                genres = shares { k -> k.anime.genres.map { it.label } }, studios = shares { it.studios }, formats = shares { listOf(it.anime.format.label) },
                scores = (1..10).map { n -> all.values.count { it.score == n } },
                finished = when {
                    year != null -> Day.MONTHS.mapIndexed { i, name -> name to all.values.count { it.finished!! / 100 % 100 == i + 1 } }
                    years.isEmpty() -> emptyList()
                    // One mistyped date should not squeeze everything else together.
                    else -> (maxOf(years.min(), years.max() - 11)..years.max()).map { y -> "$y" to years.count { it == y } }
                },
                best = all.entries.filter { it.value.score != null }.sortedWith(compareByDescending<Map.Entry<String, Tracked>> { it.value.score }.thenByDescending { it.value.updated }).map { it.key }.take(12),
                longest = all.keys.filter { it in known }.maxByOrNull(::minutes)?.let { it to minutes(it) }?.takeIf { it.second > 0 },
                undated = profile.tracked.values.count { it.status == WatchStatus.Completed && it.year == null },
            )
        }
    }
}
