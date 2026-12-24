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

    private val zone = java.time.ZoneId.of("Europe/Berlin")
    private fun at(date: LocalDate, hour: Int) = date.atTime(hour, 0).atZone(zone).toInstant()

    @Test
    fun `an upload's age counts calendar days, not 24 hours`() {
        val now = at(today, 10)
        // Yesterday evening is yesterday, though only 14 hours ago.
        assertEquals("yesterday", forage.app.ui.formatAge(at(today.minusDays(1), 20), now, zone))
        assertEquals("today", forage.app.ui.formatAge(at(today, 1), now, zone))
        // The day before yesterday, late: 2 days, though under 48 hours.
        assertEquals("2 days ago", forage.app.ui.formatAge(at(today.minusDays(2), 23), now, zone))
        assertEquals("1 week ago", forage.app.ui.formatAge(at(today.minusDays(8), 9), now, zone))
        assertEquals("2 months ago", forage.app.ui.formatAge(at(today.minusDays(70), 9), now, zone))
        assertEquals("1 year ago", forage.app.ui.formatAge(at(today.minusDays(400), 9), now, zone))
        // A clock a little ahead elsewhere: not "in the future", just today.
        assertEquals("today", forage.app.ui.formatAge(at(today, 11), now, zone))
    }
}
