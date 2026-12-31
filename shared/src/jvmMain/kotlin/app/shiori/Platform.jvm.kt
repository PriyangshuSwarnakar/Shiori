package app.shiori.data

import java.io.File

actual fun dataFolder(): String =
    File(System.getProperty("user.home"), ".shiori").apply { mkdirs() }.path
actual fun configFolder(): String = dataFolder()

actual fun clockTime(seconds: Long): String = java.time.Instant.ofEpochSecond(seconds).atZone(java.time.ZoneId.systemDefault()).toLocalTime().toString().take(5)
actual val canRemind = false
actual fun arrangeReminders() = Unit
