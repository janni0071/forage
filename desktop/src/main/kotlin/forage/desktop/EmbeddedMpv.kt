package forage.desktop

import forage.core.source.Playback
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.RandomAccessFile
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.ByteChannel
import java.nio.channels.Channels
import java.nio.channels.SocketChannel
import java.util.concurrent.TimeUnit

/**
 * mpv playing inside Forage's window: drawing into the native window [wid] (`--wid`, a part of
 * Forage's window set aside for it), controlled and listened to over its JSON IPC (two
 * connections, one to listen and one to command, since a Windows pipe can't be written to while a
 * read waits on it). The streams Forage already has ([Playback], as Android's player gets them)
 * play directly, without yt-dlp; where they fail, or where there are none (the vault site's embed
 * page), the video's page goes to yt-dlp as in mpv's own window.
 */
class EmbeddedMpv(
    private val wid: Long,
    private val playback: Playback,
    private val startAt: Long?,
    private val events: Events,
    private val log: File? = null,
) {
    /** What mpv says, on threads of its own. */
    interface Events {
        fun position(seconds: Double, duration: Double) {}
        fun paused(paused: Boolean) {}
        fun ended() {}
        /** Its picture's shape (width over height), once known. */
        fun shape(aspect: Float) {}
        /** The full-screen key or a double click (mpv can't fill the screen from inside Forage's window). */
        fun fullscreen() {}
        /** Escape, to leave full screen. */
        fun escape() {}
        /** It quit before playing, after trying the page too: why, and what it said. */
        fun failed(summary: String, details: String) {}
    }

    @Volatile private var process: Process? = null
    @Volatile private var stopped = false
    @Volatile private var started = false
    @Volatile private var commands: ByteChannel? = null
    private var socket: File? = null
    @Volatile var seconds: Double = 0.0
        private set
    @Volatile var duration: Double = 0.0
        private set

    /** Starts mpv: the streams first; the page through yt-dlp where they fail or there are none. */
    fun start() {
        val direct = playback.videoUrl != null
        launch(if (direct) streamArgs() else pageArgs() ?: return fail("Nothing to play", ""), canFallBack = direct)
    }

    private fun launch(source: List<String>, canFallBack: Boolean) {
        if (stopped) return
        val socket = MpvWatcher.newSocket().also { this.socket = it }
        val mpv = MpvSetup.nativeMpv()
        val base = if (mpv != null) listOf(mpv) else listOf("flatpak", "run", MpvWatcher.flatpakAccess, Players.MPV_FLATPAK)
        val args = base + listOf(
            "--wid=$wid",
            "--input-ipc-server=${socket.path}",
            // Stays on the last picture at the end, so the end is reported and the page doesn't jump.
            "--keep-open=yes",
            "--force-window=yes",
            "--idle=no",
            "--hwdec=auto-safe",
            // mpv's own controls over the video (Forage can't draw over it), shown on mouse movement.
            "--osc=yes",
            "--input-default-bindings=yes",
            "--input-vo-keyboard=yes",
            "--quiet",
        ) + listOfNotNull(startAt?.takeIf { it > 0 }?.let { "--start=$it" }) + source
        val builder = ProcessBuilder(args).redirectErrorStream(true)
        if (mpv != null) MpvSetup.prepare(builder)
        val started = runCatching { builder.start() }.getOrElse {
            return fail("mpv couldn't be started: ${it.message ?: it}", "")
        }
        process = started
        val output = PlayerOutput(started, log, header = "Started (in Forage's window): ${args.joinToString(" ")}")
        Thread({ listen(socket, started) }, "mpv-embedded-listen").apply { isDaemon = true }.start()
        Thread({
            started.waitFor()
            if (stopped || this.started) return@Thread
            // Quit before it played: the streams once more as the page, through yt-dlp, else said.
            val fallback = if (canFallBack) pageArgs() else null
            if (fallback != null) {
                launch(fallback, canFallBack = false)
            } else {
                val lines = output.tail()
                fail(playerFailureSummary("mpv", lines, 1), lines.joinToString("\n"))
            }
        }, "mpv-embedded-wait").apply { isDaemon = true }.start()
    }

    /** The streams as they are: the picture, the sound beside it, and the headers they want. */
    private fun streamArgs(): List<String> = buildList {
        playback.headers["User-Agent"]?.let { add("--user-agent=$it") }
        val others = playback.headers.filterKeys { it != "User-Agent" }
        // mpv's list option splits on commas: commas in a value are escaped.
        if (others.isNotEmpty()) add("--http-header-fields=" + others.entries.joinToString(",") { (k, v) -> "$k: ${v.replace(",", "\\,")}" })
        playback.audioUrl?.let { add("--audio-file=$it") }
        // Subtitles to switch on from mpv's controls; none shown unless chosen.
        playback.subtitles.forEach { add("--sub-file=${it.url}") }
        if (playback.subtitles.isNotEmpty()) add("--sid=no")
        add(playback.videoUrl!!)
    }

    /** The video's page for yt-dlp (as in mpv's own window), H.264 first where it starts part-way. */
    private fun pageArgs(): List<String>? {
        val page = playback.watchUrl ?: playback.embedUrl ?: return null
        return Players.MPV_ARGS.filter { it.startsWith("--ytdl-format") } + Players.startArgs(startAt) + page
    }

    private fun fail(summary: String, details: String) {
        if (!stopped) events.failed(summary, details)
    }

    /** Whether the connection for commands is open (for checks). */
    internal val commandsReady: Boolean get() = commands != null

    /** Sends one command, e.g. `cycle pause`; nothing once mpv is gone. */
    fun command(vararg words: Any) {
        val channel = commands ?: return
        val line = JsonObject(mapOf("command" to JsonArray(words.map { w -> if (w is Number) JsonPrimitive(w) else JsonPrimitive(w.toString()) }))).toString() + "\n"
        runCatching { synchronized(channel) { channel.write(java.nio.ByteBuffer.wrap(line.toByteArray())) } }
            .onFailure { lastCommandProblem = it }
    }

    /** Why the last command couldn't be sent, if it couldn't (for checks). */
    @Volatile internal var lastCommandProblem: Throwable? = null

    /** Stops it and lets the window go. */
    fun stop() {
        stopped = true
        command("quit")
        val p = process ?: return
        Thread {
            if (!p.waitFor(2, TimeUnit.SECONDS)) p.destroy()
            if (!p.waitFor(2, TimeUnit.SECONDS)) p.destroyForcibly()
            runCatching { commands?.close() }
            socket?.takeIf { !it.path.startsWith("\\\\.\\pipe\\") }?.delete()
        }.apply { isDaemon = true }.start()
    }

    private fun listen(socket: File, process: Process) {
        val listening = connect(socket, process) ?: return
        commands = connect(socket, process)
        try {
            listening.use { channel ->
                val out = Channels.newWriter(channel, Charsets.UTF_8)
                val observe = listOf("time-pos", "duration", "pause", "eof-reached", "video-params/aspect")
                observe.forEachIndexed { i, property -> out.write("""{"command":["observe_property",${i + 1},"$property"]}""" + "\n") }
                out.flush()
                // Keys Forage takes over: full screen is Forage's window's, and Escape leaves it.
                for ((key, message) in listOf("f" to "forage-fullscreen", "MBTN_LEFT_DBL" to "forage-fullscreen", "ESC" to "forage-escape")) {
                    command("keybind", key, "script-message $message")
                }
                Channels.newReader(channel, Charsets.UTF_8).buffered().lineSequence().forEach(::handle)
            }
        } catch (_: Exception) {
            // mpv closed: it's done.
        }
    }

    internal fun handle(line: String) {
        val message = runCatching { Json.parseToJsonElement(line).jsonObject }.getOrNull() ?: return
        when (message["event"]?.jsonPrimitive?.contentOrNull) {
            "property-change" -> {
                val data = message["data"] as? JsonPrimitive
                when (message["name"]?.jsonPrimitive?.contentOrNull) {
                    "time-pos" -> data?.doubleOrNull?.let {
                        seconds = it
                        if (!started && it > 0) started = true
                        if (duration > 0) events.position(it, duration)
                    }
                    "duration" -> data?.doubleOrNull?.let { duration = it }
                    "pause" -> data?.booleanOrNull?.let(events::paused)
                    "eof-reached" -> if (data?.booleanOrNull == true) events.ended()
                    "video-params/aspect" -> data?.doubleOrNull?.takeIf { it > 0 }?.let { events.shape(it.toFloat()) }
                }
            }
            "client-message" -> when ((message["args"] as? JsonArray)?.firstOrNull()?.jsonPrimitive?.contentOrNull) {
                "forage-fullscreen" -> events.fullscreen()
                "forage-escape" -> events.escape()
            }
        }
    }

    /** Once mpv has made its socket (on Windows a named pipe); null when it quit (or was stopped) first. */
    private fun connect(socket: File, process: Process): ByteChannel? {
        val pipe = socket.path.startsWith("\\\\.\\pipe\\")
        val deadline = System.currentTimeMillis() + 60_000
        while (System.currentTimeMillis() < deadline && !stopped) {
            if (pipe) {
                runCatching { return RandomAccessFile(socket.path, "rw").channel }
            } else if (socket.exists()) {
                runCatching { return SocketChannel.open(StandardProtocolFamily.UNIX).apply { connect(UnixDomainSocketAddress.of(socket.toPath())) } }
            }
            if (!process.isAlive) return null
            Thread.sleep(100)
        }
        return null
    }
}
