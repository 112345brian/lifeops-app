package com.lifeops.briefing.ui

import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.tasks.QuickRepeat
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.LocalDateTime

@RunWith(RobolectricTestRunner::class)
class QuickAddHooksTest {
    @Test
    fun `the phone reads every repeat the line parser writes`() {
        val deadline = LocalDateTime.parse("2027-01-31T23:59")
        assertEquals(Recurrence(1, Recurrence.Unit.DAY), Recurrence.parse(QuickRepeat(1, "day").toJson(deadline)))
        assertEquals(Recurrence(2, Recurrence.Unit.WEEK), Recurrence.parse(QuickRepeat(2, "week").toJson(null)))
        assertEquals(Recurrence(1, Recurrence.Unit.MONTH, 31), Recurrence.parse(QuickRepeat(1, "month").toJson(deadline)))
        assertEquals("Every 2 weeks", repeatLabel(QuickRepeat(2, "week").toJson(null)))
    }

    @Test
    fun `shared text becomes one line`() {
        assertEquals("A page https://x.test/a", sharedTaskText("https://x.test/a", "A page"))
        assertEquals("two lines", sharedTaskText("two\n\n lines\u0000", null))
        assertEquals("Body", sharedTaskText("Body", "Other"))
        assertEquals("Only subject", sharedTaskText(null, "Only subject"))
        assertEquals("", sharedTaskText("  \n ", ""))
        assertEquals(500, sharedTaskText("a".repeat(100_000), null).length)
    }
}
