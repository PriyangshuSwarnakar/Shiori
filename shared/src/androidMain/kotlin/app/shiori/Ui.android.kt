package app.shiori.ui

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.view.View
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontWeight
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
actual fun wallpaperAccent(): Color? {
    if (Build.VERSION.SDK_INT < 31) return null
    val context = LocalContext.current
    return remember(context) { dynamicDarkColorScheme(context).primary }
}

actual fun fontFromFile(path: String, weight: FontWeight): Font = Font(File(path), weight)

actual fun checkFont(path: String) {
    // createFromFile quietly returns the default font for a bad file; the builder returns null.
    requireNotNull(Typeface.Builder(File(path)).build()) { "Not a font" }
}

@Composable
actual fun rememberFilePicker(onPicked: (name: String, bytes: ByteArray) -> Unit): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val (name, bytes) = withContext(Dispatchers.IO) {
                runCatching {
                    val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { if (it.moveToFirst()) it.getString(0) else null }
                    (name ?: "File") to context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                }.getOrDefault("" to ByteArray(0)) // every caller refuses an empty file, and says so
            }
            onPicked(name, bytes)
        }
    }
    // File managers disagree on what type a font or profile is, so everything is offered and checked afterwards.
    // Some phones have no file manager, or it is switched off.
    return { runCatching { launcher.launch(arrayOf("*/*")) }.onFailure { onPicked("", ByteArray(0)) } }
}

@Composable
actual fun rememberFileSaver(content: suspend () -> ByteArray, onDone: (Boolean) -> Unit): (name: String) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            onDone(withContext(Dispatchers.IO) { runCatching { context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(content()) } }.isSuccess })
        }
    }
    return { name -> runCatching { launcher.launch(name) }.onFailure { onDone(false) } }
}

@Composable
actual fun FullRefreshRate(enabled: Boolean) {
    val activity = LocalActivity.current ?: return
    val view = LocalView.current
    DisposableEffect(activity, view, enabled) {
        // Panels and dialogs are windows of their own. The one that has the focus decides how fast the screen runs.
        val window = generateSequence(view.parent) { it.parent }.filterIsInstance<DialogWindowProvider>().firstOrNull()?.window ?: activity.window
        @Suppress("DEPRECATION")
        val display = if (Build.VERSION.SDK_INT >= 30) activity.display else activity.windowManager.defaultDisplay
        val current = display?.mode
        // Only modes with the current resolution: changing that would make the screen flicker.
        val best = display?.supportedModes.orEmpty()
            .filter { it.physicalWidth == current?.physicalWidth && it.physicalHeight == current.physicalHeight }
            .maxByOrNull { it.refreshRate }
        window.attributes = window.attributes.apply {
            preferredDisplayModeId = if (enabled) best?.modeId ?: 0 else 0
            preferredRefreshRate = if (enabled) best?.refreshRate ?: 0f else 0f
        }
        // Android 15 slows the screen down again for movement it considers minor, unless told otherwise.
        if (Build.VERSION.SDK_INT >= 35) {
            window.isFrameRatePowerSavingsBalanced = !enabled
            val rate = if (enabled) View.REQUESTED_FRAME_RATE_CATEGORY_HIGH else View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT
            window.decorView.requestedFrameRate = rate
            view.requestedFrameRate = rate
        }
        onDispose {}
    }
}

actual fun ImageRequest.Builder.readable(): ImageRequest.Builder = allowHardware(false)
actual fun coil3.Image.asBitmap(): ImageBitmap = toBitmap().asImageBitmap()
actual fun bitmapOf(pixels: IntArray, width: Int, height: Int): ImageBitmap =
    android.graphics.Bitmap.createBitmap(pixels, width, height, android.graphics.Bitmap.Config.ARGB_8888).asImageBitmap()

@Composable
actual fun rememberPhotoPicker(onPicked: (ByteArray?) -> Unit): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Android's own photo picker shows the app nothing but the chosen picture, so no permission is needed.
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch { onPicked(withContext(Dispatchers.IO) { runCatching { squarePhoto(context.contentResolver, uri) }.getOrNull() }) }
    }
    return { runCatching { launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }.onFailure { onPicked(null) } }
}

private fun squarePhoto(resolver: ContentResolver, uri: Uri): ByteArray {
    val photo = if (Build.VERSION.SDK_INT >= 28) {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ -> // also turns it upright
            val shrink = (PHOTO.toFloat() / minOf(info.size.width, info.size.height)).coerceAtMost(1f)
            decoder.setTargetSize(maxOf(1, (info.size.width * shrink).toInt()), maxOf(1, (info.size.height * shrink).toInt()))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    } else {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, bounds) }
        val options = BitmapFactory.Options().apply { inSampleSize = maxOf(1, minOf(bounds.outWidth, bounds.outHeight) / PHOTO) }
        resolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, options) }!!
    }
    val side = minOf(photo.width, photo.height)
    // Faces are usually above the middle of a tall photo.
    val square = Bitmap.createBitmap(photo, (photo.width - side) / 2, (photo.height - side) / 3, side, side)
    val small = Bitmap.createBitmap(minOf(side, PHOTO), minOf(side, PHOTO), Bitmap.Config.ARGB_8888)
    Canvas(small).run { drawColor(android.graphics.Color.WHITE); drawBitmap(square, null, Rect(0, 0, small.width, small.height), Paint(Paint.FILTER_BITMAP_FLAG)) }
    return ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
}

@Composable
actual fun BackGesture(enabled: Boolean, onDrag: suspend (Float) -> Unit, onCancel: () -> Unit, onBack: () -> Unit) {
    val drag by rememberUpdatedState(onDrag)
    val cancel by rememberUpdatedState(onCancel)
    val back by rememberUpdatedState(onBack)
    PredictiveBackHandler(enabled) { swipe ->
        try {
            swipe.collect { drag(it.progress) }
        } catch (e: CancellationException) {
            cancel()
            throw e
        }
        back()
    }
}

@Composable
actual fun rememberNotificationPermission(onAnswer: (Boolean) -> Unit): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { onAnswer(it) }
    return {
        val notes = context.getSystemService(android.app.NotificationManager::class.java)
        if (notes.areNotificationsEnabled()) onAnswer(true)
        else if (Build.VERSION.SDK_INT >= 33) launcher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        else onAnswer(false)
    }
}

@Composable
actual fun rememberNotificationSettings(): () -> Unit {
    val context = LocalContext.current
    return {
        runCatching {
            context.startActivity(android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName))
        }
    }
}
