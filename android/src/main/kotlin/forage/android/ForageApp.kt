package forage.android

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import forage.app.AppModel
import forage.app.Models
import forage.app.Settings
import forage.app.Storage
import forage.core.db.ForageDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import java.io.InputStream

/**
 * Holds the model for the app's whole life, so it outlives screens being rebuilt (rotation) and is
 * there for "Share → Forage" without opening the app.
 */
class ForageApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    lateinit var platform: AndroidPlatform
        private set

    var model by mutableStateOf<AppModel?>(null)
        private set

    override fun onCreate() {
        super.onCreate()
        // ONNX Runtime (the recommendation model) reports to Microsoft unless told not to before it
        // loads: Forage sends nothing anywhere but to the sites it reads.
        runCatching { android.system.Os.setenv("ORT_DISABLE_TELEMETRY", "1", true) }
        platform = AndroidPlatform(this)
        open()
    }

    private fun storage(): Storage {
        val driver = AndroidSqliteDriver(ForageDatabase.Schema, this, DATABASE)
        return Storage(
            db = ForageDatabase(driver),
            driver = driver,
            settings = Settings(File(filesDir, "settings.properties")),
            thumbnailsDir = File(cacheDir, "thumbnails"),
            playerLog = null,
            closeAction = { driver.close() },
        )
    }

    /** The model whose library has loaded, once it has. */
    private val loaded = kotlinx.coroutines.flow.MutableStateFlow<AppModel?>(null)

    /** Waits for the library to load (a check started with Forage, by the system, needs it). */
    suspend fun ready(): AppModel = loaded.first { it != null && it === model }!!

    private var shown = false
    private var warmed: AppModel? = null

    /**
     * The screens are up: the recommendation models load, and new uploads are looked for while
     * Forage runs. Not before: Forage started only for a check in the background needs neither.
     */
    fun screensShown() {
        shown = true
        warm()
    }

    private fun warm() {
        val m = model ?: return
        if (!shown || warmed === m || loaded.value !== m) return
        warmed = m
        m.warmUp()
        // The check of the subscriptions the library's loading leaves out until the screens are up.
        m.refreshFeeds()
        m.watchForUploads()
    }

    private fun open(fromAnotherDevice: Boolean = false) {
        val opened = AppModel(filesDir, scope, Dispatchers.IO, storage(), Models(filesDir, platform), platform)
        // A forage.db from the computer brings the computer's sync identity along: this phone's starts afresh.
        if (fromAnotherDevice) opened.sync?.forgetIdentity()
        model = opened
        scope.launch {
            // Not the subscriptions' check yet: Forage may have been started only for the check
            // in the background, which the system pauses Forage after (see [screensShown]).
            opened.reload(refresh = false)
            loaded.value = opened
            opened.sync?.start()
            opened.backUpAutomatically()
            warm()
        }
    }

    /**
     * Replaces this phone's database with [source], a forage.db from another device (until sync
     * arrives, that's how a library gets here). Returns why it couldn't, or null. Blocks.
     */
    fun replaceDatabase(source: InputStream): String? {
        val incoming = File(cacheDir, "incoming.db")
        source.use { input -> incoming.outputStream().use { input.copyTo(it) } }
        val header = incoming.inputStream().use { it.readNBytes(16) }
        if (!header.contentEquals(SQLITE_HEADER)) {
            incoming.delete()
            return "That file isn't a Forage database (forage.db)"
        }
        model?.close()
        val target = getDatabasePath(DATABASE)
        target.parentFile?.mkdirs()
        for (suffix in listOf("", "-wal", "-shm", "-journal")) File(target.path + suffix).delete()
        check(incoming.renameTo(target) || incoming.copyTo(target, overwrite = true).exists()) { "Couldn't move the database into place" }
        incoming.delete()
        open(fromAnotherDevice = true)
        return null
    }

    companion object {
        const val DATABASE = "forage.db"
        private val SQLITE_HEADER = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
    }
}
