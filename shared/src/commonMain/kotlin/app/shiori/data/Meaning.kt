package app.shiori.data

/**
 * What every title is about, worked out beforehand by tools/build_ai.py: the meaning of its description as the [Reader]
 * sees it, its feel by genres and tags, and which words describe it. Titles are known here by their place in [ids].
 */
class Meaning(private val bytes: ByteArray, at: Int = 0) {
    val ids: IntArray
    /** 0 when the pack has no language model. */
    private val textSize: Int
    private val feelSize: Int
    private val textAt: Int
    private val feelAt: Int
    private val hashes: IntArray
    private val ends: IntArray
    private val wordsAt: Int
    private val wordScale: Float
    private val places = HashMap<Int, Int>()

    init {
        val file = Unpacker(bytes, at)
        file.expect("SHIMEAN2")
        val n = file.int(); textSize = file.int(); feelSize = file.int(); val terms = file.int(); wordScale = Float.fromBits(file.int())
        ids = file.ints(n)
        hashes = file.ints(terms)
        ends = file.ints(terms)
        textAt = file.skip(n * textSize)
        feelAt = file.skip(n * feelSize)
        wordsAt = file.at
        ids.forEachIndexed { i, id -> places[id] = i }
    }

    val size get() = ids.size
    val hasText get() = textSize > 0
    fun place(id: Long): Int? = places[id.toInt()]

    /** Closeness of every title to [query], from -1 to 1. */
    fun byText(query: FloatArray) = FloatArray(size) { dot(bytes, textAt + it * textSize, query) / 127f }
    fun byFeel(query: FloatArray) = FloatArray(size) { dot(bytes, feelAt + it * feelSize, query) / 127f }
    fun text(place: Int) = FloatArray(textSize) { bytes[textAt + place * textSize + it] / 127f }
    fun feel(place: Int) = FloatArray(feelSize) { bytes[feelAt + place * feelSize + it] / 127f }

    /** Adds up how much each title has to do with the [words]. Rare words count for more, which is in the file already. */
    fun byWords(words: Map<String, Float>): FloatArray {
        val out = FloatArray(size)
        for ((word, weight) in words) {
            val term = hashes.asList().binarySearch(hashOf(word))
            if (term < 0) continue
            var at = wordsAt + if (term == 0) 0 else ends[term - 1]
            val end = wordsAt + ends[term]
            var place = 0
            while (at < end) {
                // Each step is a distance in sevens of bits, followed by the strength.
                var shift = 0
                do { val b = bytes[at++].toInt(); place += (b and 127) shl shift; shift += 7 } while (b < 0)
                out[place] += (bytes[at++].toInt() and 255) * wordScale * weight
            }
        }
        return out
    }

    companion object {
        /** FNV-1a. Kept in step with build_ai.py, like the rest of this. */
        internal fun hashOf(word: String): Int {
            var h = 0x811C9DC5.toInt()
            for (b in word.encodeToByteArray()) h = (h xor (b.toInt() and 255)) * 16777619
            return h
        }

        private val plain = ("a an the and or of to in on at by for with from is are was were be been being it its this that these those who whom whose " +
            "which what when where how he she his her him they them their i you your we our as but not no so if than then there into about after before " +
            "while during all any each some such only own same very can will just do does did has have had having anime show series movie something " +
            "someone one two up down out over under again more most other also").split(' ').toSet()
        private val endings = listOf(
            "iness" to "y", "ational" to "ate", "ations" to "ate", "ation" to "ate", "fulness" to "ful", "ies" to "y", "ied" to "y", "ing" to "",
            "edly" to "", "ed" to "", "ers" to "er", "es" to "", "s" to "",
        )

        /** Cuts words down to a common root, roughly. It need not be right, only the same on both sides. */
        internal fun root(word: String): String {
            var w = word
            for ((end, instead) in endings) if (w.endsWith(end) && w.length - end.length >= 3 && !w.endsWith("ss")) {
                w = w.dropLast(end.length) + instead
                if ((end == "ing" || end == "ed") && w.length > 3 && w[w.length - 1] == w[w.length - 2] && w.last() !in "ls") w = w.dropLast(1)
                break
            }
            return if (w.length > 4 && w.endsWith("e")) w.dropLast(1) else w
        }

        private val words = Regex("[a-z0-9]+")
        fun roots(text: String): List<String> = words.findAll(foldAccents(text.lowercase()).replace("'s", "").replace("’s", ""))
            .map { it.value }.filter { it.length > 1 && it !in plain }.map(::root).toList()
    }
}
