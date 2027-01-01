package com.lifeops.briefing.ui

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class RoutineFormTest {
    private val today = LocalDate.of(2027, 1, 4)

    private fun errors(
        title: String = "Laundry", isNew: Boolean = true, sinceLast: Boolean = false, times: String = "1",
        days: String = "7", endsOn: String = "", endAfter: String = "",
    ) = routineFormErrors(title, isNew, sinceLast, times, days, endsOn, endAfter, today)

    @Test fun aGoodFormHasNoErrors() {
        assertEquals(RoutineFormErrors(), errors())
        assertEquals(RoutineFormErrors(), errors(times = " 4 ", endsOn = "2027-01-04", endAfter = "3"))
        // Only a new routine needs a name: an old one falls back to its id.
        assertEquals(RoutineFormErrors(), errors(title = " ", isNew = false))
    }

    @Test fun eachFieldSaysWhatIsWrongWithIt() {
        val bad = errors(title = " ", times = "0", days = "", endsOn = "2027-01-03", endAfter = "x")
        assertEquals("Give it a name", bad.title)
        assertEquals("Times must be 1 or more", bad.times)
        assertEquals("Days must be 1 or more", bad.days)
        assertEquals("Pick today or later", bad.endsOn)
        assertEquals("Use 1 or more, or leave it empty", bad.endAfter)
    }

    @Test fun countingFromTheLastTimeDoesNotAskForTimes() {
        assertEquals(RoutineFormErrors(), errors(sinceLast = true, times = ""))
    }
}
