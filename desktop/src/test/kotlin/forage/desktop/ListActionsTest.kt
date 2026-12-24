package forage.desktop

import forage.app.AppModel
import forage.app.Models
import forage.app.Platform
import forage.app.Player
import forage.core.PlatformId
import forage.core.source.Capability
import forage.core.source.ExtractorSource
import forage.core.source.Playback
import forage.core.source.SourceException
import forage.core.source.VideoDetails
import forage.core.source.VideoStub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Lists without Play buttons: removals wait for Undo, and on a phone opening a video plays it. */
class ListActionsTest {
    private val dir = Files.createTempDirectory("list-actions").toFile()
    private val offline = object : ExtractorSource {
        override val platform = "youtube"
        override val capabilities = setOf(Capability.SEARCH)
        override fun video(id: PlatformId): VideoDetails = throw SourceException.NotAvailable("offline")
        override fun search(query: String): List<VideoStub> = emptyList()
        override fun watchUrl(id: PlatformId) = ""
        override fun playback(id: PlatformId) = Playback(embedUrl = "https://example.invalid/$id")
        override fun parseLink(text: String): PlatformId? =
            if (Regex("[A-Za-z0-9_-]{11}").matches(text.trim())) PlatformId.youtube(text.trim()) else forage.core.YouTubeUrls.video(text)?.id
    }
    private val models = ArrayList<AppModel>()

    private fun model(platform: Platform = DesktopPlatform): AppModel =
        AppModel(dir, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined, DesktopStorage.plain(dir), Models(dir, platform), platform) { offline }
            .also { models += it; runBlocking { it.reload() } }

    @AfterTest
    fun cleanUp() {
        models.forEach { it.close() }
        dir.deleteRecursively()
    }

    private fun waitFor(condition: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (!condition()) {
            check(System.currentTimeMillis() < until) { "Waited 10 s in vain" }
            Thread.sleep(20)
        }
    }

    @Test
    fun `a removal hides the video at once, and is done only if not undone`() {
        val m = model()
        val a = PlatformId.youtube("aaaaaaaaaa1")
        var done = 0
        m.removeWithUndo(a, "Removed from the queue") { done++ }
        assertTrue(m.removing(a))
        assertEquals("Removed from the queue", m.pendingRemoval?.text)
        m.undoRemoval()
        assertFalse(m.removing(a))
        assertNull(m.pendingRemoval)
        // A second removal does the one before it at once.
        val b = PlatformId.youtube("bbbbbbbbbb1")
        m.removeWithUndo(a, "Removed") { done++ }
        m.removeWithUndo(b, "Removed") { done += 10 }
        assertEquals(1, done)
        assertTrue(m.removing(b))
        // Left alone, it's done after a few seconds.
        waitFor { m.pendingRemoval == null }
        assertEquals(11, done)
    }

    @Test
    fun `on a computer opening a video opens its page, and plays it there with In Forage`() {
        val m = model()
        val id = PlatformId.youtube("cccccccccc1")
        // mpv in its own window (or the browser): the page, and Play there.
        m.choosePlayer(Player.MPV)
        assertFalse(m.playsOnOpen)
        m.showVideo(id, "A video")
        assertFalse(m.videoPage!!.playing)
        m.closeAllVideos()
        // Forage's own player (mpv inside its window): it starts, as on a phone.
        m.choosePlayer(Player.IN_APP)
        assertTrue(m.playsOnOpen)
    }

    @Test
    fun `on a phone opening a video plays it, and it counts as watched only after a few seconds`() {
        val phone = object : Platform by DesktopPlatform {
            override val isMobile = true
            override val players = listOf(Player.IN_APP)
        }
        val m = model(phone)
        m.choosePlayer(Player.IN_APP)
        assertTrue(m.playsOnOpen)
        val id = PlatformId.youtube("dddddddddd1")
        m.showVideo(id, "A video")
        assertTrue(m.videoPage!!.playing)
        // An accidental tap: no history.
        m.notePosition(id, 2, 600)
        Thread.sleep(200)
        assertFalse(id in m.library.watchedIds())
        // Played a few seconds: it counts.
        m.notePosition(id, 6, 600)
        waitFor { id in m.library.watchedIds() }
    }

    @Test
    fun `a video playing on a phone plays on in the background unless switched off, and says what it is`() {
        val phone = object : Platform by DesktopPlatform {
            override val isMobile = true
            override val players = listOf(Player.IN_APP)
        }
        val m = model(phone)
        m.choosePlayer(Player.IN_APP)
        assertTrue(m.playsInBackground)
        assertNull(m.nowPlaying())
        val id = PlatformId.youtube("eeeeeeeeee1")
        m.showVideo(id, "A video", channelName = "A Channel")
        assertEquals("A video", m.nowPlaying()?.title)
        assertEquals("A Channel", m.nowPlaying()?.creator)
        m.settings.backgroundPlay = false
        assertFalse(m.playsInBackground)
    }

    @Test
    fun `links from elsewhere open their video, forage links too, and a copied one is offered once`() {
        val m = model()
        val rick = PlatformId.youtube("dQw4w9WgXcQ")
        assertEquals(rick, m.linkedVideo("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertEquals(rick, m.linkedVideo("https://youtu.be/dQw4w9WgXcQ?t=42"))
        assertEquals(rick, m.linkedVideo("forage://https%3A%2F%2Fwww.youtube.com%2Fwatch%3Fv%3DdQw4w9WgXcQ"))
        assertEquals(rick, m.linkedVideo("forage://https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        // Some browsers fold the two slashes of a link inside another.
        assertEquals(rick, m.linkedVideo("forage://https:/www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertEquals(rick, m.linkedVideo("Watch this: https://m.youtube.com/watch?v=dQw4w9WgXcQ !"))
        // Not links: an 11-letter word isn't taken for a video.
        assertNull(m.linkedVideo("programming"))
        assertNull(m.linkedVideo("https://example.com/watch?v=dQw4w9WgXcQ"))

        assertNull(m.openLink("forage://https%3A%2F%2Fyoutu.be%2FdQw4w9WgXcQ"))
        assertEquals(rick, m.videoPage?.id)
        assertEquals("That isn't a link to a video Forage can open", m.openLink("forage://nothing"))

        // Copied elsewhere: offered once, not again for the same text, not for the video on screen.
        m.closeVideo()
        m.offerCopiedLink("https://www.youtube.com/watch?v=dQw4w9WgXcQ")
        assertEquals(rick, m.linkOffer?.id)
        m.dismissLinkOffer()
        m.offerCopiedLink("https://www.youtube.com/watch?v=dQw4w9WgXcQ")
        assertNull(m.linkOffer)
        m.offerCopiedLink("Just some text")
        assertNull(m.linkOffer)
        m.offerCopiedLink("https://youtu.be/aaaaaaaaaa1")
        m.openLinkOffer()
        assertEquals(PlatformId.youtube("aaaaaaaaaa1"), m.videoPage?.id)
        assertNull(m.linkOffer)
        m.offerCopiedLink("https://www.youtube.com/watch?v=aaaaaaaaaa1&list=x")
        assertNull(m.linkOffer)
    }
}
