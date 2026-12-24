package forage.desktop

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import forage.app.AppModel
import forage.app.Models
import forage.app.PickedFile
import forage.app.Platform
import forage.app.RecommendationModel
import forage.app.Player
import forage.app.Settings
import forage.app.Storage
import forage.core.PlatformId
import forage.core.embedding.Embedder
import forage.core.language.LanguageDetector
import forage.core.source.ExtractorSource
import forage.core.source.Sources
import forage.core.vault.PrivateVaults
import forage.language.lingua.LinguaDetector
import forage.core.sql.JdbcSqlFile
import forage.core.sql.SqlFile
import forage.source.youtube.YouTubeSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.Image
import java.io.File
import java.util.concurrent.TimeUnit

/** The desktop's side of the app: JDBC storage, the full model, Lingua, players as programs, Skia images. */
object DesktopPlatform : Platform {
    override val isMobile = false

    override val uploadNotices: forage.app.UploadNotices? get() = DesktopNotices.takeIf { it.available }

    override fun decodeImage(bytes: ByteArray): ImageBitmap = Image.makeFromEncoded(bytes).toComposeImageBitmap()

    override fun embedderDownloaded(dataDir: File) = RecommendationModel.downloaded(dataDir)

    override fun loadEmbedder(dataDir: File, update: (String) -> Unit): Embedder =
        RecommendationModel.load(dataDir, update).also {
            // Earlier versions used the full model (470 MB); with the smaller one ready it isn't needed.
            File(dataDir, "models/minilm").deleteRecursively()
        }

    override fun loadLanguageDetector(): LanguageDetector = LinguaDetector()

    /**
     * In Forage (mpv inside Forage's window), FreeTube, mpv in a window of its own, the browser; the
     * first that works is the one chosen until the user picks. On Windows Forage's own comes after
     * mpv, as it's experimental there (checked in CI, not yet by people).
     */
    override val players = if (Programs.windows) listOf(Player.FREETUBE, Player.MPV, Player.IN_APP, Player.BROWSER)
    else listOf(Player.IN_APP, Player.FREETUBE, Player.MPV, Player.BROWSER)

    /** Forage's own on Linux (tried there by people); mpv in its own window on Windows. */
    override val recommendedPlayer: Player get() = if (Programs.windows) Player.MPV else Player.IN_APP

    override val experimentalPlayers: Set<Player> get() = if (Programs.windows) setOf(Player.IN_APP) else emptySet()

    /** Forage's own player is mpv inside its window: it needs what mpv needs. */
    override fun playerProblem(player: Player): String? = Players.problem(if (player == Player.IN_APP) Player.MPV else player)

    override fun playerParts(): List<forage.app.PlayerPart> = MpvSetup.parts()

    override fun installPlayerParts(update: (String) -> Unit) = MpvSetup.install(update)

    /** mpv says how far it got over its control socket (for every platform it plays); FreeTube and the browser can't. */
    override fun reportsBack(player: Player, id: PlatformId) =
        player == Player.MPV && Players.problem(Player.MPV) == null

    override fun openVideo(id: PlatformId, url: String, player: Player, log: File?, report: (String) -> Unit, watching: forage.app.Watching?) {
        // One mpv at a time: one still getting (or stuck on) the last video is closed first, so
        // they can't pile up and all start playing later.
        if (player == Player.MPV) lastMpv?.let { previous ->
            lastMpv = null
            previous.replaced.set(true)
            stop(previous.process)
        }
        launch(id, url, player, log, report, watching, attempt = 1)
    }

    /**
     * Starts [player] on the video. mpv quitting before it played, for a reason that tends to pass
     * (YouTube refusing yt-dlp's request for a moment), is started again quietly, [PLAYER_ATTEMPTS]
     * times in all, before anything is said: a second try usually works.
     */
    private fun launch(id: PlatformId, url: String, player: Player, log: File?, report: (String) -> Unit, watching: forage.app.Watching?, attempt: Int) {
        val socket = if (watching != null && reportsBack(player, id)) MpvWatcher.newSocket() else null
        val args = socket?.let { mpvReportArgs(it, watching?.startAt) + Players.startArgs(watching?.startAt) }.orEmpty()
        val process = Players.open(player, id, url, args) ?: return
        val replaced = java.util.concurrent.atomic.AtomicBoolean(false)
        if (player == Player.MPV) lastMpv = Started(process, replaced)
        // The private vault has no log (nothing about its videos on disk): what the player says is
        // then kept in memory only, for as long as it's needed to say why it failed.
        val output = PlayerOutput(process, log, header = runCatching { process.info().commandLine().orElse(null) }.getOrNull()?.let { "Started: $it" })
        /** Tries again, or says why it couldn't play; true when it tries again. */
        val failed = failed@{ code: Int ->
            if (replaced.get()) return@failed false
            val lines = output.tail()
            if (player == Player.MPV && attempt < PLAYER_ATTEMPTS && playerFailurePasses(lines)) {
                Thread.sleep(RETRY_PAUSE_MILLIS * attempt)
                // Another video opened meanwhile: this one is done with.
                if (replaced.get() || lastMpv?.process !== process) return@failed false
                launch(id, url, player, log, report, watching, attempt + 1)
                return@failed true
            }
            val tail = lines.joinToString("\n")
            report(
                playerFailureSummary(player.label, lines, attempt) +
                    (explainPlayerFailure(lines)?.let { "\n\n$it" } ?: "") +
                    "\n\n$PLAYER_DETAILS (it quit with code $code)" +
                    (if (tail.isNotEmpty()) "\n\nWhat it said last:\n$tail" else "") +
                    (log?.let { "\n\nEverything it said is in ${it.path}" } ?: ""),
            )
            false
        }
        if (socket != null && watching != null) {
            // mpv says when it starts playing; until then, a quit with an error is reported however
            // long it took (yt-dlp can take a while to fetch the video before failing), and a start
            // that drags on is said to be still on its way. Closing is passed on once it played, or
            // once it won't be tried again.
            val started = java.util.concurrent.atomic.AtomicBoolean(false)
            val reporting = forage.app.Watching(
                watching.startAt,
                { seconds, duration ->
                    if (started.compareAndSet(false, true)) watching.started()
                    watching.position(seconds, duration)
                },
                { if (started.get()) watching.closed() },
            )
            MpvWatcher(socket, reporting, alive = process::isAlive).start()
            Thread {
                val since = System.nanoTime()
                var told = false
                while (process.isAlive && !started.get() && !replaced.get()) {
                    val waited = System.nanoTime() - since
                    if (!told && waited > TimeUnit.SECONDS.toNanos(STILL_STARTING_SECONDS)) {
                        told = true
                        watching.stillStarting()
                    }
                    if (waited > TimeUnit.SECONDS.toNanos(GIVE_UP_SECONDS)) {
                        // Stuck (seen: mpv with the video and its sound, but never a window): stopped,
                        // rather than left to start playing by surprise minutes later.
                        replaced.set(true)
                        stop(process)
                        val lines = output.tail()
                        val tail = lines.joinToString("\n")
                        report(
                            stuckExplanation(lines, GIVE_UP_SECONDS) +
                                "\n\n$PLAYER_DETAILS" +
                                (if (tail.isNotEmpty()) "\n\nWhat it said last:\n$tail" else "") +
                                (log?.let { "\n\nEverything it said is in ${it.path}" } ?: ""),
                        )
                        watching.closed()
                        return@Thread
                    }
                    Thread.sleep(200)
                }
                if (started.get()) return@Thread
                process.waitFor(5, TimeUnit.SECONDS)
                val retried = !process.isAlive && process.exitValue() != 0 && failed(process.exitValue())
                if (!retried && !replaced.get()) watching.closed()
            }.apply { isDaemon = true }.start()
            return
        }
        // A player that can't play the link usually quits within seconds; say why instead of doing nothing.
        Thread {
            if (process.waitFor(15, TimeUnit.SECONDS) && process.exitValue() != 0) failed(process.exitValue())
        }.apply { isDaemon = true }.start()
    }

    override fun openFolder(dir: File): Boolean = runCatching { java.awt.Desktop.getDesktop().open(dir) }.isSuccess

    override fun openLink(url: String): Boolean =
        runCatching { java.awt.Desktop.getDesktop().browse(java.net.URI(url)) }.isSuccess ||
            runCatching { ProcessBuilder("xdg-open", url).start() }.isSuccess

    override fun clipboardText(): String? = runCatching {
        java.awt.Toolkit.getDefaultToolkit().systemClipboard.getData(java.awt.datatransfer.DataFlavor.stringFlavor) as? String
    }.getOrNull()

    override fun share(title: String?, url: String): String? {
        java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(java.awt.datatransfer.StringSelection(url), null)
        return "Link copied: paste it wherever you'd like to share it"
    }

    override fun automaticUiScale(): Float = automaticZoom()

    override val hasPrivateVault = true

    override fun openPrivateVault(dataDir: File, pin: CharArray, create: Boolean, settings: Settings): Storage? {
        val vaults = PrivateVaults(File(dataDir, "private"))
        val vault = (if (create) vaults.create(pin) else vaults.unlock(pin)) ?: return null
        return Storage.private(EncryptedDatabase(vaults, vault), settings)
    }

    override fun chooseFile(title: String, extensions: List<String>, chosen: (PickedFile) -> Unit) {
        val chooser = javax.swing.JFileChooser().apply {
            dialogTitle = title
            fileFilter = javax.swing.filechooser.FileNameExtensionFilter(extensions.joinToString(", ") { ".$it" }, *extensions.toTypedArray())
            currentDirectory = File(System.getProperty("user.home"), "Downloads").takeIf { it.isDirectory }
        }
        if (chooser.showOpenDialog(null) != javax.swing.JFileChooser.APPROVE_OPTION) return
        val file = chooser.selectedFile
        chosen(PickedFile(file.name, file.length()) { file.inputStream() })
    }

    override val sqlFiles: SqlFile.Opener = JdbcSqlFile

    override fun scratchDatabase(): app.cash.sqldelight.db.SqlDriver =
        app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver(app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver.IN_MEMORY)

    override fun saveFile(title: String, name: String, mimeType: String, chosen: (forage.app.SaveTarget) -> Unit) {
        val chooser = javax.swing.JFileChooser().apply {
            dialogTitle = title
            currentDirectory = File(System.getProperty("user.home"), "Documents").takeIf { it.isDirectory } ?: File(System.getProperty("user.home"))
            selectedFile = File(currentDirectory, name)
        }
        if (chooser.showSaveDialog(null) != javax.swing.JFileChooser.APPROVE_OPTION) return
        val file = chooser.selectedFile
        if (file.exists() && javax.swing.JOptionPane.showConfirmDialog(
                null, "${file.name} exists already. Replace it?", title, javax.swing.JOptionPane.YES_NO_OPTION,
            ) != javax.swing.JOptionPane.YES_OPTION
        ) return
        chosen(forage.app.SaveTarget(file.name) { file.outputStream() })
    }

    /** The machine's own id (systemd's), the same for as long as the system is installed. */
    override val installationId: String? = runCatching { File("/etc/machine-id").readText().trim() }.getOrNull()?.takeIf { it.isNotEmpty() }

    override val deviceName: String? =
        System.getenv("HOSTNAME") ?: runCatching { java.net.InetAddress.getLocalHost().hostName }.getOrNull()
}

/** The shared model, as the desktop app (and its tests) create it. */
typealias DesktopModel = AppModel

@Suppress("FunctionName")
fun DesktopModel(
    dataDir: File,
    scope: CoroutineScope,
    io: CoroutineDispatcher = Dispatchers.IO,
    storage: Storage = DesktopStorage.plain(dataDir),
    models: Models = Models(dataDir, DesktopPlatform),
    privateSourceFactory: () -> ExtractorSource = forage.app.defaultPrivateSources,
    sourceFactory: () -> ExtractorSource = { YouTubeSource() },
): AppModel = AppModel(dataDir, scope, io, storage, models, DesktopPlatform, privateSourceFactory, sourceFactory)

/**
 * What a player says, read as it comes: written to [log] where there is one, and the last lines
 * kept in memory, for the error dialog. Status lines a player redraws (mpv's "AV: 00:03:25 / ...")
 * say nothing and are left out.
 */
class PlayerOutput(process: Process, log: File?, header: String? = null) {
    private val last = ArrayDeque<String>()
    private val finished = java.util.concurrent.CountDownLatch(1)

    init {
        Thread({
            try {
                val writer = log?.let { runCatching { it.parentFile?.mkdirs(); it.bufferedWriter() }.getOrNull() }
                writer.use {
                    if (header != null) writer?.apply { write(header); newLine(); flush() }
                    // mpv ends its status lines with a carriage return; reading lines splits on it too.
                    process.inputStream.bufferedReader().forEachLine { raw ->
                        val line = raw.trim()
                        if (line.isEmpty() || STATUS.any { line.startsWith(it) }) return@forEachLine
                        writer?.apply { write(line); newLine(); flush() }
                        synchronized(last) {
                            last.addLast(line)
                            while (last.size > KEPT) last.removeFirst()
                        }
                    }
                }
            } catch (_: Exception) {
                // The player went away mid-line: what came before is what there is.
            } finally {
                finished.countDown()
            }
        }, "player-output").apply { isDaemon = true }.start()
    }

    /** Its last lines, once it's done talking (or after a moment, if it isn't). */
    fun tail(lines: Int = 15): List<String> {
        finished.await(2, TimeUnit.SECONDS)
        return synchronized(last) { last.toList().takeLast(lines) }
    }

    private companion object {
        val STATUS = listOf("AV:", "A:", "V:", "(Paused)", "(Buffering)")
        const val KEPT = 60
    }
}

/** After this long without playing, a player is said to be still getting the video. */
private const val STILL_STARTING_SECONDS = 25L

/** After this long without playing, mpv is taken to be stuck, and stopped. */
private const val GIVE_UP_SECONDS = 90L

/** mpv is started this many times at most for one video, while its failures look like they pass. */
private const val PLAYER_ATTEMPTS = 3

/** The pause before trying again, longer each time. */
private const val RETRY_PAUSE_MILLIS = 1_500L

/** The mpv Forage started last, while it may still be running. */
@Volatile
private var lastMpv: Started? = null

private class Started(val process: Process, val replaced: java.util.concurrent.atomic.AtomicBoolean)

/** Stops a player and what it started (yt-dlp), forcibly if it doesn't go within a few seconds. */
private fun stop(process: Process) {
    val children = runCatching { process.descendants().toList() }.getOrDefault(emptyList())
    process.destroy()
    children.forEach { it.destroy() }
    Thread {
        if (!process.waitFor(3, TimeUnit.SECONDS)) process.destroyForcibly()
        children.filter { it.isAlive }.forEach { it.destroyForcibly() }
    }.apply { isDaemon = true }.start()
}

/**
 * Why mpv was stopped after [seconds] without playing, from its last lines: with its sound open
 * but no video output ("VO:"), the first picture never came (mpv on Wayland shows its window only
 * with it). Seen resuming far into a VP9 video (see [Players.RESUME_FORMAT]), now avoided; kept for what else may do it.
 */
/** Where a player failure's explanation ends and what the player said begins: shown on request. */
const val PLAYER_DETAILS = "Details"

/**
 * Whether trying again may help: not where YouTube says the video can't be watched (members only,
 * private, age-restricted, removed, not in this country) or wants a sign-in against bots (which
 * asking again only prolongs). The rest (a refused request, a timeout, a format not offered this
 * time) tends to pass.
 */
internal fun playerFailurePasses(lines: List<String>): Boolean {
    val said = lines.joinToString("\n").lowercase()
    return PERMANENT.none { it in said } && "not a bot" !in said
}

private val PERMANENT = listOf(
    "member", "private video", "video unavailable", "this video is not available", "confirm your age", "age-restricted",
    "inappropriate", "removed", "terminated", "not available in your country", "geo restrict", "premieres in", "live event will begin",
)

/** The failure in a sentence or two, before the details. */
internal fun playerFailureSummary(player: String, lines: List<String>, attempts: Int): String {
    val said = lines.joinToString("\n").lowercase()
    return when {
        "member" in said -> "This video is for the channel's paying members: it plays only signed in to YouTube."
        "confirm your age" in said || "age-restricted" in said || "inappropriate" in said -> "YouTube plays this video only to signed-in adults."
        "private video" in said -> "The video is private."
        "not available in your country" in said || "geo restrict" in said -> "The video isn't offered in your country."
        "premieres in" in said || "live event will begin" in said -> "The video hasn't started yet: it's a premiere or a live stream still to come."
        "not a bot" in said -> "YouTube wants a sign-in to show it's not a bot. That usually passes after a while; meanwhile it plays in your browser."
        PERMANENT.any { it in said } -> "YouTube says the video isn't available."
        attempts > 1 -> "$player couldn't get the video from YouTube, even after $attempts tries. That usually passes: try again in a minute."
        else -> "$player couldn't play the video."
    }
}

internal fun stuckExplanation(lines: List<String>, seconds: Long): String {
    val sound = lines.any { it.startsWith("AO:") }
    val window = lines.any { it.startsWith("VO:") }
    return if (sound && !window) {
        "mpv had the sound ready, but the first picture of the video didn't come within $seconds " +
            "seconds, so Forage stopped it (its window opens with that picture). Try again; if it " +
            "keeps happening with this video, what it said is below."
    } else {
        "mpv didn't start playing within $seconds seconds, so Forage stopped it. Try again; if it " +
            "keeps happening, what it said is below."
    }
}

/** What a player's last lines mean, where it's a known case worth explaining (the vault's site's cases); null otherwise. */
internal fun explainPlayerFailure(lines: List<String>): String? = forage.app.Edition.vaultSite?.explainPlayerFailure(lines)
