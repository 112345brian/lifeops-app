package com.lifeops.briefing.ui

import com.lifeops.briefing.calendar.CalEvent
import com.lifeops.briefing.scheduling.TimeSpan
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class CalendarTitleAndSearchTest {
    @Test
    fun `the title names the month and year or the range`() {
        fun title(first: String, last: String) = periodTitle(LocalDate.parse(first), LocalDate.parse(last))
        assertEquals("Dec 2026", title("2026-12-28", "2026-12-31"))
        assertEquals("Nov – Dec 2026", title("2026-11-30", "2026-12-02"))
        assertEquals("Dec 2026 – Jan 2027", title("2026-12-30", "2027-01-02"))
    }

    private fun event(id: String, title: String, day: Int, repeats: Boolean = false, location: String? = null) =
        Instant.parse("2026-12-01T10:00:00Z").plusSeconds(day * 86_400L).let {
            CalEvent(id, 1, title, TimeSpan(it, it.plusSeconds(3600)), repeats = repeats, location = location)
        }

    @Test
    fun `events are found by title or place, coming ones first, repeats once`() {
        val events = listOf(
            event("old", "Dentist", 1), event("later", "Dentist", 20), event("soon", "Check-up", 12, location = "Dentist"),
            event("a", "Dentist class", 11, repeats = true), event("b", "Dentist class", 18, repeats = true),
            event("other", "Lunch", 12),
        )
        val now = Instant.parse("2026-12-10T00:00:00Z")
        assertEquals(listOf("a", "soon", "later", "old"), searchEvents(events, "dentist", now).map { it.id })
        assertEquals(emptyList<CalEvent>(), searchEvents(events, " \u0000", now))
    }
}
