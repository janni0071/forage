package forage.desktop

import forage.app.ui.formatViews
import kotlin.test.Test
import kotlin.test.assertEquals

class FormatViewsTest {
    @Test
    fun `view counts read short`() {
        assertEquals("842 views", formatViews("842"))
        assertEquals("1 view", formatViews("1"))
        assertEquals("15K views", formatViews("15234"))
        assertEquals("1.2M views", formatViews("1234567"))
        assertEquals("3M views", formatViews("3000000"))
        assertEquals("1.5B views", formatViews("1,500,000,000"))
        assertEquals(null, formatViews(null))
        assertEquals(null, formatViews("unknown"))
    }
}
