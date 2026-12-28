package com.lifeops.briefing.tasks

import com.lifeops.briefing.sync.SyncTask
import java.time.LocalDateTime
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class TaskRulesTest {
    private val now = 1_800_000_000_000L
    private val daily = SyncTask(
        "local:a", "Water", 600_000, earliestStartEpochMillis = now - 1000, deadlineEpochMillis = now + 1000,
        recurrenceJson = """{"every":1,"unit":"day"}""",
    )

    @Test fun titles() {
        assertEquals("a b", cleanTitle("  a\u0000 b "))
        assertEquals(500, cleanTitle("x".repeat(900)).length)
        for (blank in listOf("", "   ", "\u0000")) assertThrows(IllegalArgumentException::class.java) { cleanTitle(blank) }
    }

    @Test fun `a due date without a time is the end of the day`() {
        assertEquals(LocalDateTime.parse("2027-01-04T23:59"), parseDueAt(" 2027-01-04 "))
        assertEquals(LocalDateTime.parse("2027-01-04T17:00"), parseDueAt("2027-01-04 17:00"))
        assertEquals(LocalDateTime.parse("2027-01-04T17:00:30"), parseDueAt("2027-01-04T17:00:30"))
        for (bad in listOf("", "soon", "2027-13-01", "2027-01-04 25:00")) {
            assertThrows(IllegalArgumentException::class.java) { parseDueAt(bad) }
        }
    }

    @Test fun `finishing makes the next one and reopening takes it back`() {
        val done = completedWithRepeat(listOf(daily), daily.id, true, now, ZoneOffset.UTC)
        assertEquals(2, done.size)
        assertEquals(done, completedWithRepeat(done, daily.id, true, now, ZoneOffset.UTC))
        assertEquals(listOf(daily), completedWithRepeat(done, daily.id, false, now, ZoneOffset.UTC))
    }

    @Test fun `an unknown task is refused`() {
        assertThrows(IllegalArgumentException::class.java) { completedWithRepeat(emptyList(), "x", true, now) }
    }
}
