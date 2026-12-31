package app.shiori.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Where the packs are published, without a slash at the end: https://github.com/OWNER/REPOSITORY/releases/download/ai-1
 * Empty until there is such a place, and then packs can only be added from a file.
 */
const val AI_SOURCE = "https://github.com/PriyangshuSwarnakar/Shiori/releases/download/ai-1"

/**
 * What the phone can work with on its own. None comes with the app. Made by tools/build_ai.py, which prints the size and the fingerprint.
 * They name titles by their row in catalogue.bin, so a new catalogue needs new packs.
 */
enum class AiPack(val detail: String, val good: String, val bytes: Long, val sha256: String) {
    Light("Suggestions and similar titles. Finds descriptions by the words in them", "Small and quick", 5_567_608, "3c98a1ae18d2dec34d85c5d48e2eef2e2c0a4b0c6130253772fae2136d0201d6"),
    Standard("Also understands what a description means", "The best balance", 39_460_603, "a8e253dfc51db8f7e74076a217a7e64d1e76f412441ceb03fc89670acb0dd3b9"),
    Strong("Understands descriptions best. Takes about twice as long to think", "The most accurate", 50_280_532, "97e8dd291ca1575d1d5ebf0dab71d9b4cbb1c6e2f7d1044b4c7e97ad0b4fd424");

    val file get() = "${name.lowercase()}.shiori-ai"
    val megabytes get() = (bytes + 500_000) / 1_000_000

    /** The two halves of a pack: the language model, if it has one, and what every title is about. */
    class Open(val reader: Reader?, val meaning: Meaning)

    companion object {
        fun open(bytes: ByteArray): Open {
            val file = Unpacker(bytes)
            file.expect("SHIPACK1")
            val length = file.int()
            val at = file.skip(length)
            return Open(if (length > 0) Reader(bytes, at) else null, Meaning(bytes, file.at))
        }
    }
}

/** The pack on this phone: getting it, keeping it, throwing it away. */
class AiPacks(
    private val folder: String, private val scope: CoroutineScope, private val source: String = AI_SOURCE,
    private val download: suspend (url: String, path: String, onBytes: (Long) -> Unit) -> Unit = ::httpDownload,
) {
    private fun path(pack: AiPack) = "$folder/ai-${pack.sha256.take(12)}-${pack.file}"

    /** Null when there is none. */
    var pack by mutableStateOf(AiPack.entries.lastOrNull { fileExists(path(it)) })
        private set
    /** The one being fetched, and how much of it is here, from 0 to 1. */
    var coming by mutableStateOf<AiPack?>(null); private set
    var progress by mutableStateOf(0f); private set
    var problem by mutableStateOf<String?>(null); private set
    private var job: Job? = null

    val canDownload get() = source.isNotEmpty()

    fun load(): ByteArray? = pack?.let { runCatching { readBytes(path(it)) }.getOrNull() }

    fun get(wanted: AiPack) {
        if (coming != null) return
        coming = wanted; progress = 0f; problem = null
        job = scope.launch {
            val part = "${path(wanted)}.part"
            try {
                download("$source/${wanted.file}", part) { progress = (it.toFloat() / wanted.bytes).coerceIn(0f, 1f) }
                if (withContext(ioDispatcher) { sha256(part) } != wanted.sha256) throw SyncProblem("The download arrived damaged. Try again.")
                keep(wanted, part)
            } catch (e: CancellationException) {
                deleteFile(part)
                throw e
            } catch (e: Exception) {
                deleteFile(part)
                // Cutting off a download shows as a broken connection.
                currentCoroutineContext().ensureActive()
                problem = (e as? SyncProblem)?.message ?: "The download did not work. Check the connection and that ${wanted.megabytes * 2} MB are free."
            } finally {
                coming = null
            }
        }
    }

    fun cancel() { job?.cancel() }

    /** Takes a pack that was fetched in some other way. */
    suspend fun add(bytes: ByteArray) {
        problem = null
        try {
            if (bytes.isEmpty()) throw SyncProblem("No file could be opened.")
            withContext(ioDispatcher) {
                val found = AiPack.entries.firstOrNull { it.bytes == bytes.size.toLong() } ?: throw SyncProblem("That file isn't an AI pack for this version of Shiori.")
                val part = "${path(found)}.part"
                writeBytes(part, bytes)
                if (sha256(part) != found.sha256) { deleteFile(part); throw SyncProblem("That file isn't an AI pack for this version of Shiori.") }
                keep(found, part)
            }
        } catch (e: CancellationException) { throw e } catch (e: Exception) { problem = (e as? SyncProblem)?.message ?: "The file could not be saved. Free up some space on this phone." }
    }

    private fun keep(new: AiPack, part: String) {
        renameFile(part, path(new))
        deleteOthers(folder, "ai-", path(new).substringAfterLast('/'))
        pack = new
    }

    fun remove() { deleteOthers(folder, "ai-", ""); pack = null; problem = null }
}
