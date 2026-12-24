package forage.desktop

import forage.desktop.ui.Controls
import forage.desktop.ui.PAGE_CONTROLS
import forage.desktop.ui.controls
import kotlin.test.Test
import kotlin.test.assertEquals

/** mpv's controls in Forage's window. */
class ControlsScaleTest {
    @Test
    fun `on the page the box, a little bigger, in full screen the bar, growing with the screen as in mpv's window`() {
        assertEquals(Controls("box", PAGE_CONTROLS), controls(fullscreen = false, heightPx = 495f, screenScale = 1f))
        // Full screen: mpv's own default, sized for a 720 pixel high video.
        assertEquals(Controls("bottombar", 1.5), controls(true, 1080f, 1f))
        assertEquals(Controls("bottombar", 2.0), controls(true, 1440f, 1f))
        assertEquals(Controls("bottombar", 3.0), controls(true, 2160f, 1f))
        // A sharper screen (scaled twice): the page's box doubled too, rather than shrinking.
        assertEquals(Controls("box", PAGE_CONTROLS * 2), controls(false, 990f, 2f))
    }
}
