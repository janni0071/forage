package forage.desktop

import forage.app.VideoPage
import forage.core.PlatformId
import forage.core.source.VideoStub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UprightTest {
    private val model = DesktopModel(Files.createTempDirectory("upright").toFile(), CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined)

    @Test
    fun theShapeThePlayerSaysWinsOverBeingAShort() {
        val id = PlatformId.youtube("aaaaaaaaaaa")
        assertFalse(model.upright(VideoPage(id)))
        assertTrue(model.upright(VideoPage(id, aspect = 9f / 16f)))
        assertFalse(model.upright(VideoPage(id, aspect = 16f / 9f)))
    }

    @Test
    fun aShortOpenedAsOneIsUprightBeforeItPlays() {
        val id = PlatformId.youtube("bbbbbbbbbbb")
        runCatching { model.showVideo(VideoStub(id, "A Short", null, null, 30, true, null)) }
        assertTrue(model.upright(VideoPage(id)))
        // Played, it turns out wide after all: the player's word counts.
        assertFalse(model.upright(VideoPage(id, aspect = 16f / 9f)))
    }
}
