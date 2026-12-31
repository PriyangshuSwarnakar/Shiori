package app.shiori.data

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.text.Normalizer
import java.util.Calendar
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

actual val ioDispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO

actual fun currentSeason(): Season = Calendar.getInstance().let {
    Season.of(it.get(Calendar.YEAR), it.get(Calendar.MONTH) + 1)
}

private val marks = Regex("[\\u0300-\\u036f]+")
actual fun foldAccents(text: String): String =
    Normalizer.normalize(Normalizer.normalize(text, Normalizer.Form.NFD).replace(marks, ""), Normalizer.Form.NFC)

actual fun fileExists(path: String) = File(path).exists()

actual fun unpackIfMissing(path: String, gzipped: ByteArray) {
    val target = File(path)
    if (target.exists()) return
    val partial = File("$path.part")
    GZIPInputStream(ByteArrayInputStream(gzipped), 1 shl 16).use { input ->
        partial.outputStream().use { input.copyTo(it, 1 shl 16) }
    }
    if (!partial.renameTo(target)) throw IOException("Could not store the catalogue")
}

actual fun deleteOthers(folder: String, prefix: String, keep: String) {
    File(folder).listFiles { f -> f.name.startsWith(prefix) && f.name != keep }?.forEach { it.delete() }
}

// Plain http is only for an AI at home, so nothing that starts out encrypted may end up there.
private val client by lazy { OkHttpClient.Builder().followSslRedirects(false).build() }

/** For requests with keys in them, which must not follow a redirect to somewhere else. */
private val strict by lazy { client.newBuilder().followRedirects(false).build() }

private suspend fun send(request: Request): String = runInterruptible(Dispatchers.IO) {
    client.newCall(request).execute().use { response ->
        if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
        response.body.string()
    }
}

actual suspend fun httpGet(url: String): String =
    send(Request.Builder().url(url).header("Accept", "application/vnd.api+json").build())

actual suspend fun httpPostJson(url: String, body: String): String = send(
    Request.Builder().url(url).header("Accept", "application/json")
        .post(body.toRequestBody("application/json".toMediaType())).build(),
)

actual fun nowSeconds(): Long = System.currentTimeMillis() / 1000

actual fun readTextOrNull(path: String): String? = File(path).takeIf { it.exists() }?.readText()

actual fun readBytes(path: String): ByteArray = File(path).readBytes()

actual fun writeText(path: String, text: String) = writeBytes(path, text.encodeToByteArray())

actual fun writeBytes(path: String, bytes: ByteArray) {
    val target = File(path)
    target.parentFile?.mkdirs()
    val partial = File("$path.part")
    // Without the sync, a phone that dies at the wrong moment can be left with an empty file in place of the old one.
    partial.outputStream().use { it.write(bytes); it.fd.sync() }
    if (!partial.renameTo(target)) throw IOException("Could not save $path")
}

actual fun deleteFile(path: String) { File(path).delete() }

actual suspend fun httpSend(call: HttpCall): HttpReply = runInterruptible(Dispatchers.IO) {
    val body = call.json?.toRequestBody("application/json".toMediaType())
        ?: call.form?.let { FormBody.Builder().apply { it.forEach { (k, v) -> add(k, v) } }.build() }
    val request = Request.Builder().url(call.url).apply { call.headers.forEach { (k, v) -> header(k, v) } }.method(call.method, body).build()
    val patient = strict.newBuilder().readTimeout(call.patience.toLong(), java.util.concurrent.TimeUnit.SECONDS).build()
    patient.newCall(request).execute().use { HttpReply(it.code, it.body.string(), it.header("Retry-After")?.toIntOrNull()) }
}

actual fun secureToken(bytes: Int): String =
    java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(bytes).also { java.security.SecureRandom().nextBytes(it) })

actual fun <T> locked(lock: Any, block: () -> T): T = synchronized(lock, block)

actual fun renameFile(from: String, to: String) { if (!File(from).renameTo(File(to))) throw IOException("Could not save $to") }

actual fun sha256(path: String): String {
    val digest = java.security.MessageDigest.getInstance("SHA-256")
    File(path).inputStream().use { input ->
        val buffer = ByteArray(1 shl 16)
        while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

actual suspend fun httpDownload(url: String, path: String, onBytes: (Long) -> Unit): Unit = runInterruptible(Dispatchers.IO) {
    client.newCall(Request.Builder().url(url).build()).execute().use { response ->
        if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
        File(path).outputStream().use { out ->
            val buffer = ByteArray(1 shl 16)
            var all = 0L
            response.body.byteStream().let { input ->
                while (true) {
                    if (Thread.interrupted()) throw InterruptedException()
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n); all += n; onBytes(all)
                }
            }
        }
    }
}

actual fun localDay(seconds: Long): Day = java.time.Instant.ofEpochSecond(seconds).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
    .let { Day(it.year, it.monthValue, it.dayOfMonth, it.dayOfWeek.value, it.toEpochDay()) }
