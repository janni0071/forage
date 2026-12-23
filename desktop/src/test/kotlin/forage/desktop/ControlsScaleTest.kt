package forage.desktop

import forage.desktop.ui.PAGE_CONTROLS
import forage.desktop.ui.controlsScale
import kotlin.test.Test
import kotlin.test.assertEquals

/** The size of mpv's controls in Forage's window. */
class ControlsScaleTest {
    @Test
    fun `on the page a size of their own, in full screen growing with the screen as in mpv's window`() {
        // The page's player area: the page's size.
        assertEquals(PAGE_CONTROLS, controlsScale(495f, 1f))
        // Full screen: mpv's own default, sized for a 720 pixel high video.
        assertEquals(1.5, controlsScale(1080f, 1f))
        assertEquals(2.0, controlsScale(1440f, 1f))
        assertEquals(3.0, controlsScale(2160f, 1f))
        // A sharper screen (scaled twice): the page's size doubled too, rather than shrinking.
        assertEquals(PAGE_CONTROLS * 2, controlsScale(990f, 2f))
    }
}
