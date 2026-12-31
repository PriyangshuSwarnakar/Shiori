package app.shiori.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import coil3.request.ImageRequest
import coil3.toBitmap
import java.awt.image.BufferedImage
import kotlinx.coroutines.launch
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import java.awt.FileDialog
import java.awt.Frame
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO

@Composable actual fun wallpaperAccent(): Color? = null

actual fun fontFromFile(path: String, weight: FontWeight): Font = Font(File(path), weight)

actual fun checkFont(path: String) { java.awt.Font.createFont(java.awt.Font.TRUETYPE_FONT, File(path)) }

@Composable
actual fun rememberFilePicker(onPicked: (name: String, bytes: ByteArray) -> Unit): () -> Unit = {
    val dialog = FileDialog(null as Frame?, "Choose a file").apply { isVisible = true }
    dialog.files.firstOrNull()?.let { onPicked(it.name, it.readBytes()) }
}

@Composable actual fun FullRefreshRate(enabled: Boolean) = Unit

@Composable
actual fun rememberFileSaver(content: suspend () -> ByteArray, onDone: (Boolean) -> Unit): (name: String) -> Unit {
    val scope = rememberCoroutineScope()
    return { name ->
        val dialog = FileDialog(null as Frame?, "Save", FileDialog.SAVE).apply { file = name; isVisible = true }
        dialog.files.firstOrNull()?.let { file -> scope.launch { onDone(runCatching { file.writeBytes(content()) }.isSuccess) } }
    }
}

actual fun ImageRequest.Builder.readable(): ImageRequest.Builder = this
actual fun coil3.Image.asBitmap(): ImageBitmap = toBitmap().asComposeImageBitmap()
actual fun bitmapOf(pixels: IntArray, width: Int, height: Int): ImageBitmap =
    BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB).apply { setRGB(0, 0, width, height, pixels, 0, width) }.toComposeImageBitmap()

@Composable
actual fun rememberPhotoPicker(onPicked: (ByteArray?) -> Unit): () -> Unit = rememberFilePicker { _, bytes -> onPicked(runCatching { squarePhoto(bytes) }.getOrNull()) }

fun squarePhoto(bytes: ByteArray): ByteArray {
    val photo = ImageIO.read(bytes.inputStream())!!
    val side = minOf(photo.width, photo.height)
    val small = BufferedImage(PHOTO, PHOTO, BufferedImage.TYPE_INT_RGB)
    val left = (photo.width - side) / 2
    val top = (photo.height - side) / 3
    small.createGraphics().drawImage(photo, 0, 0, PHOTO, PHOTO, left, top, left + side, top + side, java.awt.Color.WHITE, null)
    return ByteArrayOutputStream().also { ImageIO.write(small, "jpg", it) }.toByteArray()
}

/** Desktop windows have no such gesture; the back buttons do. */
@Composable
actual fun BackGesture(enabled: Boolean, onDrag: suspend (Float) -> Unit, onCancel: () -> Unit, onBack: () -> Unit) = Unit

@Composable actual fun rememberNotificationPermission(onAnswer: (Boolean) -> Unit): () -> Unit = { onAnswer(false) }
@Composable actual fun rememberNotificationSettings(): () -> Unit = {}
