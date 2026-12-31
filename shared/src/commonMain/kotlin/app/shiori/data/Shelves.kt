package app.shiori.data

/** The shelves Home can have. Their names are saved in the settings: do not change them. */
object Shelves {
    const val WATCHING = "watching"
    const val PICKS = "picks"
    const val SEASON = "season"
    private const val GENRE = "genre:"
    private const val DECADE = "decade:"
    private const val STATUS = "status:"
    private const val LIST = "list:"
    private const val TAG = "tag:"
    private const val FORMAT = "format:"

    fun of(genre: Genre) = GENRE + genre.name
    fun of(status: WatchStatus) = STATUS + status.name
    fun of(list: CustomList) = LIST + list.id
    fun of(tag: Tag) = TAG + tag.name

    private val fixed = linkedMapOf(
        WATCHING to "Continue watching", PICKS to "For you", SEASON to "This season", "upcoming" to "Coming up", "top" to "Top rated", "films" to "Top films",
        "popular" to "Widely listed", "new" to "Newest", FORMAT + "OVA" to "Top OVAs", FORMAT + "ONA" to "Top web series", FORMAT + "SPECIAL" to "Top specials",
    )

    val standard = listOf(WATCHING, PICKS, SEASON, "upcoming", "top", "films") + listOf(Genre.Psychological, Genre.Romance, Genre.SciFi, Genre.SliceOfLife, Genre.Fantasy).map(::of)

    val general get() = fixed.keys.toList()
    val library = (WatchStatus.entries - WatchStatus.Watching).map(::of)
    val genres = Genre.entries.map(::of)
    val decades = (2020 downTo 1960 step 10).map { DECADE + it }

    /** Null when the shelf no longer exists, such as one for a deleted list. */
    fun label(id: String, lists: List<CustomList> = emptyList()): String? = fixed[id] ?: when {
        id.startsWith(GENRE) -> genre(id)?.label
        id.startsWith(DECADE) -> "Best of the ${id.removePrefix(DECADE)}s"
        id.startsWith(STATUS) -> status(id)?.label
        id.startsWith(LIST) -> list(id, lists)?.name
        id.startsWith(TAG) -> id.removePrefix(TAG)
        else -> null
    }

    fun status(id: String) = WatchStatus.entries.firstOrNull { of(it) == id }
    fun list(id: String, lists: List<CustomList>) = lists.firstOrNull { of(it) == id }
    fun genre(id: String) = Genre.entries.firstOrNull { of(it) == id }
    fun decade(id: String) = if (id.startsWith(DECADE)) id.removePrefix(DECADE).toIntOrNull() else null
    fun tag(id: String) = if (id.startsWith(TAG)) id.removePrefix(TAG) else null
    fun format(id: String) = if (id.startsWith(FORMAT)) Format.of(id.removePrefix(FORMAT)) else null
}
