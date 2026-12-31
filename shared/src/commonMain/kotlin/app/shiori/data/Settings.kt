package app.shiori.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

enum class Accent(val label: String) {
    Lantern("Lantern"), Sakura("Sakura"), Matcha("Matcha"), Sky("Sky"), Wisteria("Wisteria"), Moon("Moon"), Wallpaper("Wallpaper")
}
enum class MotionLevel(val label: String) { Fluid("Fluid"), Calm("Calm"), Off("Off") }
enum class PosterSize(val label: String, val grid: Int, val shelf: Int) {
    Small("Small", 84, 108), Medium("Medium", 96, 128), Large("Large", 148, 160)
}
enum class GridGap(val label: String, val size: Int) { Tight("Tight", 6), Normal("Normal", 12), Airy("Airy", 20) }
enum class Captions(val label: String) { On("On the poster"), Below("Below it"), None("None") }
/** What the large pictures at the top of Home show. */
enum class Banner(val label: String) { Season("This season"), ForYou("For you"), Top("Top rated"), Watching("Watching"), Off("Off") }
enum class FontSlot(val label: String, val standard: String) {
    Text("Text", "Cabin"), Bold("Headings", "Poppins"), Reading("Synopsis and years", "Rokkitt")
}

@Serializable
data class CustomFont(val name: String, val path: String)

@Serializable
data class Settings(
    val accent: Accent = Accent.Lantern,
    val black: Boolean = true,
    val textScale: Float = 1f,
    val posters: PosterSize = PosterSize.Medium,
    val glass: Float = 1f,
    val motion: MotionLevel = MotionLevel.Fluid,
    val fullRefreshRate: Boolean = true,
    val showFrameRate: Boolean = false,
    val stacked: Boolean = true,
    val englishTitles: Boolean = true,
    /** From before 0.6. Only read to work out [home]. */
    val hiddenShelves: Set<String> = emptySet(),
    /** The shelves of Home from top to bottom, see [Shelves]. */
    val home: List<String> = Shelves.standard,
    val banner: Banner = Banner.Season,
    /** How many posters stand side by side on a phone held upright, or 0 to go by [posters]. */
    val columns: Int = 0,
    val gap: GridGap = GridGap.Normal,
    val corners: Int = 16,
    val captions: Captions = Captions.On,
    val badges: Boolean = true,
    /** Lines with more about each title in place of the grid. */
    val asRows: Boolean = false,
    /** Notifications when episodes come out. */
    val reminders: Boolean = false,
    val fonts: Map<FontSlot, CustomFont> = emptyMap(),
    /** Which defaults these were saved under. Files from before 0.3 lack it. */
    val since: Int = 0,
)

/** The user's choices, saved as soon as they change. */
class SettingsStore(private val folder: String) {
    private val path = "$folder/settings.json"

    var value by mutableStateOf(
        // An unreadable file should cost the choices, not the app.
        runCatching { readTextOrNull(path)?.let { json.decodeFromString<Settings>(it) } }.getOrNull() ?.let(::upgrade) ?: Settings(since = SINCE),
    )
        private set

    fun update(change: (Settings) -> Settings) {
        value = change(value).copy(since = SINCE)
        runCatching { writeText(path, json.encodeToString(value)) }
    }

    /** [check] throws when the file is not a usable font; nothing changes then. */
    fun useFont(slot: FontSlot, name: String, bytes: ByteArray, check: (String) -> Unit) {
        val file = "$folder/fonts/${slot.name}-${nowSeconds()}.ttf"
        writeBytes(file, bytes)
        try { check(file) } catch (e: Exception) { deleteFile(file); throw e }
        val old = value.fonts[slot]
        update { it.copy(fonts = it.fonts + (slot to CustomFont(name, file))) }
        if (old != null && old.path != file) deleteFile(old.path)
    }

    fun standardFont(slot: FontSlot) {
        val old = value.fonts[slot] ?: return
        update { it.copy(fonts = it.fonts - slot) }
        deleteFile(old.path)
    }

    companion object {
        private const val SINCE = 4

        /** 0.3 moved to a black background, so carry over everybody who never chose otherwise. */
        internal fun upgrade(old: Settings) = (if (old.since < 3) old.copy(black = true) else old)
            .let { s -> if (s.since < 4) s.copy(home = Shelves.standard.filter { Shelves.label(it) !in s.hiddenShelves }, hiddenShelves = emptySet(), since = SINCE) else s }
            .let { s -> s.copy(fonts = s.fonts.filterValues { font -> runCatching { readBytes(font.path).isNotEmpty() }.getOrDefault(false) }) }

        private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; encodeDefaults = true }
    }
}
