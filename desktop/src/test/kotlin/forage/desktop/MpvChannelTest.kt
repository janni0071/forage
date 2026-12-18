package forage.desktop

import forage.app.Watching
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Forage hears mpv over its control channel (a Unix socket on Linux, a named pipe on Windows):
 * where it is, and that it played to the end. Needs mpv, so it only runs where asked
 * (FORAGE_TEST_MPV=1: the Windows check in CI installs mpv for it); elsewhere it passes at once.
 */
class MpvChannelTest {
    @Test
    fun `mpv reports where it is and that it ended`() {
        if (System.getenv("FORAGE_TEST_MPV") != "1") return
        val mpv = MpvSetup.nativeMpv() ?: error("FORAGE_TEST_MPV is set, but there's no mpv")
        val socket = MpvWatcher.newSocket()
        val positions = CopyOnWriteArrayList<Pair<Long, Long>>()
        val closed = CountDownLatch(1)
        // A generated clip of six seconds: no file, no network, no window, no sound.
        val process = ProcessBuilder(
            mpv, "--no-config", "--vo=null", "--ao=null", "--idle=no", "--input-ipc-server=${socket.path}",
            "av://lavfi:testsrc=duration=6:rate=10",
        ).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
        try {
            MpvWatcher(socket, Watching(null, { seconds, duration -> positions += seconds to duration }, { closed.countDown() }), alive = process::isAlive).start()
            assertTrue(closed.await(60, TimeUnit.SECONDS), "mpv's channel never closed")
            assertTrue(positions.isNotEmpty(), "mpv said nothing over its channel")
            // Played to the end: the last report is the whole length (the six-second clip's last frame
            // starts at 5.9 s, so mpv counts five whole seconds or six).
            assertTrue(positions.last().second in 5L..6L, "length ${positions.last().second}")
            assertEquals(positions.last().second, positions.last().first)
        } finally {
            process.destroy()
        }
    }
}
