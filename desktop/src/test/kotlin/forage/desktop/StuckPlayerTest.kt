package forage.desktop

import kotlin.test.Test
import kotlin.test.assertTrue

class StuckPlayerTest {
    @Test
    fun soundButNoPictureIsExplainedSo() {
        val lines = listOf("(+) Video --vid=1 (*) (vp9 1920x1080 30.000fps)", "(+) Audio --aid=1 (*) (opus 2ch 48000Hz)", "AO: [pipewire] 48000Hz stereo 2ch floatp")
        assertTrue("the first picture of the video didn't come" in stuckExplanation(lines, 90))
    }

    @Test
    fun otherwiseItJustSaysItStoppedIt() {
        val text = stuckExplanation(listOf("[ytdl_hook] ..."), 90)
        assertTrue("didn't start playing within 90 seconds" in text)
    }
}

class ResumeFormatTest {
    @Test
    fun resumingAsksForH264FirstAndFromTheStartNothingChanges() {
        kotlin.test.assertEquals(emptyList(), Players.startArgs(null))
        kotlin.test.assertEquals(emptyList(), Players.startArgs(0))
        val args = Players.startArgs(4035)
        assertTrue(args.single().startsWith("--ytdl-format=bestvideo[vcodec^=avc1]+bestaudio/"))
        // The usual choice stays as the fallback (Pornhub, or a video without H.264).
        assertTrue(args.single().endsWith(Players.MPV_ARGS.last().removePrefix("--ytdl-format=")))
    }
}
