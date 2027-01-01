package com.lifeops.briefing.availability

import com.lifeops.briefing.scheduling.HourSets

import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.data.nextInstance
import com.lifeops.briefing.data.withLead
import com.lifeops.briefing.scheduling.Due
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.dayPlan
import com.lifeops.briefing.scheduling.fits
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.sync.changes
import com.lifeops.briefing.sync.materialize
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AvailabilityTest {
    private val zone: ZoneId = ZoneOffset.UTC

    /** January 2027: the 4th is a Monday. */
    private fun at(day: Int, hour: Int, minute: Int = 0) = LocalDateTime.of(2027, 1, day, hour, minute)
    private fun millis(time: LocalDateTime) = time.atZone(zone).toInstant().toEpochMilli()
    private fun instant(time: LocalDateTime) = time.atZone(zone).toInstant()

    private fun task(earliest: LocalDateTime = at(4, 9), deadline: LocalDateTime? = null, repeat: String? = null) =
        SyncTask(
            "t", "Task", 3_600_000, 0, millis(earliest), deadline?.let(::millis), 0, false, false, 900_000,
            "[]", "[]", repeat, null, null, null,
        )

    @Test fun overnightWindowOpensMondayAndEndsTuesday() {
        val gate = RoutineGate("mon 18:00-07:00")
        assertFalse(gate.openAt(at(4, 17, 59)))
        assertTrue(gate.openAt(at(4, 18)))
        assertTrue(gate.openAt(at(5, 7)))
        assertFalse(gate.openAt(at(5, 7, 1)))
        assertEquals(at(5, 7), gate.span(at(4, 20))!!.end)
        assertEquals(at(4, 18), gate.opensAt(at(4, 12)))
        assertEquals(at(11, 18), gate.opensAt(at(5, 8)))
        assertThrows(NotAvailableException::class.java) { gate.require("Move the car", at(5, 8)) }
        gate.require("Move the car", at(5, 6))
        assertTrue(gate.answered(listOf("2027-01-04T19:00:00"), at(5, 6)))
        assertFalse(gate.answered(listOf("2026-12-29T06:00:00"), at(5, 6)))
    }

    @Test fun startDateAndUnreadableText() {
        val gate = RoutineGate(notBefore = at(6, 0))
        assertFalse(gate.openAt(at(5, 23)))
        assertTrue(gate.openAt(at(6, 0)))
        assertEquals(at(6, 0), gate.opensAt(at(4, 0)))
        // Text that cannot be read restricts nothing, and is refused when typed.
        assertTrue(RoutineGate("whenever").openAt(at(4, 0)))
        assertThrows(IllegalArgumentException::class.java) { WeeklyWindows.parse("mon 25:00-07:00") }
        assertNull(WeeklyWindows.parse("  "))
        val windows = WeeklyWindows.parse("mon-fri 09:00-12:00; sat,sun 10:00-14:00")!!
        assertEquals(windows, WeeklyWindows.parse(windows.text()))
        assertEquals(at(4, 0), RoutineGate.of("""{"not_before":"2027-01-04"}""", HourSets()).notBefore)
    }

    @Test fun aTaskCannotBeFinishedEarlyButCanAlwaysBeReopened() {
        val later = task(earliest = at(6, 9))
        assertThrows(NotAvailableException::class.java) { later.completedAs(true, millis(at(6, 8)), listOf(later)) }
        assertTrue(later.completedAs(true, millis(at(6, 9)), listOf(later)).completed)
        assertFalse(later.copy(completed = true).completedAs(false, millis(at(4, 0)), listOf(later)).completed)
    }

    @Test fun repeatsKeepTheOffsetBeforeTheDueTime() {
        val weekly = Recurrence(1, Recurrence.Unit.WEEK).toJson()
        val rule = withLead(weekly, millis(at(4, 18)), millis(at(5, 7)), zone)
        val first = task(earliest = at(4, 18), deadline = at(5, 7), repeat = rule)
        val next = nextInstance(first, millis(at(5, 6)), zone)!!
        assertEquals(millis(at(12, 7)), next.deadlineEpochMillis)
        assertEquals(millis(at(11, 18)), next.earliestStartEpochMillis)
        assertNull(Recurrence.parse(withLead(rule, null, millis(at(5, 7)), zone))!!.leadMinutes)
    }

    @Test fun chosenWeekdaysAndYearly() {
        val days = Recurrence(1, Recurrence.Unit.WEEK, days = setOf(DayOfWeek.MONDAY, DayOfWeek.THURSDAY))
        assertEquals(days, Recurrence.parse(days.toJson()))
        assertEquals(at(7, 0).toLocalDate(), days.step(at(4, 0).toLocalDate()))
        assertEquals(at(11, 0).toLocalDate(), days.step(at(7, 0).toLocalDate()))
        val yearly = Recurrence(1, Recurrence.Unit.YEAR)
        assertEquals(yearly, Recurrence.parse(yearly.toJson()))
        assertEquals(at(4, 0).toLocalDate().plusYears(1), yearly.step(at(4, 0).toLocalDate()))
    }

    private fun due(id: String, hours: Long, deadline: LocalDateTime, spec: String? = null, whole: Boolean = false) =
        Due(id, Duration.ofHours(hours), instant(deadline), hours = spec, whole = whole)

    @Test fun schedulingHoursLimitWhatFits() {
        val work = WorkHours(Duration.ofHours(8))
        fun short(spec: String?) =
            fits(listOf(due("a", 3, at(9, 0), spec)), instant(at(4, 9)), work, zone).getValue("a").short
        assertFalse(short(null))
        assertFalse(short("mon 18:00-22:00"))
        assertTrue(short("mon 18:00-20:00"))
    }

    @Test fun theDayScheduleKeepsToHoursAndDoesNotSplitAWholeTask() {
        val day = TimeSpan(instant(at(4, 9)), instant(at(4, 17)))
        val noon = listOf(TimeSpan(instant(at(4, 10)), instant(at(4, 11))))
        val hoursOnly = dayPlan(listOf(due("a", 1, at(9, 0), "mon 13:00-15:00")), day, instant(at(4, 9)), zone = zone)
        assertEquals(instant(at(4, 13)), hoursOnly.single().second.start)
        val whole = dayPlan(listOf(due("a", 2, at(9, 0), whole = true)), day, instant(at(4, 9)), noon, zone)
        assertEquals(TimeSpan(instant(at(4, 11)), instant(at(4, 13))), whole.single().second)
    }

    @Test fun newFieldsSurviveSync() {
        val full = task().copy(tags = listOf("Home"), hoursSpec = "daily 18:00-22:00", wholeBlock = true, dropIfMissed = true)
        val ops = changes(emptyList(), emptyList(), listOf(full), "phone", 5)
        assertEquals(full, materialize(ops).single())
    }
}
