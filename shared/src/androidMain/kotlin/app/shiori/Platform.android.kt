package app.shiori.data

import android.annotation.SuppressLint
import android.content.Context

/** Set by the Android app before anything is loaded. Always the application context. */
@SuppressLint("StaticFieldLeak")
lateinit var appContext: Context
    private set

/** The resource library normally finds the app by itself, but not on every phone, and without it nothing can be read. */
@OptIn(org.jetbrains.compose.resources.ExperimentalResourceApi::class)
fun startWith(context: Context) {
    appContext = context
    org.jetbrains.compose.resources.setResourceReaderAndroidContext(context)
}

actual fun dataFolder(): String = appContext.noBackupFilesDir.path
actual fun configFolder(): String = appContext.filesDir.path

actual fun clockTime(seconds: Long): String = android.text.format.DateFormat.getTimeFormat(appContext).format(java.util.Date(seconds * 1000))
actual val canRemind = true
actual fun arrangeReminders() = Reminders.arrange()
