package app.shiori.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** A panel from the bottom. It is a window of its own to the phone, which has to be asked for the fast screen again. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) =
    ModalBottomSheet(onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        FullRefreshRate(LocalSettings.current.fullRefreshRate)
        if (LocalSettings.current.showFrameRate) FrameMeter(Modifier.padding(start = 24.dp, bottom = 8.dp))
        content()
    }

/** What a stretch of frames was like: frames per second, and how many of them came at least one frame late. */
internal fun paceOf(times: List<Long>): Pair<Int, Int>? {
    if (times.size < 3) return null
    val gaps = times.zipWithNext { a, b -> b - a }
    val usual = gaps.sorted()[gaps.size / 2].coerceAtLeast(1)
    return (gaps.size * 1e9 / (times.last() - times.first())).roundToInt() to gaps.count { it > usual * 3 / 2 }
}

/** Shows how fast the screen really runs, twice a second. */
@Composable
fun FrameMeter(modifier: Modifier = Modifier) {
    var text by remember { mutableStateOf("…") }
    LaunchedEffect(Unit) {
        val times = ArrayList<Long>(80)
        while (true) {
            times += withFrameNanos { it }
            if (times.last() - times.first() < 500_000_000) continue
            paceOf(times)?.let { (rate, late) -> text = "$rate fps" + if (late > 0) " · $late late" else "" }
            val last = times.last(); times.clear(); times += last
        }
    }
    Text(
        text, modifier.background(Color.Black.copy(alpha = 0.7f), RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 3.dp),
        color = Color.White, style = MaterialTheme.typography.labelSmall,
    )
}
