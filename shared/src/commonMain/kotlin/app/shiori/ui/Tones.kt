package app.shiori.ui

import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import coil3.Image
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.size.Precision
import coil3.size.Scale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Android's graphics memory cannot be read back, so ask for a picture in ordinary memory. */
expect fun ImageRequest.Builder.readable(): ImageRequest.Builder
expect fun Image.asBitmap(): ImageBitmap
expect fun bitmapOf(pixels: IntArray, width: Int, height: Int): ImageBitmap

/** What a poster looks like from far away: a dark shade of its lower part, and a soft blur of the whole. */
class Tone(val shade: Color, val blur: ImageBitmap)

// The most recent posters. Worked out from a thumbnail once, rather than blurred by the phone on every frame.
private val tones = LinkedHashMap<String, Tone>()
private const val KEPT = 400

/** Null until the poster has arrived, or for good when there is none. */
@Composable
fun rememberTone(picture: String?): Tone? {
    val context = LocalPlatformContext.current
    return produceState(picture?.let { tones[it] }, picture) {
        if (picture == null || tones[picture]?.also { value = it } != null) return@produceState
        val request = ImageRequest.Builder(context).data(picture).size(32, 48).scale(Scale.FILL).precision(Precision.EXACT).readable().build()
        val image = (SingletonImageLoader.get(context).execute(request) as? SuccessResult)?.image ?: return@produceState
        val tone = withContext(Dispatchers.Default) { toneOf(image.asBitmap()) }
        if (tones.size >= KEPT) tones.remove(tones.keys.first())
        tones[picture] = tone
        value = tone
    }.value
}

internal fun toneOf(image: ImageBitmap): Tone {
    val w = image.width
    val h = image.height
    val pixels = IntArray(w * h).also { image.readPixels(it) }
    return Tone(shadeOf(pixels, w, h), bitmapOf(softened(pixels, w, h), w, h))
}

/** The average of the lower part, leaning towards its colourful pixels, made dark enough for white text. */
internal fun shadeOf(pixels: IntArray, w: Int, h: Int): Color {
    var r = 0f; var g = 0f; var b = 0f; var all = 0f
    for (i in w * (h * 3 / 5) until w * h) {
        val p = pixels[i]
        val pr = (p shr 16 and 255) / 255f; val pg = (p shr 8 and 255) / 255f; val pb = (p and 255) / 255f
        val weight = 0.15f + maxOf(pr, pg, pb) - minOf(pr, pg, pb)
        r += pr * weight; g += pg * weight; b += pb * weight; all += weight
    }
    r /= all; g /= all; b /= all
    val top = maxOf(r, g, b)
    if (top < 0.01f) return Color(0xFF0C0C0E)
    // Averages turn out greyer than a picture feels, so push the channels apart a little.
    fun tint(c: Float) = ((top - (top - c) * 1.35f).coerceAtLeast(0f) / top * minOf(top, 0.3f)).coerceIn(0f, 1f)
    return Color(tint(r), tint(g), tint(b))
}

/** Three passes of a box blur, which together look like a smooth one. */
private fun softened(source: IntArray, w: Int, h: Int, radius: Int = 3): IntArray {
    var from = source
    fun pass(across: Boolean) {
        val out = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var r = 0; var g = 0; var b = 0
            for (d in -radius..radius) {
                val p = from[(if (across) y else (y + d).coerceIn(0, h - 1)) * w + if (across) (x + d).coerceIn(0, w - 1) else x]
                r += p shr 16 and 255; g += p shr 8 and 255; b += p and 255
            }
            val n = radius * 2 + 1
            out[y * w + x] = (255 shl 24) or (r / n shl 16) or (g / n shl 8) or b / n
        }
        from = out
    }
    repeat(3) { pass(true); pass(false) }
    return from
}
