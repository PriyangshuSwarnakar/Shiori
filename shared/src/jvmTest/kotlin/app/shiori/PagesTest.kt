package app.shiori

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import app.shiori.ui.growth
import kotlin.math.abs
import kotlin.test.*

class PagesTest {
    private val size = Size(824f, 1784f)
    private val landing = Rect(Offset(236f, 144f), Size(352f, 528f))

    @Test fun aPageStartsExactlyOnTheTappedPosterAndEndsAsTheWholeScreen() {
        for (card in listOf(Rect(Offset(40f, 1200f), Size(248f, 372f)), Rect(Offset(40f, 300f), Size(112f, 160f)))) {
            val first = growth(0f, card, landing, size)
            fun seen(r: Rect, scale: Float, by: Offset) = Rect(r.left * scale + by.x, r.top * scale + by.y, r.right * scale + by.x, r.bottom * scale + by.y)
            val shown = seen(first.window, first.scale, first.offset)
            for ((a, b) in listOf(shown.left to card.left, shown.top to card.top, shown.right to card.right, shown.bottom to card.bottom)) assertTrue(abs(a - b) < 0.01f, "$shown is not $card")
            val last = growth(1f, card, landing, size)
            assertEquals(Rect(Offset.Zero, size), last.window)
            assertEquals(1f, last.scale)
            assertTrue(last.offset.getDistance() < 0.01f)
        }
    }

    @Test fun nothingJumpsOrTurnsBackOnTheWay() {
        val card = Rect(Offset(500f, 1100f), Size(248f, 372f))
        val steps = (0..100).map { growth(it / 100f, card, landing, size) }
        val poster = steps.map { landing.center * it.scale + it.offset }
        for ((a, b) in steps.zipWithNext()) assertTrue(b.scale >= a.scale && b.window.width >= a.window.width)
        // The poster moves along a straight line in even steps.
        val hops = poster.zipWithNext { a, b -> (b - a) }
        assertTrue(hops.all { (it - hops.first()).getDistance() < 0.05f })
    }
}
