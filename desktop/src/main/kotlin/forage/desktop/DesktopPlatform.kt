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

    override fun decodeImage(bytes: ByteArray): ImageBitmap = Image.makeFromEncoded(bytes).toComposeImageBitmap()

    override fun embedderDownloaded(dataDir: File) = RecommendationModel.downloaded(dataDir)

    override fun loadEmbedder(dataDir: File, update: (String) -> Unit): Embedder =
        RecommendationModel.load(dataDir, update).also {
            // Earlier versions used the full model (470 MB); with the smaller one ready it isn't needed.
            File(dataDir, "models/minilm").deleteRecursively()
        }

    override fun loadLanguageDetector(): LanguageDetector = LinguaDetector()

    override val players = listOf(Player.FREETUBE, Player.MPV, Player.BROWSER)

    override fun playerProblem(player: Player): String? = Players.problem(player)

    override fun playerParts(): List<forage.app.PlayerPart> = MpvSetup.parts()

    override fun installPlayerParts(update: (String) -> Unit) = MpvSetup.install(update)

    /** mpv says how far it got over its control socket (for every platform it plays); FreeTube and the browser can't. */
    override fun reportsBack(player: Player, id: PlatformId) =
        player == Player.MPV && Players.problem(Player.MPV) == null

    override fun openVideo(id: PlatformId, url: String, player: Player, log: File?, report: (String) -> Unit, watching: forage.app.Watching?) =
        start(id, url, player, log, report, watching, softwareDecoding)

    private fun start(id: PlatformId, url: String, player: Player, log: File?, report: (String) -> Unit, watching: forage.app.Watching?, software: Boolean) {
        // One mpv at a time: one still getting (or stuck on) the last video is closed first, so
        // they can't pile up and all start playing later.
        if (player == Player.MPV) lastMpv?.let { previous ->
            lastMpv = null
            previous.replaced.set(true)
            stop(previous.process)
        }
        val socket = if (watching != null && reportsBack(player, id)) MpvWatcher.newSocket() else null
        val args = socket?.let { mpvReportArgs(it, watching?.startAt) }.orEmpty() +
            (if (player == Player.MPV && software) listOf("--hwdec=no") else emptyList())
        val process = Players.open(player, id, url, args) ?: return
        val replaced = java.util.concurrent.atomic.AtomicBoolean(false)
        // Set when this mpv is stopped to start the same video again: its closing isn't the video's.
        val retried = java.util.concurrent.atomic.AtomicBoolean(false)
        if (player == Player.MPV) lastMpv = Started(process, replaced)
        // The private vault has no log (nothing about its videos on disk): what the player says is
        // then kept in memory only, for as long as it's needed to say why it failed.
        val output = PlayerOutput(process, log)
        val failed = failed@{ code: Int ->
            if (replaced.get()) return@failed
            val lines = output.tail()
            val tail = lines.joinToString("\n")
            report(
                "${player.label} couldn't play the video (it quit with code $code)." +
                    (explainPlayerFailure(lines)?.let { "\n\n$it" } ?: "") +
                    (if (tail.isNotEmpty()) "\n\nWhat it said last:\n$tail" else "") +
                    (log?.let { "\n\nEverything it said is in ${it.path}" } ?: ""),
            )
        }
        if (socket != null && watching != null) {
            // mpv says when it starts playing; until then, a quit with an error is reported however
            // long it took (yt-dlp can take a while to fetch the video before failing), and a start
            // that drags on is said to be still on its way.
            val started = java.util.concurrent.atomic.AtomicBoolean(false)
            val reporting = forage.app.Watching(
                watching.startAt,
                { seconds, duration ->
                    if (started.compareAndSet(false, true)) watching.started()
                    watching.position(seconds, duration)
                },
                { if (!retried.get()) watching.closed() },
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
                    if (!software && output.stalledDecoding(TimeUnit.SECONDS.toNanos(STALLED_DECODING_SECONDS))) {
                        // Seen with Intel's hardware decoding while the desktop ran on an NVIDIA card:
                        // the sound ready, the first picture never decoded. Without hardware decoding
                        // it plays, so this video starts again that way, and so do the next ones
                        // while Forage runs.
                        softwareDecoding = true
                        retried.set(true)
                        replaced.set(true)
                        stop(process)
                        start(id, url, player, log, report, watching, software = true)
                        return@Thread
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
                                (if (tail.isNotEmpty()) "\n\nWhat it said last:\n$tail" else "") +
                                (log?.let { "\n\nEverything it said is in ${it.path}" } ?: ""),
                        )
                        return@Thread
                    }
                    Thread.sleep(200)
                }
                if (!started.get() && !process.isAlive && process.exitValue() != 0) failed(process.exitValue())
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
class PlayerOutput(process: Process, log: File?) {
    private val last = ArrayDeque<String>()
    private val finished = java.util.concurrent.CountDownLatch(1)

    init {
        Thread({
            try {
                val writer = log?.let { runCatching { it.parentFile?.mkdirs(); it.bufferedWriter() }.getOrNull() }
                writer.use {
                    // mpv ends its status lines with a carriage return; reading lines splits on it too.
                    process.inputStream.bufferedReader().forEachLine { raw ->
                        val line = raw.trim()
                        if (line.isEmpty() || STATUS.any { line.startsWith(it) }) return@forEachLine
                        note(line)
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

    @Volatile private var hardwareDecoding = false
    @Volatile private var soundSince = 0L
    @Volatile private var picture = false

    /** What mpv's lines say about its start: hardware decoding asked for, the sound and the picture ready. */
    internal fun note(line: String) {
        when {
            line.startsWith("[vo/gpu] Loading hwdec driver") || line.startsWith("Using hardware decoding") -> hardwareDecoding = true
            line.startsWith("AO:") -> if (soundSince == 0L) soundSince = System.nanoTime()
            line.startsWith("VO:") -> picture = true
        }
    }

    /** mpv tried hardware decoding and has had its sound ready for [nanos] without a first picture. */
    fun stalledDecoding(nanos: Long, now: Long = System.nanoTime()): Boolean =
        hardwareDecoding && !picture && soundSince != 0L && now - soundSince > nanos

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

/** After this long with its sound ready but no picture, mpv's hardware decoding is taken to be stuck. */
private const val STALLED_DECODING_SECONDS = 12L

/** Set once hardware decoding got stuck: mpv then decodes without it until Forage quits. */
@Volatile
private var softwareDecoding = false

/** After this long without playing, mpv is taken to be stuck, and stopped. */
private const val GIVE_UP_SECONDS = 90L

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
 * but no video output ("VO:"), it had the video and couldn't open its window, which is about mpv
 * and the graphics setup, not the video.
 */
internal fun stuckExplanation(lines: List<String>, seconds: Long): String {
    val sound = lines.any { it.startsWith("AO:") }
    val window = lines.any { it.startsWith("VO:") }
    return if (sound && !window) {
        "mpv had the video but didn't open its window within $seconds seconds, so Forage stopped it. " +
            "That's mpv and your graphics setup rather than the video: if it keeps happening, run " +
            "mpv on any video in a terminal to see whether it opens a window there."
    } else {
        "mpv didn't start playing within $seconds seconds, so Forage stopped it. Try again; if it " +
            "keeps happening, what it said is below."
    }
}

/** What a player's last lines mean, where it's a known case worth explaining (the vault's site's cases); null otherwise. */
internal fun explainPlayerFailure(lines: List<String>): String? = forage.app.Edition.vaultSite?.explainPlayerFailure(lines)
