package forage.desktop

import kotlin.test.Test
import kotlin.test.assertTrue

class StuckPlayerTest {
    @Test
    fun soundButNoWindowIsExplainedAsTheWindow() {
        val lines = listOf("(+) Video --vid=1 (*) (vp9 1920x1080 30.000fps)", "(+) Audio --aid=1 (*) (opus 2ch 48000Hz)", "AO: [pipewire] 48000Hz stereo 2ch floatp")
        assertTrue("didn't open its window" in stuckExplanation(lines, 90))
    }

    @Test
    fun otherwiseItJustSaysItStoppedIt() {
        val text = stuckExplanation(listOf("[ytdl_hook] ..."), 90)
        assertTrue("didn't start playing within 90 seconds" in text)
    }
}

class StalledDecodingTest {
    private fun output() = PlayerOutput(ProcessBuilder("true").start(), null)

    @Test
    fun soundWithoutAPictureAfterHardwareDecodingIsAStall() {
        val out = output()
        out.note("[vo/gpu] Loading hwdec driver 'vaapi'")
        out.note("AO: [pipewire] 48000Hz stereo 2ch floatp")
        val later = System.nanoTime() + 13_000_000_000L
        assertTrue(out.stalledDecoding(12_000_000_000L, later))
        kotlin.test.assertFalse(out.stalledDecoding(12_000_000_000L), "not yet")
        out.note("VO: [gpu] 1920x1080 vaapi[nv12]")
        kotlin.test.assertFalse(out.stalledDecoding(12_000_000_000L, later), "the picture came")
    }

    @Test
    fun withoutHardwareDecodingItIsNot() {
        val out = output()
        out.note("AO: [pipewire] 48000Hz stereo 2ch floatp")
        kotlin.test.assertFalse(out.stalledDecoding(12_000_000_000L, System.nanoTime() + 60_000_000_000L))
    }
}
