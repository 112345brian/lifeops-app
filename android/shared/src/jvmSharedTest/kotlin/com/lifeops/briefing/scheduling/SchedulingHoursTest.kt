package com.lifeops.briefing.scheduling

import java.time.*
import org.junit.Assert.*
import org.junit.Test

class SchedulingHoursTest {
    private fun time(hour: Int) = LocalTime.of(hour, 0)
    @Test fun weeklyHoursClipAndMergeOverlaps() {
        val h = SchedulingHours(ZoneOffset.UTC, mapOf(DayOfWeek.MONDAY to
            listOf(DailyHours(time(9), time(12)), DailyHours(time(11), time(17)))))
        val start = Instant.parse("2026-12-28T10:00:00Z")
        val end = Instant.parse("2026-12-28T18:00:00Z")
        assertEquals(listOf(TimeSpan(start, Instant.parse("2026-12-28T17:00:00Z"))), schedulingWindows(h, start, end))
    }
    @Test fun blockedDayRemovesOvernightCarry() {
        val h = SchedulingHours(ZoneOffset.UTC, mapOf(DayOfWeek.MONDAY to listOf(DailyHours(time(22), time(2)))),
            mapOf(LocalDate.parse("2026-12-29") to emptyList()))
        assertTrue(schedulingWindows(h, Instant.parse("2026-12-29T00:00:00Z"), Instant.parse("2026-12-30T00:00:00Z")).isEmpty())
    }
    @Test fun overnightCarryIsIncludedAtHorizonStart() {
        val h = SchedulingHours(ZoneOffset.UTC, mapOf(DayOfWeek.MONDAY to listOf(DailyHours(time(22), time(2)))))
        val start = Instant.parse("2026-12-29T00:00:00Z")
        assertEquals(listOf(TimeSpan(start, start.plusSeconds(7200))), schedulingWindows(h, start, start.plusSeconds(86400)))
    }
    @Test fun springForwardUsesActualElapsedTime() {
        val h = SchedulingHours(ZoneId.of("America/Los_Angeles"), mapOf(DayOfWeek.SUNDAY to listOf(DailyHours(time(1), time(4)))))
        val result = schedulingWindows(h, Instant.parse("2026-03-08T00:00:00Z"), Instant.parse("2026-03-09T00:00:00Z"))
        assertEquals(Duration.ofHours(2), result.single().duration)
    }
}
