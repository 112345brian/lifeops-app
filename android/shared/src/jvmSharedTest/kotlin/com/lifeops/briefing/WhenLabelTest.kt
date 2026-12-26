package com.lifeops.briefing

import com.lifeops.briefing.ui.whenLabel
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class WhenLabelTest {
    private val today = LocalDate.of(2026, 12, 26)

    @Test
    fun `reads relative to today`() {
        assertEquals("1:00 PM", whenLabel("2026-12-26T13:00:00", today))
        assertEquals("Tomorrow 9:05 AM", whenLabel("2026-12-27T09:05", today))
        assertEquals("Fri 9:00 AM", whenLabel("2027-01-01T09:00:00", today))
        assertEquals("Jan 2, 9:00 AM", whenLabel("2027-01-02T09:00:00", today))
        assertEquals("Dec 25, 9:00 AM", whenLabel("2026-12-25T09:00:00", today))
    }

    @Test
    fun `handles date-only, offsets and junk`() {
        assertEquals("Today", whenLabel("2026-12-26", today))
        assertEquals("3:00 PM", whenLabel("2026-12-26T15:00:00-05:00", today))
        assertEquals("", whenLabel("", today))
        assertEquals("soon", whenLabel("soon", today))
        assertEquals("2026-13-45T99:00", whenLabel("2026-13-45T99:00", today))
    }
}
