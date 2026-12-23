package forage.desktop

import forage.app.AppModel
import forage.app.Models
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * New uploads of those with a bell, looked for with Forage closed (Linux): a systemd timer of the
 * user's runs the installed Forage with [ARG] every half hour (and a few minutes after logging in),
 * which looks, notifies (a click opens the video in Forage) and quits, without a window. Forage sets
 * the timer up while anyone has a bell ([schedule]), and takes it away when nobody has one. While
 * Forage is open it looks itself, so the timer's run then does nothing.
 */
object BackgroundCheck {
    /** Forage started with this looks for new uploads and quits. */
    const val ARG = "--check-uploads"

    private const val UNIT = "forage-uploads"

    /** The look itself, in a Forage started by the timer. */
    fun run(dataDir: File) {
        // No window, no X11: nothing of the screen is touched.
        System.setProperty("java.awt.headless", "true")
        // The open Forage looks for itself.
        if (SingleInstance.running(dataDir)) return
        if (!File(dataDir, "forage.db").isFile) return
        DesktopNotices.detached = true
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val model = AppModel(dataDir, scope, Dispatchers.IO, DesktopStorage.plain(dataDir), Models(dataDir, DesktopPlatform), DesktopPlatform)
        try {
            runBlocking {
                model.reload(refresh = false)
                model.checkBells()
            }
        } finally {
            model.close()
        }
    }

    /** The installed Forage's launcher (`/opt/forage-full/bin/Forage`); null when run otherwise (from a build). */
    internal val launcher: String? get() = System.getProperty("jpackage.app-path")?.takeIf { File(it).canExecute() }

    @Volatile private var scheduled: Boolean? = null

    /**
     * Sets the timer up while [on] (someone has a bell), else takes it away. On Linux, for an
     * installed Forage; once per state while Forage runs.
     */
    fun schedule(on: Boolean) {
        if (Programs.windows || "linux" !in System.getProperty("os.name").lowercase()) return
        if (scheduled == on) return
        val launcher = launcher ?: return
        if (Programs.find("systemctl") == null) return
        scheduled = on
        val dir = File(System.getenv("XDG_CONFIG_HOME") ?: (System.getProperty("user.home") + "/.config"), "systemd/user")
        val service = File(dir, "$UNIT.service")
        val timer = File(dir, "$UNIT.timer")
        runCatching {
            if (on) {
                dir.mkdirs()
                service.writeText(serviceUnit(launcher))
                timer.writeText(TIMER_UNIT)
                systemctl("daemon-reload")
                systemctl("enable", "--now", "$UNIT.timer")
            } else if (timer.exists() || service.exists()) {
                systemctl("disable", "--now", "$UNIT.timer")
                timer.delete()
                service.delete()
                systemctl("daemon-reload")
            }
        }
    }

    private fun systemctl(vararg args: String) {
        ProcessBuilder(listOf("systemctl", "--user") + args).redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor(20, TimeUnit.SECONDS)
    }

    /**
     * The look, as a one-off run. Its notifications wait for a click in processes of their own, which
     * outlive it (KillMode=process): a click then opens the video in Forage.
     */
    internal fun serviceUnit(launcher: String) = """
        [Unit]
        Description=Forage: look for new uploads of those you follow with a bell

        [Service]
        Type=oneshot
        ExecStart="$launcher" $ARG
        KillMode=process
        Nice=10
    """.trimIndent() + "\n"

    /** A few minutes after logging in, then every half hour. */
    internal val TIMER_UNIT = """
        [Unit]
        Description=Forage: new uploads of those you follow with a bell, with Forage closed

        [Timer]
        OnStartupSec=3min
        OnUnitActiveSec=30min
        AccuracySec=1min

        [Install]
        WantedBy=timers.target
    """.trimIndent() + "\n"
}
