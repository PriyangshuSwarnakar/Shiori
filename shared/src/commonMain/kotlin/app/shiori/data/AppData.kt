package app.shiori.data

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import app.shiori.res.Res
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext

class AppData(val catalogue: Catalogue, val online: Online, val ai: Ai, val schedule: Schedule, val updates: Updates) {
    companion object {
        /**
         * Raise when catalogue.bin is replaced, so that installed apps unpack the new one. The file is a
         * gzipped database, but must not be named .gz: Android packaging unpacks and renames those.
         */
        private const val CATALOGUE_VERSION = 2

        suspend fun open(folder: String = dataFolder(), now: Season = currentSeason(), http: suspend (HttpCall) -> HttpReply = ::httpSend, schedule: Schedule = Schedule.at(folder), post: suspend (String, String) -> String = ::httpPostJson): AppData = withContext(ioDispatcher) {
            val name = "catalogue-$CATALOGUE_VERSION.db"
            val path = "$folder/$name"
            if (!fileExists(path)) {
                unpackIfMissing(path, Res.readBytes("files/catalogue.bin"))
                deleteOthers(folder, prefix = "catalogue-", keep = name)
            }
            val driver = BundledSQLiteDriver()
            val catalogue = Catalogue(driver.open(path), ioDispatcher, now)
            AppData(catalogue, Online(driver.open("$folder/cache.db"), ioDispatcher), Ai(folder, catalogue, CoroutineScope(SupervisorJob() + ioDispatcher), http), schedule, Updates(catalogue, post))
        }
    }
}
