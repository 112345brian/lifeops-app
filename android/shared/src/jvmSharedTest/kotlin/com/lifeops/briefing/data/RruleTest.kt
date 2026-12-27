package com.lifeops.briefing.data

import com.lifeops.briefing.sync.SyncTask
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RruleTest {
    private val zone = ZoneId.of("UTC")
    private fun day(month: Int, day: Int) = LocalDate.of(2027, month, day)
    private fun rule(text: String, anchor: LocalDate = day(1, 12)) = recurrenceFromRrule(text, anchor, zone)!!
    private fun dates(text: String, from: LocalDate, n: Int): List<LocalDate> {
        val rule = Recurrence.parse(rule(text, from).toJson())!!
        return generateSequence(rule.step(from), rule::step).take(n).toList()
    }

    @Test fun `plain rules`() {
        assertEquals(Recurrence(1, Recurrence.Unit.DAY), rule("FREQ=DAILY;INTERVAL=1"))
        assertEquals(Recurrence(3, Recurrence.Unit.DAY), rule("RRULE:FREQ=DAILY;INTERVAL=3"))
        assertEquals(Recurrence(1, Recurrence.Unit.DAY, weekdays = true), rule("FREQ=DAILY;BYDAY=MO,TU,WE,TH,FR"))
        assertEquals(Recurrence(1, Recurrence.Unit.MONTH, 12), rule("FREQ=MONTHLY"))
        assertEquals(Recurrence(1, Recurrence.Unit.YEAR), rule("FREQ=YEARLY"))
        assertEquals(listOf(day(1, 14), day(1, 26)), dates("FREQ=WEEKLY;INTERVAL=2;BYDAY=TU,TH", day(1, 12), 2))
    }

    @Test fun `custom monthly and yearly rules`() {
        // Second Tuesdays of 2027.
        assertEquals(listOf(day(2, 9), day(3, 9), day(4, 13)), dates("FREQ=MONTHLY;BYDAY=2TU", day(1, 12), 3))
        assertEquals(listOf(day(1, 29), day(2, 26)), dates("FREQ=MONTHLY;BYDAY=MO,TU,WE,TH,FR;BYSETPOS=-1", day(1, 12), 2))
        assertEquals(listOf(day(1, 31), day(2, 28), day(3, 31)), dates("FREQ=MONTHLY;BYMONTHDAY=-1", day(1, 12), 3))
        assertEquals(listOf(day(1, 15), day(2, 1), day(2, 15)), dates("FREQ=MONTHLY;BYMONTHDAY=1,15", day(1, 12), 3))
        assertEquals(LocalDate.of(2027, 11, 25), rule("FREQ=YEARLY;BYMONTH=11;BYDAY=4TH").step(day(1, 12)))
        assertEquals(listOf(day(7, 12), LocalDate.of(2028, 1, 12)), dates("FREQ=YEARLY;BYMONTH=1,7", day(1, 12), 2))
    }

    @Test fun `the week can start on Sunday`() {
        // With weeks from Sunday, the Sunday after a Monday belongs to the next period.
        assertEquals(listOf(day(1, 24), day(1, 25)), dates("FREQ=WEEKLY;INTERVAL=2;BYDAY=SU,MO;WKST=SU", day(1, 11), 2))
    }

    @Test fun `what cannot be followed gives no rule`() {
        listOf(
            "", "FREQ=HOURLY", "FREQ=DAILY;BYHOUR=9", "FREQ=DAILY;INTERVAL=2;BYDAY=MO", "FREQ=DAILY;INTERVAL=x",
            "FREQ=DAILY;INTERVAL=0", "FREQ=MONTHLY;BYDAY=1MO,2TU", "FREQ=MONTHLY;BYDAY=0MO", "FREQ=MONTHLY;BYSETPOS=1",
            "FREQ=YEARLY;BYDAY=20MO", "FREQ=YEARLY;BYWEEKNO=2", "FREQ=WEEKLY;COUNT=0", "FREQ=WEEKLY;UNTIL=soon",
            "FREQ=WEEKLY;BYDAY=XX", "FREQ=WEEKLY;FREQ=DAILY", "nonsense\u0000",
        ).forEach { assertNull(it, recurrenceFromRrule(it, day(1, 12), zone)) }
    }

    @Test fun `an impossible rule still moves forward`() {
        assertTrue(rule("FREQ=YEARLY;BYMONTH=2;BYMONTHDAY=30").step(day(1, 12)) > day(1, 12))
    }

    private fun millis(date: LocalDate) = LocalDateTime.of(date, java.time.LocalTime.of(17, 0)).atZone(zone).toInstant().toEpochMilli()

    private fun task(json: String) = SyncTask(
        id = "a", title = "A", estimatedDurationMillis = 60_000, earliestStartEpochMillis = millis(day(1, 4)),
        deadlineEpochMillis = millis(day(1, 4)), recurrenceJson = json,
    )

    @Test fun `a counted series ends and undo still recognises its successor`() {
        val first = task(rule("FREQ=WEEKLY;COUNT=3").toJson())
        val second = nextInstance(first, millis(day(1, 4)), zone)!!
        assertEquals(2, Recurrence.parse(second.recurrenceJson)!!.count)
        assertTrue(isUntouchedSuccessor(first, second))
        val third = nextInstance(second, millis(day(1, 11)), zone)!!
        assertNull(nextInstance(third, millis(day(1, 18)), zone))
        // Missed weeks count against it too.
        assertNull(nextInstance(first, millis(day(1, 20)), zone))
        assertFalse(isUntouchedSuccessor(first, second.copy(recurrenceJson = rule("FREQ=DAILY").toJson())))
    }

    @Test fun `until and skipped dates`() {
        val rule = rule("FREQ=WEEKLY;UNTIL=20270118T235959Z").copy(except = setOf(day(1, 11)))
        val next = nextInstance(task(rule.toJson()), millis(day(1, 4)), zone)!!
        assertEquals(millis(day(1, 18)), next.deadlineEpochMillis)
        assertNull(nextInstance(next, millis(day(1, 18)), zone))
        assertEquals(setOf(day(1, 11)), Recurrence.parse(rule.toJson())!!.except)
        assertEquals(DayOfWeek.MONDAY, Recurrence.parse(rule.toJson())!!.weekStart)
    }
}
