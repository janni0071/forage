package forage.desktop

import forage.app.ui.dayLabel
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals

class DayLabelTest {
    private val today = LocalDate.of(2026, 11, 28) // a Saturday

    @Test
    fun `the history's days read as people say them`() {
        assertEquals("Today", dayLabel(today, today))
        assertEquals("Yesterday", dayLabel(today.minusDays(1), today))
        assertEquals(today.minusDays(3).dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.getDefault()), dayLabel(today.minusDays(3), today))
        assertEquals("15 November", dayLabel(LocalDate.of(2026, 11, 15), today))
        assertEquals("24 December 2025", dayLabel(LocalDate.of(2025, 12, 24), today))
    }
}
