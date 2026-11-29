package forage.desktop

import forage.app.AppModel
import forage.app.Models
import forage.core.PlatformId
import forage.core.source.Capability
import forage.core.source.ExtractorSource
import forage.core.source.SourceException
import forage.core.source.VideoDetails
import forage.core.source.VideoStub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ShortsTest {
    private val asked = AtomicInteger()
    private val short1 = PlatformId.youtube("short000001")
    private val short2 = PlatformId.youtube("short000002")
    private val video = PlatformId.youtube("video000001")
    private val long = PlatformId.youtube("long0000001")
    private val source = object : ExtractorSource {
        override val platform = "youtube"
        override val capabilities = setOf(Capability.SEARCH)
        override fun video(id: PlatformId): VideoDetails = throw SourceException.NotAvailable("offline")
        override fun search(query: String) = listOf(
            VideoStub(short1, "A Short", null, "C", 45, false),
            VideoStub(video, "A video", null, "C", 120, false),
            VideoStub(short2, "Another Short", null, "C", 30, false),
            VideoStub(long, "A long video", null, "C", 1200, false),
        )
        override fun watchUrl(id: PlatformId) = ""
        override fun checkShort(id: PlatformId): Boolean {
            asked.incrementAndGet()
            return id == short1 || id == short2
        }
    }

    private fun waitFor(condition: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (!condition()) {
            check(System.currentTimeMillis() < until) { "Waited 10 s in vain" }
            Thread.sleep(20)
        }
    }

    @Test
    fun `search results YouTube says are Shorts are marked, hidden when Shorts are off, and asked about once`() {
        val home = Files.createTempDirectory("shorts").toFile()
        val m = AppModel(home, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined, DesktopStorage.plain(home), Models(home, DesktopPlatform), DesktopPlatform) { source }
        try {
            runBlocking { m.reload() }
            m.settings.showShorts = false
            m.searchVideos("anything")
            // Only those up to three minutes are asked about; the Shorts then leave the results.
            waitFor { m.shortIds.size == 2 }
            waitFor { m.searchResults.map { it.id } == listOf(video, long) }
            assertEquals(3, asked.get())

            // Shown: they stay, marked as Shorts (for the upright row); nothing is asked again.
            m.settings.showShorts = true
            m.searchVideos("anything")
            waitFor { !m.searching }
            assertEquals(listOf(short1, short2), m.searchResults.filter { it.isShort }.map { it.id })
            assertTrue(video in m.searchResults.map { it.id })
            Thread.sleep(300)
            assertEquals(3, asked.get())
        } finally {
            m.close()
            home.deleteRecursively()
        }
    }
}
