package forage.desktop

import forage.desktop.ui.PAGE_CONTROLS

import forage.core.source.Playback
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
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
 * Forage's window set aside for it), listened to and controlled over its JSON IPC. One connection
 * listens. Commands go another way, since a Windows pipe can't be written to while a read waits on
 * it: mpv answers every command and tells every connection its events, and it waits until what it
 * says is read (a Windows pipe holds next to nothing), so a connection nobody reads stops it
 * listening to that connection. On Linux and macOS commands go over a second connection whose
 * answers are read and dropped; on Windows each command opens a connection, waits for its answer
 * and closes it. The streams Forage already has ([Playback], as Android's player gets them)
 * play directly, without yt-dlp; where they fail, or where there are none (the vault site's embed
 * page), the video's page goes to yt-dlp as in mpv's own window.
 */
class EmbeddedMpv(
    private val wid: Long,
    private val playback: Playback,
    private val startAt: Long?,
    private val events: Events,
    private val log: File? = null,
    /** More options for mpv (for checks: what it logs). */
    private val extraArgs: List<String> = emptyList(),
) {
    /** For checks: the lines heard on the listening connection, and the answers to commands sent on Windows. */
    @Volatile internal var heard = 0
    internal val answers = java.util.concurrent.CopyOnWriteArrayList<String>()
    @Volatile internal var listenProblem: Throwable? = null
    /** What mpv says, on threads of its own. */
    interface Events {
        fun position(seconds: Double, duration: Double) {}
        fun paused(paused: Boolean) {}
        fun ended() {}
        /** The picture moves: it has started (or carried on after starting part-way). */
        fun started() {}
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
    /** Commands go one after another, off the caller's thread (on Windows each waits for its answer). */
    private val sending = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "mpv-embedded-commands").apply { isDaemon = true } }
    @Volatile private var requests = 0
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
        val polling = asks(socket)
        val mpv = MpvSetup.nativeMpv()
        // Forage's window is an X11 window (through XWayland under Wayland), and mpv can only draw
        // into it as an X11 client: under Wayland it would open a window of its own and ignore
        // --wid (seen on Pop!_OS). So it isn't told about Wayland at all.
        val base = if (mpv != null) listOf(mpv) else listOf("flatpak", "run", "--nosocket=wayland", MpvWatcher.flatpakAccess, Players.MPV_FLATPAK)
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
            // In the layout and at the size Forage gives ([controls]: on the page the box, in full
            // screen the bar) rather than shrinking with the page's player area (too small there,
            // seen on Pop!_OS), without window buttons (it's part of Forage's page) and without a
            // title (Forage's page has it; for a stream it would be the stream's address).
            // Appended, so anyone's own mpv settings still count.
            "--script-opts-append=osc-vidscale=no",
            "--script-opts-append=osc-layout=box",
            "--script-opts-append=osc-scalewindowed=${scaleText(PAGE_CONTROLS)}",
            "--script-opts-append=osc-windowcontrols=no",
            "--script-opts-append=osc-title= ",
            "--input-default-bindings=yes",
            "--input-vo-keyboard=yes",
            "--quiet",
        ) + listOfNotNull(if (polling) keysScript()?.let { "--script=${it.path}" } else null) + extraArgs + listOfNotNull(startAt?.takeIf { it > 0 }?.let { "--start=$it" }) + source
        val builder = ProcessBuilder(args).redirectErrorStream(true)
        if (mpv != null) MpvSetup.prepare(builder)
        builder.environment().remove("WAYLAND_DISPLAY")
        val started = runCatching { builder.start() }.getOrElse {
            return fail("mpv couldn't be started: ${it.message ?: it}", "")
        }
        process = started
        val output = PlayerOutput(started, log, header = "Started (in Forage's window): ${args.joinToString(" ")}")
        // On Windows a connection held open to listen stopped hearing mpv after a while (seen in CI:
        // the commands worked, the pause they caused never came back): there Forage asks instead.
        if (polling) Thread({ poll(socket, started) }, "mpv-embedded-poll").apply { isDaemon = true }.start()
        else Thread({ listen(socket, started) }, "mpv-embedded-listen").apply { isDaemon = true }.start()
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

    /** Whether commands can be sent (for checks). */
    internal val commandsReady: Boolean get() = commands != null || (pipe && socket != null)

    private val pipe get() = socket?.let(::asks) == true

    /**
     * mpv's controls: their layout (`box`, `bottombar`) and size, [scale] times their size in
     * pixels (with `osc-vidscale=no`, a size of their own rather than the video area's). Taken
     * while a video plays (seen with mpv 0.37).
     */
    fun controls(layout: String, scale: Double) {
        command("change-list", "script-opts", "append", "osc-layout=$layout")
        command("change-list", "script-opts", "append", "osc-scalewindowed=${scaleText(scale)}")
    }

    private fun scaleText(scale: Double) = "%.2f".format(java.util.Locale.ROOT, scale)

    /** Sends one command, e.g. `cycle pause`, after those before it; nothing once mpv is gone. */
    fun command(vararg words: Any) {
        val id = ++requests
        val line = JsonObject(
            mapOf(
                "command" to JsonArray(words.map { w -> if (w is Number) JsonPrimitive(w) else JsonPrimitive(w.toString()) }),
                "request_id" to JsonPrimitive(id),
            ),
        ).toString() + "\n"
        runCatching { sending.execute { send(line, id) } }
    }

    private fun send(line: String, id: Int) {
        runCatching {
            if (pipe) {
                // A connection of its own: the command, then lines until its answer, then closed.
                val socket = socket ?: return
                open(socket).use { channel ->
                    channel.write(java.nio.ByteBuffer.wrap(line.toByteArray()))
                    val reader = Channels.newInputStream(channel).bufferedReader()
                    val deadline = System.currentTimeMillis() + 5_000
                    while (System.currentTimeMillis() < deadline) {
                        val answer = reader.readLine() ?: break
                        answers += answer
                        if ("\"request_id\":$id" in answer.replace(" ", "")) break
                    }
                }
            } else {
                val channel = commands ?: return
                channel.write(java.nio.ByteBuffer.wrap(line.toByteArray()))
            }
        }.onFailure { lastCommandProblem = it }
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
            sending.shutdown()
            socket?.takeIf { !it.path.startsWith("\\\\.\\pipe\\") }?.delete()
        }.apply { isDaemon = true }.start()
    }

    /**
     * Windows: twice a second, over a connection of its own, how far mpv is, how long the video,
     * whether it's paused or at its end, the picture's shape, and the keys Forage takes over
     * (counted in mpv's `user-data` by [keysScript]: a key binding alone can't count there). Told
     * as [handle] is.
     */
    private fun poll(socket: File, process: Process) {
        connect(socket, process)?.close() ?: return
        val properties = listOf("time-pos", "duration", "pause", "eof-reached", "video-params/aspect", "user-data/forage-fs", "user-data/forage-esc")
        var paused: Boolean? = null
        val presses = HashMap<String, Long>()
        while (!stopped && process.isAlive) {
            val values = runCatching { ask(socket, properties) }.getOrNull()
            if (values != null) {
                for ((property, value) in values) {
                    when (property) {
                        // Told only when it changes, as events would.
                        "pause" -> (value as? JsonPrimitive)?.booleanOrNull?.let { if (it != paused) { paused = it; handle(change(property, value)) } }
                        "user-data/forage-fs", "user-data/forage-esc" -> {
                            // Not there until the first press.
                            val count = (value as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.toLong() ?: 0L
                            val before = presses.put(property, count)
                            if (before != null && count > before) {
                                handle("""{"event":"client-message","args":["${if (property.endsWith("fs")) "forage-fullscreen" else "forage-escape"}"]}""")
                            }
                        }
                        else -> handle(change(property, value))
                    }
                }
            }
            Thread.sleep(POLL_MILLIS)
        }
    }

    private fun change(property: String, value: kotlinx.serialization.json.JsonElement) =
        JsonObject(mapOf("event" to JsonPrimitive("property-change"), "name" to JsonPrimitive(property), "data" to value)).toString()

    /** Asks for [properties] over a connection of their own; each one's value (JSON null where mpv has none yet). */
    private fun ask(socket: File, properties: List<String>): Map<String, kotlinx.serialization.json.JsonElement> {
        val ids = properties.indices.associateBy { 10_000 + it }
        val values = HashMap<String, kotlinx.serialization.json.JsonElement>()
        open(socket).use { channel ->
            val batch = properties.withIndex().joinToString("") { (i, p) -> """{"command":["get_property","$p"],"request_id":${10_000 + i}}""" + "\n" }
            channel.write(java.nio.ByteBuffer.wrap(batch.toByteArray()))
            val reader = Channels.newInputStream(channel).bufferedReader()
            val deadline = System.currentTimeMillis() + 2_000
            while (values.size < properties.size && System.currentTimeMillis() < deadline) {
                val line = reader.readLine() ?: break
                val answer = runCatching { Json.parseToJsonElement(line).jsonObject }.getOrNull() ?: continue
                val id = (answer["request_id"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: continue
                val index = ids[id] ?: continue
                values[properties[index]] = if ((answer["error"] as? JsonPrimitive)?.contentOrNull == "success") answer["data"] ?: JsonNull else JsonNull
            }
        }
        return values
    }

    /** Whether Forage asks mpv rather than listens (see [poll]): on Windows. */
    private fun asks(socket: File) = socket.path.startsWith("\\\\.\\pipe\\") || System.getProperty("forage.mpv.poll") == "true"

    /** A connection of its own to mpv: its named pipe on Windows, else its Unix socket. */
    private fun open(socket: File): ByteChannel =
        if (socket.path.startsWith("\\\\.\\pipe\\")) RandomAccessFile(socket.path, "rw").channel
        else SocketChannel.open(StandardProtocolFamily.UNIX).apply { connect(UnixDomainSocketAddress.of(socket.toPath())) }

    private fun listen(socket: File, process: Process) {
        val listening = connect(socket, process) ?: return
        // On Windows each command connects on its own (see [send]); elsewhere one connection,
        // its answers read and dropped so mpv never waits on it.
        if (!socket.path.startsWith("\\\\.\\pipe\\")) {
            commands = connect(socket, process)?.also { channel ->
                Thread({
                    runCatching { Channels.newInputStream(channel).bufferedReader().lineSequence().forEach { } }
                }, "mpv-embedded-answers").apply { isDaemon = true }.start()
            }
        }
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
        } catch (e: Exception) {
            // mpv closed: it's done.
            listenProblem = e
        }
    }

    /** The first position heard, and whether [Events.started] was said. */
    private var firstPosition: Double? = null
    private var told = false

    private fun moving() {
        if (told) return
        told = true
        events.started()
    }

    internal fun handle(line: String) {
        heard++
        val message = runCatching { Json.parseToJsonElement(line).jsonObject }.getOrNull() ?: return
        when (message["event"]?.jsonPrimitive?.contentOrNull) {
            "property-change" -> {
                val data = message["data"] as? JsonPrimitive
                when (message["name"]?.jsonPrimitive?.contentOrNull) {
                    "time-pos" -> data?.doubleOrNull?.let {
                        seconds = it
                        if (!started && it > 0) started = true
                        // Moving on from where it first was: the picture is there.
                        val first = firstPosition ?: it.also { f -> firstPosition = f }
                        if (it != first) moving()
                        if (duration > 0) events.position(it, duration)
                    }
                    "duration" -> data?.doubleOrNull?.let { duration = it }
                    "pause" -> data?.booleanOrNull?.let(events::paused)
                    "eof-reached" -> if (data?.booleanOrNull == true) events.ended()
                    "video-params/aspect" -> data?.doubleOrNull?.takeIf { it > 0 }?.let { events.shape(it.toFloat()) }
                }
            }
            // mpv says it's playing (from the start, or after going to where it was left off).
            "playback-restart" -> moving()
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

    private companion object {
        /** How often Forage asks mpv on Windows (see [poll]). */
        const val POLL_MILLIS = 500L

        /**
         * A small mpv script (Lua, which mpv's builds include) counting presses of the keys Forage
         * takes over into `user-data`, for [poll] to read. Written once, next to mpv's sockets.
         */
        @Volatile private var script: File? = null

        fun keysScript(): File? = script ?: runCatching {
            File(System.getProperty("java.io.tmpdir"), "forage-mpv-keys.lua").apply {
                writeText(
                    """
                    local function press(name)
                        local key = "user-data/forage-" .. name
                        mp.set_property_native(key, (mp.get_property_native(key) or 0) + 1)
                    end
                    mp.add_forced_key_binding("f", "forage-fullscreen", function() press("fs") end)
                    mp.add_forced_key_binding("MBTN_LEFT_DBL", "forage-fullscreen-click", function() press("fs") end)
                    mp.add_forced_key_binding("ESC", "forage-escape", function() press("esc") end)
                    """.trimIndent() + "\n",
                )
            }.also { script = it }
        }.getOrNull()
    }
}
