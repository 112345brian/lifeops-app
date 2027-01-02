package com.lifeops.briefing

import org.junit.Assert.assertEquals
import org.junit.Test

class Issue21HeadingTest {
    @Test
    fun `a window routine that is not late is headed by its period`() {
        val window = RoutineStatus.Window(due = true, timesThisWindow = 1)
        assertEquals("This week", dueHeading(window, 7))
        assertEquals("Today", dueHeading(window, 1))
        assertEquals("This period", dueHeading(window, 10))
    }

    @Test
    fun `a since-last routine due but not late is due today`() {
        assertEquals("Today", dueHeading(RoutineStatus.SinceLast(due = true, daysSinceLast = 7), 7))
    }
}
