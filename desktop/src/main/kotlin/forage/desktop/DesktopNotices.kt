package forage.desktop

import forage.app.NewUpload
import forage.app.UploadNotices
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * New uploads as the computer's own notifications, while Forage is open. On Linux through
 * `notify-send` (the desktop's notification service, with the video's picture, and a click opening
 * the video in Forage); elsewhere (Windows) through the system tray, whose notification opens the
 * video too. Where there's neither, none: the model then says this computer can't show them.
 */
internal object DesktopNotices : UploadNotices {
    /** Opens a video's link in Forage, as a link handed over from outside would; set once the window is up. */
    @Volatile
    var onOpen: (String) -> Unit = {}

    /**
     * True in a Forage started only to look ([BackgroundCheck]), which quits right after: each
     * notification then waits for its click in a process of its own, which starts Forage with the
     * video's link.
     */
    @Volatile
    var detached = false

    private val linux = "linux" in System.getProperty("os.name").lowercase()
    private val notifySend: String? by lazy { if (linux) Programs.find("notify-send") else null }
    private val traySupported: Boolean by lazy { runCatching { java.awt.SystemTray.isSupported() }.getOrDefault(false) }

    /** Whether this computer can show them at all. */
    val available: Boolean get() = notifySend != null || traySupported

    override val allowed: Boolean get() = available

    override fun show(uploads: List<NewUpload>) {
        // A handful at most: the rest are in Subscriptions.
        val shown = uploads.take(MAX_AT_ONCE)
        when {
            notifySend != null && detached -> shown.forEach { u -> runCatching { notifyDetached(notifySend!!, u) } }
            notifySend != null -> shown.forEach { u -> Thread({ runCatching { notifyLinux(notifySend!!, u) } }, "forage-notice").apply { isDaemon = true }.start() }
            traySupported -> shown.forEach { u -> runCatching { notifyTray(u) } }
        }
    }

    /**
     * One notification through `notify-send`, waiting for a click (its default action, or Watch)
     * to open the video. Versions too old for actions (before libnotify 0.7.9) show it without.
     */
    /** With Forage closed (Linux, a background check's): the timer looks while there's a bell. */
    override fun checkInBackground(on: Boolean) = BackgroundCheck.schedule(on)

    /** notify-send's options for [upload]'s notification, before its actions and text. */
    private fun baseArgs(program: String, picture: File?) = buildList {
        add(program)
        add("--app-name=Forage")
        appIcon()?.let { add("--icon=${it.path}") }
        add("--hint=string:desktop-entry:$windowClass")
        picture?.let { add("--hint=string:image-path:${it.toURI()}") }
    }

    /** Whether this notify-send has actions and waits for them (libnotify 0.7.9 and later). */
    private val actions: Boolean by lazy {
        val program = notifySend ?: return@lazy false
        runCatching {
            val help = ProcessBuilder(program, "--help").redirectErrorStream(true).start()
            val text = help.inputStream.bufferedReader().readText()
            help.waitFor(5, TimeUnit.SECONDS)
            "--action" in text
        }.getOrDefault(false)
    }

    /**
     * One notification from a Forage that quits right after: notify-send waits for a click in a
     * session of its own (setsid), and on one starts the installed Forage with the video's link
     * (handed to Forage if it's open by then). The picture stays in Forage's cache for the
     * notification to show; old ones are cleared at the next look.
     */
    private fun notifyDetached(program: String, upload: NewUpload) {
        val picture = upload.pictureUrl?.let { download(it, keep = true) }
        val launcher = BackgroundCheck.launcher
        val clickable = actions && launcher != null
        val args = baseArgs(program, picture) + (if (clickable) listOf("--action=default=Watch", "--action=watch=Watch", "--wait") else emptyList()) +
            listOf(upload.video.title, upload.creator)
        // The notification's command comes in as the script's arguments: nothing is quoted into the script.
        val script = if (clickable) "a=\$(\"\$@\" 2>/dev/null); case \"\$a\" in *default*|*watch*) exec \"\$FORAGE_LAUNCHER\" \"\$FORAGE_LINK\" ;; esac"
        else "exec \"\$@\""
        val command = listOfNotNull(Programs.find("setsid")) + listOf("sh", "-c", script, "sh") + args
        ProcessBuilder(command).apply {
            environment()["FORAGE_LAUNCHER"] = launcher.orEmpty()
            environment()["FORAGE_LINK"] = upload.link
            redirectOutput(ProcessBuilder.Redirect.DISCARD)
            redirectError(ProcessBuilder.Redirect.DISCARD)
        }.start()
    }

    private fun notifyLinux(program: String, upload: NewUpload) {
        val picture = upload.pictureUrl?.let(::download)
        val base = baseArgs(program, picture)
        val text = listOf(upload.video.title, upload.creator)
        val withActions = base + listOf("--action=default=Watch", "--action=watch=Watch", "--wait") + text
        val process = ProcessBuilder(withActions).redirectErrorStream(true).start()
        // Waits as long as the notification is up: till it's clicked, closed, or a day has gone by.
        val finished = process.waitFor(1, TimeUnit.DAYS)
        if (!finished) {
            process.destroy()
            return
        }
        val answer = process.inputStream.bufferedReader().readText().trim()
        when {
            answer.lines().any { it.trim() == "default" || it.trim() == "watch" } -> onOpen(upload.link)
            process.exitValue() != 0 && "action" in answer.lowercase() -> ProcessBuilder(base + text).start().waitFor(10, TimeUnit.SECONDS)
        }
        picture?.delete()
    }

    private var tray: java.awt.TrayIcon? = null

    /** The link of the tray's last notification: clicking it opens that. */
    @Volatile
    private var lastLink: String? = null

    private fun notifyTray(upload: NewUpload) {
        val icon = synchronized(this) {
            tray ?: run {
                val image = javax.imageio.ImageIO.read(DesktopNotices::class.java.classLoader.getResource("forage.png"))
                java.awt.TrayIcon(image, "Forage").apply {
                    isImageAutoSize = true
                    addActionListener { lastLink?.let(onOpen) }
                    java.awt.SystemTray.getSystemTray().add(this)
                }.also { tray = it }
            }
        }
        lastLink = upload.link
        icon.displayMessage(upload.video.title, upload.creator, java.awt.TrayIcon.MessageType.NONE)
    }

    /** The icon the Linux package installs beside Forage (`/opt/forage/lib/Forage.png`), if this is an installed Forage. */
    private fun appIcon(): File? {
        val launcher = System.getProperty("jpackage.app-path") ?: return null
        return File(launcher).parentFile?.parentFile?.resolve("lib/Forage.png")?.takeIf { it.isFile }
    }

    /**
     * The video's picture in a file, for the notification; null if it doesn't come. [keep]: in
     * Forage's cache, outliving this Forage (a background check's), old ones cleared now; else a
     * temporary file gone when Forage quits.
     */
    private fun download(url: String, keep: Boolean = false): File? = runCatching {
        val connection = java.net.URI(url).toURL().openConnection().apply {
            connectTimeout = 10_000
            readTimeout = 10_000
        }
        val file = if (keep) {
            val dir = File(System.getenv("XDG_CACHE_HOME") ?: (System.getProperty("user.home") + "/.cache"), "forage/notices").apply { mkdirs() }
            val old = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(2)
            dir.listFiles()?.filter { it.lastModified() < old }?.forEach { it.delete() }
            File.createTempFile("notice", ".jpg", dir)
        } else File.createTempFile("forage-notice", ".jpg").apply { deleteOnExit() }
        connection.getInputStream().use { input -> file.outputStream().use { input.copyTo(it) } }
        file
    }.getOrNull()

    private const val MAX_AT_ONCE = 5
}
