package app.shiori.data

/** Bit positions match GENRES in tools/build_catalogue.py, so only ever append. */
enum class Genre(val label: String) {
    Action("Action"), Adventure("Adventure"), Comedy("Comedy"), Drama("Drama"), Fantasy("Fantasy"),
    Romance("Romance"), SciFi("Sci-Fi"), SliceOfLife("Slice of Life"), Mystery("Mystery"),
    Horror("Horror"), Psychological("Psychological"), Thriller("Thriller"),
    Supernatural("Supernatural"), Sports("Sports"), Music("Music"), Mecha("Mecha"),
    MagicalGirl("Magical Girl"), Historical("Historical"), Isekai("Isekai"), Military("Military"),
    MartialArts("Martial Arts"), School("School");

    val mask: Long get() = 1L shl ordinal

    companion object {
        fun fromMask(mask: Long) = entries.filter { mask and it.mask != 0L }
    }
}

enum class Format(val label: String) {
    TV("TV"), MOVIE("Movie"), OVA("OVA"), ONA("Web"), SPECIAL("Special"), UNKNOWN("Unknown");

    companion object {
        fun of(name: String) = entries.firstOrNull { it.name == name } ?: UNKNOWN
    }
}

/** A quarter of a year, stored as `year * 4 + quarter` so that seasons sort and compare as numbers. */
data class Season(val index: Int) : Comparable<Season> {
    val label: String get() = "${NAMES[index % 4]} ${index / 4}"
    override fun compareTo(other: Season) = index.compareTo(other.index)

    companion object {
        private val NAMES = listOf("Winter", "Spring", "Summer", "Fall")
        fun of(year: Int, month: Int) = Season(year * 4 + (month - 1) / 3)
    }
}

/** What a poster card needs. */
data class Anime(
    val id: Long,
    /** Survives catalogue rebuilds, e.g. "mal:9253". Row ids do not. */
    val uid: String,
    val title: String,
    val format: Format,
    val episodes: Int,
    val year: Int?,
    val score: Double?,
    val picture: String?,
    val genres: List<Genre>,
    /** Shared by every season, film and spin-off of one series: the row id of the entry that stands for it. */
    val series: Long,
    val seriesSize: Int,
    val season: Season? = null,
    val rawStatus: String = "UNKNOWN",
    /** In search results, the other name that matched, when the main title did not. */
    val matchedName: String? = null,
)

data class AnimeDetails(
    val anime: Anime,
    val rawStatus: String,
    val season: Season?,
    val minutes: Int?,
    val studios: List<String>,
    val tags: List<Tag>,
    val synonyms: List<String>,
    /** The whole series including this entry, or empty when it stands alone. */
    val series: List<Entry>,
    /** Connected titles that belong to other series. */
    val related: List<Anime>,
    val links: List<ServiceLink>,
    val kitsuId: Long?,
    val anilistId: Long?,
)

/** One member of a series. */
data class Entry(
    val anime: Anime,
    val rawStatus: String,
    val season: Season?,
    val minutes: Int?,
    val anilistId: Long?,
    /** Known to MyAnimeList or AniList. */
    val listed: Boolean,
)

/** [theme] marks the few dozen tags worth showing without being searched for. */
data class Tag(val id: Long, val name: String, val theme: Boolean = true, val uses: Int = 0)
data class ServiceLink(val service: String, val url: String)

/**
 * The dataset is a snapshot, so a stored "upcoming" may have aired since. Seasons are trusted over
 * the stored status, and nothing is claimed that the two cannot support.
 */
fun airingLabel(rawStatus: String, season: Season?, now: Season): String = when {
    rawStatus == "FINISHED" -> "Finished"
    // These two only come from AniList, which is current.
    rawStatus == "RELEASING" -> "Airing"
    rawStatus == "NOT_YET_RELEASED" -> "Upcoming"
    rawStatus == "CANCELLED" -> "Cancelled"
    rawStatus == "HIATUS" -> "On hiatus"
    season == null -> when (rawStatus) {
        "ONGOING" -> "Airing"
        "UPCOMING" -> "Announced"
        else -> "Unknown"
    }
    season > now -> "Upcoming"
    season == now -> "This season"
    else -> "Since ${season.label}"
}

/** The one thing worth pointing out on a poster. */
fun Anime.highlight(now: Season): String? = when {
    season != null && season > now -> "Upcoming"
    season == null && rawStatus == "UPCOMING" -> "Announced"
    season == now -> "This season"
    score != null && score >= 8.5 -> "Top rated"
    else -> null
}

enum class Sort(val label: String) {
    Rating("Top rated"), Popularity("Widely listed"), Newest("Newest"), Title("A to Z")
}

enum class Airing(val label: String) { Now("This season"), Upcoming("Upcoming"), Aired("Already out") }

data class Filter(
    val genres: Set<Genre> = emptySet(),
    /** An entry has to carry every one of these itself, on top of every genre. */
    val tags: Set<Tag> = emptySet(),
    val formats: Set<Format> = emptySet(),
    val airing: Airing? = null,
    val decade: Int? = null,
    val minScore: Int? = null,
    /** Only series with several parts. */
    val seriesOnly: Boolean = false,
    val sort: Sort = Sort.Rating,
) {
    /** Choices beyond the sort order, for the badge on the filter button. */
    val activeCount: Int
        get() = genres.size + formats.size + tags.size + listOfNotNull(airing, decade, minScore).size
}
