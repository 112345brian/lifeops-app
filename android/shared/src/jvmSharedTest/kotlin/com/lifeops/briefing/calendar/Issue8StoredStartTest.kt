package com.lifeops.briefing.calendar

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class Issue8StoredStartTest {
    private val zone = ZoneId.of("America/New_York")

    @Test
    fun aTimedEventStartsWhenItIsStored() {
        val at = Instant.parse("2027-03-05T20:00:00Z")
        assertEquals(at, storedStart(at.toEpochMilli(), false, zone))
    }

    @Test
    fun anAllDayEventStartsAtTheLocalMidnightOfItsUtcDate() {
        val stored = Instant.parse("2027-03-05T00:00:00Z").toEpochMilli()
        assertEquals(LocalDate.parse("2027-03-05").atStartOfDay(zone).toInstant(), storedStart(stored, true, zone))
    }
}
