package forage.desktop

import forage.app.AppModel
import forage.app.Models
import forage.app.NewUpload
import forage.app.Platform
import forage.app.UploadNotices
import forage.core.PlatformId
import forage.core.source.Capability
import forage.core.source.ChannelFeed
import forage.core.source.CreatorOrder
import forage.core.source.CreatorVideos
import forage.core.source.ExtractorSource
import forage.core.source.SourceException
import forage.core.source.VideoDetails
import forage.core.source.VideoStub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Creators' pages (all their videos, newest or most watched) and bells (a notification when they upload). */
class CreatorPagesTest {
    private fun id(s: String) = PlatformId.youtube(s)
    private val wren = id("UCwren")
    private fun stub(v: String, uploaded: Instant? = Instant.parse("2026-11-01T00:00:00Z"), channel: PlatformId = wren) =
        VideoStub(id(v), "Video $v", channel, "Workshop Wren", 600, false, uploaded, views = 1_200)

    private val dir = Files.createTempDirectory("forage-creators").toFile()

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private val asked = ArrayList<String>()
    private var feed = listOf(stub("old"))

    private val source = object : ExtractorSource {
        override val platform = "youtube"
        override val capabilities = setOf(Capability.CHANNEL_FEED, Capability.CREATOR_PLAYLISTS)
        override fun video(id: PlatformId): VideoDetails = throw SourceException.NotAvailable("offline")
        override fun search(query: String): List<VideoStub> = emptyList()
        override fun watchUrl(id: PlatformId) = "https://www.youtube.com/watch?v=${id.id}"
        override fun forPlatform(platform: String) = takeIf { platform == "youtube" }
        override fun channelFeed(channel: PlatformId, name: String?): ChannelFeed {
            asked += "feed ${channel.id}"
            return ChannelFeed(if (channel == wren) feed else listOf(stub("other-${feed.size}", Instant.now(), channel)), "Workshop Wren")
        }
        override fun creatorPlaylists(channel: PlatformId, next: Any?) = forage.core.source.CreatorPlaylists(
            listOf(forage.core.source.CreatorPlaylist("https://www.youtube.com/playlist?list=PLjoints", "Joinery", 2, null)),
        )
        override fun playlistVideos(playlist: forage.core.source.CreatorPlaylist, next: Any?): CreatorVideos {
            asked += "playlist ${playlist.title}"
            return CreatorVideos(listOf(stub("j1"), stub("j2", channel = id("UCguest")).copy(channelName = "A Guest")))
        }
        override fun playback(id: PlatformId): forage.core.source.Playback =
            throw SourceException.NotAvailable("Not available: streams of $id (This video is only available to members of this channel)")
        override fun creatorVideos(channel: PlatformId, name: String?, order: CreatorOrder, next: Any?): CreatorVideos {
            asked += "$order ${next ?: 1}"
            return when (order) {
                CreatorOrder.LATEST -> if (next == null) CreatorVideos(listOf(stub("l1"), stub("l2")), next = 2, name = "Workshop Wren")
                else CreatorVideos(listOf(stub("l2"), stub("l3")), next = null)
                CreatorOrder.POPULAR -> CreatorVideos(listOf(stub("p1")), next = null)
            }
        }
    }

    private val shown = ArrayList<NewUpload>()
    private var allow = true
    private val notices = object : UploadNotices {
        override val allowed get() = allow
        override fun show(uploads: List<NewUpload>) {
            shown += uploads
        }
    }
    private val platform = object : Platform by DesktopPlatform {
        override val uploadNotices: UploadNotices = notices
    }

    private val model = AppModel(
        dir, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined, DesktopStorage.plain(dir),
        Models(dir, DesktopPlatform), platform,
    ) { source }.apply { runBlocking { reload() } }

    @Test
    fun `a creator's page loads page after page, keeps each order, and Back goes the way it came`() {
        // From a video's page: theirs goes on top of it.
        model.showVideo(stub("watching"))
        model.openCreator(wren, "Workshop Wren")
        assertEquals(wren, model.creatorPage?.channel)
        assertEquals(listOf("l1", "l2"), model.creatorPage!!.list.videos.map { it.id.id })
        assertFalse(model.creatorPage!!.list.end)

        // Further down, the next page: what it repeats is left out, and it's the last.
        model.moreCreatorVideos()
        assertEquals(listOf("l1", "l2", "l3"), model.creatorPage!!.list.videos.map { it.id.id })
        assertTrue(model.creatorPage!!.list.end)
        model.moreCreatorVideos()
        assertEquals(listOf("LATEST 1", "LATEST 2"), asked)

        // Most watched, then back to the newest without asking again.
        model.creatorOrder(CreatorOrder.POPULAR)
        assertEquals(listOf("p1"), model.creatorPage!!.list.videos.map { it.id.id })
        assertEquals(1_200L, model.creatorPage!!.list.videos.single().views)
        model.creatorOrder(CreatorOrder.LATEST)
        assertEquals(3, model.creatorPage!!.list.videos.size)
        assertEquals(3, asked.size)

        // A video from their page goes on top; Back returns to the page, then to the first video.
        model.showVideo(model.creatorPage!!.list.videos.first())
        assertNull(model.creatorPage)
        assertEquals("l1", model.videoPage?.id?.id)
        model.back()
        assertEquals(wren, model.creatorPage?.channel)
        model.back()
        assertNull(model.creatorPage)
        assertEquals("watching", model.videoPage?.id?.id)
        model.back()
        assertFalse(model.canGoBack)
    }

    @Test
    fun `following from a creator's page shows at once, and a tab leaves the page`() {
        model.openCreator(wren, "Workshop Wren")
        model.toggleFollow(forage.app.Creator(wren, "Workshop Wren"))
        assertTrue(model.following.any { it.channel == wren })
        assertTrue(model.library.follows(wren))
        model.go(forage.app.Screen.SUBSCRIPTIONS)
        assertNull(model.creatorPage)
        assertTrue(model.creatorStack.isEmpty())
    }

    /** Checks of several channels pause between them, and finish after the call returns. */
    private fun refresh() {
        model.refreshFeeds(force = true)
        val until = System.currentTimeMillis() + 10_000
        while (model.checkingFeeds && System.currentTimeMillis() < until) Thread.sleep(20)
    }

    @Test
    fun `a bell rings for a new upload of theirs, not for their back catalogue or anyone else's`() {
        model.library.follow(wren, "Workshop Wren")
        model.library.follow(id("UCother"), "Someone Else")
        refresh()
        assertTrue(shown.isEmpty())

        model.toggleBell(wren)
        assertTrue(model.following.single { it.channel == wren }.bell)
        assertEquals("You'll get a notification when Workshop Wren uploads", model.message)

        // A new video, and an old one listed for the first time (made public late): only the new one rings.
        feed = listOf(stub("new", Instant.now()), stub("late", Instant.now().minus(Duration.ofDays(30)))) + feed
        refresh()
        assertEquals(listOf("new"), shown.map { it.video.id.id })
        assertEquals("Workshop Wren", shown.single().creator)
        assertEquals("https://www.youtube.com/watch?v=new", shown.single().link)

        // Checked just now: the check in the background leaves them be.
        val before = asked.size
        runBlocking { model.checkBells() }
        assertEquals(before, asked.size)

        // Bell off: nothing more.
        model.toggleBell(wren)
        assertFalse(model.following.single { it.channel == wren }.bell)
        feed = listOf(stub("newer", Instant.now())) + feed
        refresh()
        assertEquals(1, shown.size)
    }

    @Test
    fun `a bell switched on where notifications are off says so`() {
        allow = false
        model.library.follow(wren, "Workshop Wren")
        runBlocking { model.reload() }
        model.toggleBell(wren)
        assertTrue(model.following.single().bell)
        assertTrue("notifications are off" in model.message.orEmpty(), model.message)
    }

    @Test
    fun `started only for the check in the background, Forage checks just those with a bell`() {
        model.library.follow(wren, "Workshop Wren")
        model.library.follow(id("UCother"), "Someone Else")
        model.library.setBell(wren, true)
        asked.clear()
        // Loading the library leaves the subscriptions' check for the screens.
        runBlocking { model.reload(refresh = false) }
        assertTrue(asked.isEmpty(), asked.toString())
        runBlocking { model.checkBells() }
        assertEquals(listOf("feed UCwren"), asked)
        assertFalse(model.checkingFeeds)
    }

    @Test
    fun `a creator's playlists open to their videos, and Back goes from a playlist to the list of them`() {
        model.openCreator(wren, "Workshop Wren")
        assertTrue(model.hasCreatorPlaylists(wren))
        model.showCreatorPlaylists()
        assertEquals(listOf("Joinery"), model.creatorPage!!.playlists.playlists.map { it.title })
        assertTrue(model.creatorPage!!.playlists.end)
        model.openCreatorPlaylist(model.creatorPage!!.playlists.playlists.single())
        assertEquals(listOf("j1", "j2"), model.creatorPage!!.list.videos.map { it.id.id })
        model.back()
        assertNull(model.creatorPage!!.playlist)
        assertTrue(model.creatorPage!!.showingPlaylists)
        // Back to their videos, as they were.
        model.creatorOrder(CreatorOrder.LATEST)
        assertEquals(listOf("l1", "l2"), model.creatorPage!!.list.videos.map { it.id.id })
        model.back()
        assertNull(model.creatorPage)
    }

    @Test
    fun `a members-only video started on a phone says so on its page, with nothing to try again`() {
        val phone = object : Platform by DesktopPlatform {
            override val isMobile = true
            override val players = listOf(forage.app.Player.IN_APP)
            // A phone's own player needs nothing installed (on a computer it needs mpv).
            override fun playerProblem(player: forage.app.Player): String? = null
            override val uploadNotices: UploadNotices = notices
        }
        val dir2 = Files.createTempDirectory("forage-phone").toFile()
        val m = AppModel(dir2, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined, DesktopStorage.plain(dir2), Models(dir2, phone), phone) { source }
        try {
            runBlocking { m.reload() }
            m.showVideo(stub("members"))
            val page = m.videoPage!!
            assertFalse(page.playing)
            assertNull(page.playbackProblem)
            assertTrue(page.gone)
            assertEquals("Members only", forage.app.unavailable(page.problem).label)
        } finally {
            m.close()
            dir2.deleteRecursively()
        }
    }

    @Test
    fun `mpv failures that pass are tried again, those that won't aren't, and each is said in a sentence`() {
        val refused = listOf("[youtube] abc: Downloading webpage", "ERROR: [youtube] abc: Unable to download API page: HTTP Error 403: Forbidden")
        assertTrue(playerFailurePasses(refused))
        assertEquals("mpv couldn't get the video from YouTube, even after 3 tries. That usually passes: try again in a minute.", playerFailureSummary("mpv", refused, 3))
        val members = listOf("ERROR: [youtube] abc: Join this channel to get access to members-only content like this video")
        assertFalse(playerFailurePasses(members))
        assertTrue(playerFailureSummary("mpv", members, 1).startsWith("This video is for the channel's paying members"))
        assertFalse(playerFailurePasses(listOf("ERROR: [youtube] abc: Sign in to confirm you're not a bot")))
    }
}
