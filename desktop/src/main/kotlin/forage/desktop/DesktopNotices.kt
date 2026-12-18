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
            notifySend != null -> shown.forEach { u -> Thread({ runCatching { notifyLinux(notifySend!!, u) } }, "forage-notice").apply { isDaemon = true }.start() }
            traySupported -> shown.forEach { u -> runCatching { notifyTray(u) } }
        }
    }

    /**
     * One notification through `notify-send`, waiting for a click (its default action, or Watch)
     * to open the video. Versions too old for actions (before libnotify 0.7.9) show it without.
     */
    private fun notifyLinux(program: String, upload: NewUpload) {
        val picture = upload.pictureUrl?.let(::download)
        val base = buildList {
            add(program)
            add("--app-name=Forage")
            appIcon()?.let { add("--icon=${it.path}") }
            add("--hint=string:desktop-entry:$windowClass")
            picture?.let { add("--hint=string:image-path:${it.toURI()}") }
        }
        val text = listOf(heading(upload), upload.video.title)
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
        icon.displayMessage(heading(upload), upload.video.title, java.awt.TrayIcon.MessageType.NONE)
    }

    private fun heading(upload: NewUpload) = "${upload.creator} uploaded"

    /** The icon the Linux package installs beside Forage (`/opt/forage/lib/Forage.png`), if this is an installed Forage. */
    private fun appIcon(): File? {
        val launcher = System.getProperty("jpackage.app-path") ?: return null
        return File(launcher).parentFile?.parentFile?.resolve("lib/Forage.png")?.takeIf { it.isFile }
    }

    /** The video's picture in a temporary file, for the notification; null if it doesn't come. */
    private fun download(url: String): File? = runCatching {
        val connection = java.net.URI(url).toURL().openConnection().apply {
            connectTimeout = 10_000
            readTimeout = 10_000
        }
        val file = File.createTempFile("forage-notice", ".jpg").apply { deleteOnExit() }
        connection.getInputStream().use { input -> file.outputStream().use { input.copyTo(it) } }
        file
    }.getOrNull()

    private const val MAX_AT_ONCE = 5
}
