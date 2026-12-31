package app.shiori.data

import kotlinx.coroutines.CoroutineDispatcher

expect val ioDispatcher: CoroutineDispatcher
expect fun currentSeason(): Season
expect fun foldAccents(text: String): String

/** Private folder for the app's databases. */
expect fun dataFolder(): String

/** Private folder for choices worth keeping when moving to a new phone. */
expect fun configFolder(): String

/** Unpacks [gzipped] to [path] unless it is already there; the file appears only once complete. */
expect fun unpackIfMissing(path: String, gzipped: ByteArray)
expect fun fileExists(path: String): Boolean
expect fun deleteOthers(folder: String, prefix: String, keep: String)
expect suspend fun httpGet(url: String): String
expect suspend fun httpPostJson(url: String, body: String): String
expect fun nowSeconds(): Long
expect fun readTextOrNull(path: String): String?
expect fun readBytes(path: String): ByteArray

/** Replaces the file in one step, so that a crash cannot leave half of it. */
expect fun writeText(path: String, text: String)
expect fun writeBytes(path: String, bytes: ByteArray)
expect fun deleteFile(path: String)

/** Like the others, but leaves it to the caller to judge the answer. */
expect suspend fun httpSend(call: HttpCall): HttpReply

/** Letters and digits nobody can guess, made from [bytes] random bytes. */
expect fun secureToken(bytes: Int): String
expect fun <T> locked(lock: Any, block: () -> T): T

expect fun renameFile(from: String, to: String)

/** The file's fingerprint, in small letters. */
expect fun sha256(path: String): String

/** Saves what [url] leads to at [path], and tells every now and then how many bytes have arrived. */
expect suspend fun httpDownload(url: String, path: String, onBytes: (Long) -> Unit)

/** Whether this device can tell about new episodes while the app is closed. */
expect val canRemind: Boolean
/** Sets the alarm for the next episode, or takes it back when the user does not want any. */
expect fun arrangeReminders()
