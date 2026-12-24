package forage.desktop

import forage.app.AppModel
import forage.app.Models
import forage.core.PlatformId
import forage.core.profile.VideoState
import forage.core.recommend.Cluster
import forage.core.recommend.ProfileVideo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Tastes as the screens use them: made, made from a topic, edited, liked into, switched, never Everything deleted. */
class TastesModelTest {
    private val dir = Files.createTempDirectory("forage-tastes").toFile()
    private val model = AppModel(dir, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined, DesktopStorage.plain(dir), Models(dir, DesktopPlatform), DesktopPlatform)
        .apply { runBlocking { reload() } }

    @AfterTest
    fun cleanUp() {
        model.close()
        dir.deleteRecursively()
    }

    private fun id(s: String) = PlatformId.youtube(s)

    @Test
    fun `a new taste gets its emoji, takes no name of Everything's, and can be renamed`() {
        assertTrue(model.profile.isEverything)
        assertEquals("That name is Everything's", model.createProfile("Everything"))
        assertEquals(null, model.createProfile("Learning", "🎓"))
        assertEquals("🎓 Learning", model.profile.label)
        assertEquals(listOf("Everything", "🎓 Learning"), model.profileList.map { it.first.label })
        assertEquals(null, model.editTaste("Studying", "📚"))
        assertEquals("📚 Studying", model.profile.label)
        assertEquals(listOf("Everything", "📚 Studying"), model.profileList.map { it.first.label })
    }

    @Test
    fun `a taste made from a topic holds its videos, and liking into a taste counts in Everything`() {
        val videos = (1..3).map { ProfileVideo(id("vid0000000$it"), "Video $it", null, FloatArray(4)) }
        model.makeTasteFrom(Cluster(0, videos, FloatArray(4), listOf("woodworking", "joinery", "tools")))
        val made = model.profileList.map { it.first }.firstOrNull { it.name == "Woodworking, joinery, tools" }
        assertNotNull(made)
        assertEquals(videos.map { it.id }.toSet(), model.profiles.entries(made, VideoState.LIKED).map { it.video }.toSet())
        // Still on Everything; a like for the taste counts there too.
        assertTrue(model.profile.isEverything)
        model.likeInto(listOf(id("bbbbbbbbbbb")), made)
        assertTrue(model.profiles.entries(made, VideoState.LIKED).any { it.video == id("bbbbbbbbbbb") })
        assertTrue(model.profiles.entries(model.profile, VideoState.LIKED).any { it.video == id("bbbbbbbbbbb") })
        assertEquals("Liked for Woodworking, joinery, tools", model.message)
    }

    @Test
    fun `Everything can't be deleted, and a deleted taste goes back to Everything`() {
        model.deleteProfile()
        assertEquals(1, model.profileList.size)
        model.createProfile("Evening")
        model.deleteProfile()
        assertTrue(model.profile.isEverything)
        assertEquals(listOf("Everything"), model.profileList.map { it.first.label })
    }

    @Test
    fun `a pick's reason names its topic, which opens Your taste there`() {
        assertEquals("Programming Humor", forage.app.ui.pickTopic("similar to \"A\"; near your Programming Humor topic"))
        assertEquals("dovetails", forage.app.ui.pickTopic("new channel near your dovetails topic; similar to 3 videos"))
        assertEquals(null, forage.app.ui.pickTopic("similar to \"A\""))
        model.openTopic("Programming Humor")
        assertEquals(forage.app.LibraryView.TASTE, model.libraryView)
        assertEquals("Programming Humor", model.focusTopic)
        assertTrue(!model.tasteIntroShown)
        model.dismissTasteIntro()
        assertTrue(model.tasteIntroShown && model.settings.tasteIntroShown)
    }

    @Test
    fun `a pick's reason reads as lines`() {
        assertEquals(
            listOf("Like “Hand-cut dovetails” and 2 more you liked.", "In your topic “Woodwork”.", "YouTube shows it next to “Planes”.", "Found by searching “joinery”."),
            forage.app.ui.explainPick("similar to 3 videos in your profile, e.g. \"Hand-cut dovetails\"; near your Woodwork topic", "related to \"Planes\"; search \"joinery\""),
        )
        assertEquals(
            listOf("From a channel you don't follow or watch yet.", "In your topic “Chess”.", "Like “The Sicilian”, which you liked.", "Uploaded lately, and you often watch this kind of video soon after it's out."),
            forage.app.ui.explainPick("new channel near your Chess topic; similar to \"The Sicilian\"; recent upload", ""),
        )
    }
}
