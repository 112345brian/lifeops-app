package com.lifeops.desktop

import com.lifeops.briefing.data.Recurrence
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TimesInDaysCellTest {
    private val done = setOf(LocalDate.of(2027, 1, 1))
    private val gym = Recurrence(7, Recurrence.Unit.DAY, afterDone = true, times = 4, doneOn = done)

    @Test fun `a table cell reads back what it shows`() {
        assertEquals("4 times in 7 days", repeatText(gym))
        assertEquals(gym.copy(doneOn = emptySet()), typedRepeat(repeatText(gym)))
        assertEquals("4 times in 7 days (custom)", repeatText(gym.copy(count = 3)))
        assertEquals(4, typedRepeat("4 times in 7 days (custom)")!!.times)
    }

    @Test fun `typing the rule again keeps the days already done`() {
        val typed = typedRepeat("4 times in 7 days")!!.toJson()
        val saved = repeatFor(typed, gym.toJson(), null, null, ZoneOffset.UTC)
        assertEquals(done, Recurrence.parse(saved)!!.doneOn)
        val plain = repeatFor(typedRepeat("every 7 days")!!.toJson(), gym.toJson(), null, null, ZoneOffset.UTC)
        assertTrue(Recurrence.parse(plain)!!.doneOn.isEmpty())
    }
}
