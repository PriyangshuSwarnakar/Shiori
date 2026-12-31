package app.shiori.data

import kotlin.io.encoding.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** A whole profile in one file: library, lists, settings and fonts, to move to another device. */
@Serializable
class ProfileFile(
    val format: String = "",
    val version: Int = 0,
    val exported: Long = 0,
    val profile: Profile = Profile(),
    val settings: Settings = Settings(),
    val fonts: Map<FontSlot, FontFile> = emptyMap(),
) {
    @Serializable class FontFile(val name: String, val data: String)

    companion object {
        private const val FORMAT = "shiori-profile"
        private const val VERSION = 1
        private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; encodeDefaults = true }

        fun export(profile: Profile, settings: Settings, now: Long = nowSeconds()): ByteArray {
            val fonts = settings.fonts.mapNotNull { (slot, font) ->
                runCatching { slot to FontFile(font.name, Base64.encode(readBytes(font.path))) }.getOrNull()
            }.toMap()
            // Paths mean nothing on another device, so fonts travel as data.
            return json.encodeToString(ProfileFile(FORMAT, VERSION, now, profile.copy(removed = emptyMap(), removedLists = emptyMap()), settings.copy(fonts = emptyMap()), fonts)).encodeToByteArray()
        }

        /** Throws with a message fit for the user when [bytes] is not a profile this version understands. */
        fun read(bytes: ByteArray): ProfileFile {
            val file = runCatching { json.decodeFromString<ProfileFile>(bytes.decodeToString()) }.getOrNull()
            require(file != null && file.format == FORMAT) { "That file isn't a Shiori profile" }
            require(file.version <= VERSION) { "That profile comes from a newer version of Shiori. Update this app first" }
            return file
        }
    }

    /** The file may have been edited, so only what makes sense is taken from it. */
    fun checkedProfile(): Profile = profile.copy(
        person = profile.person.copy(name = profile.person.name.take(40), picture = profile.person.picture?.takeIf(Person::allowed)),
        tracked = profile.tracked.mapValues { (_, t) -> t.copy(progress = t.progress.coerceIn(0, 9999), score = t.score?.takeIf { it in 1..10 }, finished = t.finished?.takeIf { it in 0..22_001_231 }) },
        lists = profile.lists.distinctBy { it.id }.map { it.copy(uids = it.uids.distinct()) },
        removed = emptyMap(), removedLists = emptyMap(),
    )

    /** Takes over look and behaviour. Fonts that cannot be used here are skipped. */
    fun applySettings(store: SettingsStore, checkFont: (String) -> Unit) {
        FontSlot.entries.forEach(store::standardFont)
        store.update {
            // The file may come from an older version.
            SettingsStore.upgrade(settings).copy(
                fonts = emptyMap(), columns = settings.columns.takeIf { it in 2..5 } ?: 0, corners = settings.corners.coerceIn(0, 28), textScale = settings.textScale.coerceIn(0.85f, 1.3f), glass = settings.glass.coerceIn(0f, 1.5f),
            )
        }
        for ((slot, font) in fonts) runCatching { store.useFont(slot, font.name, Base64.decode(font.data), checkFont) }
    }
}
