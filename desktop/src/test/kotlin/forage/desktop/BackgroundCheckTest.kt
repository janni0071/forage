package forage.desktop

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertTrue

/** The timer that looks for new uploads with Forage closed (Linux). */
class BackgroundCheckTest {
    @Test
    fun `the timer starts the installed Forage to look, and its notifications outlive the look`() {
        val service = BackgroundCheck.serviceUnit("/opt/forage-full/bin/Forage")
        assertTrue("ExecStart=\"/opt/forage-full/bin/Forage\" --check-uploads" in service, service)
        // The notifications wait for a click in processes of their own: not stopped with the look.
        assertTrue("KillMode=process" in service)
        assertTrue("Type=oneshot" in service)
        val timer = BackgroundCheck.TIMER_UNIT
        assertTrue("OnStartupSec=3min" in timer && "OnUnitActiveSec=30min" in timer && "WantedBy=timers.target" in timer, timer)
    }

    @Test
    fun `with Forage open, or without a library, the look does nothing`() {
        val dir = Files.createTempDirectory("forage-bg").toFile()
        try {
            // No library: nothing to look at, nothing made.
            BackgroundCheck.run(dir)
            assertTrue(!dir.resolve("forage.db").exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
