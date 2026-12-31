package app.shiori.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** Icons of the bottom bar that Material does not have in this shape. */
object TabIcons {
    /** A house with soft corners: the thick round outline is what rounds them. */
    val Home: ImageVector by lazy {
        icon("Home") {
            path(fill = SolidColor(Color.Black), stroke = SolidColor(Color.Black), strokeLineWidth = 2.2f, strokeLineJoin = StrokeJoin.Round) {
                moveTo(12f, 4.1f); lineTo(20.8f, 11.4f); lineTo(17.9f, 11.4f); lineTo(17.9f, 18.9f); lineTo(15.1f, 18.9f); lineTo(15.1f, 12.9f)
                lineTo(8.9f, 12.9f); lineTo(8.9f, 18.9f); lineTo(6.1f, 18.9f); lineTo(6.1f, 11.4f); lineTo(3.2f, 11.4f); close()
            }
        }
    }

    /** A round, sturdy magnifier. */
    val Search: ImageVector by lazy {
        icon("Search") {
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 2.5f, strokeLineCap = StrokeCap.Round) {
                moveTo(18.25f, 10.9f)
                arcToRelative(7.25f, 7.25f, 0f, true, true, -14.5f, 0f)
                arcToRelative(7.25f, 7.25f, 0f, true, true, 14.5f, 0f)
                close()
                moveTo(16.3f, 16.2f); lineTo(20.6f, 20.5f)
            }
        }
    }

    /** A drawer with two more behind it. */
    val Library: ImageVector by lazy {
        icon("Library") {
            path(fill = SolidColor(Color.Black), pathFillType = PathFillType.EvenOdd) {
                moveTo(5.6f, 3.5f); lineTo(6.7f, 2.3f); quadTo(7.2f, 1.8f, 7.9f, 1.8f)
                lineTo(16.2f, 1.8f); quadTo(16.9f, 1.8f, 17.4f, 2.3f); lineTo(18.5f, 3.5f); close()

                moveTo(3.25f, 6.5f); lineTo(4.5f, 5.2f); quadTo(5.2f, 4.55f, 6.1f, 4.55f)
                lineTo(18f, 4.55f); quadTo(18.9f, 4.55f, 19.6f, 5.2f); lineTo(20.8f, 6.5f); close()

                moveTo(5.1f, 7.4f); lineTo(19f, 7.4f); quadTo(22.4f, 7.4f, 22.05f, 10.7f)
                lineTo(21f, 19.1f); quadTo(20.6f, 22.05f, 17.7f, 22.05f)
                lineTo(6.4f, 22.05f); quadTo(3.5f, 22.05f, 3.1f, 19.1f)
                lineTo(2f, 10.7f); quadTo(1.7f, 7.4f, 5.1f, 7.4f); close()

                moveTo(8.9f, 17.1f); lineTo(15.25f, 17.1f)
                arcToRelative(0.82f, 0.82f, 0f, false, true, 0f, 1.64f)
                lineTo(8.9f, 18.74f)
                arcToRelative(0.82f, 0.82f, 0f, false, true, 0f, -1.64f); close()
            }
        }
    }

    private fun icon(name: String, draw: ImageVector.Builder.() -> Unit) = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply(draw).build()
}
