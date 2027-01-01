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
    fun `shared text becomes a name and notes`() {
        assertEquals(SharedTask("A page", "https://x.test/a"), sharedTask("https://x.test/a", "A page"))
        assertEquals(SharedTask("A page", "https://x.test/a"), sharedTask("A page\nhttps://x.test/a", "A page"))
        assertEquals(SharedTask("two", "lines"), sharedTask("two\n\n lines\u0000", null))
        assertEquals(SharedTask("buy milk", ""), sharedTask("buy milk", null))
        assertEquals(SharedTask("Read this", "Read this https://x.test/a"), sharedTask("Read this https://x.test/a", null))
        assertEquals(SharedTask("x.test", "https://www.x.test/a"), sharedTask("https://www.x.test/a", null))
        assertEquals(SharedTask("Other", "Body"), sharedTask("Body", "Other"))
        assertEquals(SharedTask("Only subject", ""), sharedTask(null, "Only subject"))
        assertEquals(SharedTask("", ""), sharedTask("  \n ", ""))
        val long = sharedTask("a".repeat(100_000), null)
        assertEquals(100, long.name.length)
        assertEquals(10_000, long.notes.length)
    }
}
