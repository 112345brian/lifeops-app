package com.lifeops.desktop

import com.lifeops.briefing.data.Recurrence
import org.junit.Assert.assertEquals
import org.junit.Test

class TimesInDaysCellTest {
    private val gym = Recurrence(7, Recurrence.Unit.DAY, afterDone = true, times = 4)

    @Test fun `a table cell reads back what it shows`() {
        assertEquals("4 times in 7 days", repeatText(gym))
        assertEquals(gym, typedRepeat(repeatText(gym)))
        assertEquals("4 times in 7 days (custom)", repeatText(gym.copy(count = 3)))
        assertEquals(4, typedRepeat("4 times in 7 days (custom)")!!.times)
    }
}
