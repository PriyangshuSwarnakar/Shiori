package app.shiori.data

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Reads the numbers of a file made by tools/build_ai.py, which are little-endian. */
internal class Unpacker(val bytes: ByteArray, var at: Int = 0) {
    fun int(): Int = intAt(at).also { at += 4 }
    fun intAt(i: Int) = (bytes[i].toInt() and 255) or (bytes[i + 1].toInt() and 255 shl 8) or (bytes[i + 2].toInt() and 255 shl 16) or (bytes[i + 3].toInt() shl 24)
    fun ints(n: Int) = IntArray(n) { int() }
    fun floats(n: Int) = FloatArray(n) { Float.fromBits(int()) }
    fun skip(n: Int): Int = at.also { at += n }
    fun expect(name: String) { for (c in name) require(bytes[at++].toInt() == c.code) { "Not a $name file" } }
}

/**
 * A small language model (all-MiniLM-L6-v2 or bge-small-en-v1.5) that turns a sentence into 384 numbers, so that sentences meaning
 * the same end up close to each other. It runs on the phone alone. The weights stay in [bytes], one byte each, with one scale a row.
 */
class Reader(bytes: ByteArray, at: Int = 0) {
    private class Grid(val at: Int, val rows: Int, val columns: Int, val scale: FloatArray)
    private class Dense(val weight: Grid, val bias: FloatArray)
    private class Norm(val weight: FloatArray, val bias: FloatArray)
    private class Layer(val query: Dense, val key: Dense, val value: Dense, val out: Dense, val outNorm: Norm, val wide: Dense, val narrow: Dense, val norm: Norm)

    private val file = Unpacker(bytes, at)
    private val data = bytes
    private val vocabulary = HashMap<String, Int>(64_000)
    private val words: Grid
    private val places: Grid
    private val start: Norm
    private val layers: List<Layer>
    /** Whether the first token speaks for the whole sentence, or the mean of all. */
    private val first: Boolean
    /** What the model wants to hear before a question. */
    private val prefix: String

    init {
        file.expect("SHIREAD2")
        val depth = file.int()
        first = file.int() == 1
        val said = file.int()
        val saidAt = file.skip(said)
        prefix = bytes.decodeToString(saidAt, saidAt + said)
        val length = file.int()
        val from = file.skip(length)
        bytes.decodeToString(from, from + length).split('\n').forEachIndexed { i, word -> vocabulary[word] = i }
        words = grid(); places = grid(); start = norm()
        layers = List(depth) { Layer(dense(), dense(), dense(), dense(), norm(), dense(), dense(), norm()) }
    }

    private fun grid(): Grid { val r = file.int(); val c = file.int(); val scale = file.floats(r); return Grid(file.skip(r * c), r, c, scale) }
    private fun dense() = grid().let { Dense(it, file.floats(it.rows)) }
    private fun norm() = Norm(file.floats(SIZE), file.floats(SIZE))

    /** Splits text the way the model learned it: known words, or else the longest known pieces of them. */
    internal fun tokens(text: String): IntArray {
        val out = arrayListOf(START)
        val word = StringBuilder()
        fun finish() {
            if (word.isEmpty()) return
            val pieces = ArrayList<Int>()
            var from = 0
            while (from < word.length) {
                var to = word.length
                var id: Int? = null
                while (to > from) {
                    id = vocabulary[(if (from > 0) "##" else "") + word.substring(from, to)]
                    if (id != null) break
                    to--
                }
                if (id == null) { pieces.clear(); pieces += UNKNOWN; break }
                pieces += id
                from = to
            }
            out += pieces
            word.clear()
        }
        for (c in foldAccents(text.lowercase())) when {
            c.isWhitespace() -> finish()
            // Beyond ASCII, signs such as emoji count as letters.
            c.isLetterOrDigit() && c.code !in 0x3400..0x9FFF || c.code > 127 && !c.category.code.startsWith("P") && c.code !in 0x3400..0x9FFF -> word.append(c)
            else -> { finish(); word.append(c); finish() }
        }
        finish()
        return (out.take(LONGEST - 1) + END).toIntArray()
    }

    suspend fun read(text: String): FloatArray = withContext(Dispatchers.Default) {
        val ids = tokens(prefix + text)
        val n = ids.size
        var x = Array(n) { t ->
            FloatArray(SIZE) { i -> data[words.at + ids[t] * SIZE + i] * words.scale[ids[t]] + data[places.at + t * SIZE + i] * places.scale[t] }.also { apply(start, it) }
        }
        for (layer in layers) {
            val q = each(n) { apply(layer.query, x[it]) }
            val k = each(n) { apply(layer.key, x[it]) }
            val v = each(n) { apply(layer.value, x[it]) }
            x = each(n) { t ->
                val seen = FloatArray(SIZE)
                val weights = FloatArray(n)
                for (head in 0 until SIZE step HEAD) {
                    var most = Float.NEGATIVE_INFINITY
                    for (o in 0 until n) {
                        var sum = 0f
                        for (i in head until head + HEAD) sum += q[t][i] * k[o][i]
                        weights[o] = sum / ROOT
                        if (weights[o] > most) most = weights[o]
                    }
                    var all = 0f
                    for (o in 0 until n) { weights[o] = exp(weights[o] - most); all += weights[o] }
                    for (o in 0 until n) { val w = weights[o] / all; for (i in head until head + HEAD) seen[i] += w * v[o][i] }
                }
                val a = apply(layer.out, seen)
                for (i in 0 until SIZE) a[i] += x[t][i]
                apply(layer.outNorm, a)
                val wide = apply(layer.wide, a)
                for (i in wide.indices) wide[i] = gelu(wide[i])
                val b = apply(layer.narrow, wide)
                for (i in 0 until SIZE) b[i] += a[i]
                apply(layer.norm, b)
                b
            }
        }
        val mean = FloatArray(SIZE)
        for (row in if (first) x.take(1) else x.asList()) for (i in 0 until SIZE) mean[i] += row[i]
        val length = sqrt(mean.sumOf { (it * it).toDouble() }).toFloat()
        FloatArray(SIZE) { mean[it] / length }
    }

    /** Spreads the words of the sentence over the processor's cores. */
    private suspend fun each(n: Int, work: (Int) -> FloatArray): Array<FloatArray> {
        val out = arrayOfNulls<FloatArray>(n)
        coroutineScope { val parts = min(4, n); repeat(parts) { p -> launch { for (i in p until n step parts) out[i] = work(i) } } }
        @Suppress("UNCHECKED_CAST")
        return out as Array<FloatArray>
    }

    private fun apply(dense: Dense, x: FloatArray): FloatArray {
        val w = dense.weight
        val out = FloatArray(w.rows)
        for (r in 0 until w.rows) out[r] = dot(data, w.at + r * w.columns, x) * w.scale[r] + dense.bias[r]
        return out
    }

    private fun apply(norm: Norm, x: FloatArray) {
        var mean = 0f
        for (v in x) mean += v
        mean /= SIZE
        var spread = 0f
        for (v in x) spread += (v - mean) * (v - mean)
        val by = 1 / sqrt(spread / SIZE + 1e-12f)
        for (i in x.indices) x[i] = (x[i] - mean) * by * norm.weight[i] + norm.bias[i]
    }

    private fun gelu(x: Float): Float {
        val z = abs(x) / sqrt(2f)
        val t = 1 / (1 + 0.3275911f * z)
        val erf = 1 - (((((1.061405429f * t - 1.453152027f) * t) + 1.421413741f) * t - 0.284496736f) * t + 0.254829592f) * t * exp(-z * z)
        return x * 0.5f * (1 + if (x < 0) -erf else erf)
    }

    companion object {
        const val SIZE = 384
        private const val HEAD = 32
        private val ROOT = sqrt(32f)
        private const val LONGEST = 64
        private const val UNKNOWN = 100
        private const val START = 101
        private const val END = 102
    }
}

/** The heart of it all, so it goes four at a time. */
internal fun dot(a: ByteArray, from: Int, b: FloatArray): Float {
    var s0 = 0f; var s1 = 0f; var s2 = 0f; var s3 = 0f
    var i = 0
    while (i < b.size) {
        s0 += a[from + i] * b[i]; s1 += a[from + i + 1] * b[i + 1]; s2 += a[from + i + 2] * b[i + 2]; s3 += a[from + i + 3] * b[i + 3]
        i += 4
    }
    return s0 + s1 + s2 + s3
}
