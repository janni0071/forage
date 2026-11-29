package forage.desktop

import forage.app.Player
import forage.app.Player.BROWSER
import forage.app.Player.FREETUBE
import forage.app.Player.MPV
import forage.core.PlatformId
import forage.core.Platforms
import java.awt.Desktop
import java.io.File
import java.net.URI

/** Starting the desktop players: FreeTube and mpv as programs (or Flatpaks), the browser through Java. */
object Players {
    /** How this player would be started, or why it can't be. */
    sealed interface Launch {
        data class Command(val args: List<String>) : Launch
        data class Unavailable(val reason: String) : Launch
    }

    /** [mpvArgs] go to mpv before the link (to report back, say). */
    fun launch(player: Player, url: String, extraMpvArgs: List<String> = emptyList()): Launch = when (player) {
        FREETUBE -> onPath("freetube")?.let { Launch.Command(listOf(it, url)) }
            ?: flatpak(FREETUBE_FLATPAK, url)
            ?: Launch.Unavailable("not installed")
        MPV -> {
            val mpvArgs = MPV_ARGS + extraMpvArgs
            val mpv = onPath("mpv")
            // mpv hands YouTube links to yt-dlp; without it, it quits without playing anything.
            val ytdlp = MpvSetup.ytDlp()
            when {
                mpv != null && ytdlp != null -> Launch.Command(listOf(mpv) + mpvArgs + url)
                // The Flatpak build ships its own yt-dlp; its sandbox is opened to where the socket goes.
                else -> flatpak(MPV_FLATPAK, url, mpvArgs, listOf(MpvWatcher.flatpakAccess).takeIf { extraMpvArgs.isNotEmpty() }.orEmpty())
                    ?: if (mpv != null) Launch.Unavailable("needs yt-dlp") else Launch.Unavailable("not installed")
            }
        }
        // Android's choices; the desktop treats them as the browser.
        BROWSER, Player.IN_APP, Player.OTHER_APP -> Launch.Command(emptyList())
    }

    /** Null when the player can be used, otherwise a short reason. */
    fun problem(player: Player): String? = (launch(player, "x") as? Launch.Unavailable)?.reason

    /**
     * Anything but AV1 where YouTube has it (VP9 or H.264, as good or nearly): graphics cards'
     * AV1 decoders are young, and one that fails takes FFmpeg down with it ("Assertion ... failed
     * at libavcodec/decode.c"), so the video never plays. Where there's nothing else, AV1 it is.
     */
    internal val MPV_ARGS = listOf(
        // No status line redrawn several times a second: what it says is then what matters.
        "--quiet",
        // How it opens its window, step by step: where that hangs, the log shows it.
        "--msg-level=vo=v,ytdl_hook=v",
        "--ytdl-format=$FORMATS")

    private const val FORMATS = "bestvideo[vcodec!^=av01]+bestaudio/best[vcodec!^=av01]/bestvideo+bestaudio/best"

    /**
     * Resuming (`--start`), H.264 first: YouTube's VP9 of a long video could be started at the
     * beginning but not an hour in (seen at 1:07:15 of a 1:30 video: the sound came, the first
     * picture never did, with or without hardware decoding), where its H.264 played at once.
     * H.264 goes up to 1080p on YouTube. Later on mpv's command line, so it wins over [MPV_ARGS].
     */
    internal const val RESUME_FORMAT = "--ytdl-format=bestvideo[vcodec^=avc1]+bestaudio/$FORMATS"

    /** What mpv gets on top of [MPV_ARGS] for where it starts: nothing from the beginning. */
    fun startArgs(startAt: Long?): List<String> = if (startAt != null && startAt > 0) listOf(RESUME_FORMAT) else emptyList()

    private const val FREETUBE_FLATPAK = "io.freetubeapp.FreeTube"
    const val MPV_FLATPAK = "io.mpv.Mpv"

    /**
     * Opens [url], the link to [id], in [player]. FreeTube is for YouTube; mpv plays whatever its
     * yt-dlp knows (YouTube and Pornhub both). The rest opens in the browser. Returns the started process, so the caller can report
     * it if it quits with an error; null for the browser. Throws with a readable message when
     * the player can't be started at all.
     */
    fun open(player: Player, id: PlatformId, url: String, mpvArgs: List<String> = emptyList()): Process? {
        val player = if (id.platform == Platforms.YOUTUBE || player == MPV) player else BROWSER
        if (player == BROWSER) {
            if (!Desktop.isDesktopSupported() || !Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                error("This system can't open a browser from Java; copy the link instead: $url")
            }
            Desktop.getDesktop().browse(URI(url))
            return null
        }
        return when (val launch = launch(player, url, mpvArgs)) {
            is Launch.Unavailable -> error(
                when (launch.reason) {
                    "needs yt-dlp" -> "mpv needs yt-dlp to play videos: Settings, Playback, sets it up with one click."
                    else -> "${player.label} isn't installed"
                }
            )
            // Its output is read as it comes (see PlayerOutput): kept in memory, and in the log
            // where there is one.
            is Launch.Command -> ProcessBuilder(launch.args).redirectErrorStream(true).also {
                // A native mpv finds Forage's own yt-dlp (and yt-dlp its Deno) first on its PATH.
                if (player == MPV && launch.args.first() != "flatpak") MpvSetup.prepare(it)
            }.start()
        }
    }

    private fun flatpak(app: String, url: String, args: List<String> = emptyList(), access: List<String> = emptyList()): Launch? =
        if (flatpakHas(app)) Launch.Command(listOf("flatpak", "run") + access + app + args + url) else null

    private fun onPath(name: String): String? =
        System.getenv("PATH").orEmpty().split(File.pathSeparator)
            .map { File(it, name) }
            .firstOrNull { it.isFile && it.canExecute() }?.path

    private val flatpaks = HashMap<String, Boolean>()

    /** After installing a Flatpak, so it's looked for again. */
    fun forgetFlatpaks() = synchronized(flatpaks) { flatpaks.clear() }

    fun flatpakHas(app: String): Boolean = synchronized(flatpaks) {
        flatpaks.getOrPut(app) {
            onPath("flatpak") != null && runCatching {
                ProcessBuilder("flatpak", "info", app).redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor() == 0
            }.getOrDefault(false)
        }
    }
}
