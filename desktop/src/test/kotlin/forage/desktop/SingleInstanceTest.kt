package forage.desktop

import java.nio.file.Files
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** A second start hands its link to the Forage already running, and only to that one. */
class SingleInstanceTest {
    @Test
    fun `a later start hands its link over, and none is taken when nothing runs`() {
        val dir = Files.createTempDirectory("single").toFile()
        try {
            // Nothing runs yet: this start carries on itself.
            assertFalse(SingleInstance.handOver(dir, "forage://x"))
            val received = LinkedBlockingQueue<String>()
            val listening = assertNotNull(SingleInstance.listen(dir) { received.put(it) })
            assertTrue(SingleInstance.handOver(dir, "forage://https%3A%2F%2Fyoutu.be%2FdQw4w9WgXcQ"))
            assertEquals("forage://https%3A%2F%2Fyoutu.be%2FdQw4w9WgXcQ", received.poll(5, TimeUnit.SECONDS))
            assertTrue(SingleInstance.handOver(dir, SingleInstance.SHOW))
            assertEquals(SingleInstance.SHOW, received.poll(5, TimeUnit.SECONDS))
            // Stopped (Forage closed): the next start is on its own again.
            listening.close()
            assertFalse(SingleInstance.handOver(dir, "forage://y"))
        } finally {
            dir.deleteRecursively()
        }
    }
}
