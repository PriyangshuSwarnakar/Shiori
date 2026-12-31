package app.shiori.data

enum class Part(val label: String, val hint: String) {
    Main("Main story", "Watch these in order"),
    Side("Side stories & specials", "Extra episodes set around the main story"),
    SpinOff("Spin-offs", "Same world, different focus"),
    Alternate("Alternate versions", "Remakes and other tellings of the same story"),
    Recap("Recaps & compilations", "Retell what you have already seen"),
    Extra("Shorts & promos", "Skippable"),
}

/** A series sorted into what to watch and in which order. */
class WatchGuide(
    /** By release date within each part. Parts without entries are left out. */
    val parts: Map<Part, List<Entry>>,
    /** The main story in the order events happen. */
    val story: List<Entry>,
    /** Whether AniList's relations were available, or names and formats had to do. */
    val exact: Boolean,
) {
    val main: List<Entry> get() = parts[Part.Main].orEmpty()
    val ordersDiffer: Boolean get() = story != main

    /** Watching time of the main story. */
    val mainMinutes: Int get() = main.sumOf { it.anime.episodes.coerceAtLeast(1) * (it.minutes ?: 0) }
}

private val RECAP = Regex("recap|compilation|soushuuhen|sōshūhen|digest", RegexOption.IGNORE_CASE)
private val PROMO = Regex("\\bpv\\b|\\bcms?\\b|promo|teaser|mini anime|\\bop\\b|\\bed\\b|music video", RegexOption.IGNORE_CASE)

/** [first] is the row id of the entry that stands for the series. */
fun watchGuide(all: List<Entry>, media: Map<Long, Media>, first: Long, complete: Boolean = true): WatchGuide {
    // What neither MyAnimeList nor AniList knows is nearly always an advert or a second record of something here.
    val entries = all.filter { it.listed }.ifEmpty { all }
    val byAniList = entries.filter { it.anilistId != null }.associateBy { it.anilistId!! }
    val part = mutableMapOf<Entry, Part>()

    fun release(e: Entry): Int = media[e.anilistId]?.released
        ?: e.season?.let { it.index / 4 * 10_000 + (it.index % 4 * 3 + 1) * 100 }
        ?: e.anime.year?.let { it * 10_000 } ?: Int.MAX_VALUE
    val byRelease = compareBy<Entry>({ release(it) }, { it.anime.id })

    // Everything one step away from an entry, read from both ends of each relation.
    class Step(val to: Entry, val type: String)
    val steps = mutableMapOf<Entry, MutableList<Step>>()
    for (e in entries) for (link in media[e.anilistId]?.links.orEmpty()) {
        val other = byAniList[link.to] ?: continue
        steps.getOrPut(e) { mutableListOf() } += Step(other, link.type)
        val back = when (link.type) {
            "SEQUEL" -> "PREQUEL"
            "PREQUEL" -> "SEQUEL"
            else -> null // the far end says for itself what this entry is to it
        }
        if (back != null) steps.getOrPut(other) { mutableListOf() } += Step(e, back)
    }

    // The main story is whatever the first entry reaches through sequels and prequels; the rest are
    // placed by how they hang off something already placed, sequels keeping the part they continue.
    fun spread(from: Entry, into: Part) {
        val queue = ArrayDeque(listOf(from))
        part[from] = into
        while (queue.isNotEmpty()) {
            for (s in steps[queue.removeFirst()].orEmpty()) {
                if ((s.type == "SEQUEL" || s.type == "PREQUEL") && s.to !in part) {
                    part[s.to] = if (isRecap(s.to)) Part.Recap else into
                    queue += s.to
                }
            }
        }
    }
    val known = media.isNotEmpty() && entries.any { steps[it] != null }
    if (known) {
        entries.firstOrNull { it.anime.id == first }?.let { spread(it, Part.Main) }
        do {
            // Closest kinship first, and loose relations only once nothing better is left.
            val next = part.keys.toList().flatMap { from -> steps[from].orEmpty().filter { it.to !in part }.map { from to it } }
                .minWithOrNull(compareBy({ (_, s) -> s.type == "OTHER" || s.type == "CHARACTER" }, { (from, s) -> partOf(s.type, part.getValue(from), s.to) }))
                ?.let { (from, s) -> s.to to partOf(s.type, part.getValue(from), s.to) }
            if (next != null) spread(next.first, next.second)
        } while (next != null)
    }
    for (e in entries) if (e !in part) part[e] = guess(e, known)

    val parts = Part.entries.associateWith { p -> entries.filter { part[it] == p }.sortedWith(byRelease) }.filterValues { it.isNotEmpty() }
    val main = parts[Part.Main].orEmpty()
    return WatchGuide(parts, storyOrder(main) { e -> steps[e].orEmpty().filter { it.type == "PREQUEL" }.map { it.to } }, known && complete)
}

private fun partOf(relation: String, from: Part, to: Entry): Part {
    val part = when (relation) {
        "PARENT" -> Part.Main
        "SIDE_STORY" -> Part.Side
        "SPIN_OFF" -> Part.SpinOff
        "ALTERNATIVE" -> Part.Alternate
        "SUMMARY", "COMPILATION", "CONTAINS" -> Part.Recap
        // Loosely related: full-length works stand on their own, the rest is promotion.
        else -> if ((to.minutes ?: 0) >= 20 && !PROMO.containsMatchIn(to.anime.title)) Part.SpinOff else Part.Extra
    }
    // The parent of a spin-off's special is that spin-off, not the main story.
    return if (part == Part.Main && from != Part.Main) from else part
}

private fun isRecap(e: Entry) = RECAP.containsMatchIn(e.anime.title)

private fun guess(e: Entry, relationsKnown: Boolean): Part = when {
    isRecap(e) -> Part.Recap
    PROMO.containsMatchIn(e.anime.title) || (e.minutes ?: 24) < 5 -> Part.Extra
    relationsKnown -> Part.Side
    e.anime.format == Format.SPECIAL || e.anime.format == Format.OVA -> Part.Side
    else -> Part.Main
}

/** Every prequel before what follows it, otherwise by release. */
private fun storyOrder(main: List<Entry>, prequels: (Entry) -> List<Entry>): List<Entry> {
    val left = main.toMutableList()
    return buildList {
        while (left.isNotEmpty()) {
            // Contradictory relations would leave nothing free, so fall back to the oldest.
            val next = left.firstOrNull { e -> prequels(e).none { it in left && it != e } } ?: left.first()
            left -= next
            add(next)
        }
    }
}
